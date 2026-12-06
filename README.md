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
  | Shelly Plus / Pro / Gen3 / Gen4 | `GET /rpc/Switch.Set?id=<kanal>&on=true\|false` |
  | Tasmota (Nous, Delock, Gosund …) | `GET /cm?cmnd=Power On\|Off`, optional Web-Passwort |
  | myStrom Switch | `GET /relay?state=1\|0` |
  | ESPHome (`web_server`) | `POST /switch/<id>/turn_on\|turn_off` |
  | AVM FRITZ!DECT | AHA-Schnittstelle der FRITZ!Box (Anmeldung mit PBKDF2 bzw. MD5, AIN) |
  | Home Assistant | `POST /api/services/<domain>/turn_on\|turn_off` mit Token; damit auch Tapo, Tuya, Meross usw. |
  | Eigene URL | je eine frei wählbare GET-Adresse für Ein und Aus (Webhooks, andere Geräte) |

  Ist die Steckdose nicht erreichbar, kommt die Erinnerung zum Abstecken.
- **Ohne Root und ohne Steckdose**: Beim Limit kommt eine Benachrichtigung mit Ton und Vibration („bitte abstecken“).
  Außerdem zeigt die App, wo der eingebaute Akkuschutz des Herstellers zu finden ist
  (z. B. Samsung „Akkuschutz“, Pixel „Auf 80 % begrenzen“) und öffnet die Akku-Einstellungen.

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
