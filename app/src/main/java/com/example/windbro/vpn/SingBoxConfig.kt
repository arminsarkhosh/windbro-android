package com.example.windbro.vpn

/*
 * sing-box config for Android, modelled on config_builder.py.
 * Differences from Windows:
 *  - No auto_route / strict_route / interface_name: Android's VpnService owns the TUN fd.
 *  - No process-name rules: our own app is excluded with VpnService.Builder.addDisallowedApplication.
 *  - No local probe inbound: server pings are done by the app over the normal network.
 */

import org.json.JSONArray
import org.json.JSONObject

const val PROXY_TAG = "proxy"
const val TUN_V4 = "172.19.0.1"
const val TUN_V6 = "fdfe:dcba:9876::1"
const val FAKE_IP_RANGE = "198.18.0.0/15"
private val ALWAYS_REAL_DNS = listOf("msftncsi.com", "msftconnecttest.com")

data class ResolvedHost(val hostname: String, val address: String)

fun parentDomain(host: String): String {
    val labels = host.trim('.').split(".")
    return if (labels.size > 2) labels.takeLast(2).joinToString(".") else host.trim('.')
}

fun buildConfig(hosts: List<ResolvedHost>, username: String, password: String, port: Int = 443): String {
    require(hosts.isNotEmpty()) { "At least one proxy host is required." }

    val outbounds = JSONArray()
    val members = JSONArray()
    hosts.forEachIndexed { i, h ->
        val tag = if (hosts.size == 1) PROXY_TAG else "ws-${i + 1}"
        members.put(tag)
        outbounds.put(JSONObject()
            .put("type", "http").put("tag", tag)
            .put("server", h.address).put("server_port", port)
            .put("username", username).put("password", password)
            // connect by IP, verify the certificate against the host's name
            .put("tls", JSONObject().put("enabled", true).put("server_name", h.hostname))
            .put("connect_timeout", "8s"))
    }
    if (hosts.size > 1) {
        outbounds.put(JSONObject()
            .put("type", "urltest").put("tag", PROXY_TAG).put("outbounds", members)
            .put("url", "https://www.gstatic.com/generate_204").put("interval", "1m")
            .put("tolerance", 150).put("interrupt_exist_connections", true))
    }
    outbounds.put(JSONObject().put("type", "direct").put("tag", "direct"))

    val realDns = (hosts.map { parentDomain(it.hostname) }.toSet() + ALWAYS_REAL_DNS).sorted()
    val dnsRules = JSONArray()
        .put(JSONObject().put("query_type", JSONArray(listOf("AAAA"))).put("action", "predefined").put("rcode", "NOERROR"))
        .put(JSONObject().put("domain_suffix", JSONArray(realDns)).put("action", "route").put("server", "dns-remote"))
        .put(JSONObject().put("query_type", JSONArray(listOf("A"))).put("action", "route")
            .put("server", "dns-fake").put("rewrite_ttl", 60))

    val rules = JSONArray()
        .put(JSONObject().put("action", "sniff"))
        .put(JSONObject().put("protocol", "dns").put("action", "hijack-dns"))
        .put(JSONObject().put("port", 53).put("action", "hijack-dns"))
        .put(JSONObject().put("ip_is_private", true).put("action", "route").put("outbound", "direct"))
        // HTTPS proxies carry TCP only: refuse UDP so nothing leaks (QUIC falls back to TCP)
        .put(JSONObject().put("network", "udp").put("action", "reject"))

    val config = JSONObject()
        .put("log", JSONObject().put("level", "info").put("timestamp", true))
        .put("dns", JSONObject()
            .put("servers", JSONArray()
                .put(JSONObject().put("type", "https").put("tag", "dns-remote")
                    .put("server", "1.1.1.1").put("detour", PROXY_TAG))
                .put(JSONObject().put("type", "fakeip").put("tag", "dns-fake")
                    .put("inet4_range", FAKE_IP_RANGE)))
            .put("rules", dnsRules)
            .put("final", "dns-remote")
            .put("strategy", "ipv4_only"))
        .put("inbounds", JSONArray().put(JSONObject()
            .put("type", "tun").put("tag", "tun-in")
            .put("address", JSONArray(listOf("$TUN_V4/30", "$TUN_V6/126")))
            .put("mtu", 9000)
            .put("stack", "mixed")))
        .put("outbounds", outbounds)
        .put("route", JSONObject()
            .put("rules", rules)
            .put("final", PROXY_TAG)
            .put("auto_detect_interface", true)
            .put("default_domain_resolver", "dns-remote"))
        .put("experimental", JSONObject()
            .put("cache_file", JSONObject().put("enabled", true).put("store_fakeip", true)))

    return config.toString(2)
}
