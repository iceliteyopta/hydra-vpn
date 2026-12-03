package io.nekohasekai.sfa.bg

import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress

data class HydraSmartPolicy(
    val mode: String = "profile",
    val vpnApps: Set<String> = emptySet(),
    val directApps: Set<String> = emptySet(),
    val selectedApps: Set<String> = emptySet(),
    val outsideApps: Set<String> = emptySet(),
) {
    fun androidExclusions(ownPackage: String): Set<String> = outsideApps - vpnApps - directApps - ownPackage
}

/** Builds a temporary runtime configuration. The user's profile stays on disk in its original form. */
internal object HydraSmartRouting {
    private fun JSONObject.section(key: String) = optJSONObject(key) ?: JSONObject().also { put(key, it) }
    private fun JSONObject.list(key: String) = optJSONArray(key) ?: JSONArray().also { put(key, it) }
    private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }

    private fun freeTag(base: String, used: Set<String>): String {
        if (base !in used) return base
        return generateSequence(2) { it + 1 }.map { "$base $it" }.first { it !in used }
    }

    private fun routes(entries: JSONArray): Map<String, JSONObject> =
        entries.objects().mapIndexed { index, item -> item.optString("tag").ifBlank { index.toString() } to item }.toMap()

    private fun usesTunnel(tag: String, entries: Map<String, JSONObject>, path: Set<String> = emptySet()): Boolean {
        val entry = entries[tag] ?: return false
        if (tag in path) return false
        return when (entry.optString("type")) {
            "selector", "urltest" -> {
                val members = entry.optJSONArray("outbounds") ?: return false
                members.length() > 0 && (0 until members.length()).all {
                    usesTunnel(members.getString(it), entries, path + tag)
                }
            }
            "socks", "http", "shadowsocks", "snell", "vmess", "trojan", "naive", "tor", "ssh",
            "vless", "anytls", "hysteria", "hysteria2", "tuic", "wireguard", "openvpn-client", "openconnect" -> true
            "tailscale" -> entry.optString("exit_node").isNotBlank()
            else -> false
        }
    }

    private fun rule(key: String, value: Any, targetKey: String, target: String) =
        JSONObject().put(key, value).put(targetKey, target)

    private fun appendApps(rules: JSONArray, packages: Set<String>, key: String, target: String) {
        if (packages.isNotEmpty()) rules.put(rule("package_name", JSONArray(packages.sorted()), key, target))
    }

    private fun appendAppPolicy(rules: JSONArray, policy: HydraSmartPolicy, key: String, vpn: String, direct: String) {
        appendApps(rules, policy.vpnApps, key, vpn)
        appendApps(rules, policy.directApps - policy.vpnApps, key, direct)
        if (policy.vpnApps.isNotEmpty()) {
            // An unidentifiable Android socket might belong to an app forced through the tunnel.
            rules.put(rule("package_name_regex", ".+", key, vpn).put("invert", true))
        }
    }

    private fun appendDomains(rules: JSONArray, geo: JSONObject, key: String, target: String) {
        val listed = JSONObject().put(key, target)
        for (field in listOf("domain_suffix", "domain")) {
            val names = geo.getJSONArray(field)
            if (names.length() > 0) listed.put(field, names)
        }
        require(listed.length() > 1) { "Russian domain list is empty" }
        rules.put(listed)
    }

    private fun appendVerifiedHosts(rules: JSONArray, hostsByPackage: Map<String, Set<String>>, key: String, direct: String) {
        for ((pkg, hosts) in hostsByPackage) {
            if (hosts.isNotEmpty()) rules.put(rule("package_name", pkg, key, direct).put("domain", JSONArray(hosts.sorted())))
        }
    }

    private fun canReuseDnsHost(raw: String): Boolean {
        val host = raw.lowercase().trimEnd('.').removeSurrounding("[", "]")
        if (':' !in host && !host.all { it.isDigit() || it == '.' }) {
            return '.' in host && listOf(".local", ".localhost", ".localdomain", ".lan", ".internal", ".home.arpa").none(host::endsWith)
        }
        if (host.isEmpty() || '%' in host) return false
        val ip = runCatching { InetAddress.getByName(host) }.getOrNull() ?: return false
        val bytes = ip.address
        return !ip.isAnyLocalAddress && !ip.isLoopbackAddress && !ip.isLinkLocalAddress && !ip.isSiteLocalAddress &&
            !ip.isMulticastAddress && !(bytes.size == 16 && (bytes[0].toInt() and 0xfe) == 0xfc) &&
            !(bytes.size == 4 && bytes[0].toInt() == 100 && (bytes[1].toInt() and 0xc0) == 0x40)
    }

    fun prepare(
        original: String,
        policy: HydraSmartPolicy,
        ownPackage: String,
        catalogHosts: List<String> = emptyList(),
        verifiedHosts: Map<String, Set<String>> = emptyMap(),
        loadGeo: () -> JSONObject,
    ): String {
        if (policy.mode == "profile") return original
        val regional = policy.mode == "ru"
        require(regional || policy.mode == "selective") { "Unknown routing mode" }
        val config = JSONObject(original)
        val tun = config.list("inbounds").objects().singleOrNull { it.optString("type") == "tun" }
        require(tun != null && tun.optBoolean("auto_route")) { "Smart routing requires an Android VPN (TUN) profile with auto_route" }
        for (field in listOf("include_package", "exclude_package", "route_address", "route_address_set",
            "route_exclude_address", "route_exclude_address_set", "inet4_route_address", "inet6_route_address",
            "inet4_route_exclude_address", "inet6_route_exclude_address")) tun.remove(field)
        tun.put("dns_mode", "hijack")
        if (regional) {
            val excluded = policy.androidExclusions(ownPackage)
            if (excluded.isNotEmpty()) tun.put("exclude_package", JSONArray(excluded.sorted()))
        } else {
            // An empty Android allowlist captures every app. Hydra's own UID is always present.
            tun.put("include_package", JSONArray((policy.selectedApps + ownPackage).sorted()))
        }

        val outbounds = config.list("outbounds")
        val entries = routes(outbounds) + routes(config.optJSONArray("endpoints") ?: JSONArray())
        val route = config.section("route")
        val vpn = (listOf(route.optString("final")) + entries.keys).firstOrNull { usesTunnel(it, entries) }
        require(vpn != null) { "Add a VPN tunnel to the active profile to enable smart routing" }
        val direct = entries.entries.firstOrNull { (_, entry) ->
            entry.optString("type") == "direct" && entry.keys().asSequence().all { it == "type" || it == "tag" }
        }?.key ?: freeTag("hydra-direct", entries.keys).also {
            outbounds.put(JSONObject().put("type", "direct").put("tag", it))
        }
        val geo = if (regional) loadGeo() else null
        if (geo != null && catalogHosts.isNotEmpty()) {
            val exact = geo.getJSONArray("domain")
            val names = (0 until exact.length()).mapTo(linkedSetOf(), exact::getString)
            names.addAll(catalogHosts)
            geo.put("domain", JSONArray(names.toList()))
        }
        val source = route.list("rules").objects()
        val rules = JSONArray()
        if (source.none { it.optString("action") == "sniff" && it.length() == 1 }) {
            rules.put(JSONObject().put("action", "sniff"))
        }
        for (entry in source) {
            when (entry.optString("action", "route")) {
                "route" -> if (entries[entry.optString("outbound")]?.optString("type") == "block") rules.put(entry)
                "bypass" -> Unit
                "resolve" -> {
                    entry.remove("server")
                    rules.put(entry)
                }
                else -> rules.put(entry)
            }
        }
        if (source.none { it.optString("action") == "hijack-dns" &&
                (it.opt("protocol") == "dns" || it.optJSONArray("protocol")?.let { p -> p.length() == 1 && p.optString(0) == "dns" } == true) && it.length() == 2 }) {
            rules.put(JSONObject().put("protocol", "dns").put("action", "hijack-dns"))
        }
        if (geo != null) {
            appendAppPolicy(rules, policy, "outbound", vpn, direct)
            appendVerifiedHosts(rules, verifiedHosts, "outbound", direct)
            appendDomains(rules, geo, "outbound", direct)
            val addresses = geo.getJSONArray("ip_cidr")
            require(addresses.length() > 0) { "Russian IP list is empty" }
            rules.put(rule("ip_cidr", addresses, "outbound", direct))
            if (policy.vpnApps.isNotEmpty() || policy.directApps.isNotEmpty() || verifiedHosts.isNotEmpty()) route.put("find_process", true)
        }
        route.put("rules", rules).put("final", vpn)
        configureDns(config, route, policy, geo, vpn, verifiedHosts)
        return config.toString()
    }

    private fun configureDns(
        config: JSONObject, route: JSONObject, policy: HydraSmartPolicy, geo: JSONObject?,
        vpn: String, verifiedHosts: Map<String, Set<String>>,
    ) {
        val dns = config.section("dns")
        val servers = dns.list("servers")
        val existing = routes(servers)
        val local = existing.entries.firstOrNull { (_, s) ->
            s.optString("type") == "local" && s.keys().asSequence().all { it == "type" || it == "tag" }
        }?.key ?: freeTag("hydra-system-dns", existing.keys).also {
            servers.put(JSONObject().put("type", "local").put("tag", it))
        }
        if (!route.has("default_domain_resolver")) route.put("default_domain_resolver", local)
        val preferred = dns.optString("final").ifBlank { existing.keys.firstOrNull().orEmpty() }
        val tunnelDns = (listOf(preferred) + existing.keys).firstOrNull { tag ->
            val server = existing[tag]
            server?.optString("detour") == vpn ||
                (server?.optString("type") == "openvpn" && server.optString("endpoint") == vpn)
        } ?: freeTag("hydra-vpn-dns", existing.keys + local).also { tag ->
            val original = existing[preferred]
            val server = if (original != null && original.optString("type") in setOf("https", "tls", "tcp")
                && canReuseDnsHost(original.optString("server"))
                && original.keys().asSequence().none { it in setOf("bind_interface", "inet4_bind_address", "inet6_bind_address", "network_strategy", "network_type", "fallback_network_type", "routing_mark", "netns") }) {
                JSONObject(original.toString())
            } else {
                JSONObject().put("type", "https").put("server", "1.1.1.1")
            }
            servers.put(server.put("tag", tag).put("detour", vpn))
        }
        val previous = dns.list("rules").objects()
        val rules = JSONArray()
        require(previous.none { it.optString("action") in setOf("evaluate", "respond") }) {
            "This profile evaluates DNS responses. Select profile routing to use its DNS policy."
        }
        previous.filter { it.optString("action") in setOf("reject", "predefined", "route-options") }.forEach { rules.put(it) }
        if (geo != null) {
            appendAppPolicy(rules, policy, "server", tunnelDns, local)
            appendVerifiedHosts(rules, verifiedHosts, "server", local)
            appendDomains(rules, geo, "server", local)
            // A shared CDN address can serve unrelated hosts. Use the name from this connection.
            dns.put("reverse_mapping", false)
        }
        dns.put("rules", rules).put("final", tunnelDns)
    }
}
