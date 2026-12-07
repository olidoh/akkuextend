package de.olidoh.akkuextend.remind

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import de.olidoh.akkuextend.AkkuApp
import de.olidoh.akkuextend.MainActivity
import de.olidoh.akkuextend.R
import de.olidoh.akkuextend.charge.BatteryState
import de.olidoh.akkuextend.container

/**
 * Hinweis „AkkuExtend ist ausgeschaltet“, wenn das Gerät ein WLAN betritt und der Akku niedrig ist.
 * Android weckt dafür nur kurz diesen Empfänger, es läuft nichts dauerhaft im Hintergrund.
 */
object OffReminder {
    private const val NOTIFICATION_ID = 3

    /** Beim WLAN-Betreten benachrichtigt werden. Mehrfaches Aufrufen ersetzt die vorherige Anmeldung. */
    fun register(context: Context) {
        runCatching {
            val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
            context.getSystemService(ConnectivityManager::class.java).registerNetworkCallback(request, pendingIntent(context))
        }
    }

    private fun pendingIntent(context: Context): PendingIntent {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
        return PendingIntent.getBroadcast(context, 10, Intent(context, WifiReceiver::class.java), flags)
    }

    fun cancel(context: Context) {
        NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
    }

    internal fun onWifi(context: Context, network: Network?) {
        val s = context.container.settings
        if (s.enabled.value || !s.offReminder.value) return
        val handle = network?.networkHandle ?: 0L
        if (handle != 0L && handle == s.lastReminderNetwork) return
        val state = BatteryState.current(context) ?: return
        if (state.level >= s.offReminderLevel.value) return
        s.lastReminderNetwork = handle

        val open = PendingIntent.getActivity(
            context, 11, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val enable = PendingIntent.getActivity(
            context, 12,
            Intent(context, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_ENABLE, true)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(context, AkkuApp.HINT_CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_battery)
            .setContentTitle("AkkuExtend ist ausgeschaltet")
            .setContentText("Akku bei ${state.level} %. Das Ladelimit ist gerade nicht aktiv.")
            .setContentIntent(open)
            .addAction(0, "Einschalten", enable)
            .setAutoCancel(true)
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, n) }
    }
}

class WifiReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        @Suppress("DEPRECATION")
        val network: Network? = if (Build.VERSION.SDK_INT >= 33)
            intent.getParcelableExtra(ConnectivityManager.EXTRA_NETWORK, Network::class.java)
        else intent.getParcelableExtra(ConnectivityManager.EXTRA_NETWORK)
        OffReminder.onWifi(context, network)
    }
}
