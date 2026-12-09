package de.olidoh.akkuextend.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.olidoh.akkuextend.container
import de.olidoh.akkuextend.sync.Provider
import de.olidoh.akkuextend.sync.WebDavAccount
import de.olidoh.akkuextend.sync.WebDavStore
import kotlinx.coroutines.launch

/** Steckdosen zwischen den Geräten abgleichen: OneDrive, Dropbox, Nextcloud oder Synology. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SyncCard() {
    val sync = LocalContext.current.container.sync
    val provider by sync.accounts.provider.collectAsStateWithLifecycle()
    val status by sync.status.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    /** Gerade im Formular: Nextcloud oder Synology */
    var webDavFor by remember { mutableStateOf<Provider?>(null) }
    /** Gerade bei OneDrive oder Dropbox in der Anmeldung */
    var signingIn by remember { mutableStateOf<Provider?>(null) }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val p = signingIn ?: return@rememberLauncherForActivityResult
        signingIn = null
        val account = sync.oauth(p) ?: return@rememberLauncherForActivityResult
        scope.launch {
            busy = true
            account.handleResult(result.data)
                .onSuccess {
                    sync.accounts.setProvider(p)
                    message = sync.sync()?.let { "Verbunden, aber der Abgleich ging nicht: $it" }
                }
                .onFailure { message = "Anmeldung fehlgeschlagen: ${it.message}" }
            busy = false
        }
    }

    SettingsCard("Steckdosen abgleichen", Icons.Filled.CloudSync) {
        val current = provider
        if (current == null) {
            Text(
                "Steckdosen auf mehreren Geräten (Handy, Tablet …) gleich halten: Änderungen auf einem Gerät " +
                    "erscheinen auf den anderen. Abgeglichen werden nur die Steckdosen, nicht Limit und andere Einstellungen.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val form = webDavFor
            if (form != null) {
                WebDavForm(
                    provider = form,
                    busy = busy,
                    onCancel = { webDavFor = null; message = null },
                    onConnect = { url, user, password ->
                        busy = true
                        message = null
                        scope.launch {
                            message = connectWebDav(sync, form, url, user, password)
                            if (message == null) webDavFor = null
                            busy = false
                        }
                    },
                )
            } else {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Provider.entries.forEach { p ->
                        val oauth = sync.oauth(p)
                        OutlinedButton(
                            enabled = !busy && (oauth == null || oauth.available),
                            onClick = {
                                message = null
                                if (oauth == null) webDavFor = p
                                else {
                                    // Fehler beim Start der Anmeldung anzeigen statt die App zu beenden
                                    runCatching { oauth.signInIntent() }
                                        .onSuccess { signingIn = p; launcher.launch(it) }
                                        .onFailure { message = "Anmeldung konnte nicht starten: ${it.message ?: it.javaClass.simpleName}" }
                                }
                            },
                        ) { Text(p.label) }
                    }
                }
                val missing = Provider.entries.filter { sync.oauth(it)?.available == false }
                if (missing.isNotEmpty()) {
                    Text(
                        missing.joinToString(" und ") { it.label } + " ist in dieser Version noch nicht freigeschaltet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            Text("Verbunden mit ${current.label}", style = MaterialTheme.typography.bodyLarge)
            Text("Ordner: ${current.folderHint}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val time = status.lastOk.takeIf { it > 0 }?.let {
                java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(it))
            }
            Text(
                when {
                    status.running -> "Gleicht ab …"
                    status.error != null -> "Abgleich fehlgeschlagen: ${status.error}"
                    time != null -> "Zuletzt abgeglichen um $time"
                    else -> "Noch nicht abgeglichen"
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (status.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(enabled = !busy && !status.running, onClick = {
                    message = null
                    scope.launch { busy = true; sync.sync(); busy = false }
                }) { Text("Jetzt abgleichen") }
                TextButton(enabled = !busy, onClick = { sync.disconnect(); message = null }) { Text("Trennen") }
                if (busy || status.running) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            }
        }
        message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
private fun WebDavForm(
    provider: Provider,
    busy: Boolean,
    onCancel: () -> Unit,
    onConnect: (String, String, String) -> Unit,
) {
    var url by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    val nextcloud = provider == Provider.NEXTCLOUD
    Text(
        if (nextcloud) "Nextcloud: Serveradresse, Benutzername und ein App-Passwort (Nextcloud › Einstellungen › Sicherheit)."
        else "Synology: Paket „WebDAV Server“ mit HTTPS (Port 5006). Adresse samt freigegebenem Ordner, z. B. nas.example.de:5006/home. Das Zertifikat muss gültig sein.",
        style = MaterialTheme.typography.bodySmall,
    )
    Field(if (nextcloud) "Serveradresse, z. B. cloud.example.de" else "Adresse, z. B. nas.example.de:5006/home", url) { url = it }
    Field("Benutzername", user) { user = it }
    Field(if (nextcloud) "App-Passwort" else "Passwort", password, secret = true) { password = it }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Button(enabled = !busy && url.isNotBlank() && user.isNotBlank() && password.isNotBlank(), onClick = { onConnect(url, user, password) }) {
            Text("Verbinden")
        }
        TextButton(enabled = !busy, onClick = onCancel) { Text("Abbrechen") }
        if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
    }
}

/** Prüft die Zugangsdaten, legt den Ordner an und gleicht ab. Liefert null bei Erfolg, sonst die Fehlermeldung. */
private suspend fun connectWebDav(
    sync: de.olidoh.akkuextend.sync.PlugSync,
    provider: Provider,
    input: String,
    user: String,
    password: String,
): String? = runCatching {
    val base = if (provider == Provider.NEXTCLOUD) {
        val raw = WebDavStore.baseUrl(input, null) ?: return "Ungültige Adresse."
        val root = WebDavStore.nextcloudRoot(raw)
        val id = WebDavStore.nextcloudUserId(sync.http, root, user.trim(), password)
        WebDavStore.baseUrl(root.toString(), id)
    } else {
        WebDavStore.baseUrl(input, null)
    } ?: return "Ungültige Adresse."
    WebDavStore(sync.http, base, user.trim(), password, provider.label).check()
    sync.accounts.saveWebDav(WebDavAccount(base.toString(), user.trim(), password))
    sync.accounts.setProvider(provider)
    sync.sync()?.let { "Verbunden, aber der Abgleich ging nicht: $it" }
}.getOrElse { it.message ?: it.javaClass.simpleName }
