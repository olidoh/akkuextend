package de.olidoh.akkuextend.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/**
 * OneDrive über Microsoft Graph. Die Datei liegt im App-Ordner `OneDrive › Apps › AkkuExtend`
 * (Berechtigung Files.ReadWrite.AppFolder, die App sieht nichts anderes).
 */
class OneDriveStore(private val http: OkHttpClient, private val auth: OAuthAccount) : CloudStore {
    private val item = "$GRAPH/me/drive/special/approot:/${CloudStore.FILE_NAME}"

    override suspend fun read(): RemoteData? = withContext(Dispatchers.IO) {
        val token = auth.accessToken()
        val meta = http.newCall(Request.Builder().url(item).header("Authorization", "Bearer $token").build()).execute().use { r ->
            if (r.code == 404) return@withContext null
            if (!r.isSuccessful) throw error(r.code, r.body?.string().orEmpty())
            JSONObject(r.body?.string().orEmpty())
        }
        val tag = meta.optString("eTag").ifBlank { null }
        val bytes = http.newCall(Request.Builder().url("$item:/content").header("Authorization", "Bearer $token").build()).execute().use { r ->
            if (r.code == 404) return@withContext null
            if (!r.isSuccessful) throw error(r.code, r.body?.string().orEmpty())
            r.body?.bytes() ?: ByteArray(0)
        }
        RemoteData(bytes, tag)
    }

    override suspend fun write(bytes: ByteArray, expectedTag: String?) = withContext(Dispatchers.IO) {
        val token = auth.accessToken()
        val url = "$item:/content" + if (expectedTag == null) "?@microsoft.graph.conflictBehavior=fail" else ""
        val req = Request.Builder().url(url)
            .header("Authorization", "Bearer $token")
            .put(bytes.toRequestBody("application/json".toMediaType()))
        if (expectedTag != null) req.header("If-Match", expectedTag)
        http.newCall(req.build()).execute().use { r ->
            when {
                r.code == 412 || r.code == 409 -> throw CloudConflictException()
                !r.isSuccessful -> throw error(r.code, r.body?.string().orEmpty())
            }
        }
    }

    private fun error(code: Int, body: String): CloudException {
        val msg = runCatching { JSONObject(body).getJSONObject("error").getString("message") }.getOrNull()
        return CloudException(code, "OneDrive: Fehler $code" + (msg?.let { " ($it)" } ?: ""))
    }

    companion object {
        private const val GRAPH = "https://graph.microsoft.com/v1.0"
    }
}
