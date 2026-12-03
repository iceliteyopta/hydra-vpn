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
    println("Verified smart modes, Android app exclusions, package precedence, bundled regional data, DNS and profile restoration.")
}
