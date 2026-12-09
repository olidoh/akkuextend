package de.olidoh.akkuextend.sync

import android.content.Context
import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import net.openid.appauth.AuthState
import net.openid.appauth.AuthorizationException
import net.openid.appauth.AuthorizationRequest
import net.openid.appauth.AuthorizationResponse
import net.openid.appauth.AuthorizationService
import net.openid.appauth.AuthorizationServiceConfiguration
import net.openid.appauth.ResponseTypeValues
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Anmeldung per OAuth 2.0 (Authorization Code + PKCE) über AppAuth, wie in re.list, modplayer und PicTresor.
 * Wird für OneDrive (Microsoft-Konto) und Dropbox benutzt.
 */
class OAuthAccount(
    context: Context,
    private val name: String,
    private val clientId: String,
    authorizeUrl: String,
    tokenUrl: String,
    private val scope: String?,
    /** z. B. „select_account“; muss über setPrompt gehen, AppAuth lehnt es als Zusatzparameter ab */
    private val prompt: String? = null,
    private val extraParams: Map<String, String> = emptyMap(),
) {
    private val prefs = context.getSharedPreferences("auth_$name", Context.MODE_PRIVATE)
    private val service by lazy { AuthorizationService(context.applicationContext) }
    private val lock = Any()

    private var state: AuthState = prefs.getString(KEY_STATE, null)
        ?.let { runCatching { AuthState.jsonDeserialize(it) }.getOrNull() } ?: AuthState()

    private val _signedIn = MutableStateFlow(state.isAuthorized)
    val signedIn: StateFlow<Boolean> = _signedIn

    private val config = AuthorizationServiceConfiguration(Uri.parse(authorizeUrl), Uri.parse(tokenUrl))

    /** Ist eine App-ID eingebaut? Ohne sie lässt sich dieses Ziel nicht verbinden. */
    val available: Boolean get() = clientId.isNotBlank()

    fun signInIntent(): Intent {
        val b = AuthorizationRequest.Builder(config, clientId, ResponseTypeValues.CODE, Uri.parse(REDIRECT_URI))
        scope?.let { b.setScope(it) }
        prompt?.let { b.setPrompt(it) }
        if (extraParams.isNotEmpty()) b.setAdditionalParameters(extraParams)
        return service.getAuthorizationRequestIntent(b.build())
    }

    suspend fun handleResult(data: Intent?): Result<Unit> {
        if (data == null) return Result.failure(Exception("Anmeldung abgebrochen"))
        val response = AuthorizationResponse.fromIntent(data)
        val error = AuthorizationException.fromIntent(data)
        if (response == null) {
            val text = when (error) {
                null -> "Anmeldung abgebrochen"
                else -> listOfNotNull(error.error, error.errorDescription).joinToString(": ").ifBlank { "Fehler" } +
                    " (Typ ${error.type}, Code ${error.code})"
            }
            return Result.failure(Exception(text))
        }
        val newState = AuthState(response, error)
        return suspendCancellableCoroutine { cont ->
            service.performTokenRequest(response.createTokenExchangeRequest()) { token, ex ->
                newState.update(token, ex)
                if (token != null) {
                    synchronized(lock) { state = newState; save() }
                    cont.resume(Result.success(Unit))
                } else {
                    cont.resume(Result.failure(Exception(ex?.errorDescription ?: "Token konnte nicht abgerufen werden")))
                }
            }
        }
    }

    /** Gültiges Access-Token, bei Bedarf erneuert. */
    suspend fun accessToken(): String {
        val current = synchronized(lock) { state }
        if (!current.isAuthorized) throw NotSignedInException(name)
        return suspendCancellableCoroutine { cont ->
            current.performActionWithFreshTokens(service) { token, _, ex ->
                synchronized(lock) { save() }
                when {
                    token != null -> cont.resume(token)
                    ex != null && ex.type == AuthorizationException.TYPE_OAUTH_TOKEN_ERROR -> {
                        signOut()
                        cont.resumeWithException(NotSignedInException(name))
                    }
                    else -> cont.resumeWithException(IOException(ex?.message ?: "Kein Token", ex))
                }
            }
        }
    }

    fun signOut() {
        synchronized(lock) {
            state = AuthState()
            save()
        }
    }

    private fun save() {
        prefs.edit().putString(KEY_STATE, state.jsonSerializeString()).apply()
        _signedIn.value = state.isAuthorized
    }

    companion object {
        /** Gilt für Microsoft und Dropbox; muss dort jeweils als Umleitungs-URI eingetragen sein. */
        const val REDIRECT_URI = "de.olidoh.akkuextend://auth"
        private const val KEY_STATE = "state"
    }
}
