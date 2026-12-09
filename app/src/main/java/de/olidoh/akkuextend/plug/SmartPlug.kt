package de.olidoh.akkuextend.plug

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import javax.crypto.spec.SecretKeySpec

/** Einstellungen einer WLAN-Steckdose. Welche Felder genutzt werden, hängt vom [type] ab. */
data class PlugConfig(
    val id: String = java.util.UUID.randomUUID().toString(),
    /** Frei wählbarer Name, z. B. „Zuhause“ */
    val name: String = "",
    val type: SmartPlug.Type? = null,
    /** IP-Adresse oder Name, bei Home Assistant die Adresse inkl. Port */
    val host: String = "",
    val user: String = "",
    /** Passwort, bei Home Assistant der Zugriffstoken */
    val password: String = "",
    /** Kanal (Shelly), AIN (FRITZ!DECT), Entität (Home Assistant), Schalter-ID (ESPHome) */
    val device: String = "",
    /** Nur „Eigene URL“ */
    val onUrl: String = "",
    val offUrl: String = "",
    /** Geräte-ID (MAC), beim ersten Kontakt gelernt. Schützt davor, in einem fremden Netz ein anderes Gerät mit derselben IP zu schalten. */
    val mac: String = "",
    /** Zeitpunkt der letzten Änderung (ms), für den Abgleich zwischen Geräten */
    val updated: Long = 0L,
) {
    val title: String get() = name.ifBlank { type?.label ?: "Steckdose" }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("type", type?.name ?: "")
        .put("host", host).put("user", user).put("password", password).put("device", device)
        .put("onUrl", onUrl).put("offUrl", offUrl).put("mac", mac).put("updated", updated)

    companion object {
        fun fromJson(o: JSONObject) = PlugConfig(
            id = o.optString("id").ifBlank { java.util.UUID.randomUUID().toString() },
            name = o.optString("name"),
            type = SmartPlug.type(o.optString("type")),
            host = o.optString("host"),
            user = o.optString("user"),
            password = o.optString("password"),
            device = o.optString("device"),
            onUrl = o.optString("onUrl"),
            offUrl = o.optString("offUrl"),
            mac = o.optString("mac"),
            updated = o.optLong("updated", 0L),
        )

        fun listToJson(list: List<PlugConfig>): String = JSONArray().apply { list.forEach { put(it.toJson()) } }.toString()

        fun listFromJson(json: String?): List<PlugConfig> {
            if (json.isNullOrBlank()) return emptyList()
            return runCatching {
                val a = JSONArray(json)
                (0 until a.length()).map { fromJson(a.getJSONObject(it)) }
            }.getOrDefault(emptyList())
        }
    }

    val isComplete: Boolean
        get() = when (type) {
            null -> false
            SmartPlug.Type.CUSTOM -> onUrl.isNotBlank() && offUrl.isNotBlank()
            SmartPlug.Type.FRITZ -> host.isNotBlank() && device.isNotBlank() && password.isNotBlank()
            SmartPlug.Type.HOME_ASSISTANT -> host.isNotBlank() && device.isNotBlank() && password.isNotBlank()
            SmartPlug.Type.ESPHOME -> host.isNotBlank() && device.isNotBlank()
            else -> host.isNotBlank()
        }
}

/**
 * Schaltet eine WLAN-Steckdose direkt im Heimnetz über ihre lokale Schnittstelle (ohne Cloud).
 * Das Ladegerät steckt in der Steckdose; aus = Laden gestoppt.
 */
object SmartPlug {

    enum class Type(val label: String, val hint: String) {
        /** Alle Shelly-Generationen; die App erkennt Gen1 bzw. Gen2+ selbst über /shelly. */
        SHELLY_GEN1("Shelly Gen1, Gen2 (Plus/Pro), Gen3, Gen4", "Für alle Shelly-Steckdosen von Gen1 bis Gen4 (z. B. Plug S, Plug S Gen3, Plug M Gen3), die App erkennt die Generation selbst. Kanal leer lassen. Benutzer und Passwort nur, wenn in der Shelly-App der Zugangsschutz an ist; Benutzer kann leer bleiben (admin)."),
        /** Früherer eigener Typ für Gen2+, bleibt für bestehende Einträge erhalten, wird aber nicht mehr zur Auswahl angeboten. */
        SHELLY_GEN2("Shelly Gen1, Gen2 (Plus/Pro), Gen3, Gen4", "Für alle Shelly-Steckdosen von Gen1 bis Gen4 (z. B. Plug S, Plug S Gen3, Plug M Gen3), die App erkennt die Generation selbst. Kanal leer lassen. Benutzer und Passwort nur, wenn in der Shelly-App der Zugangsschutz an ist; Benutzer kann leer bleiben (admin)."),
        TASMOTA("Tasmota (z. B. Nous, Delock, Gosund)", "Benutzer „admin“ und Passwort nur, wenn ein Web-Passwort gesetzt ist."),
        MYSTROM("myStrom Switch", ""),
        ESPHOME("ESPHome", "Braucht die Komponente „web_server“. Schalter-ID = Name des Schalters in Kleinbuchstaben mit _ (z. B. relay)."),
        FRITZ("AVM FRITZ!DECT (über die FRITZ!Box)", "Adresse meist fritz.box. AIN steht in der FRITZ!Box unter Smart Home. Benutzer mit Smart-Home-Recht."),
        HOME_ASSISTANT("Home Assistant", "Adresse z. B. 192.168.178.10:8123, Token unter Profil › Sicherheit › Langlebige Zugriffstoken, Entität z. B. switch.ladegeraet. Damit gehen auch Tapo, Tuya, Meross usw."),
        CUSTOM("Eigene URL (HTTP GET)", "Für alles andere: je eine Adresse zum Ein- und Ausschalten, z. B. ein Webhook."),
    }

    fun type(id: String?): Type? = Type.entries.firstOrNull { it.name == id }

    sealed interface Result {
        data object Ok : Result
        data class Error(val message: String) : Result
    }

    private class HttpResult(val code: Int, val body: String, val authenticate: String? = null)

    /** Steckdose ein- (true) oder ausschalten (false). */
    suspend fun set(cfg: PlugConfig, on: Boolean): Result = withContext(Dispatchers.IO) {
        val type = cfg.type ?: return@withContext Result.Error("Keine Steckdose gewählt.")
        if (!cfg.isComplete) return@withContext Result.Error("Bitte die Angaben zur Steckdose vollständig eintragen.")
        try {
            when (type) {
                Type.SHELLY_GEN1, Type.SHELLY_GEN2 ->
                    if (shellyRpc(cfg)) check(shellyGet(cfg, "/rpc/Switch.Set?id=${channel(cfg)}&on=$on"))
                    else check(get(base(cfg) + "/relay/${channel(cfg)}?turn=" + onOff(on), cfg.basicAuth()))
                Type.TASMOTA -> {
                    val auth = if (cfg.password.isNotBlank()) "&user=${enc(cfg.user.ifBlank { "admin" })}&password=${enc(cfg.password)}" else ""
                    val r = get(base(cfg) + "/cm?cmnd=Power%20" + (if (on) "On" else "Off") + auth, null)
                    if (r.code in 200..299 && !r.body.contains(if (on) "\"ON\"" else "\"OFF\"", ignoreCase = true))
                        Result.Error("Unerwartete Antwort von Tasmota: ${r.body.take(80)}")
                    else check(r)
                }
                Type.MYSTROM -> check(get(base(cfg) + "/relay?state=" + (if (on) "1" else "0"), null))
                Type.ESPHOME -> check(request(base(cfg) + "/switch/${cfg.device.trim()}/" + (if (on) "turn_on" else "turn_off"), "POST", null, null, null))
                Type.FRITZ -> fritz(cfg, on)
                Type.HOME_ASSISTANT -> {
                    val domain = cfg.device.trim().substringBefore('.', "switch")
                    val body = "{\"entity_id\":\"${cfg.device.trim().replace("\"", "")}\"}"
                    check(request(base(cfg) + "/api/services/$domain/" + (if (on) "turn_on" else "turn_off"), "POST",
                        "Bearer ${cfg.password.trim()}", "application/json", body))
                }
                Type.CUSTOM -> check(get((if (on) cfg.onUrl else cfg.offUrl).trim(), cfg.basicAuth()))
            }
        } catch (e: Exception) {
            Result.Error("Steckdose nicht erreichbar (${e.javaClass.simpleName}). Ist das Handy im selben WLAN?")
        }
    }

    /** Aktueller Schaltzustand: true = an, false = aus, null = unbekannt bzw. nicht erreichbar */
    suspend fun state(cfg: PlugConfig): Boolean? = withContext(Dispatchers.IO) {
        val type = cfg.type ?: return@withContext null
        if (!cfg.isComplete) return@withContext null
        try {
            fun flag(body: String, key: String): Boolean? =
                Regex("\"$key\"\\s*:\\s*\"?(true|false|on|off|1|0)\"?", RegexOption.IGNORE_CASE).find(body)
                    ?.groupValues?.get(1)?.lowercase()?.let { it == "true" || it == "on" || it == "1" }
            when (type) {
                Type.SHELLY_GEN1, Type.SHELLY_GEN2 ->
                    if (shellyRpc(cfg)) flag(shellyGet(cfg, "/rpc/Switch.GetStatus?id=${channel(cfg)}").body, "output")
                    else flag(get(base(cfg) + "/relay/${channel(cfg)}", cfg.basicAuth()).body, "ison")
                Type.TASMOTA -> {
                    val auth = if (cfg.password.isNotBlank()) "&user=${enc(cfg.user.ifBlank { "admin" })}&password=${enc(cfg.password)}" else ""
                    flag(get(base(cfg) + "/cm?cmnd=Power$auth", null).body, "POWER\\d*")
                }
                Type.MYSTROM -> flag(get(base(cfg) + "/report", null).body, "relay")
                Type.ESPHOME -> {
                    val body = get(base(cfg) + "/switch/${cfg.device.trim()}", null).body
                    flag(body, "value") ?: flag(body, "state")
                }
                Type.FRITZ -> {
                    val (r, body) = fritzCommand(cfg, "getswitchstate")
                    if (r != Result.Ok) null else when (body.trim()) { "1" -> true; "0" -> false; else -> null }
                }
                Type.HOME_ASSISTANT -> {
                    val r = request(base(cfg) + "/api/states/${cfg.device.trim()}", "GET", "Bearer ${cfg.password.trim()}", null, null)
                    if (r.code !in 200..299) null else flag(r.body, "state")
                }
                Type.CUSTOM -> null
            }
        } catch (e: Exception) {
            null
        }
    }

    sealed interface Identity {
        /** Gerät antwortet und hat diese MAC */
        data class Mac(val mac: String) : Identity
        /** Dieser Typ hat keine abfragbare Geräte-ID (Anmeldung bzw. AIN reichen als Schutz) */
        data object NotSupported : Identity
        data object Unreachable : Identity
    }

    /** Fragt die Geräte-ID (MAC) ab, wo das geht. */
    suspend fun identify(cfg: PlugConfig): Identity = withContext(Dispatchers.IO) {
        if (!cfg.isComplete) return@withContext Identity.Unreachable
        try {
            val (url, auth) = when (cfg.type) {
                Type.SHELLY_GEN1, Type.SHELLY_GEN2 -> base(cfg) + "/shelly" to null
                Type.TASMOTA -> {
                    val a = if (cfg.password.isNotBlank()) "&user=${enc(cfg.user.ifBlank { "admin" })}&password=${enc(cfg.password)}" else ""
                    base(cfg) + "/cm?cmnd=Status%205$a" to null
                }
                Type.MYSTROM -> base(cfg) + "/info" to null
                else -> return@withContext Identity.NotSupported
            }
            val r = get(url, auth)
            if (r.code !in 200..299) return@withContext Identity.Unreachable
            val mac = Regex("\"mac\"\\s*:\\s*\"([0-9A-Fa-f:]+)\"", RegexOption.IGNORE_CASE).find(r.body)?.groupValues?.get(1)
            if (mac == null) Identity.Unreachable else Identity.Mac(mac.replace(":", "").uppercase())
        } catch (e: Exception) {
            Identity.Unreachable
        }
    }

    private fun check(r: HttpResult): Result = when {
        r.code == 401 || r.code == 403 -> Result.Error("Zugriff verweigert (${r.code}). Bitte Benutzer, Passwort oder Token prüfen.")
        r.code !in 200..299 -> Result.Error("Die Steckdose antwortet mit Fehler ${r.code}.")
        else -> Result.Ok
    }

    // --- FRITZ!Box (AHA-HTTP-Schnittstelle) ---

    private fun fritz(cfg: PlugConfig, on: Boolean): Result = fritzCommand(cfg, if (on) "setswitchon" else "setswitchoff").first

    /** Meldet sich an, führt den Befehl aus und gibt Ergebnis und Antworttext zurück. */
    private fun fritzCommand(cfg: PlugConfig, cmd: String): Pair<Result, String> {
        val base = base(cfg)
        val login = get("$base/login_sid.lua?version=2", null).body
        val challenge = tag(login, "Challenge") ?: return Result.Error("Keine FRITZ!Box unter ${cfg.host} gefunden.") to ""
        val response = if (challenge.startsWith("2$")) pbkdf2Response(challenge, cfg.password) else md5Response(challenge, cfg.password)
        val user = cfg.user.ifBlank { tag(login, "User") ?: "" }
        val sidXml = get("$base/login_sid.lua?version=2&username=${enc(user)}&response=${enc(response)}", null).body
        val sid = tag(sidXml, "SID")
        if (sid == null || sid.all { it == '0' }) return Result.Error("Anmeldung an der FRITZ!Box fehlgeschlagen. Bitte Benutzer und Passwort prüfen.") to ""
        val ain = enc(cfg.device.replace(" ", ""))
        val r = get("$base/webservices/homeautoswitch.lua?ain=$ain&switchcmd=$cmd&sid=$sid", null)
        runCatching { get("$base/login_sid.lua?version=2&logout=1&sid=$sid", null) }
        val result = if (r.code == 400 || r.code == 500) Result.Error("Die FRITZ!Box kennt die AIN ${cfg.device} nicht.") else check(r)
        return result to r.body
    }

    private fun tag(xml: String, name: String): String? =
        Regex("<$name(?:\\s[^>]*)?>([^<]*)</$name>").find(xml)?.groupValues?.get(1)

    /** Neues Verfahren: 2$iter1$salt1$iter2$salt2 */
    private fun pbkdf2Response(challenge: String, password: String): String {
        val p = challenge.split("$")
        val hash1 = pbkdf2(password.toByteArray(Charsets.UTF_8), hex(p[2]), p[1].toInt())
        val hash2 = pbkdf2(hash1, hex(p[4]), p[3].toInt())
        return p[4] + "$" + hash2.toHex()
    }

    private fun md5Response(challenge: String, password: String): String {
        val md5 = MessageDigest.getInstance("MD5").digest("$challenge-$password".toByteArray(Charsets.UTF_16LE))
        return "$challenge-" + md5.toHex()
    }

    /** PBKDF2-HMAC-SHA256 mit 32 Byte Ergebnis (ein Block). Schlüssel darf beliebige Bytes enthalten. */
    private fun pbkdf2(key: ByteArray, salt: ByteArray, iterations: Int): ByteArray {
        val mac = javax.crypto.Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }
        var u = mac.doFinal(salt + byteArrayOf(0, 0, 0, 1))
        val out = u.copyOf()
        repeat(iterations - 1) {
            u = mac.doFinal(u)
            for (i in out.indices) out[i] = (out[i].toInt() xor u[i].toInt()).toByte()
        }
        return out
    }

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }

    // --- Shelly ---

    /** Generation je Adresse: true = Gen2 oder neuer (RPC), false = Gen1. Wird beim ersten Kontakt über /shelly erkannt. */
    private val shellyGen = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    private fun shellyRpc(cfg: PlugConfig): Boolean {
        val key = base(cfg)
        shellyGen[key]?.let { return it }
        val r = get("$key/shelly", null)
        if (r.code !in 200..299) return cfg.type == Type.SHELLY_GEN2
        val gen = Regex("\"gen\"\\s*:\\s*(\\d+)").find(r.body)?.groupValues?.get(1)?.toIntOrNull()
        val rpc = gen != null && gen >= 2
        shellyGen[key] = rpc
        return rpc
    }

    /** RPC-Aufruf bei Shelly Gen2+, mit Digest-Anmeldung (SHA-256, Benutzer „admin“), falls der Zugangsschutz an ist. */
    private fun shellyGet(cfg: PlugConfig, path: String): HttpResult {
        val url = base(cfg) + path
        val first = get(url, null)
        if (first.code != 401 || cfg.password.isBlank()) return first
        val challenge = first.authenticate ?: return first
        val auth = digest(challenge, "GET", URL(url).file, cfg.user.ifBlank { "admin" }, cfg.password) ?: return first
        return get(url, auth)
    }

    private fun digest(header: String, method: String, uri: String, user: String, password: String): String? {
        if (!header.trimStart().startsWith("Digest", ignoreCase = true)) return null
        val params = Regex("(\\w+)=(\"([^\"]*)\"|[^,\\s]+)").findAll(header).associate {
            it.groupValues[1].lowercase() to it.groupValues[3].ifEmpty { it.groupValues[2] }
        }
        val realm = params["realm"] ?: return null
        val nonce = params["nonce"] ?: return null
        val algorithm = params["algorithm"] ?: "MD5"
        val md = when (algorithm.uppercase()) { "SHA-256" -> "SHA-256"; "MD5" -> "MD5"; else -> return null }
        fun h(x: String) = MessageDigest.getInstance(md).digest(x.toByteArray()).toHex()
        val cnonce = java.util.UUID.randomUUID().toString().replace("-", "").take(16)
        val nc = "00000001"
        val ha1 = h("$user:$realm:$password")
        val ha2 = h("$method:$uri")
        val qop = params["qop"]?.split(',')?.map { it.trim() }?.firstOrNull { it == "auth" }
        val response = if (qop != null) h("$ha1:$nonce:$nc:$cnonce:$qop:$ha2") else h("$ha1:$nonce:$ha2")
        return buildString {
            append("Digest username=\"$user\", realm=\"$realm\", nonce=\"$nonce\", uri=\"$uri\", ")
            append("algorithm=$algorithm, response=\"$response\"")
            if (qop != null) append(", qop=$qop, nc=$nc, cnonce=\"$cnonce\"")
            params["opaque"]?.let { append(", opaque=\"$it\"") }
        }
    }

    // --- HTTP ---

    private fun get(url: String, auth: String?) = request(url, "GET", auth, null, null)

    private fun request(url: String, method: String, auth: String?, contentType: String?, body: String?): HttpResult {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 5000
        conn.readTimeout = 8000
        conn.useCaches = false
        conn.requestMethod = method
        auth?.let { conn.setRequestProperty("Authorization", it) }
        try {
            if (method == "POST") {
                conn.doOutput = true
                contentType?.let { conn.setRequestProperty("Content-Type", it) }
                conn.outputStream.use { it.write((body ?: "").toByteArray()) }
            }
            val code = conn.responseCode
            val text = runCatching {
                (if (code < 400) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }
            }.getOrNull().orEmpty()
            return HttpResult(code, text, conn.getHeaderField("WWW-Authenticate"))
        } finally {
            conn.disconnect()
        }
    }

    private fun PlugConfig.basicAuth(): String? {
        if (user.isBlank() && password.isBlank()) return null
        val raw = "${user.ifBlank { "admin" }}:$password".toByteArray()
        return "Basic " + Base64.encodeToString(raw, Base64.NO_WRAP)
    }

    private fun base(cfg: PlugConfig): String {
        val h = cfg.host.trim().removeSuffix("/")
        return if (h.startsWith("http://") || h.startsWith("https://")) h else "http://$h"
    }

    private fun channel(cfg: PlugConfig) = cfg.device.trim().toIntOrNull() ?: 0
    private fun onOff(on: Boolean) = if (on) "on" else "off"
    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
}
