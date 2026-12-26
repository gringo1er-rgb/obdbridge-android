#!/usr/bin/env python3
"""Relais public → Hermes.

La voiture est sur le réseau mobile ; la machine d'Hermes est derrière une Livebox
sans port ouvert. Ce script fait le trajet inverse : il VIENT chercher les relevés
sur le relais public (hébergement Infomaniak), puis les injecte dans le webhook
local de Hermes, signé au secret de la route.

    voiture --4G--> ingest.php  --(ce script, en cron)-->  localhost:8644/webhooks/obd
                                                                    |
                                                        script de route obd-ingest.py
                                                                    |
                                                    alerte Monal uniquement si notable

Aucun port entrant, aucun tunnel, aucun fournisseur de plus.
"""
import base64
import hashlib
import hmac
import json
import os
import re
import subprocess
import sys
import time
import urllib.request
import datetime

HOME = os.environ.get("HERMES_HOME") or os.path.expanduser("~/.hermes")
STATE = os.path.join(HOME, "obd", "relay-offset.json")
# l'archive durable vit ICI, pas chez l'hébergeur du relais : le relais public
# n'est qu'un tuyau, on en réduit la rétention d'autant
ARCHIVE = os.path.join(HOME, "obd", "archive")

# --- configuration : tout est surchargeable par l'environnement ---------------
# Relais public : la VM aaPanel derrière https://hermes.del-aguila.eu
# (avant : l'hébergement Infomaniak, surchargeable via OBD_RELAY_HOST / OBD_RELAY_FILE)
RELAY_HOST = os.environ.get("OBD_RELAY_HOST", "aapanel")
RELAY_DIR = os.environ.get("OBD_RELAY_DIR",
                           "/www/wwwroot/hermes.del-aguila.eu/obd-data")
RELAY_FILE = os.environ.get("OBD_RELAY_FILE",
                            RELAY_DIR + "/obd-$(date -u +%F).jsonl")
RELAY_YESTERDAY = os.environ.get("OBD_RELAY_FILE_YESTERDAY",
                                 RELAY_DIR + "/obd-$(date -u -d yesterday +%F).jsonl")
WEBHOOK_URL = os.environ.get("OBD_WEBHOOK_URL", "http://localhost:8644/webhooks/obd")
ROUTES_FILE = os.path.join(HOME, "webhook_subscriptions.json")
WEBHOOK_ROUTE = os.environ.get("OBD_WEBHOOK_ROUTE", "obd")


def secret_route():
    """Secret réellement retenu par la route webhook."""
    try:
        with open(ROUTES_FILE, encoding="utf-8") as f:
            return json.load(f)[WEBHOOK_ROUTE]["secret"]
    except Exception as e:
        print("secret de route introuvable (%s) — lancer hermes/subscribe.sh" % e)
        return None


def lire_depuis_relais():
    """Les relevés du jour et de la veille, dans l'ordre d'arrivée."""
    cmd = "cat %s 2>/dev/null; cat %s 2>/dev/null" % (RELAY_FILE, RELAY_YESTERDAY)
    r = subprocess.run(["ssh", "-o", "BatchMode=yes", "-o", "ConnectTimeout=15",
                        RELAY_HOST, cmd], capture_output=True, text=True, timeout=90)
    lignes = [l for l in r.stdout.splitlines() if l.strip()]
    out = []
    for l in lignes:
        try:
            out.append(json.loads(l))
        except Exception:
            pass
    return out


def empreinte(payload):
    """Identité stable d'un relevé, indépendante de l'horodatage de signature."""
    cle = "%s|%s|%s" % (payload.get("ts"), payload.get("device"),
                        json.dumps(payload.get("items"), sort_keys=True))
    return hashlib.sha256(cle.encode()).hexdigest()[:16]


def poster(secret, payload):
    corps = json.dumps(payload, ensure_ascii=False, separators=(",", ":"))
    ts = str(int(__import__("time").time()))
    sig = hmac.new(secret.encode(), (ts + "." + corps).encode(),
                   hashlib.sha256).hexdigest()
    req = urllib.request.Request(WEBHOOK_URL, data=corps.encode("utf-8"), method="POST")
    req.add_header("Content-Type", "application/json")
    req.add_header("X-Webhook-Timestamp", ts)
    req.add_header("X-Webhook-Signature-V2", sig)
    try:
        with urllib.request.urlopen(req, timeout=25) as r:
            return r.status, r.read().decode("utf-8", "replace")[:160]
    except Exception as e:
        return -1, str(e)[:160]


def main():
    secret = secret_route()
    if not secret:
        return 1
    try:
        os.makedirs(os.path.dirname(STATE), exist_ok=True)
        deja = json.load(open(STATE)) if os.path.exists(STATE) else []
    except Exception:
        deja = []

    nouveaux = [p for p in lire_depuis_relais() if empreinte(p) not in deja]
    if not nouveaux:
        # silence total : c'est ce qui laisse le cron muet tant que rien
        # n'arrive, et donc sans surcoût
        return 0

    # tous les nouveaux sont archivés localement, dans l'ordre chronologique :
    # c'est le seul endroit où l'historique complet doit survivre
    try:
        os.makedirs(ARCHIVE, exist_ok=True)
        for p in sorted(nouveaux, key=lambda x: x.get("server_ts") or x.get("ts", 0)):
            # l'heure de réception fait foi, jamais l'horloge du téléphone :
            # un décalage d'horloge éparpillerait l'archive sur plusieurs jours
            recu = p.get("server_ts") or p.get("ts") or time.time()
            jour = datetime.datetime.fromtimestamp(recu).strftime("%Y-%m-%d")
            with open(os.path.join(ARCHIVE, "readings-%s.jsonl" % jour), "a",
                      encoding="utf-8") as f:
                f.write(json.dumps(p, ensure_ascii=False) + "\n")
    except Exception as e:
        print("archive locale en échec : %s" % e)
        return 1

    # on ne réinjecte que le plus récent dans le webhook : c'est l'état courant
    # qui intéresse le récepteur, et la route débouncerait de toute façon le reste
    payload = max(nouveaux, key=lambda p: p.get("ts", 0))
    code, detail = poster(secret, payload)
    if code in (200, 202):
        deja.extend(empreinte(p) for p in nouveaux)
        # l'historique ne grossit pas sans limite
        json.dump(deja[-400:], open(STATE, "w"), ensure_ascii=False)
        # la livraison est déjà faite par la route webhook : le cron ne doit
        # rien ajouter, sinon le message arriverait deux fois
        if code == 202:
            print("%d relevé(s) en attente, dernier injecté (course d'agent) → %s"
                  % (len(nouveaux), detail))
    else:
        print("ÉCHEC injection → HTTP %s %s" % (code, detail))
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())