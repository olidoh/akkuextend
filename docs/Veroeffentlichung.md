# AkkuExtend bauen und verteilen

Jeder Push auf `main` baut ein APK und legt es als GitHub-Release `build-N` ab (Workflow `build.yml`, versionCode = N).
Der Workflow `release-intern.yml` lädt ein solches APK zu Managed Google Play hoch; Intune verteilt es von dort.

## Feste Werte – nach der ersten Veröffentlichung niemals ändern

| Was | Wert |
|---|---|
| Paketname | `de.olidoh.akkuextend` |
| Quellcode lokal | `HiDrive\Sync\Android\akkuextend` (Git-Klon von olidoh/akkuextend) |
| Signaturschlüssel | `akkuextend-release.jks` in `HiDrive\Sync\Schluessel\akkuextend`, Alias `akkuextend`, CN=AkkuExtend (eigener Schlüssel) |
| Zertifikat SHA-256 | `883fa90633b6413000d4da7c6c10c882783e19cbf68094fe503dbefe8abb663b` (`EXPECTED_CERT_SHA256` im Workflow `release-intern.yml`) |
| Play App Signing | **nicht einschalten** – sonst passen Play-Version und Direkt-APK nicht mehr zusammen |

## Einmalige Einrichtung

1. **Repo klonen:** `git clone https://github.com/olidoh/akkuextend` nach `HiDrive\Sync\Android\akkuextend`.
2. **Schlüssel anlegen:** dort in PowerShell `tools\release-schluessel-erstellen.ps1` ausführen und ein Passwort eintippen
   (keine Umlaute, Leerzeichen oder Anführungszeichen). Das Skript legt den Schlüssel in `HiDrive\Sync\Schluessel\akkuextend` ab,
   schreibt `keystore.properties` (nicht im Git), zeigt den **Zertifikat-SHA-256** an und legt den Schlüssel als Base64
   in die Zwischenablage.
3. **GitHub-Secrets** anlegen (Repo › Settings › Secrets and variables › Actions):

   | Secret | Inhalt |
   |---|---|
   | `SIGNING_KEYSTORE_BASE64` | aus der Zwischenablage (Schritt 2) |
   | `SIGNING_PASSWORD` | das Passwort aus Schritt 2 |
   | `PLAY_SERVICE_ACCOUNT_JSON` | JSON des eigenen Dienstkontos `play-upload@akkuextend.iam.gserviceaccount.com` |

4. **SHA-256 eintragen:** den Wert aus Schritt 2 (Kleinbuchstaben, ohne Doppelpunkte) als `EXPECTED_CERT_SHA256`
   in `release-intern.yml` eintragen (oder Claude geben).

Ohne die Secrets signiert `build.yml` mit einem wechselnden Debug-Schlüssel; dann muss vor jedem Update deinstalliert werden.

## Google Play / Intune (optional)

Hinweis: Google Play prüft Apps mit dem Vordergrunddienst-Typ `specialUse` und Root-Funktionen genauer.
Für die private Verteilung über Managed Google Play ist das in der Regel unproblematisch.

- Erste Version von Hand als private App im Intune Admin Center anlegen (Apps › Android › Hinzufügen ›
  Managed Google Play-App › Private Apps › „+“), APK aus dem neuesten GitHub-Release hochladen, genehmigen, zuweisen.
- Danach neue Versionen per API:
  `gh api -X POST repos/olidoh/akkuextend/actions/workflows/release-intern.yml/dispatches -f ref=main -f 'inputs[upload]=true' -f 'inputs[track]=production'`
- Zugang zu Google Play prüfen, ohne etwas zu veröffentlichen:
  `gh api -X POST repos/olidoh/akkuextend/actions/workflows/play-zugang-pruefen.yml/dispatches -f ref=main`
