#!/usr/bin/env bash
# Collecteur OBD en production sur aaPanel, joignable par
#   https://hermes.del-aguila.eu/obd/ingest.php
#
# Arborescence calquée sur l'hébergement Infomaniak, parce qu'ingest.php calcule
# son dossier de données en remontant de trois niveaux depuis sa racine :
#
#   /www/wwwroot/hermes.del-aguila.eu/                       <- « home »
#       obd-data/                                            <- HORS docroot, jamais servi
#       sites/outils.del-aguila.eu/obd/{ingest,latest}.php   <- docroot/obd
#
# C'est exactement la hiérarchie de l'hébergement Infomaniak, ce qui permet
# d'y poser les fichiers PHP de la production sans une ligne de modification.
#
# Le vhost déclare aussi l'IP interne en ServerAlias : si le terminal TLS réécrit
# l'en-tête Host en adressant aaPanel, la requête tombe quand même ici.
set -euo pipefail
SSH="ssh aapanel -o BatchMode=yes -o ConnectTimeout=12"
SRC=/root/projects/obdbridge/collector
BASE=/www/wwwroot/hermes.del-aguila.eu
DOC="$BASE/sites/outils.del-aguila.eu"
WEB="$DOC/obd"
DATA="$BASE/obd-data"
CONF=/www/server/panel/vhost/apache/hermes.del-aguila.eu.conf

B_INGEST=$(base64 -w0 "$SRC/ingest.php")
B_LATEST=$(base64 -w0 "$SRC/latest.php")

$SSH "
set -e
mkdir -p '$WEB' '$DATA'
echo '$B_INGEST' | base64 -d > '$WEB/ingest.php'
echo '$B_LATEST'  | base64 -d > '$WEB/latest.php'
if [ ! -s '$DATA/.token' ]; then openssl rand -hex 16 > '$DATA/.token'; echo 'jeton public créé'; fi
# .user.ini est posée en immuable par le panneau : le -R échoue dessus sans
# conséquence, on ignore l'erreur puis on s'assure que le nécessaire appartient à www
chown -R www:www '$BASE' 2>/dev/null || true
chown www:www '$DOC' '$WEB' '$DATA' '$WEB/ingest.php' '$WEB/latest.php' '$DATA/.token'
chmod 640 '$DATA/.token'

cat > '$CONF' <<'VHOST'
<VirtualHost *:80>
    ServerName hermes.del-aguila.eu
    ServerAlias 192.168.1.202
    DocumentRoot \"$DOC/\"
    ErrorLog \"/www/wwwlogs/hermes.del-aguila.eu-error_log\"
    CustomLog \"/www/wwwlogs/hermes.del-aguila.eu-access_log\" combined

    <FilesMatch \\.php\$>
        SetHandler \"proxy:unix:/tmp/php-cgi-85.sock|fcgi://localhost\"
    </FilesMatch>

    <Directory \"$DOC/\">
        Options -Indexes -FollowSymLinks
        AllowOverride None
        Require all granted
        DirectoryIndex index.php
    </Directory>

    # rien d'autre que le collecteur ne doit être servi ici : le docroot ne
    # contient que obd/, et -Indexes ci-dessus masque le reste
</VirtualHost>
VHOST

/www/server/apache/bin/apachectl -t 2>&1 | tail -1
/www/server/apache/bin/apachectl graceful 2>&1 | tail -1 || true
sleep 2
/www/server/apache/bin/apachectl -S 2>&1 | grep -E 'hermes.del-aguila.eu' | head -2
printf 'jeton : '; cat '$DATA/.token'
" 2>&1 | grep -viE "post-quantum|store now|may be vulnerable"