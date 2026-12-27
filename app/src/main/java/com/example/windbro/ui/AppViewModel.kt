package com.example.windbro.ui

/*
 * Port of the sign-in, restore, and sign-out logic in ui.py (App.sign_in, finish,
 * restore, signed_in, sign_out).
 */

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.windbro.api.ApiException
import com.example.windbro.api.Captcha
import com.example.windbro.api.DataCenter
import com.example.windbro.api.Location
import com.example.windbro.api.NetworkException
import com.example.windbro.api.ProxyCreds
import com.example.windbro.api.Session
import com.example.windbro.api.WindscribeApi
import com.example.windbro.secure.SecretStore
import com.example.windbro.secure.StoredSecrets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

enum class Screen { BUSY, LOGIN, MAIN }

data class UiState(
    val screen: Screen = Screen.BUSY,
    val busy: Boolean = false,
    val error: String? = null,
    val captcha: Captcha? = null,
    val retryVisible: Boolean = false,
    val username: String = "",
    val isPremium: Boolean = false,
    val trafficLine: String = "",
    val usable: Map<String, List<DataCenter>> = emptyMap(),
)

class AppViewModel(app: Application) : AndroidViewModel(app) {

    private val api = WindscribeApi()
    private val store = SecretStore(app)

    /** Sign-in inputs kept while the captcha is open. The password is only kept in memory. */
    private class Pending(val user: String, val pass: String, val token: String?, val code: String?)

    private var pending: Pending? = null
    private var session: Session? = null
    private var creds: ProxyCreds? = null

    var ui by mutableStateOf(UiState())
        private set

    var selected by mutableStateOf<DataCenter?>(null)
    var connected by mutableStateOf(false)

    init {
        viewModelScope.launch { restore() }
    }

    fun proxyCreds(): ProxyCreds? = creds

    // ---------- sign in ----------

    fun signIn(user: String, pass: String, code: String?) {
        if (user.isBlank() || pass.isBlank()) {
            ui = ui.copy(error = "Enter your username and password.")
            return
        }
        ui = ui.copy(busy = true, error = null)
        viewModelScope.launch {
            try {
                val tok = withContext(Dispatchers.IO) { api.requestAuthToken(user, pass) }
                val p = Pending(user, pass, tok.token, code)
                pending = p
                val cap = tok.captcha
                if (cap != null) {
                    // Show the slider. onCaptchaDone continues the sign-in.
                    ui = ui.copy(busy = false, captcha = cap)
                } else {
                    finish(p, null)
                }
            } catch (e: Exception) {
                fail(e)
            }
        }
    }

    fun onCaptchaDone(sol: CaptchaSolution) {
        val p = pending ?: return
        viewModelScope.launch { finish(p, sol) }
    }

    fun onCaptchaCancel() {
        pending = null
        ui = ui.copy(busy = false, captcha = null, error = "Sign-in cancelled.")
    }

    private suspend fun finish(p: Pending, sol: CaptchaSolution?) {
        ui = ui.copy(busy = true, captcha = null, error = null)
        try {
            val result = withContext(Dispatchers.IO) {
                val s = api.createSession(
                    username = p.user,
                    password = p.pass,
                    secureToken = p.token,
                    captchaSolution = sol?.solution,
                    trailX = sol?.xs,
                    trailY = sol?.ys,
                    twoFactor = p.code,
                )
                if (s.sessionAuthHash.isEmpty()) throw ApiException("Sign-in returned no session.")
                val c = api.getServerCredentials(s.sessionAuthHash)
                store.save(
                    StoredSecrets(
                        username = s.username.ifEmpty { p.user },
                        sessionAuthHash = s.sessionAuthHash,
                        proxyUsername = c.username,
                        proxyPassword = c.password,
                    )
                )
                Triple(s, c, api.getServerList(s))
            }
            pending = null
            applySignedIn(result.first, result.second, result.third)
        } catch (e: Exception) {
            fail(e)
        }
    }

    private fun fail(e: Exception) {
        ui = ui.copy(
            busy = false,
            error = e.message ?: "Error",
            screen = if (ui.screen == Screen.MAIN) Screen.MAIN else Screen.LOGIN,
        )
    }

    // ---------- restore a saved sign-in ----------

    fun retryRestore() {
        viewModelScope.launch { restore() }
    }

    private suspend fun restore() {
        val stored = withContext(Dispatchers.IO) { store.load() }
        if (stored == null) {
            ui = UiState(screen = Screen.LOGIN)
            return
        }
        ui = UiState(screen = Screen.BUSY)
        // The network is often not ready just after start-up, so wait and try again.
        val delays = listOf(3_000L, 5_000L, 10_000L, 20_000L)
        for (attempt in 0..delays.size) {
            try {
                val result = withContext(Dispatchers.IO) { loadSaved(stored) }
                applySignedIn(result.first, result.second, result.third)
                return
            } catch (e: NetworkException) {
                if (attempt == delays.size) {
                    ui = UiState(
                        screen = Screen.LOGIN,
                        error = "Can’t reach Windscribe. Your sign-in is still saved.",
                        retryVisible = true,
                    )
                    return
                }
                delay(delays[attempt])
            } catch (e: Exception) {
                // Keep the saved session; only Sign out deletes it.
                ui = UiState(
                    screen = Screen.LOGIN,
                    error = "Could not restore your session: ${e.message}",
                    retryVisible = true,
                )
                return
            }
        }
    }

    private fun loadSaved(stored: StoredSecrets): Triple<Session, ProxyCreds, List<Location>> {
        val s = api.getSession(stored.sessionAuthHash)
        val c = try {
            api.getServerCredentials(stored.sessionAuthHash)
        } catch (e: Exception) {
            ProxyCreds(stored.proxyUsername, stored.proxyPassword)
        }
        return Triple(s, c, api.getServerList(s))
    }

    // ---------- after sign-in ----------

    private fun applySignedIn(s: Session, c: ProxyCreds, locs: List<Location>) {
        session = s
        creds = c
        val usable = LinkedHashMap<String, List<DataCenter>>()
        for (loc in locs) {
            val dcs = loc.datacenters.filter { s.isPremium || !it.proOnly }
            if (dcs.isNotEmpty() && (s.isPremium || !loc.premiumOnly)) usable[loc.name] = dcs
        }
        val traffic = if (s.unlimited) {
            "Unlimited data"
        } else {
            String.format(Locale.US, "%.2f of %.0f GB", s.trafficUsed / 1e9, s.trafficMax / 1e9)
        }
        selected = usable.values.firstOrNull()?.firstOrNull()
        ui = UiState(
            screen = Screen.MAIN,
            busy = false,
            error = if (usable.isEmpty()) "No servers available for this account." else null,
            username = s.username,
            isPremium = s.isPremium,
            trafficLine = traffic,
            usable = usable,
        )
    }

    // ---------- sign out ----------

    fun signOut(onStopEngine: () -> Unit) {
        val old = session
        session = null
        creds = null
        pending = null
        selected = null
        ui = UiState(screen = Screen.LOGIN)
        onStopEngine()
        viewModelScope.launch(Dispatchers.IO) {
            store.clear()
            old?.let { runCatching { api.deleteSession(it.sessionAuthHash) } }
        }
    }
}
