# Erstellt den Release-Signaturschluessel fuer AkkuExtend und die Datei keystore.properties.
# Im eigenen Terminal ausfuehren; die Passwoerter tippen Sie selbst ein (sie werden nicht angezeigt).
#
# WICHTIG: Schluesseldatei UND Passwort sicher aufbewahren (z. B. Passwortmanager + Kopie auf einem
# zweiten Datentraeger). Ohne diesen Schluessel kann die App in Intune / Google Play nicht mehr
# aktualisiert werden.

$ErrorActionPreference = 'Stop'
# keytool suchen: JAVA_HOME, PATH, Android Studio (jbr), installierte JDKs
function Finde-Keytool {
    $kandidaten = @()
    if ($env:JAVA_HOME) { $kandidaten += Join-Path $env:JAVA_HOME 'bin\keytool.exe' }
    $imPfad = Get-Command keytool.exe -ErrorAction SilentlyContinue
    if ($imPfad) { $kandidaten += $imPfad.Source }
    $wurzeln = @($env:ProgramFiles, ${env:ProgramFiles(x86)}, $env:LOCALAPPDATA) | Where-Object { $_ }
    foreach ($w in $wurzeln) {
        foreach ($muster in @('Android\Android Studio*\jbr\bin\keytool.exe', 'Programs\Android Studio*\jbr\bin\keytool.exe',
                              'Eclipse Adoptium\*\bin\keytool.exe', 'Java\*\bin\keytool.exe', 'Microsoft\jdk*\bin\keytool.exe',
                              'Zulu\*\bin\keytool.exe', 'BellSoft\*\bin\keytool.exe', 'Amazon Corretto\*\bin\keytool.exe')) {
            $kandidaten += Get-ChildItem -Path (Join-Path $w $muster) -ErrorAction SilentlyContinue |
                Sort-Object FullName -Descending | ForEach-Object FullName
        }
    }
    $kandidaten | Where-Object { $_ -and (Test-Path $_) } | Select-Object -First 1
}
$keytool  = Finde-Keytool
$projekt  = Split-Path -Parent $PSScriptRoot
# Alle Schluessel liegen zentral in HiDrive\Sync\Schluessel (Projekt liegt in HiDrive\Sync\Android\akkuextend)
$ordner   = Join-Path (Split-Path -Parent (Split-Path -Parent $projekt)) 'Schluessel\akkuextend'
$schluessel = Join-Path $ordner 'akkuextend-release.jks'
$eigenschaften = Join-Path $projekt 'keystore.properties'

if (-not $keytool) {
    throw 'keytool nicht gefunden (kein Java/JDK und kein Android Studio gefunden). Abhilfe: in PowerShell "winget install EclipseAdoptium.Temurin.17.JDK" ausfuehren, neues Fenster oeffnen, Skript erneut starten.'
}
Write-Host "keytool: $keytool"
if (Test-Path $schluessel) { throw "Es gibt bereits einen Schluessel: $schluessel  (nicht ueberschreiben!)" }
New-Item -ItemType Directory -Force $ordner | Out-Null

function Klartext([Security.SecureString]$s) {
    [Runtime.InteropServices.Marshal]::PtrToStringBSTR([Runtime.InteropServices.Marshal]::SecureStringToBSTR($s))
}
$p1 = Klartext (Read-Host 'Neues Passwort fuer den Schluessel (mind. 8 Zeichen)' -AsSecureString)
$p2 = Klartext (Read-Host 'Passwort wiederholen' -AsSecureString)
if ($p1 -ne $p2) { throw 'Die Passwoerter stimmen nicht ueberein.' }
if ($p1.Length -lt 8) { throw 'Das Passwort ist zu kurz.' }
if ($p1 -match '[^\x21-\x7E]' -or $p1.Contains('"')) { throw 'Bitte keine Umlaute, Leerzeichen oder Anfuehrungszeichen im Passwort verwenden.' }
$p1Datei = $p1.Replace('\', '\\')

& $keytool -genkeypair -keystore $schluessel -storetype PKCS12 -alias akkuextend -keyalg RSA -keysize 4096 `
    -validity 10000 -storepass $p1 -keypass $p1 -dname 'CN=AkkuExtend, O=olidoh, C=DE'
if ($LASTEXITCODE -ne 0) { throw 'keytool ist fehlgeschlagen.' }

# Relativ zum Projektordner, damit keystore.properties auf jedem Rechner (anderer Benutzername) passt
$pfad = '../../Schluessel/akkuextend/akkuextend-release.jks'
@"
# Release-Signatur fuer AkkuExtend - NICHT ins Git (steht in .gitignore)
storeFile=$pfad
storePassword=$p1Datei
keyAlias=akkuextend
keyPassword=$p1Datei
"@ | Set-Content -Path $eigenschaften -Encoding ASCII

# SHA-256 des Zertifikats (gehoert in EXPECTED_CERT_SHA256 im Workflow)
$zert = New-Object Security.Cryptography.X509Certificates.X509Certificate2($schluessel, $p1)
$sha256 = ([BitConverter]::ToString([Security.Cryptography.SHA256]::Create().ComputeHash($zert.RawData))).Replace('-', '').ToLower()
$p1 = $null; $p2 = $null; $p1Datei = $null

# Schluessel als Base64 fuer das GitHub-Secret SIGNING_KEYSTORE_BASE64 in die Zwischenablage legen
[Convert]::ToBase64String([IO.File]::ReadAllBytes($schluessel)) | Set-Clipboard

Write-Host ''
Write-Host "Schluessel erstellt:     $schluessel"
Write-Host "keystore.properties:     $eigenschaften"
Write-Host "Zertifikat SHA-256:      $sha256"
Write-Host ''
Write-Host 'Der Schluessel liegt als Base64 in der Zwischenablage (fuer das GitHub-Secret SIGNING_KEYSTORE_BASE64).'
Write-Host 'Bitte jetzt Schluesseldatei und Passwort sicher sichern.'
