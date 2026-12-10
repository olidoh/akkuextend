# AkkuExtend

Android-App, die den Akku nur bis 80 % (einstellbar) laden lässt, damit er länger lebt.

## Wie es funktioniert

Android erlaubt normalen Apps **nicht**, das Laden abzuschalten. AkkuExtend erkennt deshalb selbst, was auf dem Gerät geht:

- **Mit Root** (Magisk, KernelSU): Die App sucht einen bekannten Ladeschalter im Kernel (`/sys/class/power_supply/...`)
  und schaltet das Laden beim Limit ab. Unter dem Wert „Wieder laden ab“ (Standard 75 %) wird wieder geladen.
  Auf Pixel-Geräten und Kerneln mit `charge_control_end_threshold` setzt die App stattdessen die Ladegrenze direkt im Kernel.
  Mit **Testen** lässt sich prüfen, ob der gewählte Schalter auf dem Gerät wirkt.
- **WLAN-Steckdose** (ohne Root): Steckt das Ladegerät in einer WLAN-Steckdose, schaltet die App sie beim Limit
  über das Heimnetz aus und beim Wert „Wieder laden ab“ wieder ein. Das Handy kennt seinen Akkustand und schickt den
  Schaltbefehl direkt an die Steckdose (lokal, keine Cloud). Unterstützt:

  | Typ | Schnittstelle |
  |---|---|
  | Shelly Gen1 (Plug S u. a.) | `GET /relay/<kanal>?turn=on\|off`, optional Basic-Auth |
  | Shelly Plus / Pro / Gen3 / Gen4 | `GET /rpc/Switch.Set?id=<kanal>&on=true\|false`, optional Digest-Anmeldung (SHA-256, `admin`); Generation wird über `/shelly` erkannt |
  | Tasmota (Nous, Delock, Gosund …) | `GET /cm?cmnd=Power On\|Off`, optional Web-Passwort |
  | myStrom Switch | `GET /relay?state=1\|0` |
  | ESPHome (`web_server`) | `POST /switch/<id>/turn_on\|turn_off` |
  | AVM FRITZ!DECT | AHA-Schnittstelle der FRITZ!Box (Anmeldung mit PBKDF2 bzw. MD5, AIN) |
  | Home Assistant | `POST /api/services/<domain>/turn_on\|turn_off` mit Token; damit auch Tapo, Tuya, Meross usw. |
  | Eigene URL | je eine frei wählbare GET-Adresse für Ein und Aus (Webhooks, andere Geräte) |

  **Mehrere Orte:** Es lassen sich beliebig viele Steckdosen anlegen (Zuhause, Büro …). Beim Limit probiert die App
  die erreichbaren durch. Bei Shelly, Tasmota und myStrom prüft sie vorher die Geräte-ID (MAC), damit in einem
  fremden Netz nie ein anderes Gerät mit derselben IP geschaltet wird. Nach dem Ausschalten prüft sie, ob das Handy
  wirklich nicht mehr am Strom hängt, sonst schaltet sie die Steckdose sofort wieder ein. Ausgeschaltete Steckdosen
  werden wieder eingeschaltet, sobald der Akku unter „Wieder laden ab“ liegt und die Steckdose erreichbar ist
  (auch direkt beim Wechsel ins WLAN).

  Von Hand ausgeschaltete Steckdosen bleiben aus, außer die Option „Unter … % Steckdose immer einschalten“ ist an
  (Prüfung alle 5 Minuten und nach jedem WLAN-Wechsel). Die Statusmeldung nennt nur die Steckdose im aktuellen WLAN,
  in fremden WLANs läuft sie über den unauffälligen Kanal „Status ohne Steckdose“.

  Ist keine passende Steckdose erreichbar, kommt die Erinnerung zum Abstecken.

  Achtung beim Kauf: Steckdosen mit „Matter“ oder „Tuya“ ohne Tasmota lassen sich nur über Home Assistant schalten.
- **Ohne Root und ohne Steckdose**: Beim Limit kommt eine Benachrichtigung mit Ton und Vibration („bitte abstecken“).
  Außerdem zeigt die App, wo der eingebaute Akkuschutz des Herstellers zu finden ist
  (z. B. Samsung „Akkuschutz“, Pixel „Auf 80 % begrenzen“) und öffnet die Akku-Einstellungen.

**Steckdose beim Einstecken wählen:** Sind im WLAN mindestens zwei Steckdosen erreichbar, fragt eine Meldung
30 Sekunden lang, an welcher das Handy lädt (Knöpfe je Steckdose). Beim Limit wird zuerst die gewählte, sonst die
zuletzt benutzte Steckdose geschaltet. **Teilen/Importieren** der Steckdosen als `akkuextend-steckdosen.json`.

**Steckdosen abgleichen** zwischen mehreren Geräten über OneDrive, Dropbox (je App-Ordner `Apps/AkkuExtend`),
Nextcloud oder Synology (WebDAV, wie in re.list): eine Datei `steckdosen.json`, Zusammenführen je Steckdose nach
Änderungszeit, Löschungen mit Zeitstempel, Schreiben nur bei unverändertem ETag bzw. Dropbox-`rev`.
Die App-IDs kommen aus `app/build.gradle.kts` bzw. den GitHub-Variablen `MS_CLIENT_ID` und `DROPBOX_APP_KEY`;
Umleitungs-URI für beide: `de.olidoh.akkuextend://auth`.

**Pausieren** (1/3/8/24 h) gibt das Laden vorübergehend frei. Ist die App ausgeschaltet, meldet sie sich beim Betreten
eines WLANs, wenn der Akku unter dem eingestellten Wert liegt (Standard 40 %).

Die Überwachung läuft als Vordergrunddienst mit einer dauerhaften, leisen Benachrichtigung und startet nach dem Neustart
automatisch wieder. Wird das Ladelimit ausgeschaltet, gibt die App das Laden sofort wieder frei.

## APK bekommen

Jeder Push auf `main` baut über GitHub Actions eine APK und veröffentlicht sie unter **Releases**.
Die APK auf dem Handy herunterladen und installieren (Installation aus unbekannten Quellen erlauben).

Damit Updates sich über die alte Version installieren lassen, muss jede APK mit demselben Schlüssel signiert sein.
Dafür zwei Repository-Secrets anlegen:

- `SIGNING_KEYSTORE_BASE64`: der Keystore als Base64
- `SIGNING_PASSWORD`: das Passwort (Schlüssel-Alias `akkuextend`)

Ohne diese Secrets wird mit einem wechselnden Debug-Schlüssel signiert, und vor jedem Update muss die alte Version deinstalliert werden.

## Technik

Kotlin, Jetpack Compose (Material 3), Vordergrunddienst (`specialUse`), Root-Befehle über `su`.

Lokal bauen: `./gradlew assembleDebug` (Android SDK nötig).
