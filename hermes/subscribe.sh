#!/usr/bin/env bash
# Branche OBD Bridge sur CETTE installation de Hermes : installe le script de
# route puis crée l'abonnement webhook. Idempotent : relancer remplace la route.
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
HM="${HERMES_HOME:-$HOME/.hermes}"
ROUTE="${1:-obd}"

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

hermes webhook subscribe "$ROUTE" \
  --script obd-ingest.py \
  --prompt "Relevé OBD notable — {alert}

{summary}

Dis, pour ce véhicule, ce qui est réparable immédiatement et ce qui se surveille.
Ne conclus pas à une panne mécanique sur un seul code de circuit électrique." \
  --deliver origin \
  --description "Relevés télémétriques et codes défaut poussés par l'app OBD Bridge"

echo
echo "URL à reporter dans l'app (menu ⋮ → Envoi serveur) :"
echo "  http://<cette-machine>:8644/webhooks/$ROUTE"
echo "Mode d'authentification : « Signature Hermes (HMAC) »"
echo "Secret HMAC             : celui de la route, voir  hermes webhook list"
