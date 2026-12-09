package de.olidoh.akkuextend.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException

/**
 * Nextcloud oder Synology (Paket „WebDAV Server“) per WebDAV, wie in re.list. [base] ist die WebDAV-Adresse des
 * eigenen Speichers, z. B. `https://cloud.example.de/remote.php/dav/files/oli/` oder `https://nas:5006/home/`.
 * Die Datei liegt darunter in `Apps/AkkuExtend/steckdosen.json`.
 */
class WebDavStore(
    private val http: OkHttpClient,
    private val base: HttpUrl,
    private val user: String,
    private val password: String,
    private val label: String,
) : CloudStore {
    private val apps = base.newBuilder().addPathSegment("Apps").addPathSegment("").build()
    private val folder = base.newBuilder().addPathSegment("Apps").addPathSegment(CloudStore.FOLDER).addPathSegment("").build()
    private val file = base.newBuilder().addPathSegment("Apps").addPathSegment(CloudStore.FOLDER).addPathSegment(CloudStore.FILE_NAME).build()

    override suspend fun read(): RemoteData? = call(Request.Builder().url(file).get()) { resp ->
        when {
            resp.code == 404 -> null
            !resp.isSuccessful -> throw error(resp, "beim Laden")
            else -> RemoteData(resp.body?.bytes() ?: ByteArray(0), resp.header("ETag")?.let(::unquote))
        }
    }

    override suspend fun write(bytes: ByteArray, expectedTag: String?) {
        ensureFolder()
        val req = Request.Builder().url(file).put(bytes.toRequestBody(JSON))
        if (expectedTag == null) req.header("If-None-Match", "*") else req.header("If-Match", "\"$expectedTag\"")
        call(req) { resp ->
            when {
                resp.code == 412 -> throw CloudConflictException()
                !resp.isSuccessful -> throw error(resp, "beim Speichern")
                else -> Unit
            }
        }
    }

    /** Prüft Adresse und Anmeldung und legt den App-Ordner an. */
    suspend fun check() = ensureFolder()

    private suspend fun ensureFolder() {
        val exists = call(
            Request.Builder().url(folder).header("Depth", "0")
                .method("PROPFIND", PROPFIND.toRequestBody("application/xml; charset=utf-8".toMediaType())),
        ) { resp ->
            when {
                resp.code == 404 -> false
                !resp.isSuccessful -> throw error(resp, "beim Lesen des Ordners")
                else -> true
            }
        }
        if (exists) return
        for (url in listOf(apps, folder)) {
            call(Request.Builder().url(url).method("MKCOL", null)) { resp ->
                // 405: gibt es schon
                if (!resp.isSuccessful && resp.code != 405) throw error(resp, "beim Anlegen des Ordners ${url.encodedPath}")
            }
        }
    }

    private suspend fun <T> call(builder: Request.Builder, handle: (Response) -> T): T = withContext(Dispatchers.IO) {
        val req = builder.header("Authorization", Credentials.basic(user, password, Charsets.UTF_8)).build()
        http.newCall(req).execute().use(handle)
    }

    private fun error(resp: Response, what: String) = CloudException(
        resp.code,
        when (resp.code) {
            401 -> "Anmeldung abgelehnt. Benutzername und (App-)Passwort prüfen."
            403 -> "Kein Zugriff $what (403). Hat das Konto Schreibrechte?"
            404 -> "Adresse nicht gefunden (404). WebDAV-Adresse prüfen."
            else -> "$label: Fehler ${resp.code} $what"
        },
    )

    companion object {
        private val JSON = "application/json".toMediaType()
        private const val PROPFIND = """<?xml version="1.0" encoding="utf-8"?>
<d:propfind xmlns:d="DAV:"><d:prop><d:resourcetype/></d:prop></d:propfind>"""

        private fun unquote(etag: String) = etag.removePrefix("W/").trim().removeSurrounding("\"")

        /**
         * Macht aus der Eingabe die WebDAV-Adresse. Nextcloud: Serveradresse genügt, `remote.php/dav/files/<id>/`
         * wird ergänzt. Synology: Adresse samt freigegebenem Ordner, z. B. `nas.example.de:5006/home`.
         */
        fun baseUrl(input: String, nextcloudUserId: String?): HttpUrl? {
            var text = input.trim()
            if (text.isEmpty()) return null
            if (!text.contains("://")) text = "https://$text"
            val url = text.toHttpUrlOrNull() ?: return null
            if (nextcloudUserId == null) return url.normalized()
            return nextcloudRoot(url).newBuilder()
                .addPathSegments("remote.php/dav/files").addPathSegment(nextcloudUserId).addPathSegment("")
                .build().normalized()
        }

        /** Serveradresse von Nextcloud ohne `index.php`, `remote.php` usw. */
        fun nextcloudRoot(url: HttpUrl): HttpUrl {
            val segments = url.pathSegments.filter { it.isNotEmpty() }
            val cut = segments.indexOfFirst { it == "index.php" || it == "remote.php" || it == "apps" || it == "ocs" }
            val keep = if (cut >= 0) segments.take(cut) else segments
            val b = url.newBuilder().encodedPath("/").query(null).fragment(null)
            keep.forEach { b.addPathSegment(it) }
            return b.addPathSegment("").build()
        }

        /** Benutzer-ID bei Nextcloud (steht im WebDAV-Pfad, kann vom Anmeldenamen abweichen). */
        suspend fun nextcloudUserId(http: OkHttpClient, root: HttpUrl, user: String, password: String): String =
            withContext(Dispatchers.IO) {
                val url = root.newBuilder().addPathSegments("ocs/v1.php/cloud/user").addQueryParameter("format", "json").build()
                val req = Request.Builder().url(url)
                    .header("OCS-APIRequest", "true")
                    .header("Authorization", Credentials.basic(user, password, Charsets.UTF_8))
                    .build()
                http.newCall(req).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    when {
                        resp.code == 401 -> throw CloudException(401, "Anmeldung abgelehnt. Benutzername und App-Passwort prüfen.")
                        resp.code == 404 -> throw CloudException(404, "Unter dieser Adresse wurde keine Nextcloud gefunden.")
                        !resp.isSuccessful -> throw CloudException(resp.code, "Nextcloud antwortet mit Fehler ${resp.code}.")
                    }
                    Regex("\"id\"\\s*:\\s*\"([^\"]+)\"").find(body)?.groupValues?.get(1)
                        ?: throw IOException("Unter dieser Adresse wurde keine Nextcloud gefunden.")
                }
            }

        private fun HttpUrl.normalized(): HttpUrl {
            val segs = pathSegments.filter { it.isNotEmpty() }
            val b = newBuilder().encodedPath("/")
            segs.forEach { b.addPathSegment(it) }
            return b.addPathSegment("").build()
        }
    }
}
