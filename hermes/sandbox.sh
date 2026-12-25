#!/usr/bin/env bash
# Bac à sable local : miroir strict du collecteur OBD, dans un conteneur, avec la
# MÊME arborescence que l'hébergement Infomaniak. Les fichiers PHP testés ici sont
# byte pour byte ceux de la production — c'est le seul intérêt du dispositif.
#
#   POST http://127.0.0.1:8742/sites/outils.del-aguila.eu/obd/ingest.php
#   GET  http://127.0.0.1:8742/sites/outils.del-aguila.eu/obd/latest.php?token=…
#
# ingest.php calcule son dossier de données en remontant de trois niveaux depuis
# sa racine web (realpath(__DIR__.'/../../..') . '/obd-data'), donc la hiérarchie
# complète est montée EN ÉCRITURE : sans ça le collecteur échoue à l'écriture.
#
# Volontairement réservé à la boucle locale : le port n'est publié que sur 127.0.0.1.
set -euo pipefail

NAME=obd-sandbox
PORT=8742
BASE=/root/sandbox/obd
WEB="$BASE/web/sites/outils.del-aguila.eu/obd"
DATA="$BASE/web/obd-data"
SRC=/root/projects/obdbridge/collector

mkdir -p "$WEB" "$DATA"
cp "$SRC/ingest.php" "$SRC/latest.php" "$WEB/"

if [ ! -f "$DATA/.token" ]; then
  openssl rand -hex 16 > "$DATA/.token"
  echo "jeton de bac à sable créé (distinct de celui de la production)"
fi

docker rm -f "$NAME" >/dev/null 2>&1 || true
docker run -d --name "$NAME" --restart unless-stopped \
  -p 127.0.0.1:${PORT}:8742 \
  -v "$BASE/web":/var/www/html \
  -w /var/www/html \
  php:8.4-cli php -S 0.0.0.0:8742 -t /var/www/html >/dev/null

sleep 3
echo "=== conteneur ==="
docker ps --filter name="$NAME" --format "{{.Names}}  {{.Status}}  {{.Ports}}"
echo "=== test de bout en bout dans le sable ==="
TOK=$(cat "$DATA/.token")
curl -sS --max-time 15 -X POST "http://127.0.0.1:${PORT}/sites/outils.del-aguila.eu/obd/ingest.php" \
  -H "Content-Type: application/json" -H "X-OBD-Token: $TOK" \
  -d '{"app":"OBD-Bridge","version":"sandbox","state":"ready","items":{"speed":50,"rpm":2000,"coolant":85,"voltage":12.6},"dtcs":["P0043"]}' \
  -w "\nHTTP %{http_code}\n"
echo "jeton sandbox : $TOK"
echo "URL sandbox   : http://127.0.0.1:${PORT}/sites/outils.del-aguila.eu/obd/ingest.php"
