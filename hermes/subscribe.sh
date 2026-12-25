#!/usr/bin/env bash
# Branche OBD Bridge sur CETTE installation de Hermes : installe le script de
# route puis crée l'abonnement webhook. Idempotent : relancer remplace la route.
#
#   bash hermes/subscribe.sh [nom-de-route]
#   OBD_DELIVER=telegram OBD_DELIVER_CHAT_ID=-100123 hermes/subscribe.sh
#
# La cible d'envoi est déduite du canal par défaut déjà configuré, parce que
# `--deliver origin` n'est pas accepté par le CLI : il veut un nom de plateforme.
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
HM="${HERMES_HOME:-$HOME/.hermes}"
ROUTE="${1:-obd}"
CFG="$HM/config.yaml"

mkdir -p "$HM/scripts"
cp "$HERE/obd-ingest.py" "$HM/scripts/obd-ingest.py"
chmod +x "$HM/scripts/obd-ingest.py"
echo "script de route installé : $HM/scripts/obd-ingest.py"

if hermes webhook list 2>&1 | grep -qi "not enabled"; then
  SECRET="$(openssl rand -hex 16)"
  cat <<EOF

La plateforme webhook n'est pas activée sur cette installation. Trois commandes,
puis un redémarrage de la passerelle (à lancer depuis ton shell, pas par un agent) :

  hermes config set platforms.webhook.enabled true
  hermes config set platforms.webhook.extra.port 8644
  hermes config set platforms.webhook.extra.secret "$SECRET"
  hermes gateway restart

Relance ensuite :  bash $0 $ROUTE
EOF
  exit 1
fi

# --- cible d'envoi : celle du canal par défaut configuré --------------------
DELIVER="${OBD_DELIVER:-}"
CHAT="${OBD_DELIVER_CHAT_ID:-}"

if [ -z "$DELIVER" ] && [ -f "$CFG" ]; then
  # premier home_channel rencontré parmi les plateformes activées
  read -r DELIVER CHAT < <(python3 - "$CFG" <<'PY'
import re, sys
t = open(sys.argv[1], encoding="utf-8").read()
for m in re.finditer(r'^  ([a-z_0-9]+):\n((?:    .*\n|\n)*?)(?=^  \S|\Z)', t, re.M):
    nom, bloc = m.group(1), m.group(2)
    if nom in ("webhook", "api_server"):
        continue
    if not re.search(r'^\s+enabled:\s*true', bloc, re.M):
        continue
    hc = re.search(r'home_channel:\s*\n((?:\s{4,}.*\n)+)', bloc)
    if not hc:
        continue
    cid = re.search(r'chat_id:\s*(\S+)', hc.group(1))
    plat = re.search(r'platform:\s*(\S+)', hc.group(1))
    if cid:
        print(plat.group(1) if plat else nom, cid.group(1))
        break
PY
)
fi

if [ -z "$DELIVER" ]; then
  echo "Aucun canal de livraison par défaut trouvé dans $CFG."
  echo "Relance avec :  OBD_DELIVER=telegram OBD_DELIVER_CHAT_ID=<id> bash $0 $ROUTE"
  exit 1
fi
echo "livraison des alertes vers : $DELIVER ($CHAT)"

# --deliver-only : le script de route a déjà calculé {alert} et {summary}.
# Faire raisonner un agent dessus coûterait une course pour répéter ce que le
# script sait déjà formuler, et sur ce build la réponse d'une course d'agent
# repart vers l'appelant HTTP au lieu de la cible XMPP (vérifié sur le vif).
hermes webhook subscribe "$ROUTE" \
  --script obd-ingest.py \
  --deliver-only \
  --prompt "🚗 OBD — {alert}

{summary}" \
  --deliver "$DELIVER" \
  --deliver-chat-id "$CHAT" \
  --description "Alertes véhicule poussées par l'app OBD Bridge"

PORT="$(grep -A6 '^\s*webhook:' "$CFG" 2>/dev/null | grep -oE 'port:\s*[0-9]+' | grep -oE '[0-9]+' | head -1)"
PORT="${PORT:-8644}"
echo
echo "URL à reporter dans l'app (menu ⋮ → Envoi serveur) :"
echo "  http://<cette-machine>:${PORT}/webhooks/${ROUTE}"
echo "Mode d'authentification : « Signature Hermes (HMAC) »"
echo "Secret HMAC             : celui de la route, voir  hermes webhook list"
echo
echo "Test :  hermes webhook test $ROUTE --payload '{\"app\":\"OBD-Bridge\",\"dtcs\":[\"P0043\"]}'"