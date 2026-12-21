package de.olidoh.akkuextend

import android.content.Context
import de.olidoh.akkuextend.plug.PlugConfig
import de.olidoh.akkuextend.plug.SmartPlug
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private val _enabled = MutableStateFlow(prefs.getBoolean(KEY_ENABLED, false))
    /** Ladelimit eingeschaltet (Dienst läuft) */
    val enabled: StateFlow<Boolean> = _enabled
    fun setEnabled(v: Boolean) { prefs.edit().putBoolean(KEY_ENABLED, v).apply(); _enabled.value = v }

    private val _limit = MutableStateFlow(prefs.getInt(KEY_LIMIT, 80))
    /** Bis zu diesem Akkustand (Prozent) wird geladen */
    val limit: StateFlow<Int> = _limit
    fun setLimit(v: Int) {
        val l = v.coerceIn(MIN_LIMIT, 100)
        prefs.edit().putInt(KEY_LIMIT, l).apply()
        _limit.value = l
        if (_resume.value >= l) setResume(l - 5)
    }

    private val _resume = MutableStateFlow(prefs.getInt(KEY_RESUME, 75))
    /** Mit Root oder Steckdose: unter diesem Akkustand wird wieder geladen */
    val resume: StateFlow<Int> = _resume
    fun setResume(v: Int) {
        val r = v.coerceIn(MIN_RESUME, _limit.value - 1)
        prefs.edit().putInt(KEY_RESUME, r).apply()
        _resume.value = r
    }

    private val _rootGranted = MutableStateFlow(prefs.getBoolean(KEY_ROOT, false))
    /** Root-Zugriff wurde erfolgreich geprüft */
    val rootGranted: StateFlow<Boolean> = _rootGranted
    fun setRootGranted(v: Boolean) { prefs.edit().putBoolean(KEY_ROOT, v).apply(); _rootGranted.value = v }

    private val _nodeId = MutableStateFlow(prefs.getString(KEY_NODE, null))
    /** Gewählter Ladeschalter, siehe [de.olidoh.akkuextend.charge.ChargeNodes] */
    val nodeId: StateFlow<String?> = _nodeId
    fun setNodeId(v: String?) { prefs.edit().putString(KEY_NODE, v).apply(); _nodeId.value = v }

    private val _foundNodes = MutableStateFlow(prefs.getStringSet(KEY_FOUND, emptySet()).orEmpty())
    /** Auf diesem Gerät gefundene Ladeschalter */
    val foundNodes: StateFlow<Set<String>> = _foundNodes
    fun setFoundNodes(v: Set<String>) { prefs.edit().putStringSet(KEY_FOUND, v).apply(); _foundNodes.value = v }

    private val _alarm = MutableStateFlow(prefs.getBoolean(KEY_ALARM, true))
    /** Ohne Root: beim Limit mit Ton und Vibration erinnern */
    val alarm: StateFlow<Boolean> = _alarm
    fun setAlarm(v: Boolean) { prefs.edit().putBoolean(KEY_ALARM, v).apply(); _alarm.value = v }

    /**
     * „Anderes Ladegerät“ für den laufenden Ladevorgang: keine Steckdose schalten, beim Limit nur erinnern.
     * Nicht gespeichert; der Dienst setzt es beim Abstecken zurück.
     */
    val otherCharger = MutableStateFlow(false)

    /** Art der Erinnerung beim Limit */
    enum class AlarmStyle(val label: String) { ALARM("Alarm"), SOUND("Ton"), VIBRATE("Vibration"), SILENT("Nur Meldung") }

    private val _alarmStyle = MutableStateFlow(
        prefs.getString(KEY_ALARM_STYLE, null)?.let { runCatching { AlarmStyle.valueOf(it) }.getOrNull() } ?: AlarmStyle.SOUND,
    )
    val alarmStyle: StateFlow<AlarmStyle> = _alarmStyle
    fun setAlarmStyle(v: AlarmStyle) { prefs.edit().putString(KEY_ALARM_STYLE, v.name).apply(); _alarmStyle.value = v }

    private val _pausedByApp = MutableStateFlow(prefs.getBoolean(KEY_PAUSED, false))
    /** Mit Root: die App hat das Laden gerade abgeschaltet */
    val pausedByApp: StateFlow<Boolean> = _pausedByApp
    fun setPausedByApp(v: Boolean) { prefs.edit().putBoolean(KEY_PAUSED, v).apply(); _pausedByApp.value = v }

    private val _plugs = MutableStateFlow(loadPlugs())
    /** WLAN-Steckdosen an den verschiedenen Orten */
    val plugs: StateFlow<List<PlugConfig>> = _plugs

    /** Wird nach jeder Änderung an den Steckdosen aufgerufen (startet den Abgleich mit der Cloud) */
    @Volatile var onPlugsChanged: (() -> Unit)? = null

    @Synchronized
    fun savePlug(p: PlugConfig) {
        val t = p.copy(
            name = p.name.trim(), host = p.host.trim(), user = p.user.trim(), device = p.device.trim(),
            onUrl = p.onUrl.trim(), offUrl = p.offUrl.trim(),
        )
        val list = _plugs.value
        val i = list.indexOfFirst { it.id == t.id }
        if (i >= 0 && list[i] == t) return
        val stamped = t.copy(updated = System.currentTimeMillis())
        writePlugs(if (i < 0) list + stamped else list.toMutableList().also { it[i] = stamped })
        onPlugsChanged?.invoke()
    }

    @Synchronized
    fun deletePlug(id: String) {
        writePlugs(_plugs.value.filterNot { it.id == id })
        setDeletedPlugs(deletedPlugs + (id to System.currentTimeMillis()))
        setPlugOff(id, false)
        setPlugManual(id, false)
        onPlugsChanged?.invoke()
    }

    /**
     * Importierte Steckdosen übernehmen: gleiche ID oder gleiches Gerät (Typ, Adresse, Kanal) wird ersetzt,
     * alles andere hinzugefügt. Liefert (hinzugefügt, aktualisiert).
     */
    @Synchronized
    fun importPlugs(imported: List<PlugConfig>): Pair<Int, Int> {
        val now = System.currentTimeMillis()
        val list = _plugs.value.toMutableList()
        var added = 0
        var updated = 0
        with(de.olidoh.akkuextend.sync.PlugSet) {
            for (p in imported) {
                val i = list.indexOfFirst { it.id == p.id || it.sameDevice(p) }
                if (i >= 0) {
                    val merged = p.copy(id = list[i].id, mac = p.mac.ifBlank { list[i].mac })
                    if (merged.copy(updated = 0) != list[i].copy(updated = 0)) { list[i] = merged.copy(updated = now); updated++ }
                } else if (list.none { it.id == p.id }) {
                    list += p.copy(updated = now); added++
                }
            }
        }
        if (added + updated > 0) {
            writePlugs(list)
            // Eine früher hier gelöschte Steckdose ist durch den Import wieder gewollt
            setDeletedPlugs(deletedPlugs - list.map { it.id }.toSet())
            onPlugsChanged?.invoke()
        }
        return added to updated
    }

    /** Laufzeit ohne Netzteil: Beginn (Zeit, Akkustand) des laufenden Abschnitts, oder null beim Laden */
    data class Unplugged(val since: Long, val level: Int)
    /** Abgeschlossener Abschnitt ohne Netzteil: Dauer und verbrauchte Prozent */
    data class LastRun(val durationMs: Long, val drop: Int, val endedAt: Long)

    private val _unplugged = MutableStateFlow(
        prefs.getString(KEY_UNPLUG, null)?.split(';')?.takeIf { it.size == 2 }
            ?.let { runCatching { Unplugged(it[0].toLong(), it[1].toInt()) }.getOrNull() },
    )
    val unplugged: StateFlow<Unplugged?> = _unplugged

    private val _lastRun = MutableStateFlow(
        prefs.getString(KEY_LAST_RUN, null)?.split(';')?.takeIf { it.size == 3 }
            ?.let { runCatching { LastRun(it[0].toLong(), it[1].toInt(), it[2].toLong()) }.getOrNull() },
    )
    val lastRun: StateFlow<LastRun?> = _lastRun

    /** Vom Netzteil getrennt */
    fun startUnplugged(level: Int) {
        val u = Unplugged(System.currentTimeMillis(), level)
        prefs.edit().putString(KEY_UNPLUG, "${u.since};${u.level}").apply()
        _unplugged.value = u
    }

    /** Wieder angesteckt: Abschnitt abschließen (nur wenn er länger als 5 Minuten war) */
    fun endUnplugged(level: Int) {
        val u = _unplugged.value ?: return
        val now = System.currentTimeMillis()
        if (now - u.since > 5 * 60_000L) {
            val r = LastRun(now - u.since, (u.level - level).coerceAtLeast(0), now)
            prefs.edit().putString(KEY_LAST_RUN, "${r.durationMs};${r.drop};${r.endedAt}").apply()
            _lastRun.value = r
        }
        prefs.edit().remove(KEY_UNPLUG).apply()
        _unplugged.value = null
    }

    /** Steckdose, an der das Handy zuletzt nachweislich geladen hat; wird beim Limit zuerst geschaltet */
    var lastPlug: String?
        get() = prefs.getString(KEY_LAST_PLUG, null)
        set(v) = prefs.edit().putString(KEY_LAST_PLUG, v).apply()

    /** Gelöschte Steckdosen (ID → Zeitpunkt), damit der Abgleich sie nicht von einem anderen Gerät zurückholt */
    val deletedPlugs: Map<String, Long>
        get() = runCatching {
            val o = org.json.JSONObject(prefs.getString(KEY_DELETED_PLUGS, "{}") ?: "{}")
            o.keys().asSequence().associateWith { o.getLong(it) }
        }.getOrDefault(emptyMap())

    private fun setDeletedPlugs(map: Map<String, Long>) {
        // Nach 180 Tagen vergessen
        val cut = System.currentTimeMillis() - 180L * 24 * 3600 * 1000
        val o = org.json.JSONObject()
        map.filterValues { it > cut }.forEach { (k, v) -> o.put(k, v) }
        prefs.edit().putString(KEY_DELETED_PLUGS, o.toString()).apply()
    }

    /**
     * Stand aus der Cloud mit dem lokalen zusammenführen und übernehmen, ohne Zeitstempel zu ändern und ohne neuen
     * Abgleich auszulösen. Liefert den zusammengeführten Stand, der dann wieder hochgeladen wird.
     */
    @Synchronized
    fun applySynced(remote: de.olidoh.akkuextend.sync.PlugSet): de.olidoh.akkuextend.sync.PlugSet {
        val merged = de.olidoh.akkuextend.sync.PlugSet.merge(de.olidoh.akkuextend.sync.PlugSet(_plugs.value, deletedPlugs), remote)
        val plugs = merged.plugs
        val old = _plugs.value
        if (plugs != old) writePlugs(plugs)
        setDeletedPlugs(merged.deleted)
        val ids = plugs.map { it.id }.toSet()
        // Doppelt eingerichtete Steckdose zusammengelegt: Zustand („von der App aus“, Handbetrieb) übernehmen
        with(de.olidoh.akkuextend.sync.PlugSet) {
            for (gone in old.filter { it.id !in ids }) {
                val keep = plugs.firstOrNull { it.sameDevice(gone) } ?: continue
                if (gone.id in _offPlugs.value) setPlugOff(keep.id, true)
                if (gone.id in _manualPlugs.value) setPlugManual(keep.id, true)
            }
        }
        _offPlugs.value.filter { it !in ids }.forEach { setPlugOff(it, false) }
        _manualPlugs.value.filter { it !in ids }.forEach { setPlugManual(it, false) }
        return merged
    }

    private fun writePlugs(list: List<PlugConfig>) {
        prefs.edit().putString(KEY_PLUGS, PlugConfig.listToJson(list)).apply()
        _plugs.value = list
    }

    private fun loadPlugs(): List<PlugConfig> {
        prefs.getString(KEY_PLUGS, null)?.let { return PlugConfig.listFromJson(it) }
        // Übernahme aus Version 0.1 mit nur einer Steckdose
        val type = SmartPlug.type(prefs.getString(KEY_PLUG_TYPE, null)) ?: return emptyList()
        val old = PlugConfig(
            name = "Zuhause",
            type = type,
            host = prefs.getString(KEY_PLUG_HOST, "").orEmpty(),
            user = prefs.getString(KEY_PLUG_USER, "").orEmpty(),
            password = prefs.getString(KEY_PLUG_PASSWORD, "").orEmpty(),
            device = prefs.getString(KEY_PLUG_DEVICE, "").orEmpty(),
            onUrl = prefs.getString(KEY_PLUG_ON_URL, "").orEmpty(),
            offUrl = prefs.getString(KEY_PLUG_OFF_URL, "").orEmpty(),
        )
        prefs.edit().putString(KEY_PLUGS, PlugConfig.listToJson(listOf(old))).apply()
        return listOf(old)
    }

    private val _pausedUntil = MutableStateFlow(prefs.getLong(KEY_PAUSED_UNTIL, 0L))
    /** Pause bis zu diesem Zeitpunkt (ms), 0 = keine Pause */
    val pausedUntil: StateFlow<Long> = _pausedUntil
    fun setPausedUntil(v: Long) { prefs.edit().putLong(KEY_PAUSED_UNTIL, v).apply(); _pausedUntil.value = v }
    val isPaused: Boolean get() = _pausedUntil.value > System.currentTimeMillis()

    private val _offReminder = MutableStateFlow(prefs.getBoolean(KEY_OFF_REMINDER, true))
    /** Hinweis beim Betreten eines WLANs, wenn AkkuExtend aus ist und der Akku niedrig */
    val offReminder: StateFlow<Boolean> = _offReminder
    fun setOffReminder(v: Boolean) { prefs.edit().putBoolean(KEY_OFF_REMINDER, v).apply(); _offReminder.value = v }

    private val _offReminderLevel = MutableStateFlow(prefs.getInt(KEY_OFF_REMINDER_LEVEL, 40))
    /** Unter diesem Akkustand kommt der Hinweis */
    val offReminderLevel: StateFlow<Int> = _offReminderLevel
    fun setOffReminderLevel(v: Int) {
        val l = v.coerceIn(10, 90)
        prefs.edit().putInt(KEY_OFF_REMINDER_LEVEL, l).apply(); _offReminderLevel.value = l
    }

    /** Netzwerk, für das zuletzt ein Hinweis kam (damit er pro WLAN-Betreten nur einmal kommt) */
    var lastReminderNetwork: Long
        get() = prefs.getLong(KEY_LAST_REMINDER_NET, 0L)
        set(v) = prefs.edit().putLong(KEY_LAST_REMINDER_NET, v).apply()

    private val _plugAlwaysOn = MutableStateFlow(prefs.getBoolean(KEY_PLUG_ALWAYS_ON, false))
    /** Unter dem Wiedereinschaltwert jede erreichbare Steckdose einschalten, auch wenn sie von Hand ausgeschaltet wurde */
    val plugAlwaysOn: StateFlow<Boolean> = _plugAlwaysOn
    fun setPlugAlwaysOn(v: Boolean) { prefs.edit().putBoolean(KEY_PLUG_ALWAYS_ON, v).apply(); _plugAlwaysOn.value = v }

    private val _offPlugs = MutableStateFlow(prefs.getStringSet(KEY_OFF_PLUGS, emptySet()).orEmpty())
    /** Steckdosen (IDs), die die App ausgeschaltet hat und beim Wiedereinschaltwert wieder einschaltet */
    val offPlugs: StateFlow<Set<String>> = _offPlugs
    fun setPlugOff(id: String, off: Boolean) {
        val v = if (off) _offPlugs.value + id else _offPlugs.value - id
        prefs.edit().putStringSet(KEY_OFF_PLUGS, v).apply()
        _offPlugs.value = v
    }

    private val _manualPlugs = MutableStateFlow(prefs.getStringSet(KEY_MANUAL_PLUGS, emptySet()).orEmpty())
    /** Steckdosen (IDs) im Handbetrieb, z. B. um andere Geräte zu laden: Die App schaltet sie dann nie selbst. */
    val manualPlugs: StateFlow<Set<String>> = _manualPlugs
    fun setPlugManual(id: String, manual: Boolean) {
        val v = if (manual) _manualPlugs.value + id else _manualPlugs.value - id
        prefs.edit().putStringSet(KEY_MANUAL_PLUGS, v).apply()
        _manualPlugs.value = v
        // Im Handbetrieb gehört die Steckdose dem Nutzer, die App merkt sie sich nicht mehr zum Wiedereinschalten
        if (manual) setPlugOff(id, false)
    }

    companion object {
        const val MIN_LIMIT = 50
        const val MIN_RESUME = 10
        private const val KEY_PAUSED_UNTIL = "paused_until"
        private const val KEY_OFF_REMINDER = "off_reminder"
        private const val KEY_OFF_REMINDER_LEVEL = "off_reminder_level"
        private const val KEY_LAST_REMINDER_NET = "last_reminder_network"
        private const val KEY_PLUGS = "plugs"
        private const val KEY_PLUG_ALWAYS_ON = "plug_always_on"
        private const val KEY_OFF_PLUGS = "off_plugs"
        private const val KEY_MANUAL_PLUGS = "manual_plugs"
        private const val KEY_DELETED_PLUGS = "deleted_plugs"
        private const val KEY_LAST_PLUG = "last_plug"
        private const val KEY_UNPLUG = "unplug_session"
        private const val KEY_LAST_RUN = "last_run"
        private const val KEY_PLUG_TYPE = "plug_type"
        private const val KEY_PLUG_HOST = "plug_host"
        private const val KEY_PLUG_USER = "plug_user"
        private const val KEY_PLUG_PASSWORD = "plug_password"
        private const val KEY_PLUG_DEVICE = "plug_device"
        private const val KEY_PLUG_ON_URL = "plug_on_url"
        private const val KEY_PLUG_OFF_URL = "plug_off_url"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_LIMIT = "limit"
        private const val KEY_RESUME = "resume"
        private const val KEY_ROOT = "root_granted"
        private const val KEY_NODE = "node"
        private const val KEY_FOUND = "found_nodes"
        private const val KEY_ALARM = "alarm"
        private const val KEY_ALARM_STYLE = "alarm_style"
        private const val KEY_PAUSED = "paused_by_app"
    }
}
