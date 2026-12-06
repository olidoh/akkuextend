package de.olidoh.akkuextend.charge

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import de.olidoh.akkuextend.AkkuApp
import de.olidoh.akkuextend.MainActivity
import de.olidoh.akkuextend.R
import de.olidoh.akkuextend.container
import de.olidoh.akkuextend.plug.SmartPlug
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Überwacht den Akkustand und sorgt dafür, dass nur bis zum Limit geladen wird.
 * Mit Root wird das Laden abgeschaltet, ohne Root gibt es eine Erinnerung zum Abstecken.
 */
class ChargeService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mutex = Mutex()
    private val c get() = container

    /** Schalter, den die App gerade benutzt (null = keiner, also Alarm-Modus) */
    private var activeNode: ChargeNode? = null
    private var appliedLimit: Pair<Int, Int>? = null
    private var switchSynced = false
    private var alarmShown = false
    private var lastText: String? = null
    /** Steckdose, die die App gerade benutzt */
    private var activePlug: Pair<SmartPlug.Type, String>? = null
    private var plugAttemptAt = 0L
    private var plugAttemptWanted: Boolean? = null
    private var plugError: String? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val state = BatteryState.from(intent) ?: return
            c.battery.value = state
            evaluate()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ServiceCompat.startForeground(
            this, STATUS_ID, buildStatus("Ladelimit aktiv"),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0,
        )
        val sticky = ContextCompat.registerReceiver(
            this, receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        BatteryState.from(sticky)?.let { c.battery.value = it }
        // Auf geänderte Einstellungen sofort reagieren
        scope.launch {
            val s = c.settings
            combine(
                combine(s.limit, s.resume, s.nodeId, s.rootGranted, s.alarm) { _, _, _, _, _ -> },
                s.plugType, s.plugHost,
            ) { _, _, _ -> }.collect { evaluate() }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!c.settings.enabled.value) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(receiver) }
        scope.cancel()
        // Beim Beenden das Laden immer wieder freigeben
        val node = activeNode
        val app = container
        if (node != null) app.scope.launch {
            if (app.charge.restore(node)) app.settings.setPausedByApp(false)
        }
        val plug = activePlug
        if (plug != null && app.settings.plugOffByApp.value) app.scope.launch {
            if (SmartPlug.set(plug.first, plug.second, on = true) == SmartPlug.Result.Ok) app.settings.setPlugOffByApp(false)
        }
        getSystemService(NotificationManager::class.java).cancel(ALARM_ID)
        super.onDestroy()
    }

    private fun evaluate() {
        scope.launch { mutex.withLock { evaluateLocked() } }
    }

    private suspend fun evaluateLocked() {
        val s = c.settings
        val state = c.battery.value ?: return
        val limit = s.limit.value
        val resume = s.resume.value
        val wanted = if (s.rootGranted.value) ChargeNodes.byId(s.nodeId.value) else null

        // Schalter gewechselt oder Root weg: den alten wieder freigeben
        val old = activeNode
        if (old != null && old != wanted) {
            c.charge.restore(old)
            s.setPausedByApp(false)
            appliedLimit = null
        }
        if (old != wanted) switchSynced = false
        activeNode = wanted

        // Steckdose nur ohne Root-Schalter
        val plugType = SmartPlug.type(s.plugType.value)
        val wantedPlug = if (wanted == null && plugType != null && s.plugHost.value.isNotBlank()) plugType to s.plugHost.value else null
        val oldPlug = activePlug
        if (oldPlug != null && oldPlug != wantedPlug && s.plugOffByApp.value) {
            if (SmartPlug.set(oldPlug.first, oldPlug.second, on = true) == SmartPlug.Result.Ok) s.setPlugOffByApp(false)
        }
        if (oldPlug != wantedPlug) { plugAttemptWanted = null; plugError = null }
        activePlug = wantedPlug

        val text = when {
            wantedPlug != null -> plugStep(wantedPlug, state, limit, resume)
            wanted == null -> {
                checkAlarm(state, limit)
                when {
                    state.isPlugged && state.level >= limit -> "Limit erreicht: bitte abstecken (${state.level} %)"
                    state.isPlugged -> "Erinnerung bei $limit % · jetzt ${state.level} %"
                    else -> "Erinnerung bei $limit % aktiv · jetzt ${state.level} %"
                }
            }
            wanted.kind == ChargeNode.Kind.LIMIT -> {
                if (appliedLimit != limit to resume && c.charge.applyLimit(wanted, limit, resume)) appliedLimit = limit to resume
                when {
                    state.isCharging -> "Lädt bis $limit % · jetzt ${state.level} %"
                    state.isPlugged && state.level >= resume -> "Laden pausiert bei ${state.level} % (Limit $limit %)"
                    else -> "Limit $limit % aktiv · jetzt ${state.level} %"
                }
            }
            else -> {
                val paused = s.pausedByApp.value
                val pause = when {
                    state.level >= limit -> true
                    state.level <= resume -> false
                    else -> paused
                }
                if (pause != paused || !switchSynced) {
                    if (c.charge.setCharging(wanted, allowed = !pause)) {
                        s.setPausedByApp(pause)
                        switchSynced = true
                    }
                }
                if (s.pausedByApp.value) "Laden pausiert bei ${state.level} % · weiter ab $resume %"
                else if (state.isCharging) "Lädt bis $limit % · jetzt ${state.level} %"
                else "Limit $limit % aktiv · jetzt ${state.level} %"
            }
        }
        if (text != lastText) {
            lastText = text
            getSystemService(NotificationManager::class.java).notify(STATUS_ID, buildStatus(text))
        }
    }

    /** WLAN-Steckdose beim Limit aus- und beim Wiedereinschaltwert wieder einschalten. */
    private suspend fun plugStep(plug: Pair<SmartPlug.Type, String>, state: BatteryState, limit: Int, resume: Int): String {
        val s = c.settings
        val off = s.plugOffByApp.value
        val wantOff = when {
            state.level >= limit && state.isPlugged -> true
            state.level <= resume -> false
            else -> off
        }
        if (wantOff != off) {
            val now = System.currentTimeMillis()
            // Nicht bei jeder Akku-Meldung erneut versuchen, wenn die Steckdose gerade nicht erreichbar ist
            if (plugAttemptWanted != wantOff || now - plugAttemptAt > RETRY_MS) {
                plugAttemptWanted = wantOff
                plugAttemptAt = now
                when (val r = SmartPlug.set(plug.first, plug.second, on = !wantOff)) {
                    SmartPlug.Result.Ok -> { s.setPlugOffByApp(wantOff); plugError = null }
                    is SmartPlug.Result.Error -> plugError = r.message
                }
            }
        } else {
            plugError = null
        }
        // Klappt das Ausschalten nicht, wenigstens erinnern
        if (!s.plugOffByApp.value) checkAlarm(state, limit)
        return when {
            s.plugOffByApp.value -> "Steckdose aus bei $limit % · wieder an ab $resume % (jetzt ${state.level} %)"
            plugError != null -> "Steckdose: ${plugError}"
            state.isCharging -> "Lädt bis $limit % · jetzt ${state.level} %"
            else -> "Steckdose schaltet bei $limit % ab · jetzt ${state.level} %"
        }
    }

    /** Ohne Root: einmal pro Ladevorgang erinnern, sobald das Limit erreicht ist. */
    private fun checkAlarm(state: BatteryState, limit: Int) {
        val nm = getSystemService(NotificationManager::class.java)
        if (!state.isPlugged) {
            if (alarmShown) nm.cancel(ALARM_ID)
            alarmShown = false
            return
        }
        if (state.level >= limit && !alarmShown && c.settings.alarm.value) {
            alarmShown = true
            val n = NotificationCompat.Builder(this, AkkuApp.ALARM_CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_battery)
                .setContentTitle("Akku bei ${state.level} %")
                .setContentText("Ladelimit erreicht. Bitte jetzt das Ladegerät abstecken.")
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(openApp())
                .setAutoCancel(true)
                .build()
            nm.notify(ALARM_ID, n)
        }
    }

    private fun buildStatus(text: String): Notification =
        NotificationCompat.Builder(this, AkkuApp.STATUS_CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_battery)
            .setContentTitle(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setContentIntent(openApp())
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    companion object {
        private const val STATUS_ID = 1
        private const val ALARM_ID = 2
        private const val RETRY_MS = 60_000L

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, ChargeService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, ChargeService::class.java))
        }
    }
}
