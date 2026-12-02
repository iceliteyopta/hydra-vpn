import io.nekohasekai.sfa.bg.HydraRelays
import io.nekohasekai.sfa.compose.screen.settings.setRuleSetRoute
import org.json.JSONObject

private fun checkRelayConfig() {
    val profile = """{
        "route":{"auto_detect_interface":true},
        "outbounds":[
            {"type":"hysteria2","tag":"Media","server":"origin.example","server_ports":["3200:3400"],"tls":{"enabled":true}},
            {"type":"direct","tag":"Media · relay"}
        ],
        "endpoints":[{"tag":"Media · primary"}]
    }"""
    val relay = HydraRelays.Relay("relay.example", 4444, true)
    val runtime = HydraRelays.prepare(profile, true) { relay }
    val outbounds = JSONObject(runtime.content).getJSONArray("outbounds")
    val group = outbounds.getJSONObject(0)
    val primary = outbounds.getJSONObject(2)
    val via = outbounds.getJSONObject(3)
    check(group.getString("tag") == "Media" && group.getString("type") == "urltest")
    check(group.getJSONArray("outbounds").toString() == """["Media · primary 2","Media · relay 2"]""")
    check(runtime.owners == mapOf("Media" to "Media", "Media · primary 2" to "Media", "Media · relay 2" to "Media"))
    check(primary.has("server_ports") && primary.getString("server") == "origin.example")
    check(!via.has("server_ports") && via.getInt("server_port") == 4444)
    check(via.getJSONObject("tls").getString("server_name") == "origin.example")
    check(via.getJSONArray("network_type").toString() == """["wifi"]""")
    val fixed = profile.replace("\"auto_detect_interface\":true", "\"default_interface\":\"wlan0\"")
    for (original in listOf(fixed, "{unreadable")) {
        val result = HydraRelays.prepare(original, true) { relay }
        check(result.content == original && result.owners.isEmpty())
    }
    check(HydraRelays.prepare(profile, false) { error("Disabled recovery read relay") }.content == profile)
}

private fun checkDownloadRoutes() {
    val config = JSONObject("""{
        "outbounds":[{"type":"direct","tag":"direct"},{"type":"hysteria2","tag":"VPN"}],
        "http_clients":[{"tag":"first"},{"tag":"private","headers":{"X-Test":"present"},"tls":{"server_name":"example.org"}}],
        "route":{"default_http_client":"private","rule_set":[
            {"type":"remote","http_client":{"version":3,"detour":"old"}},
            {"type":"remote","http_client":"private"},
            {"type":"remote"},
            {"type":"remote","download_detour":"old"},
            {"type":"local","path":"local.srs"}
        ]}
    }""")
    val outbounds = config.getJSONArray("outbounds")
    val sets = config.getJSONObject("route").getJSONArray("rule_set")
    val shared = config.getJSONArray("http_clients").toString()
    setRuleSetRoute(config, "VPN", outbounds)
    check(sets.getJSONObject(0).getJSONObject("http_client").getInt("version") == 3)
    for (index in 0..2) {
        val rule = sets.getJSONObject(index)
        check(rule.getJSONObject("http_client").getString("detour") == "VPN" && !rule.has("download_detour"))
    }
    for (index in 1..2) {
        val client = sets.getJSONObject(index).getJSONObject("http_client")
        check(!client.has("tag") && client.getJSONObject("headers").getString("X-Test") == "present")
        check(client.getJSONObject("tls").getString("server_name") == "example.org")
    }
    check(sets.getJSONObject(3).getString("download_detour") == "VPN")
    check(sets.getJSONObject(4).length() == 2 && config.getJSONArray("http_clients").toString() == shared)
    setRuleSetRoute(config, "direct", outbounds)
    check(!sets.getJSONObject(0).getJSONObject("http_client").has("detour"))
    check(sets.getJSONObject(3).getString("download_detour") == "direct")
}

fun main() {
    checkRelayConfig()
    checkDownloadRoutes()
    println("Hydra relay and rule-set routing checks passed")
}
