package de.olidoh.akkuextend.ui

import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings

/** Wo der eingebaute Akkuschutz des Herstellers zu finden ist (je nach Version leicht anders). */
fun systemChargeTip(): String {
    val m = Build.MANUFACTURER.lowercase()
    return when {
        "samsung" in m -> "Samsung: Einstellungen › Akku › Akkuschutz › „Maximal“ (lädt bis 80 %)."
        "google" in m -> "Pixel: Einstellungen › Akku › Ladeoptimierung › „Auf 80 % begrenzen“ (ab Android 15)."
        "xiaomi" in m || "redmi" in m || "poco" in m -> "Xiaomi: Einstellungen › Akku › Akkuschutz bzw. „Intelligentes Laden“."
        "oneplus" in m || "oppo" in m || "realme" in m -> "OnePlus/Oppo: Einstellungen › Akku › Ladeoptionen › „Laden auf 80 % begrenzen“ bzw. optimiertes Laden."
        "motorola" in m -> "Motorola: Einstellungen › Akku › Akkuschutz / Ladeschutz."
        "huawei" in m || "honor" in m -> "Huawei/Honor: Einstellungen › Akku › Weitere Akku-Einstellungen › Smart-Akkuschutz."
        "sony" in m -> "Sony: Einstellungen › Akku › Akkupflege."
        "fairphone" in m -> "Fairphone: Einstellungen › Akku › Ladeoptimierung (sofern vorhanden)."
        else -> "Viele Hersteller bieten unter Einstellungen › Akku einen Akkuschutz, der bei 80 % stoppt."
    }
}

/** Öffnet die Akku-Einstellungen des Systems. */
fun openBatterySettings(context: Context) {
    val intents = listOf(
        Intent(Intent.ACTION_POWER_USAGE_SUMMARY),
        Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS),
        Intent(Settings.ACTION_SETTINGS),
    )
    for (i in intents) {
        try {
            context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        } catch (_: Exception) {
        }
    }
}

/** Öffnet die Liste der Apps, die von der Akku-Optimierung ausgenommen sind. */
fun openBatteryOptimization(context: Context) {
    try {
        context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: Exception) {
        openBatterySettings(context)
    }
}
