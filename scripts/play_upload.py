#!/usr/bin/env python3
"""Envia um AAB assinado a uma faixa de teste do Google Play (Android Publisher API v3).

Uso: PLAY_TOKEN=... play_upload.py arquivo.aab <versionCode> <versionName> <internal|alpha> notas.txt
Se o Play já tem esse versionCode, o arquivo não é reenviado: só a faixa muda.
"""
import json
import os
import sys
import urllib.error
import urllib.request

PACKAGE = "com.pt2vhf.sdr"
HOST = "https://androidpublisher.googleapis.com"
BASE = f"{HOST}/androidpublisher/v3/applications/{PACKAGE}/edits"
UPLOAD = f"{HOST}/upload/androidpublisher/v3/applications/{PACKAGE}/edits"
TRACKS = ("internal", "alpha")  # Produção fica de fora de propósito.


def call(method, url, body=None, content_type="application/json"):
    data = json.dumps(body).encode() if isinstance(body, dict) else body
    request = urllib.request.Request(url, data=data, method=method, headers={
        "Authorization": "Bearer " + os.environ["PLAY_TOKEN"], "Content-Type": content_type})
    try:
        with urllib.request.urlopen(request, timeout=300) as response:
            return json.loads(response.read() or b"{}")
    except urllib.error.HTTPError as error:
        sys.exit(f"::error::Google Play respondeu {error.code} em {method}: {error.read().decode(errors='replace')}")


def main():
    aab, code, name, track, notes_file = sys.argv[1:]
    if track not in TRACKS:
        sys.exit(f"::error::Faixa não permitida: {track}")
    with open(notes_file, encoding="utf-8") as file:
        notes = file.read().strip()
    if not 0 < len(notes) <= 500:
        sys.exit(f"::error::As novidades têm {len(notes)} caracteres; o Play aceita de 1 a 500.")

    edit = call("POST", BASE, {})["id"]
    bundles = call("GET", f"{BASE}/{edit}/bundles").get("bundles", [])
    if any(str(bundle["versionCode"]) == code for bundle in bundles):
        print(f"O versionCode {code} já está no Play; reaproveitando.")
    else:
        with open(aab, "rb") as file:
            sent = call("POST", f"{UPLOAD}/{edit}/bundles?uploadType=media", file.read(), "application/octet-stream")
        if str(sent["versionCode"]) != code:
            sys.exit(f"::error::O AAB tem versionCode {sent['versionCode']}, esperado {code}.")
        print(f"AAB enviado: versionCode {code}, SHA-256 {sent['sha256']}")
    call("PUT", f"{BASE}/{edit}/tracks/{track}", {"track": track, "releases": [{
        "name": f"{code} ({name})", "versionCodes": [code], "status": "completed",
        "releaseNotes": [{"language": "pt-BR", "text": notes}]}]})
    call("POST", f"{BASE}/{edit}:commit")
    print(f"Versão {name} ({code}) lançada na faixa {track}.")


if __name__ == "__main__":
    main()
