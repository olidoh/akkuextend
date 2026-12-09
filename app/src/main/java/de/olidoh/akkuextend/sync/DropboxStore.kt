package de.olidoh.akkuextend.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/**
 * Dropbox mit Zugriffsart „App folder“: Die Datei liegt in `Dropbox › Apps › AkkuExtend`, die App sieht nichts anderes.
 * Als Stand dient die Dropbox-Revision (`rev`).
 */
class DropboxStore(private val http: OkHttpClient, private val auth: OAuthAccount) : CloudStore {
    private val path = "/${CloudStore.FILE_NAME}"

    override suspend fun read(): RemoteData? = withContext(Dispatchers.IO) {
        val req = Request.Builder().url("https://content.dropboxapi.com/2/files/download")
            .header("Authorization", "Bearer ${auth.accessToken()}")
            .header("Dropbox-API-Arg", "{\"path\":\"$path\"}")
            .post(ByteArray(0).toRequestBody(null))
            .build()
        http.newCall(req).execute().use { r ->
            val body = if (r.isSuccessful) r.body?.bytes() ?: ByteArray(0) else null
            when {
                body != null -> {
                    val rev = r.header("Dropbox-API-Result")?.let { runCatching { JSONObject(it).optString("rev") }.getOrNull() }
                    RemoteData(body, rev?.ifBlank { null })
                }
                r.code == 409 && r.body?.string().orEmpty().contains("not_found") -> null
                else -> throw error(r.code)
            }
        }
    }

    override suspend fun write(bytes: ByteArray, expectedTag: String?) = withContext(Dispatchers.IO) {
        // Von Hand gebaut: JSONObject würde "/" als "\/" schreiben
        val mode = if (expectedTag == null) "\"add\"" else "{\".tag\":\"update\",\"update\":\"${expectedTag.filter { it.isLetterOrDigit() }}\"}"
        val arg = "{\"path\":\"$path\",\"mode\":$mode,\"autorename\":false,\"mute\":true}"
        val req = Request.Builder().url("https://content.dropboxapi.com/2/files/upload")
            .header("Authorization", "Bearer ${auth.accessToken()}")
            .header("Dropbox-API-Arg", arg)
            .post(bytes.toRequestBody("application/octet-stream".toMediaType()))
            .build()
        http.newCall(req).execute().use { r ->
            if (r.isSuccessful) return@use
            val body = r.body?.string().orEmpty()
            if (r.code == 409 && body.contains("conflict")) throw CloudConflictException()
            throw error(r.code)
        }
    }

    private fun error(code: Int) = CloudException(
        code,
        when (code) {
            401 -> "Dropbox: Anmeldung abgelaufen. Bitte neu verbinden."
            else -> "Dropbox: Fehler $code"
        },
    )
}
