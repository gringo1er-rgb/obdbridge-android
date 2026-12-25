#!/usr/bin/env bash
# Bac à sable sur la VM aaPanel (192.168.1.202) : pile Apache + PHP-FPM 8.5 réelle,
# contrairement au conteneur php -S. Les fichiers PHP testés sont ceux de la prod.
#
# Arborescence volontairement identique à l'hébergement Infomaniak, car ingest.php
# calcule son dossier de données en remontant de trois niveaux depuis sa racine :
#
#   /www/wwwroot/obd-sandbox/                 <- « home »
#       obd-data/                             <- hors docroot, donc jamais servi
#       sites/outils.del-aguila.eu/obd/       <- docroot : ingest.php, latest.php
#
# URL : http://192.168.1.202:8742/ingest.php
set -euo pipefail
SSH="ssh aapanel -o BatchMode=yes -o ConnectTimeout=12"
SRC=/root/projects/obdbridge/collector
BASE=/www/wwwroot/obd-sandbox
WEB="$BASE/sites/outils.del-aguila.eu/obd"
PORT=8742

# les sources voyagent en base64 : pas de scp à câbler vers cette VM
B_INGEST=$(base64 -w0 "$SRC/ingest.php")
B_LATEST=$(base64 -w0 "$SRC/latest.php")

$SSH "
set -e
mkdir -p '$WEB' '$BASE/obd-data'
echo '$B_INGEST' | base64 -d > '$WEB/ingest.php'
echo '$B_LATEST'  | base64 -d > '$WEB/latest.php'
[ -s '$BASE/obd-data/.token' ] || openssl rand -hex 16 > '$BASE/obd-data/.token'
chown -R www:www '$BASE'
chmod 640 '$BASE/obd-data/.token'

if [ ! -f /www/server/panel/vhost/apache/obd-sandbox.conf ]; then
  grep -q '^Listen $PORT' /www/server/apache/conf/httpd.conf 2>/dev/null \
    || echo 'Listen $PORT' >> /www/server/apache/conf/httpd.conf
  cat > /www/server/panel/vhost/apache/obd-sandbox.conf <<VHOST
<VirtualHost *:$PORT>
    DocumentRoot \"$WEB/\"
    ServerName obd-sandbox
    ErrorLog \"/www/wwwlogs/obd-sandbox-error_log\"
    CustomLog \"/www/wwwlogs/obd-sandbox-access_log\" combined
    <FilesMatch \\.php\$>
        SetHandler \"proxy:unix:/tmp/php-cgi-85.sock|fcgi://localhost\"
    </FilesMatch>
    <Directory \"$WEB/\">
        Options FollowSymLinks
        AllowOverride All
        Require all granted
        DirectoryIndex index.php
    </Directory>
    # le dossier de données reste hors du docroot ; on verrouille quand même
    <Directory \"$BASE/obd-data\">
        Require all denied
    </Directory>
</VirtualHost>
VHOST
fi

/www/server/apache/bin/apachectl -t 2>&1 | tail -1
/www/server/apache/bin/apachectl graceful 2>&1 | tail -1 || /etc/init.d/httpd reload 2>&1 | tail -1
sleep 2
ss -ltn | grep -q ':$PORT ' && echo \"apache en écoute sur $PORT\" || echo 'ÉCHEC : pas en écoute'
echo \"jeton : \$(cat $BASE/obd-data/.token)\"
" 2>&1 | grep -v "post-quantum\|store now\|may be vulnerable"
