#!/usr/bin/env python3
"""Faux collecteur pour tests : vérifie indépendamment chaque schéma d'authentification.

Le point important est le /hmac : il réimplémente le schéma « generic V2 » documenté
de l'adaptateur webhook Hermes (X-Webhook-Signature-V2 = HMAC-SHA256 hex de
"<timestamp>.<corps>", horodatage accepté à ±300 s) sans réutiliser le code Java testé.
Si les deux se correspondent, l'app parlera réellement à un Hermes.
"""
import base64
import hashlib
import hmac
import json
import sys
import time
from http.server import BaseHTTPRequestHandler, HTTPServer

SECRET = "secret-hermes-test"
TOKEN = "***"
USER, PASS = "herve", "mot-de-passe-test"
PORT = int(sys.argv[1]) if len(sys.argv) > 1 else 8799

recus = []


class H(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *a):
        pass

    def _fin(self, code, message):
        corps = json.dumps({"ok": code == 200, "error": None if code == 200 else message},
                           ensure_ascii=False).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(corps)))
        self.end_headers()
        self.wfile.write(corps)

    def do_POST(self):
        n = int(self.headers.get("Content-Length", 0))
        corps = self.rfile.read(n)
        recu = self.headers.get("X-Test-Id", "")
        if recu:
            recus.append(recu)

        if self.path == "/token":
            if self.headers.get("X-OBD-Token", "") == TOKEN:
                return self._fin(200, None)
            return self._fin(403, "jeton invalide")

        if self.path == "/basic":
            attendu = "Basic " + base64.b64encode(f"{USER}:{PASS}".encode()).decode()
            if self.headers.get("Authorization", "") == attendu:
                return self._fin(200, None)
            return self._fin(403, "identifiants invalides")

        if self.path == "/hmac":
            ts = self.headers.get("X-Webhook-Timestamp", "")
            sig = self.headers.get("X-Webhook-Signature-V2", "")
            if not ts or not sig:
                return self._fin(404, "en-têtes de signature absents")
            try:
                if abs(int(time.time()) - int(ts)) > 300:
                    return self._fin(403, "horodatage hors fenêtre")
            except ValueError:
                return self._fin(403, "horodatage invalide")
            calculee = hmac.new(SECRET.encode(), f"{ts}.".encode() + corps,
                                hashlib.sha256).hexdigest()
            if hmac.compare_digest(calculee, sig):
                return self._fin(200, None)
            return self._fin(404, "signature invalide")

        if self.path == "/horodatage-vieux":
            ts = self.headers.get("X-Webhook-Timestamp", "")
            try:
                if abs(int(time.time()) - int(ts)) > 300:
                    return self._fin(403, "horodatage hors fenêtre")
            except ValueError:
                pass
            return self._fin(200, None)

        return self._fin(404, "route inconnue")


if __name__ == "__main__":
    srv = HTTPServer(("127.0.0.1", PORT), H)
    print("ready", flush=True)
    srv.serve_forever()
