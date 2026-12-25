#!/usr/bin/env python3
"""Test du script de route obd-ingest.py : archivage, silence, alertes, anti-répétition."""
import json, os, shutil, subprocess, sys, tempfile

SRC = os.path.join(os.path.dirname(os.path.abspath(__file__)), "obd-ingest.py")
fails = 0
HOME_DIR = None

def run(payload):
    r = subprocess.run([sys.executable, SRC], input=json.dumps(payload),
                       capture_output=True, text=True,
                       env=dict(os.environ, HERMES_HOME=HOME_DIR), timeout=30)
    return r.stdout.strip()

def run_raw(text):
    r = subprocess.run([sys.executable, SRC], input=text, capture_output=True,
                       text=True, env=dict(os.environ, HERMES_HOME=HOME_DIR), timeout=30)
    return r.stdout.strip()

def check(quoi, got, want):
    global fails
    ok = got == want
    print("%-48s %-7s got=%r want=%r" % (quoi, "OK" if ok else "ÉCHEC", got, want))
    if not ok: fails += 1

def alerte(out):
    """Le script a-t-il émis une alerte, et laquelle ?"""
    if out == "[SILENT]":
        return None
    try:
        return json.loads(out).get("alert", "")
    except Exception:
        return "SORTIE NON JSON: " + out[:80]

def base(**kw):
    p = {"app": "OBD-Bridge", "device": "Pixel", "transport": "CLASSIC", "state": "ready",
         "obd": "V-LINK",
         "items": {"speed": 78, "rpm": 2145, "coolant": 92, "voltage": 13.9},
         "dtcs": ["P0043"], "mil_on": False, "mil_count": 0}
    p.update(kw)
    return p

HOME_DIR = tempfile.mkdtemp(prefix="obdtest-")
try:
    a = alerte(run(base()))
    check("premier relevé → alerte", bool(a) and "premier relevé" in a, True)

    check("relevé identique → silence", run(base()), "[SILENT]")

    a = alerte(run(base(dtcs=["P0043", "P0300"])))
    check("code inédit → alerte", a and "P0300" in a, True)
    check("  l'ancien code n'est pas resservi", a and "P0043" not in a, True)

    check("même code redondé → silence", run(base(dtcs=["P0043", "P0300"])), "[SILENT]")

    a = alerte(run(base(dtcs=["P0043", "P0300", "P0118"])))
    check("second code inédit dans la foulée → alerte", a and "P0118" in a, True)

    a = alerte(run(base(mil_on=True, mil_count=1)))
    check("MIL allumé → alerte prioritaire", a and "ALLUMÉ" in a, True)
    check("MIL toujours allumé → silence", run(base(mil_on=True, mil_count=1)), "[SILENT]")

    a = alerte(run(base(items={"coolant": 121, "voltage": 13.8})))
    check("eau 121 °C → alerte surchauffe", a and "surchauffe" in a, True)
    a = alerte(run(base(items={"coolant": 90, "voltage": 11.2})))
    check("batterie 11,2 V → alerte tension", a and "batterie" in a, True)
    check("valeurs redevenues normales → silence", run(base()), "[SILENT]")

    check("code effacé puis revenu → alerte",
          "P0118" in (alerte(run(base(dtcs=["P0043"]))) or "") or
          (run(base(dtcs=["P0043"])) == "[SILENT]" and
           "P0118" in (alerte(run(base(dtcs=["P0043", "P0118"]))) or "")), True)

    check("payload d'une autre app → silence", run({"app": "autre"}), "[SILENT]")
    check("corps non parsé → diagnostic", "non parsée" in (alerte(run_raw("pas du json")) or ""), True)

    store = os.path.join(HOME_DIR, "obd")
    jours = [f for f in os.listdir(store) if f.startswith("readings-")]
    n = sum(1 for _ in open(os.path.join(store, jours[0])))
    check("chaque relevé archivé", n >= 12, True)
    check("état persisté", os.path.exists(os.path.join(store, "state.json")), True)
finally:
    shutil.rmtree(HOME_DIR, ignore_errors=True)

print("\nTOUS LES TESTS PASSENT" if fails == 0 else "\n%d ÉCHEC(S)" % fails)
sys.exit(1 if fails else 0)
