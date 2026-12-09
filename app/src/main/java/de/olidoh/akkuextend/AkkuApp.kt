package de.olidoh.akkuextend

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import de.olidoh.akkuextend.charge.BatteryState
import de.olidoh.akkuextend.charge.ChargeController
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow

class AkkuApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(STATUS_CHANNEL, "Status", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Dauerhafte Anzeige, solange das Ladelimit aktiv ist"
                setShowBadge(false)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(QUIET_CHANNEL, "Status ohne Steckdose", NotificationManager.IMPORTANCE_MIN).apply {
                description = "Ruhige Anzeige ohne Symbol in der Statusleiste, wenn im aktuellen WLAN keine Steckdose eingerichtet ist"
                setShowBadge(false)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(HINT_CHANNEL, "Hinweis: App ausgeschaltet", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Hinweis beim Betreten eines WLANs, wenn AkkuExtend aus ist und der Akku niedrig"
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CHOOSE_CHANNEL, "Steckdose wählen", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Beim Einstecken kurz fragen, an welcher Steckdose das Handy lädt (wenn mehrere im WLAN erreichbar sind)"
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            }
        )
        de.olidoh.akkuextend.remind.OffReminder.register(this)
        nm.createNotificationChannel(
            NotificationChannel(ALARM_CHANNEL, "Ladelimit erreicht", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Erinnerung zum Abstecken, wenn das Ladelimit erreicht ist (ohne Root)"
                enableVibration(true)
            }
        )
    }

    companion object {
        const val STATUS_CHANNEL = "status"
        const val ALARM_CHANNEL = "alarm"
        const val QUIET_CHANNEL = "quiet"
        const val HINT_CHANNEL = "hint"
        const val CHOOSE_CHANNEL = "choose"
    }
}

/** Einfache manuelle Abhängigkeitsverwaltung für die ganze App. */
class AppContainer(val context: Context) {
    val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO +
            CoroutineExceptionHandler { _, e -> android.util.Log.e("akkuextend", "Hintergrundfehler", e) }
    )
    val settings = Settings(context)
    /** Abgleich der Steckdosen zwischen den Geräten */
    val sync = de.olidoh.akkuextend.sync.PlugSync(context, settings, scope)
    val charge = ChargeController()
    /** Letzter bekannter Akkustand */
    val battery = MutableStateFlow<BatteryState?>(null)
}

val Context.container: AppContainer
    get() = (applicationContext as AkkuApp).container
