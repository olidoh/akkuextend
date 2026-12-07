"""Pflegt den Store-Eintrag ueber die Google Play Developer API.

Quelle ist der Ordner play/ im Repo. Je Sprache ein Unterordner (de-DE = Standardsprache, weitere z. B. en-US):
  play/<sprache>/titel.txt            App-Name (max. 30 Zeichen)
  play/<sprache>/kurzbeschreibung.txt Kurzbeschreibung (max. 80)
  play/<sprache>/beschreibung.txt     Vollstaendige Beschreibung (max. 4000)
Bilder gelten fuer alle Sprachen, ausser eine Sprache hat im eigenen Ordner eine gleichnamige Datei bzw. einen Ordner:
  icon-512.png                        App-Symbol 512 x 512
  feature-graphic.png                 Vorstellungsgrafik 1024 x 500
  screenshots/telefon/*.png           Handy-Screenshots (2 bis 8, alphabetisch sortiert)
  screenshots/tablet7/*.png           optional, 7-Zoll-Tablet
  screenshots/tablet10/*.png          optional, 10-Zoll-Tablet

Ohne --hochladen wird nur geprueft und der aktuelle Eintrag bei Google Play angezeigt; nichts wird geaendert.
Sprachen, die bei Google Play existieren, aber nicht in play/ liegen, bleiben unveraendert.
Anmeldung: Dienstkonto-JSON in der Umgebungsvariable PLAY_SERVICE_ACCOUNT_JSON (GitHub-Secret).
"""
import argparse
import json
import os
import pathlib
import re
import sys

SCOPE = "https://www.googleapis.com/auth/androidpublisher"
STANDARD = "de-DE"
GRENZEN = {"titel.txt": 30, "kurzbeschreibung.txt": 80, "beschreibung.txt": 4000}
BILDER = [  # (Datei/Ordner, imageType, Groesse oder None, min, max)
    ("icon-512.png", "icon", (512, 512), 1, 1),
    ("feature-graphic.png", "featureGraphic", (1024, 500), 1, 1),
    ("screenshots/telefon", "phoneScreenshots", None, 2, 8),
    ("screenshots/tablet7", "sevenInchScreenshots", None, 0, 8),
    ("screenshots/tablet10", "tenInchScreenshots", None, 0, 8),
]


def dateien(p):
    if p.is_dir():
        return sorted(x for x in p.iterdir() if x.suffix.lower() in (".png", ".jpg", ".jpeg"))
    return [p] if p.is_file() else []


def lesen(ordner):
    from PIL import Image
    fehler, plan = [], {}
    sprachen = sorted(d.name for d in ordner.iterdir() if d.is_dir() and re.fullmatch(r"[a-z]{2,3}(-[A-Z]{2})?", d.name))
    if STANDARD not in sprachen:
        fehler.append(f"Ordner play/{STANDARD} fehlt")
    for sp in sprachen:
        print(f"--- {sp}")
        texte = {}
        for datei, grenze in GRENZEN.items():
            p = ordner / sp / datei
            t = p.read_text(encoding="utf-8").strip() if p.is_file() else ""
            texte[datei] = t
            print(f"{datei:22} {len(t):4}/{grenze}")
            if not t or len(t) > grenze:
                fehler.append(f"{sp}/{datei}: {len(t)} Zeichen, erlaubt 1 bis {grenze}")
        bilder = []
        for name, typ, groesse, mind, maxi in BILDER:
            liste = dateien(ordner / sp / name) or dateien(ordner / name)
            if len(liste) < mind:
                if typ == "phoneScreenshots":
                    print(f"HINWEIS: {name}: {len(liste)} Screenshots, Google verlangt mindestens {mind}. Werden ausgelassen.")
                    continue
                fehler.append(f"{sp}: {name}: {len(liste)} Dateien, mindestens {mind} noetig")
                continue
            if len(liste) > maxi:
                fehler.append(f"{sp}: {name}: {len(liste)} Dateien, hoechstens {maxi} erlaubt")
            for d in liste:
                with Image.open(d) as im:
                    b, h = im.size
                if d.stat().st_size > (1 if typ == "icon" else 8) * 1024 * 1024:
                    fehler.append(f"{d}: Datei zu gross")
                if groesse and (b, h) != groesse:
                    fehler.append(f"{d}: {b}x{h}, verlangt {groesse[0]}x{groesse[1]}")
                if not groesse and (min(b, h) < 320 or max(b, h) > 3840 or max(b, h) > 2 * min(b, h)):
                    fehler.append(f"{d}: {b}x{h} – Screenshots 320 bis 3840 px, Seitenverhaeltnis hoechstens 2:1")
                print(f"{typ:22} {d.relative_to(ordner)} {b}x{h}")
            if liste:
                bilder.append((typ, liste))
        plan[sp] = (texte, bilder)
    return plan, fehler


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--package", required=True)
    p.add_argument("--ordner", default="play")
    p.add_argument("--hochladen", action="store_true")
    a = p.parse_args()

    plan, fehler = lesen(pathlib.Path(a.ordner))
    if fehler:
        for f in fehler:
            print(f"::error::{f}")
        sys.exit(1)

    from google.oauth2 import service_account
    from googleapiclient.discovery import build
    from googleapiclient.errors import HttpError
    from googleapiclient.http import MediaFileUpload

    info = json.loads(os.environ["PLAY_SERVICE_ACCOUNT_JSON"])
    creds = service_account.Credentials.from_service_account_info(info, scopes=[SCOPE])
    edits = build("androidpublisher", "v3", credentials=creds, cache_discovery=False).edits()
    pk = a.package
    edit_id = edits.insert(packageName=pk, body={}).execute()["id"]
    try:
        standard = edits.details().get(packageName=pk, editId=edit_id).execute().get("defaultLanguage")
        vorhanden = {l["language"]: l for l in edits.listings().list(packageName=pk, editId=edit_id).execute().get("listings", [])}
        print(f"\nBei Google Play: Standardsprache {standard}, Eintraege {', '.join(vorhanden) or 'keine'}")
        for sp, l in vorhanden.items():
            print(f"  {sp}: Titel '{l.get('title', '')}', Kurz {len(l.get('shortDescription', ''))}, "
                  f"Beschreibung {len(l.get('fullDescription', ''))} Zeichen")
        fremd = [sp for sp in vorhanden if sp not in plan]
        if fremd:
            print(f"HINWEIS: Nicht in play/ und daher unveraendert: {', '.join(fremd)}")

        if not a.hochladen:
            print("\nNur geprueft, nichts geaendert. Zum Uebernehmen mit hochladen=true starten.")
            edits.delete(packageName=pk, editId=edit_id).execute()
            return

        # Erst den Eintrag der Standardsprache anlegen, dann umstellen, dann die weiteren Sprachen.
        reihenfolge = [STANDARD] + [sp for sp in plan if sp != STANDARD]
        for sp in reihenfolge:
            texte, bilder = plan[sp]
            edits.listings().update(packageName=pk, editId=edit_id, language=sp, body={
                "language": sp,
                "title": texte["titel.txt"],
                "shortDescription": texte["kurzbeschreibung.txt"],
                "fullDescription": texte["beschreibung.txt"],
            }).execute()
            print(f"{sp}: Texte gesetzt")
            if sp == STANDARD and standard != STANDARD:
                edits.details().patch(packageName=pk, editId=edit_id, body={"defaultLanguage": STANDARD}).execute()
                print(f"Standardsprache von {standard} auf {STANDARD} umgestellt")
            for typ, liste in bilder:
                edits.images().deleteall(packageName=pk, editId=edit_id, language=sp, imageType=typ).execute()
                for d in liste:
                    mime = "image/png" if d.suffix.lower() == ".png" else "image/jpeg"
                    edits.images().upload(packageName=pk, editId=edit_id, language=sp, imageType=typ,
                                          media_body=MediaFileUpload(str(d), mimetype=mime)).execute()
                print(f"{sp}: {typ} {len(liste)} hochgeladen")

        try:
            edits.commit(packageName=pk, editId=edit_id).execute()
        except HttpError as e:
            if "changesNotSentForReview" not in str(e):
                raise
            edits.commit(packageName=pk, editId=edit_id, changesNotSentForReview=True).execute()
            print("HINWEIS: Aenderungen gespeichert, aber nicht automatisch zur Pruefung gesendet "
                  "(Play Console › Veroeffentlichungsuebersicht).")
        print("Store-Eintrag uebernommen.")
    except Exception:
        try:
            edits.delete(packageName=pk, editId=edit_id).execute()
        except Exception:
            pass
        raise


if __name__ == "__main__":
    main()
