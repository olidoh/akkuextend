package de.olidoh.akkuextend.sync

import android.content.Context
import de.olidoh.akkuextend.BuildConfig
import de.olidoh.akkuextend.Settings
import de.olidoh.akkuextend.plug.PlugConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Stand des Abgleichs für die Anzeige. */
data class SyncStatus(val running: Boolean = false, val lastOk: Long = 0L, val error: String? = null)

/** Inhalt der Sync-Datei: alle Steckdosen und gelöschte IDs mit Zeitpunkt. */
data class PlugSet(val plugs: List<PlugConfig>, val deleted: Map<String, Long>) {
    /** Gleicher Inhalt, unabhängig von der Reihenfolge */
    fun sameAs(other: PlugSet) = plugs.sortedBy { it.id } == other.plugs.sortedBy { it.id } && deleted == other.deleted

    fun toJson(): ByteArray = JSONObject()
        .put("format", 1)
        .put("plugs", JSONArray().apply { plugs.sortedBy { it.id }.forEach { put(it.toJson()) } })
        .put("deleted", JSONObject().apply { deleted.toSortedMap().forEach { (k, v) -> put(k, v) } })
        .toString(2).toByteArray(Charsets.UTF_8)

    companion object {
        fun parse(bytes: ByteArray): PlugSet {
            if (bytes.isEmpty()) return PlugSet(emptyList(), emptyMap())
            val o = JSONObject(bytes.toString(Charsets.UTF_8))
            val a = o.optJSONArray("plugs") ?: JSONArray()
            val d = o.optJSONObject("deleted") ?: JSONObject()
            return PlugSet(
                (0 until a.length()).map { PlugConfig.fromJson(a.getJSONObject(it)) },
                d.keys().asSequence().associateWith { d.getLong(it) },
            )
        }

        /**
         * Führt zwei Stände zusammen: je Steckdose gewinnt die zuletzt geänderte, eine Löschung gewinnt, wenn sie
         * nach der letzten Änderung kam. Reihenfolge wie in [local], neue Steckdosen hinten.
         */
        fun merge(local: PlugSet, remote: PlugSet): PlugSet {
            val deleted = (local.deleted.keys + remote.deleted.keys).associateWith {
                maxOf(local.deleted[it] ?: 0L, remote.deleted[it] ?: 0L)
            }
            val remoteById = remote.plugs.associateBy { it.id }
            val localIds = local.plugs.map { it.id }.toSet()
            val ordered = local.plugs.map { l -> remoteById[l.id]?.takeIf { it.updated > l.updated } ?: l } +
                remote.plugs.filter { it.id !in localIds }
            val alive = ordered.filter { p -> (deleted[p.id] ?: -1L) < p.updated }
            // Dieselbe Steckdose auf zwei Geräten getrennt eingerichtet: nur einmal behalten, die andere ID als gelöscht merken
            val kept = mutableListOf<PlugConfig>()
            val dropped = mutableMapOf<String, Long>()
            for (p in alive) {
                if (kept.any { it.sameDevice(p) }) dropped[p.id] = maxOf(p.updated, deleted[p.id] ?: 0L)
                else kept += p
            }
            return PlugSet(kept, deleted + dropped)
        }

        /** Gleiche Steckdose: gleicher Typ, gleiche Adresse und gleicher Kanal bzw. gleiche AIN/Entität/URL */
        fun PlugConfig.sameDevice(o: PlugConfig): Boolean = type != null && type == o.type &&
            host.trim().equals(o.host.trim(), ignoreCase = true) && device.trim() == o.device.trim() &&
            onUrl.trim() == o.onUrl.trim() && offUrl.trim() == o.offUrl.trim()
    }
}

/**
 * Gleicht die Steckdosen über OneDrive, Dropbox, Nextcloud oder Synology zwischen den Geräten ab.
 * Alle Geräte teilen sich eine Datei; geschrieben wird nur, wenn sie sich seit dem Lesen nicht geändert hat.
 * Abgeglichen wird beim Öffnen der App, kurz nach jeder Änderung, beim WLAN-Wechsel (höchstens alle 30 Minuten)
 * und auf Knopfdruck. Nur die Steckdosen selbst werden abgeglichen, nicht ihr Zustand auf dem Gerät.
 */
class PlugSync(context: Context, private val settings: Settings, private val scope: CoroutineScope) {
    val accounts = CloudAccounts(context)
    val oneDrive = OAuthAccount(
        context, "OneDrive", BuildConfig.MS_CLIENT_ID,
        "https://login.microsoftonline.com/common/oauth2/v2.0/authorize",
        "https://login.microsoftonline.com/common/oauth2/v2.0/token",
        scope = "Files.ReadWrite.AppFolder offline_access User.Read",
        extraParams = mapOf("prompt" to "select_account"),
    )
    val dropbox = OAuthAccount(
        context, "Dropbox", BuildConfig.DROPBOX_APP_KEY,
        "https://www.dropbox.com/oauth2/authorize",
        "https://api.dropboxapi.com/oauth2/token",
        scope = null,
        extraParams = mapOf("token_access_type" to "offline"),
    )
    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private val _status = MutableStateFlow(SyncStatus())
    val status: StateFlow<SyncStatus> = _status
    private val mutex = Mutex()
    private var pending: Job? = null

    init {
        settings.onPlugsChanged = { syncSoon() }
    }

    fun oauth(p: Provider): OAuthAccount? = when (p) {
        Provider.ONEDRIVE -> oneDrive
        Provider.DROPBOX -> dropbox
        else -> null
    }

    private fun store(): CloudStore? = when (val p = accounts.provider.value) {
        null -> null
        Provider.ONEDRIVE -> if (oneDrive.signedIn.value) OneDriveStore(http, oneDrive) else null
        Provider.DROPBOX -> if (dropbox.signedIn.value) DropboxStore(http, dropbox) else null
        Provider.NEXTCLOUD, Provider.SYNOLOGY -> accounts.webDav()?.let { a ->
            a.baseUrl.toHttpUrlOrNull()?.let { WebDavStore(http, it, a.user, a.password, p.label) }
        }
    }

    /** Kurz nach einer Änderung abgleichen (mehrere Änderungen werden zusammengefasst). */
    fun syncSoon() {
        if (accounts.provider.value == null) return
        pending?.cancel()
        pending = scope.launch {
            delay(3000)
            sync()
        }
    }

    /** Abgleichen, wenn der letzte erfolgreiche Abgleich länger als [minAgeMs] her ist. */
    fun syncIfDue(minAgeMs: Long) {
        if (accounts.provider.value == null) return
        if (System.currentTimeMillis() - _status.value.lastOk < minAgeMs) return
        scope.launch { sync() }
    }

    /** Ein vollständiger Abgleich. Liefert null bei Erfolg, sonst die Fehlermeldung. */
    suspend fun sync(): String? = mutex.withLock {
        val store = store() ?: return@withLock null
        _status.value = _status.value.copy(running = true)
        val error = runCatching {
            repeat(3) {
                val remote = store.read()
                val remoteSet = remote?.let { PlugSet.parse(it.bytes) }
                val before = settings.plugs.value
                pendingOff = settings.offPlugs.value
                val merged = settings.applySynced(remoteSet ?: PlugSet(emptyList(), emptyMap()))
                releaseRemoved(before, merged.plugs)
                if (remoteSet == null || !merged.sameAs(remoteSet)) {
                    try {
                        store.write(merged.toJson(), remote?.tag)
                    } catch (e: CloudConflictException) {
                        return@repeat // ein anderes Gerät war schneller: neu lesen und zusammenführen
                    }
                }
                return@runCatching
            }
            throw java.io.IOException("Die Datei wird gerade von einem anderen Gerät geändert. Bitte später erneut versuchen.")
        }.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName }
        _status.value = if (error == null) SyncStatus(lastOk = System.currentTimeMillis())
        else _status.value.copy(running = false, error = error)
        error
    }

    /**
     * Steckdosen, die die App hier ausgeschaltet hatte und die ein anderes Gerät gelöscht hat, wieder einschalten,
     * damit nichts aus bleibt. (Bei doppelt eingerichteten übernimmt [Settings.applySynced] den Zustand.)
     */
    private suspend fun releaseRemoved(before: List<PlugConfig>, after: List<PlugConfig>) {
        val ids = after.map { it.id }.toSet()
        for (p in before) {
            if (p.id in ids || p.id !in pendingOff) continue
            if (after.none { with(PlugSet) { it.sameDevice(p) } }) {
                runCatching { de.olidoh.akkuextend.plug.SmartPlug.set(p, on = true) }
            }
        }
        pendingOff = emptySet()
    }

    /** Vor dem Übernehmen gemerkt: Steckdosen, die die App gerade ausgeschaltet hat */
    @Volatile private var pendingOff: Set<String> = emptySet()

    /** Ziel trennen: Die Steckdosen bleiben auf dem Gerät, die Datei in der Cloud bleibt erhalten. */
    fun disconnect() {
        when (accounts.provider.value) {
            Provider.ONEDRIVE -> oneDrive.signOut()
            Provider.DROPBOX -> dropbox.signOut()
            Provider.NEXTCLOUD, Provider.SYNOLOGY -> accounts.clearWebDav()
            null -> {}
        }
        accounts.setProvider(null)
        _status.value = SyncStatus()
    }
}
