#!/usr/bin/env bash
# Suite de tests hôte. Compile les classes Android RÉELLES contre android.jar,
# avec un bouchon org.json, puis :
#   1. décodage OBD2, masque 0100, codes défaut, retrait de l'écho ELM327
#   2. authentification (HMAC Hermes V2, Basic, jeton) contre un faux collecteur
#      qui réimplémente chaque schéma indépendamment
#   3. script de route Hermes (archivage, silence, alertes, anti-répétition)
# Optionnel : TEST_URL + TEST_TOKEN font aussi jouer le trajet HTTP réel.
set -uo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
AJ="${ANDROID_HOME:-/opt/android-sdk}/platforms/android-36/android.jar"
SRC="$HERE/../src/main/java/fr/delaguila/obd"
OUT="$HERE/out"
PORT=8799
SECRET="secret-hermes-test"
TOKEN="***"
USER="herve"
PASS="mot-de-passe-test"

[ -f "$AJ" ] || { echo "android.jar introuvable : $AJ"; exit 1; }
rm -rf "$OUT"; mkdir -p "$OUT"

javac -cp "$AJ" -d "$OUT" \
  "$HERE"/org/json/*.java "$HERE"/fr/delaguila/obd/*.java \
  "$HERE"/Test.java "$HERE"/TestEcho.java "$HERE"/TestAuth.java \
  "$SRC"/Pid.java "$SRC"/Dtc.java "$SRC"/Collector.java "$SRC"/Elm327.java 2>&1 \
  | grep -vE "unchecked|Recompile|^Note|deprecat"
[ -f "$OUT/Test.class" ] || { echo "COMPILATION JAVA ÉCHOUÉE"; exit 1; }

rc=0
echo "═══ 1. décodage OBD2, écho ELM327, modes 07/0A ═══"
java -cp "$OUT:$AJ" TestEcho | tail -3 || rc=1

# Le trajet HTTP joue contre un bac à sable, JAMAIS contre la production.
# Premier choix : la VM aaPanel (Apache + PHP-FPM 8.5 réels). Secours : le
# conteneur php -S local. Les deux exposent les mêmes fichiers PHP que la prod.
choisir_sable() {
  local u t
  u="http://192.168.1.202:8742/ingest.php"
  if [ -f /root/sandbox/aapanel-token ] && \
     curl -s -o /dev/null --max-time 4 -X POST "$u" -d '{}'; then
    TEST_URL="$u"; TEST_TOKEN="$(cat /root/sandbox/aapanel-token)"; SABLE="VM aaPanel"
    return 0
  fi
  u="http://127.0.0.1:8742/sites/outils.del-aguila.eu/obd/ingest.php"
  if [ -f /root/sandbox/obd/web/obd-data/.token ] && \
     curl -s -o /dev/null --max-time 4 -X POST "$u" -d '{}'; then
    TEST_URL="$u"; TEST_TOKEN="$(cat /root/sandbox/obd/web/obd-data/.token)"; SABLE="conteneur local"
    return 0
  fi
  SABLE=""; return 1
}

if choisir_sable; then
  echo
  echo "═══ 1b. trajet HTTP contre le bac à sable ($SABLE) ═══"
  java -cp "$OUT:$AJ" Test "$TEST_URL" "$TEST_TOKEN" | tail -4 || rc=1
elif [ -n "${TEST_URL:-}" ] && [ -n "${TEST_TOKEN:-}" ]; then
  echo
  echo "═══ 1b. trajet HTTP (cible fournie manuellement) ═══"
  java -cp "$OUT:$AJ" Test "$TEST_URL" "$TEST_TOKEN" | tail -3 || rc=1
else
  echo
  echo "═══ 1b. trajet HTTP ignoré ═══"
  echo "  aucun bac à sable joignable : bash hermes/sandbox-aapanel.sh (ou hermes/sandbox.sh)"
fi

echo
echo "═══ 2. authentification contre faux collecteur ═══"
python3 "$HERE/fake-collector.py" "$PORT" >/dev/null 2>&1 &
SRV=$!
for i in $(seq 1 40); do
  curl -s -o /dev/null "http://127.0.0.1:$PORT/token" -X POST -d '{}' && break
  sleep 0.25
done
MSG='1700000000.{"items":{"speed":78}}'
REF=$(python3 -c 'import hmac,hashlib,sys; print(hmac.new(sys.argv[1].encode(), sys.argv[2].encode(), hashlib.sha256).hexdigest())' "$SECRET" "$MSG")
java -cp "$OUT:$AJ" TestAuth "http://127.0.0.1:$PORT" "$SECRET" "$MSG" "$REF" "$TOKEN" "$USER" "$PASS"
AUTH_RC=$?
kill $SRV 2>/dev/null
[ $AUTH_RC -ne 0 ] && rc=1

echo
echo "═══ 3. script de route Hermes ═══"
python3 "$HERE/../hermes/test-obd-ingest.py" | tail -3 || rc=1

echo
[ $rc -eq 0 ] && echo "SUITE COMPLÈTE VERTE" || echo "SUITE EN ÉCHEC"
exit $rc

# Optionnel : --live http://hote:8644/webhooks/obd <secret-de-route>
# rejoue le bout-en-bout contre un vrai serveur webhook Hermes (202 = course
# d'agent mise en file, 200 {"status":"ignored"} = script silencieux, zéro jeton).