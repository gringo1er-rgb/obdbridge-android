# OBD Bridge

![OBD Bridge — écran principal, mode démo](docs/screenshot.png)

Passerelle **voiture → téléphone → serveur**. Lit le bus CAN via un dongle
ELM327, affiche les valeurs en direct et pousse un relevé JSON vers un
collecteur HTTP que l'agent Hermes relit ensuite.

## Télécharger

Dernière version : **`OBD-Bridge-1.5.apk`**, dans la [page des releases](../../releases) —
chaque release porte son APK et son `SHA256SUMS.txt`. Toutes les versions
intermédiaires (1.0 à 1.5) y sont conservées.

```bash
sha256sum -c SHA256SUMS.txt
```

```
sha256sum -c SHA256SUMS-OBD-Bridge.txt
```

Signature : `CN=OBD Bridge` (clé `/root/.hermes/obd-signing/obd.jks`, alias `obd`).

## Installation

1. **Appairer le dongle** dans Android → Paramètres → Appareils Bluetooth.
   Code PIN usuel : `1234` (parfois `0000`).
2. Installer l'APK (sideload).
3. Ouvrir **OBD Bridge**, autoriser Bluetooth + notifications.
4. Choisir le dongle dans la liste (ou saisir son adresse MAC), laisser
   **Auto**, toucher **Connecter**.
5. Menu ⋮ → **Envoi serveur** → *Activer l'envoi* est déjà coché, l'URL et le
   jeton sont préremplis. Toucher **Tester l'envoi** pour valider le trajet
   aller-retour, puis **Enregistrer**.

## Brancher sur une installation Hermes

Aucun serveur à écrire : Hermes sait déjà recevoir des webhooks. Sur **n'importe
quelle** installation :

```bash
bash hermes/subscribe.sh          # installe le script de route + crée l'abonnement
```

Puis dans l'app, menu ⋮ → *Envoi serveur* :

| Champ | Valeur |
|---|---|
| URL | `http://<hote>:8644/webhooks/obd` |
| Authentification | **Signature Hermes (HMAC)** |
| Secret | celui affiché par `hermes webhook list` |

Si la plateforme webhook est éteinte, le script affiche les trois commandes
`hermes config set` à passer et s'arrête sans rien casser.

**Ce que fait `hermes/obd-ingest.py`** : il archive chaque relevé dans
`$HERMES_HOME/obd/readings-AAAA-MM-JJ.jsonl`, et n'éveille l'agent **que** sur un
changement notable — voyant MIL allumé, nouveau code défaut, eau ≥ 115 °C,
batterie ≤ 11,5 V, premier relevé. Le reste du temps il renvoie `[SILENT]`, la
livraison est ignorée et **aucun jeton LLM n'est dépensé**. La même alerte ne se
répète pas avant 6 h. C'est ce qui rend supportable un flux d'un relevé toutes
les 10 secondes.

## Modes d'authentification de l'app

| Mode | En-tête émis | Usage |
|---|---|---|
| Aucune | — | collecteur ouvert, réseau local de confiance |
| **Basique** | `Authorization: Basic *** de passe)` | endpoint derrière un reverse proxy, un `auth_basic` nginx, un hébergement mutualisé |
| **Signature Hermes (HMAC)** | `X-Webhook-Signature-V2` + `X-Webhook-Timestamp` | route webhook native de Hermes ; HMAC-SHA256 hex de `<timestamp>.<corps>`, horodatage accepté à ±300 s |
| Jeton | `X-OBD-Token` | collecteur PHP fourni dans `collector/` |

Rien n'est pré-câblé dans l'APK : URL, identifiant, mot de passe et secret se
renseignent dans l'app et restent dans ses préférences privées.

## Collecteur

`https://outils.del-aguila.eu/obd/ingest.php` — sources dans `collector/`,
déployées sur l'hébergement Infomaniak `outils.del-aguila.eu/obd/`.

- `POST` JSON, authentification par en-tête `X-OBD-Token`
  (jeton hors racine web, dans `~/obd-data/.token`).
- Écrit `~/obd-data/obd-YYYY-MM-DD.jsonl` + `~/obd-data/last.json`, rotation 45 jours.
- Lecture : `GET latest.php?token=…&n=50`.

Payload :

```json
{"device":"Pixel 8","app":"OBD-Bridge","ts":1766670000,"transport":"CLASSIC",
 "state":"ready","obd":"OBDII Reader","units":{"speed":"km/h"},
 "items":{"speed":52,"rpm":1721,"coolant":89,"voltage":13.75},"dtcs":["P0420"]}
```

## Fonctionnement

| Fichier | Rôle |
|---|---|
| `Elm327.java` | Transport RFCOMM (ELM327 v1.5) **et** GATT/notify (v2.1, JDY08, HM-10) derrière la même API `send()` ; détection automatique, repli canal 1 non sécurisé |
| `Pid.java` | Table des PID mode 01 + décodage SAE J1979, filtrage par le masque `0100` |
| `Dtc.java` | Décodage des codes défaut (P/C/B/U) du mode 03 |
| `ObdService.java` | Service premier plan : boucle de lecture (~1 s/PID), boucle d'envoi, notification |
| `Collector.java` | `HttpURLConnection`, en-tête jeton, capture du corps de réponse (140 car.) pour le diagnostic |
| `Bus.java` | Valeurs partagées service ↔ interface |

Tension batterie lue via `ATRV` (commande native ELM327), pas via un PID.

## Build

```bash
export ANDROID_HOME=/opt/android-sdk
/opt/gradle-8.11.1/bin/gradle assembleRelease --no-daemon
```

`build.gradle` lit la clé et le jeton dans `/root/.hermes/obd-signing/` :
ils ne sont ni dans les sources ni dans le dépôt.

## Bac à sable

Aucun test n'écrit sur la production. Deux dispositifs, dans cet ordre de
préférence, et `tests/run.sh` choisit seul celui qui répond :

**1. VM aaPanel — `hermes/sandbox-aapanel.sh`** (recommandé). Vraie pile
Apache + PHP-FPM 8.5, pas un serveur de développement. Arborescence identique à
l'hébergement Infomaniak, car `ingest.php` calcule son dossier de données en
remontant de trois niveaux depuis sa racine :

```
/www/wwwroot/obd-sandbox/
    obd-data/                          ← hors docroot, jamais servi (vérifié 404)
    sites/outils.del-aguila.eu/obd/    ← docroot : ingest.php, latest.php
```

→ `http://192.168.1.202:8742/ingest.php`. La règle ufw n'autorise `8742` que
depuis le réseau local `192.168.1.0/24`, et la VM n'a pas d'adresse publique :
rien n'est joignable depuis Internet.

**2. Conteneur local — `hermes/sandbox.sh`** (secours hors ligne). `php:8.4-cli`
en `php -S` sur `127.0.0.1:8742`, même arborescence. Utile si la VM aaPanel est
éteinte.

Dans les deux cas le jeton est tiré au hasard et propre au sable.

## Tests

`tests/Test.java` (JVM hôte, `Collector`/`Pid`/`Dtc` compilés tels quels contre un
bouchon `org.json`) vérifie le décodage des PID, le masque `0100`, les codes
défaut et l'aller-retour HTTP réel avec jeton bon/mauvais/hôte mort.

```bash
bash tests/run.sh          # suites 1 à 3, auto-suffisantes
TEST_URL=https://…/ingest.php TEST_TOKEN=… bash tests/run.sh   # + trajet HTTP réel
```

`tests/run.sh` compile les classes Android réelles contre `android.jar` avec un
bouchon `org.json`, puis joue : décodage OBD2 et écho ELM327, authentifications
contre `tests/fake-collector.py` (qui réimplémente indépendamment le schéma
Hermes V2), et le script de route. `tests/ui-settings.py` pilote l'app sur un
émulateur et vérifie le dialogue de réglages de bout en bout.

## Historique

- **1.7** — la Toolbar était posée DANS la zone défilante : sur un téléphone réel
  elle passait sous la barre d'état et disparaissait au moindre défilement,
  rendant le menu ⋮ et donc les réglages inatteignables. Elle est désormais
  épinglée hors du `ScrollView`, la racine consomme l'inset
  (`fitsSystemWindows`), et un bouton **Réglages d'envoi** visible en tête de
  page donne accès aux réglages sans dépendre du menu.
- **1.6** — **générique**. Authentification par **identifiant + mot de passe**
  (HTTP Basic), par **signature HMAC native Hermes**, par jeton, ou aucune.
  Script de route `hermes/obd-ingest.py` et installateur `hermes/subscribe.sh` :
  n'importe quelle installation de Hermes devient un destinataire, sans écrire de
  serveur. Suppression des valeurs pré-câblées à la compilation.
- **1.5** — **mode démo** (`adb shell am start -n fr.delaguila.obd/.MainActivity --ez demo true`) :
  jeu de valeurs réalistes sans véhicule, pour vérifier l'affichage, le widget et
  le trajet d'envoi quand aucune voiture n'est branchée. Écran refondu en un seul
  scroll (la grille d'indicateurs était écrasée par les `layout_weight`, et
  « Effacer défauts » se cassait sur trois lignes) ; trois colonnes alignées en
  bas de carte ; la tension garde sa décimale ; le sélecteur de transport retombe
  toujours sur « Auto » au lieu de laisser les trois cases vides.
- **1.4** — le diagnostic s'appuie sur le **PID 0101** (bit 7 = MIL commandé,
  bits 0-6 = nombre de défauts confirmés) et le **PID 0102** (DTC du freeze
  frame), deux mode 01 que le clone gère correctement. Les modes 07 et 0A ne
  sont plus interprétés : sur ce V-LINK ils renvoient la forme `MM 00 MM 00`,
  qui n'est pas une liste de DTC valide. Leur brut reste capturé dans `diag_raw`.
- **1.3** — **correction majeure** : les clones ELM327 qui ignorent `ATE0`
  ré-émettent la commande devant la réponse. Sur les commandes courtes `03`/`07`/
  `0A`, cet écho était parsé comme un octet de données et **décalait toute la
  liste des défauts d'un octet**, fabriquant un faux code dont le poids fort est
  le numéro de mode (d'où le P0343 annoncé à tort). `send()` retire désormais
  l'écho, `Dtc.decode()` exige l'octet de réponse exact, le brut des modes
  03/07/0A est uploadé (`diag_raw`) et la version de l'app est annoncée.
- 1.2 — bouton **Diagnostic complet** : mode 07 (défauts en attente), mode 0A
  (défauts permanents, survivent à une coupure batterie) et mode 06 (rapports de
  test, stockés bruts car l'ELM327 expose les MID/TID très inégalement). Envoi
  immédiat après le diagnostic, plus les champs `pending` / `permanent` / `tests`
  / `diag` dans le JSON.
- 1.2 — bouton **Diagnostic complet** : mode 07 (défauts en attente), mode 0A
  (défauts permanents, survivent à la coupure batterie) et mode 06 (rapports de
  test, stockés bruts car l'ELM327 expose les MID/TID très inégalement). Envoi
  immédiat après le diagnostic, plus les champs `pending` / `permanent` / `tests`
  / `diag` dans le JSON.
- **1.1** — corrigé sur données réelles (V-LINK / Pixel 9 Pro) : la réponse du
  mode 01 PID 00 commence par `0x40`, pas `0x41` ; le masque des PID supportés
  était décalé d'un octet (régime, vitesse et température eau disparaissaient,
  des PID fantaisistes apparaissaient : EGT 1944 °C). Ajout du contrôle de
  l'écho du PID avant décodage ; `dtcs` envoyé en vrai tableau JSON et plus en
  chaîne `"[]"`.
- **1.0** — première livraison.

## Limites connues

- `Effacer défauts` (mode 04) écrit dans le calculateur : confirmation demandée.
- L'ELM327 ne supporte pas tous les PID d'un diesel moderne ; la liste affichée
  dépend de ce que le calculateur déclare dans `0100`.

## Emplacement public du collecteur

`https://hermes.del-aguila.eu/obd/ingest.php` — installé par
`hermes/deploy-public-aapanel.sh` sur la VM aaPanel, exposée en HTTPS par le
terminal TLS du foyer (certificat Let's Encrypt propre à ce nom).

Hiérarchie volontairement identique à celle de l'ancien relais, parce
qu'`ingest.php` remonte de trois niveaux depuis sa racine pour trouver son
dossier de données :

```
/www/wwwroot/hermes.del-aguila.eu/            <- « home »
    obd-data/                                 <- hors docroot, vérifié 404
    sites/outils.del-aguila.eu/obd/           <- docroot : ingest.php, latest.php
```

Un `ServerAlias` sur l'IP interne couvre le cas où le terminal réécrit l'en-tête
`Host`. Le vhost ne sert que `/obd/` et désactive l'indexation.

## Où vit l'historique

**Chez toi, pas chez l'hébergeur.** `obd-relay-pull.py` archive chaque relevé
dans `$HERMES_HOME/obd/archive/readings-AAAA-MM-JJ.jsonl`, calé sur l'heure de
réception du relais (jamais l'horloge du téléphone : un décalage éparpillerait
l'archive sur plusieurs jours). En conséquence `ingest.php` ne garde plus que
**48 h** sur l'hébergement public — assez pour rejouer une panne du pull, pas
assez pour devenir la mémoire du système. Le relais reste un tuyau.

L'import est idempotent (empreinte `ts|device|items` persistée dans
`relay-offset.json`, bornée à 400 entrées) : le relancer ne duplique rien.

## Trajet public (voiture sur réseau mobile)

La machine d'Hermes est derrière une Livebox, sans port entrant. `hermes/obd-relay-pull.py`
fait donc le trajet à l'envers : il **vient chercher** les relevés sur le relais public
puis les injecte dans le webhook local, signé au secret de la route.

```
voiture --4G--> ingest.php --(cron 2 min)--> localhost:8644/webhooks/obd
                                                      |
                                        obd-ingest.py (archive + ne garde que le notable)
                                                      |
                                       推送 XMPP / Telegram / … selon le canal configuré
```

Aucun port ouvert, aucun tunnel, aucun fournisseur ajouté. Le script ne sort **rien**
tant qu'il n'y a rien de nouveau : posé dans un cron, il est invisible jusqu'à ce qu'il
serve. À planifier par ce qu'on veut :

```bash
# crontab -e   (ou l'outil cron de Hermes, en script seul, sans agent)
*/2 * * * *  HERMES_HOME=$HOME/.hermes python3 $HOME/.hermes/scripts/obd-relay-pull.py
```

Testé de bout en bout : relevé posté sur le relais public → récupéré → injecté →
`direct-deliver route=obd target=xmpp`, y compris la détection d'un code inédit.