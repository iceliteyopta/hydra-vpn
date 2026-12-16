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
    val bypassRussianApps: Boolean = false,
    val regionalSites: Boolean = true,
    val profileId: Long = 0L,
    val book: HydraRuleBook = HydraRuleBook(),
    val vpnServices: Boolean = true,
) {
    fun androidExclusions(ownPackage: String): Set<String> = outsideApps - vpnApps - directApps - ownPackage

    internal fun assignedApps(): Set<String> {
        val explicit = book.rules.filter { it.enabled && it.kind == "package_name" }.flatMap { it.values }.toSet()
        return vpnApps + directApps + outsideApps + explicit
    }

    internal fun protectedApps(): Set<String> =
        if (mode == "ru" && profileId > 0) book.protectedApps - assignedApps() else emptySet()

    fun presetCandidates(): Set<String> {
        if (mode != "ru" || !bypassRussianApps) return emptySet()
        return russianApps - assignedApps() - protectedApps()
    }

    internal fun confirmedExclusions(lookup: (String) -> String?): Set<String> {
        if (mode != "ru" || profileId <= 0 || book.discoveredApps.isEmpty()) return emptySet()
        val reserved = assignedApps() + presetCandidates() + protectedApps()
        return book.discoveredApps.filter { (id, signer) ->
            id !in reserved && signer.isNotBlank() && lookup(id) == signer
        }.keys
    }

    internal fun withDiscovery(chosen: Map<String, String>, available: Map<String, String>,
                               protected: Set<String> = book.protectedApps): HydraSmartPolicy {
        if (profileId <= 0 || (chosen == book.discoveredApps && protected == book.protectedApps)) return this
        // Only a new, still-visible selection can turn on Hydra mode. Reviewing or clearing cannot.
        val confirmed = chosen.filter { (id, signer) ->
            id !in protected && signer.isNotBlank() && (signer == book.discoveredApps[id] || signer == available[id])
        }
        val added = confirmed.any { (id, signer) -> book.discoveredApps[id] != signer }
        return copy(mode = if (added) "ru" else mode,
            book = book.copy(discoveredApps = confirmed, protectedApps = protected))
    }

    fun json(): JSONObject = JSONObject().put("mode", mode)
        .put("vpnApps", JSONArray(vpnApps.sorted())).put("directApps", JSONArray((directApps - vpnApps).sorted()))
        .put("selectedApps", JSONArray(selectedApps.sorted())).put("outsideApps", JSONArray((outsideApps - vpnApps - directApps).sorted()))
        .put("bypassRussianApps", bypassRussianApps).put("regionalSites", regionalSites)
        .put("vpnServices", vpnServices)

    companion object {
        fun read(data: JSONObject, profileId: Long): HydraSmartPolicy {
            fun apps(key: String) = data.getJSONArray(key).let { a -> (0 until a.length()).mapTo(mutableSetOf(), a::getString) }
            val vpn = apps("vpnApps")
            val direct = apps("directApps") - vpn
            val book = data.optJSONObject("profiles")?.optJSONObject(profileId.toString())
            return HydraSmartPolicy(data.getString("mode").also { require(it in setOf("profile", "ru", "selective")) },
                vpn, direct, apps("selectedApps"), if (data.has("outsideApps")) apps("outsideApps") - vpn - direct else emptySet(),
                data.optBoolean("bypassRussianApps", false), data.optBoolean("regionalSites", true),
                profileId, book?.let(HydraRuleBook::read) ?: HydraRuleBook(), data.optBoolean("vpnServices", true))
        }
    }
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
        val viaVpn = policy.vpnApps + policy.protectedApps()
        appendApps(rules, viaVpn, key, vpn)
        appendApps(rules, policy.directApps - policy.vpnApps, key, direct)
        if (viaVpn.isNotEmpty()) {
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

    fun tunnels(config: JSONObject): List<String> {
        val entries = routes(config.optJSONArray("outbounds") ?: JSONArray()) +
            routes(config.optJSONArray("endpoints") ?: JSONArray())
        return entries.keys.filter { usesTunnel(it, entries) }
    }

    private fun appendOrdered(
        rules: JSONArray, book: HydraRuleBook, sets: JSONArray, direct: String, dns: Boolean,
        target: (String) -> String,
    ) {
        for (r in book.rules) {
            if (!r.enabled || (dns && r.kind !in listOf("domain", "domain_suffix", "domain_keyword", "geosite", "package_name"))) continue
            val matcher = JSONObject()
            when (r.kind) {
                "geoip", "geosite" -> {
                    val names = r.values.map { value ->
                        val file = r.kind + "-" + value
                        val url = "https://raw.githubusercontent.com/SagerNet/sing-" + r.kind + "/rule-set/" + file + ".srs"
                        val tag = sets.objects().firstOrNull { it.optString("url") == url }?.optString("tag")
                            ?: freeTag("hydra-" + file, routes(sets).keys).also {
                                sets.put(JSONObject().put("type", "remote").put("tag", it).put("format", "binary")
                                    .put("url", url).put("download_detour", direct))
                            }
                        tag
                    }
                    matcher.put("rule_set", JSONArray(names))
                }
                "port" -> matcher.put("port", JSONArray(r.values.map { it.toInt() }))
                else -> matcher.put(r.kind, JSONArray(r.values))
            }
            if (r.target == "block") matcher.put("action", "reject")
            else matcher.put(if (dns) "server" else "outbound", target(r.target))
            rules.put(matcher)
        }
    }

    fun prepare(
        original: String,
        policy: HydraSmartPolicy,
        ownPackage: String,
        catalogHosts: List<String> = emptyList(),
        verifiedHosts: Map<String, Set<String>> = emptyMap(),
        vpnRuleFile: String? = null,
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
        val book = if (regional) policy.book else HydraRuleBook()
        fun outbound(target: String) = when (target) {
            "vpn" -> vpn
            "direct" -> direct
            else -> target.removePrefix("tag:").also {
                require(usesTunnel(it, entries)) { "VPN tunnel missing in routing rules: $it" }
            }
        }
        val geo = if (regional && policy.regionalSites) loadGeo() else null
        if (geo != null) {
            // Match page resources and DNS consistently, even behind a foreign CDN.
            val suffixes = geo.getJSONArray("domain_suffix")
            for (host in listOf("habr.com", "habrastorage.org", "shazoo.ru")) suffixes.put(host)
        }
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
        if (regional) {
            appendAppPolicy(rules, policy, "outbound", vpn, direct)
            appendOrdered(rules, book, route.list("rule_set"), direct, false, ::outbound)
            if (policy.vpnApps.isNotEmpty() || policy.protectedApps().isNotEmpty() || policy.directApps.isNotEmpty() || verifiedHosts.isNotEmpty() ||
                book.rules.any { it.enabled && it.kind == "package_name" }) route.put("find_process", true)
        }
        val vpnSet = if (regional && policy.vpnServices && vpnRuleFile != null) {
            val sets = route.list("rule_set")
            val tag = freeTag("hydra-vpn-services", routes(sets).keys)
            sets.put(JSONObject().put("type", "local").put("tag", tag).put("format", "source").put("path", vpnRuleFile))
            rules.put(rule("rule_set", tag, "outbound", vpn))
            tag
        } else null
        if (geo != null) {
            appendVerifiedHosts(rules, verifiedHosts, "outbound", direct)
            appendDomains(rules, geo, "outbound", direct)
            val addresses = geo.getJSONArray("ip_cidr")
            require(addresses.length() > 0) { "Russian IP list is empty" }
            rules.put(rule("ip_cidr", addresses, "outbound", direct))
        }
        route.put("rules", rules).put("final", outbound(book.fallback))
        configureDns(config, route, policy, geo, vpn, verifiedHosts, book, direct, vpnSet, ::outbound)
        return config.toString()
    }

    private fun configureDns(
        config: JSONObject, route: JSONObject, policy: HydraSmartPolicy, geo: JSONObject?,
        vpn: String, verifiedHosts: Map<String, Set<String>>, book: HydraRuleBook, direct: String,
        vpnSet: String?, outbound: (String) -> String,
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
        fun tunnelResolver(tunnel: String): String {
            val current = routes(servers)
            return (listOf(preferred) + current.keys).firstOrNull { tag ->
                val server = current[tag]
                server?.optString("detour") == tunnel ||
                    (server?.optString("type") == "openvpn" && server.optString("endpoint") == tunnel)
            } ?: freeTag("hydra-vpn-dns", current.keys).also { tag ->
                val original = existing[preferred]
                val server = if (original != null && original.optString("type") in setOf("https", "tls", "tcp")
                    && canReuseDnsHost(original.optString("server"))
                    && original.keys().asSequence().none { it in setOf("bind_interface", "inet4_bind_address", "inet6_bind_address", "network_strategy", "network_type", "fallback_network_type", "routing_mark", "netns") }) {
                    JSONObject(original.toString())
                } else {
                    JSONObject().put("type", "https").put("server", "1.1.1.1")
                }
                servers.put(server.put("tag", tag).put("detour", tunnel))
            }
        }
        val tunnelDns = tunnelResolver(vpn)
        fun resolver(target: String) = if (target == "direct") local else tunnelResolver(outbound(target))
        val previous = dns.list("rules").objects()
        val rules = JSONArray()
        require(previous.none { it.optString("action") in setOf("evaluate", "respond") }) {
            "This profile evaluates DNS responses. Select profile routing to use its DNS policy."
        }
        previous.filter { it.optString("action") in setOf("reject", "predefined", "route-options") }.forEach { rules.put(it) }
        if (policy.mode == "ru") {
            appendAppPolicy(rules, policy, "server", tunnelDns, local)
            appendOrdered(rules, book, route.list("rule_set"), direct, true, ::resolver)
            if (vpnSet != null) rules.put(rule("rule_set", vpnSet, "server", tunnelDns))
        }
        if (geo != null) {
            appendVerifiedHosts(rules, verifiedHosts, "server", local)
            appendDomains(rules, geo, "server", local)
            // A shared CDN address can serve unrelated hosts. Use the name from this connection.
            dns.put("reverse_mapping", false)
        }
        dns.put("rules", rules).put("final", resolver(book.fallback))
    }
}
