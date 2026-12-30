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
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import de.olidoh.akkuextend.AkkuApp
import de.olidoh.akkuextend.MainActivity
import de.olidoh.akkuextend.R
import de.olidoh.akkuextend.container
import de.olidoh.akkuextend.plug.PlugConfig
import de.olidoh.akkuextend.plug.SmartPlug
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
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
    private var pauseTimerFor = 0L
    /** Letzter Schaltversuch je Steckdose, damit nicht bei jeder Akku-Meldung neu probiert wird */
    private val plugAttempts = mutableMapOf<String, Long>()
    /** Steckdosen, an denen das Handy bei diesem Ladevorgang nachweislich nicht hängt */
    private val wrongPlugs = mutableSetOf<String>()
    /** Letzte Prüfung je Steckdose für „unter dem Wiedereinschaltwert immer einschalten“ */
    private val alwaysOnChecks = mutableMapOf<String, Long>()
    private var plugError: String? = null
    /** Beim Einstecken gewählte Steckdose (gilt bis zum Abstecken) */
    @Volatile private var chosenPlug: String? = null
    /** Lässt den Alarm nach [ALARM_RING_MS] verstummen */
    private var alarmStop: kotlinx.coroutines.Job? = null
    private var wasPlugged: Boolean? = null
    /** Letzter Ladezustand für die Laufzeit ohne Netzteil */
    private var runPlugged: Boolean? = null
    /** Steckdosen, die im aktuellen WLAN erreichbar sind (null = noch nicht geprüft) */
    private var herePlugs: Set<String>? = null
    private var herePlugsFor: List<PlugConfig>? = null
    private var herePlugsAt = 0L
    /** Keine Steckdose im aktuellen WLAN: Statusmeldung ganz unauffällig (ohne Symbol in der Statusleiste) */
    private var quietStatus = false
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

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
                combine(s.plugs, s.manualPlugs, s.otherCharger, s.offPlugs) { _, _, _, _ -> },
                s.plugAlwaysOn, s.pausedUntil,
            ) { _, _, _, _ -> }.collect { evaluate() }
        }
        // In ein anderes WLAN gewechselt: sofort prüfen, ob dort eine Steckdose wieder einzuschalten ist
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                scope.launch {
                    delay(3000)
                    plugAttempts.clear()
                    alwaysOnChecks.clear()
                    herePlugs = null
                    c.sync.syncIfDue(30 * 60_000L)
                    evaluate()
                }
            }
            override fun onLost(network: Network) {
                herePlugs = null
                evaluate()
            }
        }
        runCatching {
            getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(cb)
            networkCallback = cb
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!c.settings.enabled.value) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_CHOOSE) {
            val id = intent.getStringExtra(EXTRA_PLUG)
            if (id == NO_PLUG) c.settings.otherCharger.value = true else { chosenPlug = id; c.settings.otherCharger.value = false }
            getSystemService(NotificationManager::class.java).cancel(CHOOSE_ID)
            evaluate()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(receiver) }
        networkCallback?.let { cb -> runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(cb) } }
        scope.cancel()
        // Beim Beenden das Laden immer wieder freigeben
        val node = activeNode
        val app = container
        if (node != null) app.scope.launch {
            if (app.charge.restore(node)) app.settings.setPausedByApp(false)
        }
        app.scope.launch { turnPlugsBackOn(app.settings) }
        getSystemService(NotificationManager::class.java).cancel(ALARM_ID)
        super.onDestroy()
    }

    private fun evaluate() {
        scope.launch { mutex.withLock { evaluateLocked() } }
    }

    private suspend fun evaluateLocked() {
        val s = c.settings
        val state = c.battery.value ?: return

        // Laufzeit ohne Netzteil mitschreiben (auch während einer Pause)
        if (state.isPlugged && s.unplugged.value != null) s.endUnplugged(state.level)
        if (!state.isPlugged && s.unplugged.value == null && runPlugged == true) s.startUnplugged(state.level)
        runPlugged = state.isPlugged

        // Pause: alles freigeben, nichts schalten, zum Ende der Pause automatisch weiter
        val until = s.pausedUntil.value
        if (until > System.currentTimeMillis()) {
            activeNode?.let { if (c.charge.restore(it)) s.setPausedByApp(false) }
            activeNode = null
            switchSynced = false
            if (s.offPlugs.value.isNotEmpty()) turnPlugsBackOn(s, throttled = true)
            getSystemService(NotificationManager::class.java).cancel(ALARM_ID)
            alarmShown = false
            if (pauseTimerFor != until) {
                pauseTimerFor = until
                scope.launch {
                    delay((until - System.currentTimeMillis()).coerceAtLeast(0) + 1000)
                    if (s.pausedUntil.value == until) s.setPausedUntil(0)
                }
            }
            val time = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(until))
            val text = "Pausiert bis $time · jetzt ${state.level} %"
            val detail = runtimeDetail(state)
            if ("$text|$detail" != lastText) {
                lastText = "$text|$detail"
                getSystemService(NotificationManager::class.java).notify(STATUS_ID, buildStatus(text, detail = detail))
            }
            return
        }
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

        // Steckdosen nur ohne Root-Schalter
        val plugs = if (wanted == null) s.plugs.value.filter { it.isComplete && it.id !in s.manualPlugs.value } else emptyList()
        if (plugs.isEmpty() && s.offPlugs.value.isNotEmpty()) turnPlugsBackOn(s, throttled = true)
        if (!state.isPlugged) wrongPlugs.clear()
        // Eingesteckt: bei mehreren Steckdosen im WLAN kurz fragen, welche es ist; abgesteckt: Wahl vergessen
        val plugged = state.isPlugged
        if (wasPlugged != plugged) {
            if (!plugged) {
                chosenPlug = null
                // Nur nach echtem Abstecken zurücksetzen; vor dem Einstecken gesetzt, gilt es für den nächsten Ladevorgang
                if (wasPlugged == true) c.settings.otherCharger.value = false
                getSystemService(NotificationManager::class.java).cancel(CHOOSE_ID)
            } else if (wasPlugged == false && plugs.isNotEmpty() && state.level < limit && !s.otherCharger.value) {
                askForPlug(plugs)
            }
            wasPlugged = plugged
        }

        quietStatus = false
        val text = when {
            plugs.isNotEmpty() -> plugStep(plugs, state, limit, resume)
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
        val detail = runtimeDetail(state)
        val full = "$quietStatus|$text|$detail"
        if (full != lastText) {
            lastText = full
            getSystemService(NotificationManager::class.java).notify(STATUS_ID, buildStatus(text, quietStatus, detail))
        }
    }

    /**
     * Meldung „An welcher Steckdose lädt das Handy?“ mit einem Knopf je erreichbarer Steckdose (höchstens drei),
     * 60 Sekunden lang. Wird nichts gewählt, gilt die normale Erkennung beim Limit.
     */
    private suspend fun askForPlug(plugs: List<PlugConfig>) {
        val reachable = reachablePlugs(plugs)
        val here = plugs.filter { it.id in reachable }
        if (here.isEmpty()) return
        val b = NotificationCompat.Builder(this, AkkuApp.CHOOSE_CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_battery)
            .setContentTitle("An welcher Steckdose lädt das Handy?")
            .setContentText("Ohne Auswahl findet AkkuExtend sie beim Limit selbst heraus. Bei einem anderen Ladegerät wird nur erinnert.")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
            .setTimeoutAfter(CHOOSE_TIMEOUT_MS)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
        // Zuletzt benutzte zuerst
        val last = c.settings.lastPlug
        // Höchstens drei Knöpfe: zwei Steckdosen (bei einer nur diese) und „Anderes Ladegerät“
        val choices = here.sortedBy { if (it.id == last) 0 else 1 }.take(2).map { it.id to it.title } + (NO_PLUG to "Anderes Ladegerät")
        choices.forEachIndexed { i, (id, title) ->
            val intent = Intent(this, ChargeService::class.java).setAction(ACTION_CHOOSE).putExtra(EXTRA_PLUG, id)
            val pi = PendingIntent.getService(this, 100 + i, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            b.addAction(0, title, pi)
        }
        getSystemService(NotificationManager::class.java).notify(CHOOSE_ID, b.build())
    }

    /**
     * Welche Steckdosen sind im aktuellen WLAN erreichbar? Wird nach jedem Netzwechsel einmal neu geprüft
     * (alle gleichzeitig), damit die Statusmeldung die Steckdose vor Ort nennt und nicht eine von woanders.
     */
    private suspend fun reachablePlugs(plugs: List<PlugConfig>): Set<String> {
        val now = System.currentTimeMillis()
        val cached = herePlugs
        val fresh = herePlugsFor?.map { it.id } == plugs.map { it.id } &&
            (cached?.isNotEmpty() == true || now - herePlugsAt < ALWAYS_ON_INTERVAL_MS)
        if (cached != null && fresh) return cached
        // Alle gleichzeitig fragen, die gelernten Geräte-IDs danach nacheinander speichern
        val ids = kotlinx.coroutines.coroutineScope {
            plugs.map { p -> async { p to SmartPlug.identify(p) } }.awaitAll()
        }
        val found = ids.filter { (p, id) ->
            when (id) {
                SmartPlug.Identity.Unreachable -> false
                SmartPlug.Identity.NotSupported -> true
                is SmartPlug.Identity.Mac -> when {
                    p.mac.isBlank() -> { c.settings.savePlug(p.copy(mac = id.mac)); true }
                    else -> p.mac.equals(id.mac, ignoreCase = true)
                }
            }
        }.map { it.first.id }.toSet()
        herePlugs = found
        herePlugsFor = plugs
        herePlugsAt = now
        return found
    }

    /**
     * WLAN-Steckdosen: Beim Limit die Steckdose ausschalten, an der das Handy gerade hängt, und beim
     * Wiedereinschaltwert alle wieder einschalten, die die App ausgeschaltet hat (sobald sie erreichbar sind).
     */
    private suspend fun plugStep(plugs: List<PlugConfig>, state: BatteryState, limit: Int, resume: Int): String {
        val s = c.settings
        val known = plugs.map { it.id }.toSet()
        s.offPlugs.value.filter { it !in known && s.plugs.value.none { p -> p.id == it } }.forEach { s.setPlugOff(it, false) }

        // 1) Wieder einschalten
        if (state.level <= resume) {
            turnPlugsBackOn(s, throttled = true)
            if (s.plugAlwaysOn.value) ensurePlugsOn(plugs)
        }

        // 2) Ausschalten: nur wenn das Handy lädt und noch keine Steckdose an diesem Ort aus ist
        var switchedNow: PlugConfig? = null
        // „Anderes Ladegerät“ gewählt: keine Steckdose schalten, nur erinnern
        if (state.level >= limit && state.isPlugged && !s.otherCharger.value) {
            plugError = null
            // Erst die gewählte, dann die zuletzt benutzte Steckdose, dann die übrigen
            val order = plugs.sortedBy { when (it.id) { chosenPlug -> 0; s.lastPlug -> 1; else -> 2 } }
            for (p in order) {
                if (p.id in s.offPlugs.value || p.id in wrongPlugs || !mayTry(p.id)) continue
                if (!verify(p)) continue
                when (val r = SmartPlug.set(p, on = false)) {
                    is SmartPlug.Result.Error -> { plugError = "${p.title}: ${r.message}"; continue }
                    SmartPlug.Result.Ok -> {}
                }
                // Sofort vormerken: Wird die App während der Prüfung beendet, schaltet sie die Steckdose später sicher wieder ein
                s.setPlugOff(p.id, true)
                // Prüfen, ob das Handy wirklich an dieser Steckdose hing
                delay(CHECK_DELAY_MS)
                val after = BatteryState.current(this)
                if (after != null && after.isPlugged) {
                    if (SmartPlug.set(p, on = true) == SmartPlug.Result.Ok) s.setPlugOff(p.id, false)
                    wrongPlugs += p.id
                    continue
                }
                switchedNow = p
                s.lastPlug = p.id
                break
            }
        }

        // Klappt das Ausschalten nicht, wenigstens erinnern
        if (switchedNow == null) checkAlarm(c.battery.value ?: state, limit)

        // Statusmeldung: nur die Steckdose(n) im aktuellen WLAN; in fremden Netzen ganz unauffällig
        val here = reachablePlugs(plugs) + listOfNotNull(switchedNow?.id)
        val offIds = s.offPlugs.value
        val hereOff = plugs.filter { it.id in here && it.id in offIds }
        val chosenName = plugs.firstOrNull { it.id == chosenPlug && it.id in here }?.title
        val hereNames = chosenName ?: plugs.filter { it.id in here }.joinToString { it.title }
        quietStatus = here.isEmpty() && !(state.isPlugged && state.level >= limit)
        return when {
            switchedNow != null -> "${switchedNow.title} aus bei $limit % · wieder an ab $resume % (jetzt ${state.level} %)"
            s.otherCharger.value && state.isPlugged && state.level >= limit -> "Limit erreicht: bitte abstecken (${state.level} %)"
            s.otherCharger.value && state.isPlugged -> "Anderes Ladegerät: Erinnerung bei $limit % · jetzt ${state.level} %"
            state.isPlugged && state.level >= limit && plugError != null -> plugError!!
            state.isPlugged && state.level >= limit -> "Limit erreicht, keine passende Steckdose erreichbar: bitte abstecken"
            // Lädt das Handy gerade, ist das wichtiger als eine andere, ausgeschaltete Steckdose im selben WLAN
            state.isCharging -> listOfNotNull(
                (chosenName?.let { "$it: lädt" } ?: "Lädt") + " bis $limit % · jetzt ${state.level} %",
                hereOff.takeIf { it.isNotEmpty() }?.let { off -> "${off.joinToString { it.title }} aus bis $resume %" },
            ).joinToString(" · ")
            hereOff.isNotEmpty() -> "${hereOff.joinToString { it.title }} aus · wieder an ab $resume % (jetzt ${state.level} %)"
            here.isEmpty() -> "Keine Steckdose in diesem WLAN · jetzt ${state.level} %"
            else -> "$hereNames schaltet bei $limit % ab · jetzt ${state.level} %"
        }
    }

    /**
     * Option „unter dem Wiedereinschaltwert immer einschalten“: jede erreichbare Steckdose prüfen und einschalten,
     * auch wenn sie von Hand ausgeschaltet wurde. Höchstens alle 5 Minuten je Steckdose, sofort nach einem WLAN-Wechsel.
     */
    private suspend fun ensurePlugsOn(plugs: List<PlugConfig>) {
        val now = System.currentTimeMillis()
        for (p in plugs) {
            if (p.id in c.settings.offPlugs.value) continue
            if (now - (alwaysOnChecks[p.id] ?: 0L) < ALWAYS_ON_INTERVAL_MS) continue
            alwaysOnChecks[p.id] = now
            if (!verify(p)) continue
            if (SmartPlug.state(p) == false) SmartPlug.set(p, on = true)
        }
    }

    /** Ist das wirklich unsere Steckdose? Lernt die Geräte-ID beim ersten Kontakt. */
    private suspend fun verify(p: PlugConfig): Boolean = when (val id = SmartPlug.identify(p)) {
        SmartPlug.Identity.Unreachable -> false
        SmartPlug.Identity.NotSupported -> true
        is SmartPlug.Identity.Mac -> when {
            p.mac.isBlank() -> { c.settings.savePlug(p.copy(mac = id.mac)); true }
            else -> p.mac.equals(id.mac, ignoreCase = true)
        }
    }

    private fun mayTry(id: String): Boolean {
        val now = System.currentTimeMillis()
        val last = plugAttempts[id] ?: 0L
        if (now - last < RETRY_MS) return false
        plugAttempts[id] = now
        return true
    }

    /** Alle Steckdosen wieder einschalten, die die App ausgeschaltet hat (soweit erreichbar). */
    private suspend fun turnPlugsBackOn(s: de.olidoh.akkuextend.Settings, throttled: Boolean = false) {
        for (id in s.offPlugs.value) {
            val p = s.plugs.value.firstOrNull { it.id == id }
            if (p == null) { s.setPlugOff(id, false); continue }
            if (throttled && !mayTry(id)) continue
            if (!verify(p)) continue
            if (SmartPlug.set(p, on = true) == SmartPlug.Result.Ok) s.setPlugOff(id, false)
        }
    }

    /** Ohne Root: einmal pro Ladevorgang erinnern, sobald das Limit erreicht ist. */
    private fun checkAlarm(state: BatteryState, limit: Int) {
        val nm = getSystemService(NotificationManager::class.java)
        if (!state.isPlugged) {
            alarmStop?.cancel()
            alarmStop = null
            if (alarmShown) nm.cancel(ALARM_ID)
            alarmShown = false
            return
        }
        if (state.level >= limit && !alarmShown && c.settings.alarm.value) {
            alarmShown = true
            val style = c.settings.alarmStyle.value
            val channel = when (style) {
                de.olidoh.akkuextend.Settings.AlarmStyle.ALARM -> AkkuApp.REMIND_ALARM
                de.olidoh.akkuextend.Settings.AlarmStyle.SOUND -> AkkuApp.REMIND_SOUND
                de.olidoh.akkuextend.Settings.AlarmStyle.VIBRATE -> AkkuApp.REMIND_VIBRATE
                de.olidoh.akkuextend.Settings.AlarmStyle.SILENT -> AkkuApp.REMIND_SILENT
            }
            val alarm = style == de.olidoh.akkuextend.Settings.AlarmStyle.ALARM
            fun base(ch: String) = NotificationCompat.Builder(this, ch)
                .setSmallIcon(R.drawable.ic_stat_battery)
                .setContentTitle("Akku bei ${state.level} %")
                .setContentText("Ladelimit erreicht. Bitte jetzt das Ladegerät abstecken.")
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(openApp())
                .setAutoCancel(true)
            val n = base(channel)
                .apply {
                    // Alarm: Display einschalten und Vollbild zeigen, wie ein Wecker
                    if (alarm) {
                        val full = PendingIntent.getActivity(
                            this@ChargeService, 2,
                            Intent(this@ChargeService, AlarmActivity::class.java)
                                .putExtra(AlarmActivity.EXTRA_LEVEL, state.level)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION),
                            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                        )
                        setFullScreenIntent(full, true)
                    }
                }
                .setCategory(if (style == de.olidoh.akkuextend.Settings.AlarmStyle.ALARM) NotificationCompat.CATEGORY_ALARM else NotificationCompat.CATEGORY_REMINDER)
                .build()
            // Alarm: Ton wiederholen, bis die Meldung angetippt oder weggewischt, das Handy abgesteckt wird oder 30 s um sind
            if (style == de.olidoh.akkuextend.Settings.AlarmStyle.ALARM) n.flags = n.flags or Notification.FLAG_INSISTENT
            nm.notify(ALARM_ID, n)
            // Alarm nach 30 Sekunden verstummen lassen: Meldung leise stehen lassen, kein Klingeln mehr
            if (alarm) {
                alarmStop?.cancel()
                alarmStop = scope.launch {
                    delay(ALARM_RING_MS)
                    if (nm.activeNotifications.none { it.id == ALARM_ID }) return@launch
                    nm.cancel(ALARM_ID)
                    nm.notify(ALARM_ID, base(AkkuApp.REMIND_SILENT).setOnlyAlertOnce(true).build())
                }
            }
        }
    }

    /** Zweite Zeile der Statusmeldung: Laufzeit ohne Netzteil und grobe Restlaufzeit */
    private fun runtimeDetail(state: BatteryState): String? {
        val u = c.settings.unplugged.value
        val since = Runtime.since(u, state) ?: return null
        return listOfNotNull(since, Runtime.remaining(u, state)).joinToString(" · ")
    }

    private fun buildStatus(text: String, quiet: Boolean = false, detail: String? = null): Notification =
        NotificationCompat.Builder(this, if (quiet) AkkuApp.QUIET_CHANNEL else AkkuApp.STATUS_CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_battery)
            .setContentTitle(text)
            .apply { if (detail != null) setContentText(detail).setStyle(NotificationCompat.BigTextStyle().bigText(detail)) }
            .setPriority(if (quiet) NotificationCompat.PRIORITY_MIN else NotificationCompat.PRIORITY_LOW)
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
        const val ALARM_ID = 2
        /** So lange klingelt der Alarm höchstens */
        const val ALARM_RING_MS = 30_000L
        private const val CHOOSE_ID = 3
        private const val CHOOSE_TIMEOUT_MS = 60_000L
        private const val ACTION_CHOOSE = "de.olidoh.akkuextend.CHOOSE_PLUG"
        private const val EXTRA_PLUG = "plug"
        /** Auswahl „Anderes Ladegerät“: Das Handy hängt an keiner der Steckdosen */
        private const val NO_PLUG = "-"
        private const val RETRY_MS = 60_000L
        private const val CHECK_DELAY_MS = 8_000L
        private const val ALWAYS_ON_INTERVAL_MS = 5 * 60_000L

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, ChargeService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, ChargeService::class.java))
        }
    }
}
