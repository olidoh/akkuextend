# Hinweise für Claude

Android-App „AkkuExtend“ (Kotlin, Compose, Paket `de.olidoh.akkuextend`): lädt den Akku nur bis zum Limit (Standard 80 %).
Mit Root über Kernel-Schalter (`charge/ChargeNodes.kt`), ohne Root Erinnerung plus Hinweis auf den Akkuschutz des Herstellers.
Vorbild für Stil und Aufbau: olidoh/modplayer.

- Lokal liegt der Klon in `HiDrive\Sync\Android\akkuextend`, der Schlüssel in `HiDrive\Sync\Schluessel\akkuextend`.
- Ablauf und feste Werte: `docs/Veroeffentlichung.md`.
- Niemals ändern: `applicationId`, `signingConfigs`, `PACKAGE_NAME` im Workflow und – sobald eingetragen – `EXPECTED_CERT_SHA256`.
- Niemals lesen, ausgeben oder committen: `keystore.properties`, `*.jks`, Dienstkonto-JSON.
- `gh workflow run` geht nicht (GraphQL gesperrt), REST nutzen (siehe `docs/Veroeffentlichung.md`).
- Beim Abschalten des Limits muss das Laden immer wieder freigegeben werden (`ChargeController.restore`).
