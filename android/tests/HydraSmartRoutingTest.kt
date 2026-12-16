import io.nekohasekai.sfa.bg.HydraRule
import io.nekohasekai.sfa.bg.HydraRuleBook
import io.nekohasekai.sfa.bg.HydraSmartPolicy
import io.nekohasekai.sfa.bg.HydraSmartRouting
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

private const val app = "io.github.iceliteyopta.hydra.vpn"
private val base = """
{
  "inbounds":[{"type":"tun","auto_route":true,"address":["172.19.0.1/30","fdfe:dcba:9876::1/126"],
      "exclude_package":["old.app"],"route_exclude_address":["1.1.1.0/24"]}],
  "outbounds":[{"type":"direct","tag":"old-direct","bind_interface":"wlan0"},
               {"type":"socks","tag":"hydra-direct","server":"127.0.0.1","server_port":1024},
               {"type":"selector","tag":"mixed","outbounds":["old-direct","hydra-direct"]},
               {"type":"selector","tag":"VPN","outbounds":["hydra-direct"]}],
  "route":{"final":"VPN","rules":[{"action":"reject","domain":"blocked.test"},
            {"ip_is_private":true,"outbound":"old-direct"}]},
  "dns":{"servers":[{"type":"https","tag":"upstream","server":"9.9.9.9"}],
         "rules":[{"domain":"blocked.test","action":"reject"},{"domain":"old.test","server":"upstream"}],
         "final":"upstream"}
}
""".trimIndent()

private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }
private fun JSONObject.strings(key: String) = getJSONArray(key).let { a -> (0 until a.length()).map(a::getString) }
private fun JSONObject.rules(key: String) = getJSONObject(key).getJSONArray("rules").objects()
private fun prepare(policy: HydraSmartPolicy, profile: String = base, catalog: List<String> = emptyList(),
    verified: Map<String, Set<String>> = emptyMap()): JSONObject =
    JSONObject(HydraSmartRouting.prepare(profile, policy, app, catalog, verified) {
        check(policy.mode == "ru")
        JSONObject(File("android/overlay/assets/hydra-routing/ru.json").readText())
    })

fun main() {
    val original = "// original profile bytes"
    check(HydraSmartRouting.prepare(original, HydraSmartPolicy(), app) { error("unexpected asset read") } == original)

    val settings = HydraSmartPolicy(mode = "ru", vpnApps = setOf("force.vpn"), directApps = setOf("force.direct", "force.vpn"),
        selectedApps = setOf("selected.one"))
    val ru = prepare(settings)
    fun withCatalog(policy: HydraSmartPolicy) = JSONObject(HydraSmartRouting.prepare(base, policy, app,
        vpnRuleFile = "/private/hydra-vpn-rules.json") {
        JSONObject(File("android/overlay/assets/hydra-routing/ru.json").readText())
    })
    val auto = withCatalog(settings.copy(book = HydraRuleBook(
        rules = listOf(HydraRule.parse("domain", "manual.ru", "direct")), fallback = "direct")))
    val serviceSet = auto.getJSONObject("route").getJSONArray("rule_set").objects().single()
    check(serviceSet.getString("type") == "local" && serviceSet.getString("format") == "source")
    for (field in listOf("dns", "route")) {
        val ordered = auto.rules(field)
        val vpnIndex = ordered.indexOfFirst { it.optString("rule_set") == serviceSet.getString("tag") }
        val localIndex = ordered.indexOfFirst { it.has("domain_suffix") }
        val manualIndex = ordered.indexOfFirst { it.optJSONArray("domain")?.optString(0) == "manual.ru" }
        check(manualIndex >= 0 && vpnIndex > manualIndex && localIndex > vpnIndex)
        check(ordered[localIndex].strings("domain_suffix").containsAll(listOf("habr.com", "habrastorage.org", "shazoo.ru")))
        if (field == "route") check(ordered[vpnIndex].getString("outbound") == "VPN")
        else check(ordered[vpnIndex].getString("server") == "hydra-vpn-dns")
        check(withCatalog(settings.copy(vpnServices = false)).rules(field).none { it.has("rule_set") })
        check(withCatalog(settings.copy(mode = "selective")).rules(field).none { it.has("rule_set") })
    }
    check(!HydraSmartPolicy.read(settings.copy(vpnServices = false).json(), 1).vpnServices)
    println("VPN service priorities verified for DNS, web, regional defaults, manual overrides and opt-out")
    val direct = "hydra-direct 2"
    for (field in listOf("route", "dns")) {
        val route = field == "route"
        val key = if (route) "outbound" else "server"
        val bypass = if (route) direct else "hydra-system-dns"
        val tunnel = if (route) "VPN" else "hydra-vpn-dns"
        val rules = ru.rules(field)
        val firstApp = rules.indexOfFirst { it.has("package_name") }
        val denied = rules.indexOfFirst { it.optString("action") == "reject" }
        check(denied in 0 until firstApp)
        check(rules[firstApp].strings("package_name") == listOf("force.vpn") && rules[firstApp].getString(key) == tunnel)
        check(rules[firstApp + 1].strings("package_name") == listOf("force.direct") && rules[firstApp + 1].getString(key) == bypass)
        val unknownOwner = rules[firstApp + 2]
        check(unknownOwner.getString("package_name_regex") == ".+" && unknownOwner.getBoolean("invert") && unknownOwner.getString(key) == tunnel)
        val listed = rules[firstApp + 3]
        check(listOf("ru", "xn--p1ai").all { it in listed.strings("domain_suffix") } && listed.getString(key) == bypass)
        check(rules.none { it.has("hydra_russian_service") })
        check(ru.getJSONObject(field).getString("final") == tunnel)
        if (route) {
            val ip = rules[firstApp + 4]
            check(ip.getString(key) == bypass)
            check(ip.strings("ip_cidr").any { ':' in it } && ip.strings("ip_cidr").any { '.' in it })
        }
    }
    val tun = ru.getJSONArray("inbounds").getJSONObject(0)
    check(!tun.has("include_package") && !tun.has("exclude_package") && !tun.has("route_exclude_address"))
    val outside = settings.copy(outsideApps = setOf("outside.one", app, "force.vpn", "force.direct"))
    val excluded = prepare(outside)
    val exclusionTun = excluded.getJSONArray("inbounds").getJSONObject(0)
    check(!exclusionTun.has("include_package") && exclusionTun.strings("exclude_package") == listOf("outside.one"))
    check(excluded.getJSONObject("route").toString() == ru.getJSONObject("route").toString())
    check(excluded.getJSONObject("dns").toString() == ru.getJSONObject("dns").toString())
    check(HydraSmartRouting.prepare(original, outside.copy(mode = "profile"), app) { error("unexpected asset read") } == original)
    check(ru.getJSONObject("route").getBoolean("find_process") && !ru.getJSONObject("dns").getBoolean("reverse_mapping"))
    check(ru.getJSONObject("dns").getJSONArray("servers").objects().single { it.optString("detour") == "VPN" }.getString("server") == "9.9.9.9")
    for (local in listOf("127.0.0.1", "192.168.1.1", "fd00::1", "localhost", "dns.home.arpa")) {
        val dns = prepare(settings, base.replace("9.9.9.9", local)).getJSONObject("dns")
        check(dns.getJSONArray("servers").objects().single { it.optString("detour") == "VPN" }.getString("server") == "1.1.1.1")
    }

    val enriched = prepare(settings, catalog = listOf("first-party.example"), verified = mapOf("trust.app" to setOf("app-only.example")))
    for (field in listOf("dns", "route")) {
        val rules = enriched.rules(field)
        val associated = rules.single { it.optString("package_name") == "trust.app" }
        val global = rules.single { it.has("domain_suffix") }
        check(associated.strings("domain") == listOf("app-only.example") && !associated.has("domain_suffix"))
        check("app-only.example" !in global.strings("domain") && "first-party.example" in global.strings("domain"))
        check("first-party.example" !in global.strings("domain_suffix"))
        check(rules.indexOf(associated) > rules.indexOfFirst { it.has("package_name_regex") })
    }

    for (selected in listOf(emptySet(), setOf("selected.one"))) {
        val only = prepare(outside.copy(mode = "selective", selectedApps = selected))
        val allowed = only.getJSONArray("inbounds").getJSONObject(0)
        check(allowed.strings("include_package").toSet() == selected + app && !allowed.has("exclude_package"))
        for (field in listOf("dns", "route")) check(only.rules(field).none { it.has("domain_suffix") || it.has("ip_cidr") || it.has("package_name") })
        check(only.getJSONObject("route").getString("final") == "VPN")
    }
    val chosen = prepare(settings, base.replace("\"final\":\"VPN\"", "\"final\":\"mixed\""))
    check(chosen.getJSONObject("route").getString("final") == "hydra-direct")
    val explicitResolver = prepare(settings, base.replace("\"ip_is_private\":true,\"outbound\":\"old-direct\"",
        "\"action\":\"resolve\",\"server\":\"upstream\",\"strategy\":\"prefer_ipv4\""))
    val resolve = explicitResolver.rules("route").single { it.optString("action") == "resolve" }
    check(!resolve.has("server") && resolve.getString("strategy") == "prefer_ipv4")
    check(runCatching { prepare(settings, base.replace("\"auto_route\":true", "\"auto_route\":false")) }.isFailure)
    check(runCatching { prepare(settings, base.replace("\"type\":\"socks\"", "\"type\":\"direct\"")) }.isFailure)
    for (nonVpn in listOf("bridge", "shadowtls", "openvpn-server", "new-type")) {
        check(runCatching { prepare(settings, base.replace("\"type\":\"socks\"", "\"type\":\"$nonVpn\"")) }.isFailure)
    }
    check(runCatching { prepare(settings, base.replace("\"server\":\"upstream\"", "\"action\":\"evaluate\",\"server\":\"upstream\"")) }.isFailure)
    val old = JSONObject("""{"mode":"ru","vpnApps":["ru.rostel"],"directApps":["ru.sberbankmobile"],
        "selectedApps":["selected.one"],"outsideApps":["outside.one"]}""")
    val migrated = HydraSmartPolicy.read(old, 9L)
    check(!migrated.bypassRussianApps && migrated.regionalSites && migrated.book == HydraRuleBook())
    val ordered = HydraRuleBook(listOf(
        HydraRule.parse("domain", "https://TEST.example.org/a,b.example.org", "tag:hydra-direct"),
        HydraRule.parse("domain_suffix", "example.org; test.example.org\nрф", "direct"),
        HydraRule.parse("domain_keyword", "disabled", "vpn", enabled = false),
        HydraRule.parse("port", "1, 65535", "block"),
        HydraRule.parse("ip_cidr", "127.0.0.1,2001:db8::/32", "vpn"),
        HydraRule.parse("package_name", "com.avito.android", "block"),
        HydraRule.parse("geosite", "category-ads-all", "block"),
        HydraRule.parse("geoip", "ru", "direct"),
    ), "direct")
    val custom = migrated.copy(book = ordered, bypassRussianApps = true, regionalSites = false)
    val ids = custom.presetCandidates()
    check("com.idamob.tinkoff.android" in ids && "com.wildberries.ru" in ids)
    check(listOf("ru.rostel","ru.sberbankmobile","com.avito.android","ru.test.app","ru.rostel.clone",app).none { it in ids })
    check(custom.copy(mode = "profile").presetCandidates().isEmpty())
    check(custom.copy(mode = "selective").presetCandidates().isEmpty())
    val saved = custom.json().put("profiles", JSONObject().put("9", ordered.json()))
    check(HydraSmartPolicy.read(JSONObject(saved.toString()), 9) == custom)
    check(HydraSmartPolicy.read(saved, 10).book == HydraRuleBook())
    val confirmed = mapOf("ru.rzd.pass" to "key1", "extra.app" to "key2",
        "com.avito.android" to "key3", "ru.rostel" to "key4", "ru.sberbankmobile" to "key5",
        "outside.one" to "key6", "missing.app" to "key7", "replaced.app" to "old-key")
    val discovery = custom.copy(book = ordered.copy(discoveredApps = confirmed))
    val profile = migrated.copy(mode = "profile")
    val matches = mapOf("extra.app" to "key2", "additional.app" to "new")
    check(profile.withDiscovery(emptyMap(), matches) == profile)
    check(profile.withDiscovery(mapOf("extra.app" to "replaced"), matches) == profile)
    val preview = profile.withDiscovery(mapOf("extra.app" to "key2"), matches)
    check(preview.mode == "ru" && preview.book.discoveredApps == mapOf("extra.app" to "key2"))
    check(profile.book.discoveredApps.isEmpty())
    check(preview.copy(mode = "selective").withDiscovery(emptyMap(), matches).mode == "selective")
    check(preview.withDiscovery(emptyMap(), matches).book.discoveredApps.isEmpty())
    val installed = (confirmed - "missing.app") + ("replaced.app" to "different-key") + ("new.app" to "new-key")
    val lookedUp = mutableSetOf<String>()
    val additional = discovery.confirmedExclusions { id -> lookedUp.add(id); installed[id] }
    check(additional == setOf("extra.app"))
    check(lookedUp == setOf("extra.app", "missing.app", "replaced.app"))
    val withoutPreset = discovery.copy(bypassRussianApps = false)
    check(withoutPreset.confirmedExclusions(installed::get) == setOf("ru.rzd.pass", "extra.app"))
    check(withoutPreset.confirmedExclusions { null }.isEmpty())
    check(withoutPreset.copy(profileId = 0).confirmedExclusions { error("No active profile") }.isEmpty())
    for (mode in listOf("profile", "selective")) {
        check(discovery.copy(mode = mode).confirmedExclusions { error("Inactive discovery") }.isEmpty())
    }
    val store = discovery.json().put("profiles", JSONObject().put("9", discovery.book.json()))
    val restored = HydraSmartPolicy.read(JSONObject(store.toString()), 9)
    check(restored == discovery && HydraSmartPolicy.read(store, 10).book.discoveredApps.isEmpty())
    check(HydraRuleBook.read(ordered.json().apply { remove("discoveredApps") }) == ordered)
    val applied = prepare(discovery.copy(outsideApps = discovery.outsideApps + additional))
    check(applied.getJSONArray("inbounds").getJSONObject(0).strings("exclude_package").toSet() ==
        setOf("extra.app", "outside.one"))
    println("Verified discovery opt-in, per-profile persistence, rule precedence and changed signing keys.")
    val protectedIds = setOf("com.google.android.youtube", "com.openai.chatgpt", "org.telegram.messenger")
    val mixedChoices = protectedIds.associateWith { "key" } + ("extra.app" to "key2")
    val smart = profile.withDiscovery(mixedChoices, mixedChoices, protectedIds)
    check(smart.mode == "ru" && smart.vpnApps == profile.vpnApps)
    check(smart.book.discoveredApps == mapOf("extra.app" to "key2"))
    check(smart.protectedApps() == protectedIds)
    val persistedSmart = smart.json().put("profiles", JSONObject().put("9", smart.book.json()))
    check(HydraSmartPolicy.read(JSONObject(persistedSmart.toString()), 9) == smart)
    check(HydraSmartPolicy.read(persistedSmart, 10).protectedApps().isEmpty())
    check(smart.copy(mode = "selective").protectedApps().isEmpty())
    val overlapping = smart.copy(book = smart.book.copy(discoveredApps = mixedChoices))
    check(overlapping.confirmedExclusions(mixedChoices::get) == setOf("extra.app"))
    check(smart.withDiscovery(emptyMap(), emptyMap(), emptySet()).protectedApps().isEmpty())
    check(smart.copy(outsideApps = protectedIds).protectedApps().isEmpty())
    check(smart.copy(directApps = protectedIds).protectedApps().isEmpty())
    val guarded = prepare(smart.copy(vpnApps = emptySet(), book = smart.book.copy(fallback = "direct")),
        verified = protectedIds.associateWith { setOf("service.ru") })
    for (field in listOf("route", "dns")) {
        val rules = guarded.rules(field)
        val firstPackage = rules.first { it.has("package_name") }
        check(firstPackage.strings("package_name").toSet() == protectedIds)
        check(rules.indexOf(firstPackage) < rules.indexOfFirst { it.has("domain_suffix") })
        if (field == "route") check(firstPackage.getString("outbound") == "VPN")
        else check(firstPackage.getString("server") == "hydra-vpn-dns")
    }
    println("Protected clients use the tunnel and its DNS even with a direct default and Russian hosts")
    val output = prepare(custom)
    check(output.getJSONObject("route").getString("final") == direct)
    check(output.getJSONObject("dns").getString("final") == "hydra-system-dns")
    val route = output.rules("route")
    val dns = output.rules("dns")
    val namedDns = output.getJSONObject("dns").getJSONArray("servers").objects().single { it.optString("detour") == "hydra-direct" }
    for (items in listOf(route, dns)) {
        val first = items.indexOfFirst { it.optJSONArray("domain")?.optString(0) == "test.example.org" }
        check(first >= 0 && items[first + 1].strings("domain_suffix").last() == "xn--p1ai")
        check(items.none { it.has("domain_keyword") })
        check(items.any { it.optString("action") == "reject" && it.optJSONArray("package_name")?.optString(0) == "com.avito.android" })
        check(items.any { it.has("rule_set") && it.optString("action") == "reject" })
        if (items == route) check(items[first].getString("outbound") == "hydra-direct")
        else check(items[first].getString("server") == namedDns.getString("tag"))
    }
    check(route.single { it.has("port") }.getJSONArray("port").getInt(1) == 65535)
    check(route.single { it.has("ip_cidr") }.strings("ip_cidr").first() == "127.0.0.1/32")
    check(dns.none { it.has("port") || it.has("ip_cidr") })
    check(output.getJSONObject("route").getJSONArray("rule_set").length() == 2)
    check(runCatching { prepare(custom.copy(book = ordered.copy(fallback = "tag:missing"))) }.isFailure)
    for ((kind, phrase) in listOf("port" to "65536", "ip_cidr" to "192.168.1.1/33", "ip_cidr" to "abc/7",
        "domain" to "*", "domain_suffix" to ".", "geoip" to "../data", "port" to "0", "package_name" to "ru.*")) {
        check(runCatching { HydraRule.parse(kind, phrase, "direct") }.isFailure)
    }
    println("Verified profile isolation, migration, Russian app preset, ordered rules, tunnel selection and DNS.")
    println("Verified smart modes, Android app exclusions, package precedence, bundled regional data, DNS and profile restoration.")
}
