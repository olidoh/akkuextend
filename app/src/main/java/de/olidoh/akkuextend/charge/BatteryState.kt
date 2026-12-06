package de.olidoh.akkuextend.charge

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager

data class BatteryState(
    /** Akkustand in Prozent */
    val level: Int,
    /** 0 = kein Ladegerät, sonst BatteryManager.BATTERY_PLUGGED_* */
    val plugged: Int,
    /** BatteryManager.BATTERY_STATUS_* */
    val status: Int,
    /** Temperatur in °C, null wenn unbekannt */
    val temperature: Float?,
) {
    val isPlugged get() = plugged != 0
    val isCharging get() = status == BatteryManager.BATTERY_STATUS_CHARGING

    companion object {
        fun from(intent: Intent?): BatteryState? {
            if (intent == null) return null
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            if (level < 0 || scale <= 0) return null
            val temp = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            return BatteryState(
                level = level * 100 / scale,
                plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0),
                status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN),
                temperature = if (temp == Int.MIN_VALUE) null else temp / 10f,
            )
        }

        /** Aktueller Stand aus der „klebrigen“ System-Nachricht, ohne Empfänger anzumelden. */
        fun current(context: Context): BatteryState? =
            from(context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)))
    }
}
