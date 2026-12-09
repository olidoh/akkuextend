import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
// Lokale Release-Signatur: keystore.properties (nicht im Git), angelegt von tools/release-schluessel-erstellen.ps1
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun prop(name: String): String? =
    (project.findProperty(name) as String?) ?: localProps.getProperty(name) ?: System.getenv(name)
        ?: when (name) {
            "SIGNING_STORE_FILE" -> keystoreProps.getProperty("storeFile")?.let { rootProject.file(it).path }
            "SIGNING_STORE_PASSWORD" -> keystoreProps.getProperty("storePassword")
            "SIGNING_KEY_ALIAS" -> keystoreProps.getProperty("keyAlias")
            "SIGNING_KEY_PASSWORD" -> keystoreProps.getProperty("keyPassword")
            else -> null
        }

android {
    namespace = "de.olidoh.akkuextend"
    compileSdk = 36

    defaultConfig {
        applicationId = "de.olidoh.akkuextend"
        minSdk = 26
        targetSdk = 36
        versionCode = prop("VERSION_CODE")?.toIntOrNull() ?: 1
        versionName = "0.1.${prop("VERSION_CODE") ?: "0"}"

        // Anmeldung bei OneDrive und Dropbox (AppAuth), Umleitungs-URI de.olidoh.akkuextend://auth
        manifestPlaceholders["appAuthRedirectScheme"] = "de.olidoh.akkuextend"
        // App-IDs sind nicht geheim. Überschreibbar mit den GitHub-Variablen MS_CLIENT_ID und DROPBOX_APP_KEY.
        // Microsoft-Registrierung „AkkuExtend“ (alle Kontotypen, Files.ReadWrite.AppFolder) und Dropbox-App (App-Ordner, PKCE)
        val msClientId = prop("MS_CLIENT_ID")?.takeIf { it.isNotBlank() } ?: "e5f20a9a-743d-47e3-95ee-e6a92e1c52af"
        val dropboxKey = prop("DROPBOX_APP_KEY")?.takeIf { it.isNotBlank() } ?: "is6b3o7l4effney"
        buildConfigField("String", "MS_CLIENT_ID", "\"$msClientId\"")
        buildConfigField("String", "DROPBOX_APP_KEY", "\"$dropboxKey\"")
    }

    val releaseStore = prop("SIGNING_STORE_FILE")?.let { file(it) }?.takeIf { it.exists() }
    signingConfigs {
        if (releaseStore != null) {
            create("release") {
                storeFile = releaseStore
                storePassword = prop("SIGNING_STORE_PASSWORD")
                keyAlias = prop("SIGNING_KEY_ALIAS")
                keyPassword = prop("SIGNING_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Ohne eigenen Schlüssel wird mit dem Debug-Schlüssel signiert.
            signingConfig = signingConfigs.getByName(if (releaseStore != null) "release" else "debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    // Abgleich der Steckdosen (OneDrive, Dropbox, Nextcloud, Synology), wie in re.list
    implementation("net.openid:appauth:0.11.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
