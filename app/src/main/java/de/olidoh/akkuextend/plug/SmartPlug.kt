package de.olidoh.akkuextend.plug

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/**
 * Schaltet eine WLAN-Steckdose direkt im Heimnetz über ihre lokale HTTP-Schnittstelle (ohne Cloud).
 * Das Ladegerät steckt in der Steckdose; aus = Laden gestoppt.
 */
object SmartPlug {

    enum class Type(val label: String) {
        SHELLY_GEN1("Shelly (1. Generation, z. B. Plug S)"),
        SHELLY_GEN2("Shelly Plus / Pro / Gen3 / Gen4"),
        TASMOTA("Tasmota"),
    }

    fun type(id: String?): Type? = Type.entries.firstOrNull { it.name == id }

    sealed interface Result {
        data object Ok : Result
        data class Error(val message: String) : Result
    }

    /** Steckdose ein- (true) oder ausschalten (false). */
    suspend fun set(type: Type, host: String, on: Boolean): Result = withContext(Dispatchers.IO) {
        val base = baseUrl(host) ?: return@withContext Result.Error("Bitte die IP-Adresse der Steckdose eintragen.")
        val path = when (type) {
            Type.SHELLY_GEN1 -> "/relay/0?turn=" + if (on) "on" else "off"
            Type.SHELLY_GEN2 -> "/rpc/Switch.Set?id=0&on=" + if (on) "true" else "false"
            Type.TASMOTA -> "/cm?cmnd=Power%20" + if (on) "On" else "Off"
        }
        try {
            val conn = URL(base + path).openConnection() as HttpURLConnection
            conn.connectTimeout = 4000
            conn.readTimeout = 4000
            conn.useCaches = false
            try {
                val code = conn.responseCode
                val body = runCatching { conn.inputStream.bufferedReader().use { it.readText() } }.getOrDefault("")
                when {
                    code == 401 -> Result.Error("Die Steckdose verlangt ein Passwort. Bitte den Passwortschutz in ihrer Weboberfläche ausschalten.")
                    code !in 200..299 -> Result.Error("Die Steckdose antwortet mit Fehler $code.")
                    type == Type.TASMOTA && !body.contains(if (on) "ON" else "OFF", ignoreCase = true) ->
                        Result.Error("Unerwartete Antwort: ${body.take(80)}")
                    else -> Result.Ok
                }
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            Result.Error("Steckdose nicht erreichbar (${e.javaClass.simpleName}). Ist das Handy im selben WLAN?")
        }
    }

    private fun baseUrl(host: String): String? {
        val h = host.trim().removeSuffix("/")
        if (h.isEmpty()) return null
        return if (h.startsWith("http://") || h.startsWith("https://")) h else "http://$h"
    }
}
