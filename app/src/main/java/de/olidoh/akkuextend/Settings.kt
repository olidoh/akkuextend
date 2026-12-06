package de.olidoh.akkuextend

import android.content.Context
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
    /** Mit Root: unter diesem Akkustand wird wieder geladen */
    val resume: StateFlow<Int> = _resume
    fun setResume(v: Int) {
        val r = v.coerceIn(MIN_LIMIT - 10, _limit.value - 1)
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

    private val _pausedByApp = MutableStateFlow(prefs.getBoolean(KEY_PAUSED, false))
    /** Mit Root: die App hat das Laden gerade abgeschaltet */
    val pausedByApp: StateFlow<Boolean> = _pausedByApp
    fun setPausedByApp(v: Boolean) { prefs.edit().putBoolean(KEY_PAUSED, v).apply(); _pausedByApp.value = v }

    companion object {
        const val MIN_LIMIT = 50
        private const val KEY_ENABLED = "enabled"
        private const val KEY_LIMIT = "limit"
        private const val KEY_RESUME = "resume"
        private const val KEY_ROOT = "root_granted"
        private const val KEY_NODE = "node"
        private const val KEY_FOUND = "found_nodes"
        private const val KEY_ALARM = "alarm"
        private const val KEY_PAUSED = "paused_by_app"
    }
}
