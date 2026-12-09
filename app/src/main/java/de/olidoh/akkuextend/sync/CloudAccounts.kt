package de.olidoh.akkuextend.sync

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Wohin die Steckdosen synchronisiert werden. Es ist immer höchstens ein Ziel verbunden. */
enum class Provider(val label: String, val folderHint: String) {
    ONEDRIVE("OneDrive", "OneDrive › Apps › AkkuExtend"),
    DROPBOX("Dropbox", "Dropbox › Apps › AkkuExtend"),
    NEXTCLOUD("Nextcloud", "Nextcloud › Apps › AkkuExtend"),
    SYNOLOGY("Synology NAS", "freigegebener Ordner › Apps › AkkuExtend"),
}

/** Zugangsdaten für Nextcloud oder Synology (WebDAV). */
data class WebDavAccount(val baseUrl: String, val user: String, val password: String)

/**
 * Merkt sich das gewählte Ziel und die WebDAV-Zugangsdaten. Das Passwort wird mit einem Schlüssel im
 * Android-Keystore verschlüsselt (wie in re.list).
 */
class CloudAccounts(context: Context) {
    private val prefs = context.getSharedPreferences("cloud", Context.MODE_PRIVATE)

    private val _provider = MutableStateFlow(prefs.getString(KEY_PROVIDER, null)?.let { runCatching { Provider.valueOf(it) }.getOrNull() })
    val provider: StateFlow<Provider?> = _provider

    fun setProvider(p: Provider?) {
        prefs.edit().apply { if (p == null) remove(KEY_PROVIDER) else putString(KEY_PROVIDER, p.name) }.apply()
        _provider.value = p
    }

    fun webDav(): WebDavAccount? {
        val url = prefs.getString(KEY_URL, null) ?: return null
        val user = prefs.getString(KEY_USER, null) ?: return null
        val enc = prefs.getString(KEY_PASSWORD, null) ?: return null
        val password = runCatching { decrypt(enc) }.getOrNull() ?: return null
        return WebDavAccount(url, user, password)
    }

    fun saveWebDav(account: WebDavAccount) {
        prefs.edit()
            .putString(KEY_URL, account.baseUrl)
            .putString(KEY_USER, account.user)
            .putString(KEY_PASSWORD, encrypt(account.password))
            .apply()
    }

    fun clearWebDav() {
        prefs.edit().remove(KEY_URL).remove(KEY_USER).remove(KEY_PASSWORD).apply()
    }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        return gen.generateKey()
    }

    private fun encrypt(text: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.encodeToString(cipher.iv + cipher.doFinal(text.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    }

    private fun decrypt(value: String): String {
        val data = Base64.decode(value, Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data, 0, 12))
        return cipher.doFinal(data, 12, data.size - 12).toString(Charsets.UTF_8)
    }

    companion object {
        private const val KEY_PROVIDER = "provider"
        private const val KEY_URL = "webdav_url"
        private const val KEY_USER = "webdav_user"
        private const val KEY_PASSWORD = "webdav_password"
        private const val ALIAS = "akkuextend-cloud"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
