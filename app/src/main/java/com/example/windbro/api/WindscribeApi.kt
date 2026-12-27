package com.example.windbro.api

/*
 * Windscribe private client API, ported from windscribe_api.py (GPL-3.0-or-later).
 * Uses your own account. It can break when Windscribe changes the API.
 */

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest

private const val CLIENT_AUTH_SALT = "952b4412f002315aa50751032fcaab03"
private const val SECURE_TOKEN_SALT = "if_you_copy_this_you_might_die_a_painful_death"
private val STATIC_DOMAINS = listOf("windscribe.com", "totallyacdn.com")
private const val USER_AGENT =
    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
const val MAX_TUNNEL_HOSTS = 4

class ApiException(message: String, val code: String? = null) : Exception(message)
class NetworkException(message: String) : Exception(message)

data class Captcha(val top: Int, val backgroundB64: String, val sliderB64: String)
data class AuthToken(val token: String?, val captcha: Captcha?)

data class Session(
    val sessionAuthHash: String,
    val username: String,
    val isPremium: Boolean,
    val locHash: String?,
    val trafficUsed: Long,
    val trafficMax: Long, // -1 = unlimited
    val alc: List<String>,
) {
    val unlimited: Boolean get() = trafficMax < 0
}

data class ProxyCreds(val username: String, val password: String)
data class ProxyHost(val hostname: String, val weight: Int)
data class DataCenter(val id: Int, val city: String, val nick: String, val proOnly: Boolean, val hosts: List<ProxyHost>) {
    val displayName: String get() = if (nick.isNotEmpty()) "$city – $nick" else city
    val tunnelHostnames: List<String>
        get() = hosts.sortedByDescending { it.weight }.take(MAX_TUNNEL_HOSTS).map { it.hostname }
}
data class Location(val id: Int, val name: String, val countryCode: String, val premiumOnly: Boolean, val datacenters: List<DataCenter>)

private fun md5Hex(s: String): String =
    MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

private fun sha256Hex(s: String): String =
    MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

fun clientAuthHash(t: Long) = md5Hex(CLIENT_AUTH_SALT + t)
fun secureTokenSignature(token: String?) = sha256Hex((token ?: "") + SECURE_TOKEN_SALT)

private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

fun signedPath(path: String, t: Long, authenticated: Boolean, extra: Map<String, String> = emptyMap()): String {
    val sb = StringBuilder("$path?platform=chrome&time=$t")
    if (!authenticated) sb.append("&client_auth_hash=").append(clientAuthHash(t))
    for ((k, v) in extra) sb.append("&").append(enc(k)).append("=").append(enc(v))
    return sb.toString()
}

private fun JSONObject.optIntOr(key: String, def: Int): Int =
    if (has(key) && !isNull(key)) optString(key).toDoubleOrNull()?.toInt() ?: optInt(key, def) else def

class WindscribeApi(
    private val now: () -> Long = { System.currentTimeMillis() / 1000 },
) {
    /** Domain that last worked; persisted by the caller if you want it across launches. */
    var workingDomain: String? = null

    fun requestAuthToken(username: String, password: String): AuthToken {
        val data = call("POST", { signedPath("AuthToken/login", it, false) },
            JSONObject().put("username", username).put("password", password))
        val d = data as? JSONObject ?: JSONObject()
        val cap = d.optJSONObject("captcha")
        val captcha = if (cap != null && cap.optString("background").isNotEmpty() && cap.optString("slider").isNotEmpty())
            Captcha(cap.optInt("top", 0), cap.getString("background"), cap.getString("slider")) else null
        return AuthToken(d.optString("token").ifEmpty { null }, captcha)
    }

    /** trailX/trailY: the drag path of the captcha slider, as the Windows app records it. */
    fun createSession(
        username: String,
        password: String,
        secureToken: String?,
        captchaSolution: Int? = null,
        trailX: List<Int>? = null,
        trailY: List<Int>? = null,
        twoFactor: String? = null,
    ): Session {
        val body = JSONObject().put("username", username).put("password", password).put("session_type_id", 2)
        if (!secureToken.isNullOrEmpty()) {
            body.put("secure_token", secureToken).put("secure_token_sig", secureTokenSignature(secureToken))
        }
        if (captchaSolution != null) body.put("captcha_solution", captchaSolution)
        if (trailX != null && trailY != null) {
            body.put("captcha_trail", JSONObject()
                .put("x", JSONArray(trailX)).put("y", JSONArray(trailY)))
        }
        if (!twoFactor.isNullOrEmpty()) body.put("2fa_code", twoFactor)
        return parseSession(call("POST", { signedPath("Session", it, false) }, body) as JSONObject)
    }

    fun getSession(hash: String): Session {
        val s = parseSession(call("GET", { signedPath("Session", it, true) }, null, bearer = hash) as JSONObject)
        return if (s.sessionAuthHash.isEmpty()) s.copy(sessionAuthHash = hash) else s
    }

    fun deleteSession(hash: String) {
        try {
            call("DELETE", { signedPath("Session", it, true) }, JSONObject().put("session_type_id", 2), bearer = hash)
        } catch (_: ApiException) { /* already gone */ }
    }

    fun getServerCredentials(hash: String): ProxyCreds {
        val d = call("GET", { signedPath("ServerCredentials", it, true) }, null, bearer = hash) as JSONObject
        val u = d.optString("username"); val p = d.optString("password")
        if (u.isEmpty() || p.isEmpty()) throw ApiException("ServerCredentials response had no username/password.")
        fun dec(s: String) = String(Base64.decode(s, Base64.DEFAULT), Charsets.UTF_8)
        return ProxyCreds(dec(u), dec(p))
    }

    fun getServerList(session: Session): List<Location> {
        val loc = session.locHash ?: throw ApiException("No loc_hash in session; sign in again.")
        var path = "serverlist/chrome/${if (session.isPremium) 1 else 0}/$loc"
        if (session.alc.isNotEmpty()) path += "?alc=" + session.alc.joinToString(",")
        return parseServerList(call("GET", { path }, null, assets = true) as JSONArray)
    }

    // ---------- transport ----------

    private fun call(
        method: String,
        pathFactory: (Long) -> String,
        body: JSONObject?,
        bearer: String? = null,
        assets: Boolean = false,
    ): Any {
        val candidates = buildList {
            workingDomain?.let { add(it) }
            STATIC_DOMAINS.filter { it != workingDomain }.forEach { add(it) }
        }
        var last: Exception? = null
        for (domain in candidates) {
            try {
                return sendOnce(domain, method, pathFactory, body, bearer, assets)
            } catch (e: ApiException) {
                throw e // the API answered: don't retry elsewhere
            } catch (e: Exception) {
                last = e
            }
        }
        throw NetworkException("Can't reach the Windscribe API (all domains failed): ${last?.message}")
    }

    private fun sendOnce(
        domain: String,
        method: String,
        pathFactory: (Long) -> String,
        body: JSONObject?,
        bearer: String?,
        assets: Boolean,
    ): Any {
        val host = (if (assets) "assets." else "api.") + domain
        val url = URL("https://$host/${pathFactory(now())}")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15_000
            readTimeout = 15_000
            setRequestProperty("User-Agent", USER_AGENT)
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "text/plain;charset=UTF-8")
            }
            if (!bearer.isNullOrEmpty()) setRequestProperty("Authorization", "Bearer $bearer")
        }
        try {
            if (body != null) conn.outputStream.use { it.write(body.toString().toByteArray()) }
            val status = conn.responseCode
            val stream = if (status >= 400) conn.errorStream else conn.inputStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
            val parsed: Any = try {
                if (text.trimStart().startsWith("[")) JSONArray(text) else JSONObject(text)
            } catch (e: Exception) {
                if (status >= 500) throw NetworkException("HTTP $status from $host")
                throw ApiException("Unexpected response from $host (HTTP $status)")
            }
            if (parsed is JSONObject && parsed.has("errorCode") && !parsed.isNull("errorCode")) {
                throw ApiException(parsed.optString("errorMessage", "Unknown error"), parsed.optString("errorCode"))
            }
            workingDomain = domain
            if (parsed is JSONObject && parsed.has("data")) return parsed.get("data")
            if (status >= 400) throw ApiException("HTTP $status from $host")
            return parsed
        } finally {
            conn.disconnect()
        }
    }

    // ---------- parsing ----------

    private fun parseSession(d: JSONObject): Session {
        val alc = d.optJSONArray("alc")
        return Session(
            sessionAuthHash = d.optString("session_auth_hash"),
            username = d.optString("username"),
            isPremium = d.optIntOr("is_premium", 0) != 0,
            locHash = d.optString("loc_hash").ifEmpty { null },
            trafficUsed = d.optIntOr("traffic_used", 0).toLong(),
            trafficMax = d.optIntOr("traffic_max", -1).toLong(),
            alc = (0 until (alc?.length() ?: 0)).mapNotNull { alc!!.optString(it).ifEmpty { null } },
        )
    }

    private fun parseServerList(arr: JSONArray): List<Location> {
        val out = mutableListOf<Location>()
        for (i in 0 until arr.length()) {
            val loc = arr.optJSONObject(i) ?: continue
            val groups = loc.optJSONArray("groups") ?: continue
            val dcs = mutableListOf<DataCenter>()
            for (g in 0 until groups.length()) {
                val grp = groups.optJSONObject(g) ?: continue
                val hostsArr = grp.optJSONArray("hosts") ?: continue
                val hosts = mutableListOf<ProxyHost>()
                for (h in 0 until hostsArr.length()) {
                    val ho = hostsArr.optJSONObject(h) ?: continue
                    val hn = ho.optString("hostname").trim()
                    if (hn.isNotEmpty()) hosts.add(ProxyHost(hn, ho.optIntOr("weight", 1).takeIf { it > 0 } ?: 1))
                }
                if (hosts.isEmpty()) continue // empty / offline data center
                dcs.add(DataCenter(grp.optIntOr("id", 0), grp.optString("city"), grp.optString("nick"),
                    grp.optIntOr("pro", 0) != 0, hosts))
            }
            if (dcs.isEmpty()) continue
            out.add(Location(loc.optIntOr("id", 0), loc.optString("name"), loc.optString("country_code"),
                loc.optIntOr("premium_only", 0) != 0, dcs))
        }
        return out.sortedBy { it.name.lowercase() }
    }
}
