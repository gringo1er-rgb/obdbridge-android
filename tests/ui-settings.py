import subprocess, re, time, sys
ADB = "/opt/android-sdk/platform-tools/adb"

def sh(*a):
    return subprocess.run([ADB] + list(a), capture_output=True).stdout.decode("utf-8", "replace")

def dump():
    sh("shell", "uiautomator", "dump", "/sdcard/q.xml")
    return sh("shell", "cat", "/sdcard/q.xml")

def find(match, x=None):
    x = x if x is not None else dump()
    m = match.lower()
    for node in x.split("<node"):
        if m in node.lower():
            m = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', node)
            if m:
                a, b, c, d = map(int, m.groups())
                return ((a + c) // 2, (b + d) // 2)
    return None

def tap(p):
    if not p:
        print("   introuvable"); return
    sh("shell", "input", "tap", str(p[0]), str(p[1])); time.sleep(1.4)

fails = 0
def check(quoi, cond):
    global fails
    print("%-52s %s" % (quoi, "OK" if cond else "ÉCHEC"))
    if not cond: fails += 1

# installation propre : prouve le comportement de PREMIÈRE exécution
# (aucune URL, aucun secret pré-câblés dans l'APK)
sh("shell", "pm", "clear", "fr.delaguila.obd"); time.sleep(1.5)
sh("install", "-r", "-g", "/root/.hermes/cache/scratch/OBD-Bridge-1.6.apk"); time.sleep(1)
sh("shell", "am", "force-stop", "fr.delaguila.obd"); time.sleep(1)
sh("shell", "am", "start", "-n", "fr.delaguila.obd/.MainActivity", "--ez", "demo", "true")
time.sleep(4)
check("application lancée", find("More options") is not None)

print("— ouverture des réglages —")
tap(find("More options"))
x = dump()
tap(find("Envoi serveur", x))
x = dump()
texts = re.findall(r'text="([^"]*)"', x)
check("dialogue ouvert", "Envoi vers votre serveur" in texts)
check("champ URL présent", find("in_url", x) is not None)
check("sélecteur d'authentification présent", find("sp_auth", x) is not None)
check("première exécution : mode « Aucune », rien de pré-câblé", "Aucune" in texts)
check("première exécution : URL vide", any("exemple.fr" in t for t in texts))

print("— bascule sur « Basique (identifiant + mot de passe) » —")
tap(find("sp_auth"))
x = dump()
p = find("Basique (identifiant + mot de passe)", x)
check("option basique proposée", p is not None)
tap(p)
x = dump()
check("champs identifiant + mot de passe visibles",
      find("in_user", x) is not None and find("in_pass", x) is not None)
check("champ secret HMAC masqué", find("in_secret", x) is None)

print("— bascule sur « Signature Hermes (HMAC) » —")
tap(find("sp_auth"))
tap(find("Signature Hermes (HMAC)", dump()))
x = dump()
check("champ secret HMAC visible", find("in_secret", x) is not None)
check("champs basique masqués", find("in_user", x) is None)

print("— saisie et enregistrement —")
x = dump()
etat_cb = re.search(r'id/cb_upload[^>]*checked="(\w+)"', x)
print("   case « Activer l'envoi » déjà cochée :", etat_cb.group(1) if etat_cb else "?")
if etat_cb and etat_cb.group(1) != "true":
    tap(find("cb_upload"))
tap(find("in_url")); sh("shell", "input", "text", "http://192.168.1.201:8644/webhooks/obd")
tap(find("in_secret")); sh("shell", "input", "text", "secret-test-emulateur")
sh("shell", "input", "keyevent", "111"); time.sleep(0.8)
tap(find("Enregistrer")); time.sleep(1.5)
# la ligne d'état d'envoi est en bas d'une page désormais longue : on fait défiler
sh("shell", "input", "swipe", "360", "1000", "360", "250", "400"); time.sleep(1.2)
sh("shell", "input", "swipe", "360", "1000", "360", "250", "400"); time.sleep(1.2)
x = dump()
touts = [t for t in re.findall(r'text="([^"]*)"', x) if t]
ligne = [t for t in touts if t.startswith("Envoi serveur")]
print("   ligne d'état réelle :", ligne)
check("ligne d'état reprend le mode HMAC", any("signature HMAC" in t for t in ligne))
print("crash:", repr(sh("logcat", "-b", "crash", "-d")[-300:]))
sys.exit(1 if fails else 0)