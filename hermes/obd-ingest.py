#!/usr/bin/env python3
"""Script de route webhook Hermes — récepteur générique d'OBD Bridge.

À installer sous ~/.hermes/scripts/obd-ingest.py et à brancher sur une route :

    hermes webhook subscribe obd \\
        --script obd-ingest.py \\
        --prompt "Relevé OBD notable — {alert}\\n\\n{summary}" \\
        --deliver origin

Fonctionnement :
  stdin  : le JSON posté par l'application
  stdout : du JSON qui remplace la charge utile avant rendu du prompt,
           ou [SILENT] pour ignorer la livraison (aucun agent réveillé,
           zéro jeton LLM).

Chaque relevé est archivé dans $HERMES_HOME/obd/readings-AAAA-MM-JJ.jsonl.
Seul un changement notable remonte jusqu'à l'agent : voyant MIL allumé,
nouveau code défaut, température ou tension hors seuil, premier relevé du jour.
La même alerte ne se répète pas avant 6 h.
"""
import json
import os
import sys
import time
from datetime import datetime, timezone

HOME = os.environ.get("HERMES_HOME") or os.path.expanduser("~/.hermes")
STORE = os.path.join(HOME, "obd")
STATE = os.path.join(STORE, "state.json")
SILENT = "[SILENT]"

# seuils d'alerte
CHAUFFE_CRITIQUE = 115.0   # °C
TENSION_FAIBLE = 11.5      # V
REPRISE_ALERTE = 6 * 3600  # secondes


def lire_etat():
    try:
        with open(STATE, encoding="utf-8") as f:
            return json.load(f)
    except Exception:
        return {}


def ecrire_etat(etat):
    try:
        os.makedirs(STORE, exist_ok=True)
        tmp = STATE + ".tmp"
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump(etat, f, ensure_ascii=False)
        os.replace(tmp, STATE)
    except Exception:
        pass


def archiver(payload):
    try:
        os.makedirs(STORE, exist_ok=True)
        jour = datetime.now(timezone.utc).strftime("%Y-%m-%d")
        payload = dict(payload)
        payload["recu_le"] = int(time.time())
        with open(os.path.join(STORE, "readings-%s.jsonl" % jour), "a",
                  encoding="utf-8") as f:
            f.write(json.dumps(payload, ensure_ascii=False) + "\n")
        return True
    except Exception:
        return False


def alertes(payload, etat):
    """Liste des raisons de réveiller l'agent (vide = rien de notable)."""
    out = []
    items = payload.get("items") or {}
    codes = sorted(set(payload.get("dtcs") or []))
    deja = set(etat.get("codes") or [])
    horodatage = int(time.time())
    derniere = etat.get("derniere_alerte") or {}

    def deja_alerte(cle):
        return horodatage - int(derniere.get(cle, 0)) < REPRISE_ALERTE

    if payload.get("mil_on") and not deja_alerte("mil"):
        out.append(("mil", "voyant moteur ALLUMÉ au tableau de bord"))

    # anti-répétition PAR CODE : un debounce global sur la catégorie « codes »
    # avalerait en silence un défaut inédit survenu dans la fenêtre.
    deja_alertes = set(etat.get("alerted_codes") or [])
    nouveaux = [c for c in codes if c not in deja_alertes]
    if nouveaux:
        out.append(("codes", "nouveau(x) code(s) défaut : " + ", ".join(nouveaux)))

    eau = items.get("coolant")
    if isinstance(eau, (int, float)) and eau >= CHAUFFE_CRITIQUE and not deja_alerte("chauffe"):
        out.append(("chauffe", "température d'eau %.0f °C — risque de surchauffe" % eau))

    tens = items.get("voltage")
    if isinstance(tens, (int, float)) and tens <= TENSION_FAIBLE and not deja_alerte("tension"):
        out.append(("tension", "batterie à %.1f V moteur tournant — charge en cause" % tens))

    if not etat.get("deja_un_releve"):
        out.append(("premier", "premier relevé reçu par cette installation"))

    return out, nouveaux


def resumer(payload):
    items = payload.get("items") or {}
    ordre = ["speed", "rpm", "coolant", "voltage", "intake_temp", "oil_temp",
             "fuel_level", "engine_load", "maf", "timing", "trim_long_1"]
    morceaux = []
    for k in ordre:
        if k in items:
            v = items[k]
            morceaux.append("%s=%s" % (k, round(v, 1) if isinstance(v, float) else v))
    unite = payload.get("obd") or payload.get("device") or "véhicule"
    return ("%s · %s · %s\n  %s\n  codes défaut : %s"
            % (unite, payload.get("transport", "?"), payload.get("state", "?"),
               " · ".join(morceaux) or "aucune valeur",
               ", ".join(payload.get("dtcs") or []) or "aucun"))


def main():
    brut = sys.stdin.read()
    try:
        payload = json.loads(brut)
    except Exception:
        # corps non parsé : on remonte le brut, c'est le seul diagnostic utile
        print(json.dumps({"alert": "charge utile webhook non parsée",
                          "summary": brut[:400]}, ensure_ascii=False))
        return 0
    if not isinstance(payload, dict) or payload.get("app") != "OBD-Bridge":
        print(SILENT)
        return 0

    etat = lire_etat()
    archiver(payload)

    raisons, nouveaux = alertes(payload, etat)
    # un code qui disparaît de la mémoire (effacé, ou éliminé par le compteur
    # de cycles) doit pouvoir alerter de nouveau s'il revient
    signales = set(etat.get("alerted_codes") or []) & set(payload.get("dtcs") or [])
    if not raisons:
        etat["deja_un_releve"] = True
        etat["alerted_codes"] = sorted(signales)
        ecrire_etat(etat)
        print(SILENT)
        return 0
    signales |= set(nouveaux)

    clefs = [c for c, _ in raisons]
    derniere = dict(etat.get("derniere_alerte") or {})
    for c in clefs:
        derniere[c] = int(time.time())
    etat.update({
        "codes": sorted(set(payload.get("dtcs") or [])),
        "alerted_codes": sorted(signales),
        "derniere_alerte": derniere,
        "deja_un_releve": True,
    })
    ecrire_etat(etat)

    print(json.dumps({
        "alert": " — ".join(m for _, m in raisons),
        "summary": resumer(payload),
        "dtcs": payload.get("dtcs") or [],
        "mil_on": bool(payload.get("mil_on")),
    }, ensure_ascii=False))
    return 0


if __name__ == "__main__":
    sys.exit(main())