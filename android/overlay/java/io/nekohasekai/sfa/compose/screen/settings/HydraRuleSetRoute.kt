package io.nekohasekai.sfa.compose.screen.settings

import org.json.JSONArray
import org.json.JSONObject

internal fun setRuleSetRoute(config: JSONObject, tag: String, outbounds: JSONArray) {
    val route = config.getJSONObject("route")
    val sets = route.getJSONArray("rule_set")
    val clients = config.optJSONArray("http_clients") ?: JSONArray()
    val shared = (0 until clients.length()).mapNotNull(clients::optJSONObject).associateBy { it.optString("tag") }
    val defaultClient = route.optString("default_http_client").ifBlank { shared.keys.firstOrNull().orEmpty() }
    val direct = (0 until outbounds.length()).mapNotNull(outbounds::optJSONObject).firstOrNull {
        it.optString("tag") == tag && it.optString("type") == "direct" &&
            it.keys().asSequence().all { key -> key == "type" || key == "tag" }
    } != null
    for (i in 0 until sets.length()) {
        val set = sets.optJSONObject(i) ?: continue
        if (set.optString("type") != "remote") continue
        val selected = set.opt("http_client")
        val inherited = selected as? String ?: defaultClient.takeIf { set.optString("download_detour").isBlank() }
        val options = when {
            selected is JSONObject -> selected
            !inherited.isNullOrBlank() -> JSONObject(shared.getValue(inherited).toString()).apply { remove("tag") }
            else -> null
        }
        if (options == null) {
            set.put("download_detour", tag)
        } else {
            // Preserve TLS and headers from the client's original settings without changing other users of a shared client.
            if (direct) options.remove("detour") else options.put("detour", tag)
            set.put("http_client", options)
            set.remove("download_detour")
        }
    }
}
