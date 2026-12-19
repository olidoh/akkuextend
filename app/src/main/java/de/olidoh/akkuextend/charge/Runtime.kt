package de.olidoh.akkuextend.charge

import de.olidoh.akkuextend.Settings

/** Texte zur Laufzeit ohne Netzteil, für App und Statusmeldung. */
object Runtime {
    fun duration(ms: Long): String {
        val min = ms / 60_000
        val h = min / 60
        val m = min % 60
        return when {
            h >= 24 -> "${h / 24} T. ${h % 24} Std."
            h > 0 -> "$h Std. $m Min."
            else -> "$m Min."
        }
    }

    /** „Ohne Netzteil seit …“ oder null, wenn geladen wird bzw. noch nichts gezählt ist */
    fun since(u: Settings.Unplugged?, state: BatteryState, now: Long = System.currentTimeMillis()): String? {
        if (u == null || state.isPlugged) return null
        return "Ohne Netzteil seit ${duration((now - u.since).coerceAtLeast(0))} (−${(u.level - state.level).coerceAtLeast(0)} %)"
    }

    /** Grobe Restlaufzeit, erst nach 30 Minuten und mindestens 3 % Verbrauch */
    fun remaining(u: Settings.Unplugged?, state: BatteryState, now: Long = System.currentTimeMillis()): String? {
        if (u == null || state.isPlugged) return null
        val elapsed = (now - u.since).coerceAtLeast(0)
        val drop = u.level - state.level
        if (drop < 3 || elapsed < 30 * 60_000L) return null
        return "noch ca. ${duration(state.level * elapsed / drop)}"
    }
}
