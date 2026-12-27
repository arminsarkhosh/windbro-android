package com.example.windbro.secure

/*
 * Port of secrets_store.py. Saves the Windscribe session and proxy credentials,
 * encrypted with a key in the Android Keystore (the Windows version uses DPAPI).
 * Your account password is never stored.
 * Data is removed when you sign out or uninstall the app.
 */

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

data class StoredSecrets(
    val username: String,
    val sessionAuthHash: String,
    val proxyUsername: String,
    val proxyPassword: String,
)

class SecretStore(context: Context) {

    private val prefs: SharedPreferences? = try {
        val master = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context,
            "windbro_secrets",
            master,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    } catch (e: Exception) {
        null // Keystore unavailable: nothing is saved, and sign-in is needed each launch
    }

    fun save(s: StoredSecrets) {
        prefs?.edit()
            ?.putString(K_USER, s.username)
            ?.putString(K_SESSION, s.sessionAuthHash)
            ?.putString(K_PROXY_USER, s.proxyUsername)
            ?.putString(K_PROXY_PASS, s.proxyPassword)
            ?.commit()
    }

    fun load(): StoredSecrets? {
        val p = prefs ?: return null
        return try {
            val session = p.getString(K_SESSION, null) ?: return null
            val pu = p.getString(K_PROXY_USER, null) ?: return null
            val pp = p.getString(K_PROXY_PASS, null) ?: return null
            StoredSecrets(p.getString(K_USER, null).orEmpty(), session, pu, pp)
        } catch (e: Exception) {
            null // corrupt, or the Keystore key changed
        }
    }

    fun clear() {
        prefs?.edit()?.clear()?.commit()
    }

    private companion object {
        const val K_USER = "username"
        const val K_SESSION = "session_auth_hash"
        const val K_PROXY_USER = "proxy_username"
        const val K_PROXY_PASS = "proxy_password"
    }
}
