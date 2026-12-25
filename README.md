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

## Tests

`tests/Test.java` (JVM hôte, `Collector`/`Pid`/`Dtc` compilés tels quels contre un
bouchon `org.json`) vérifie le décodage des PID, le masque `0100`, les codes
défaut et l'aller-retour HTTP réel avec jeton bon/mauvais/hôte mort.

```bash
cd tests && javac -d out org/json/*.java Test.java \
  /root/projects/obdbridge/src/main/java/fr/delaguila/obd/{Pid,Dtc,Collector}.java
java -cp out Test https://outils.del-aguila.eu/obd/ingest.php "$(cat ~/.hermes/obd-signing/collector-token)"
```

## Historique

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