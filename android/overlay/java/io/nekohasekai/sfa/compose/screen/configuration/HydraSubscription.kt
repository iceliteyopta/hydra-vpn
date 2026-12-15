package io.nekohasekai.sfa.compose.screen.configuration

import java.io.File
import java.net.URI
import java.net.URLDecoder
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import org.json.JSONArray
import org.json.JSONObject

/** Parse QR and clipboard input before fetching anything. Never use a subscription token as its display name. */
internal object HydraSubscription {
    class Source(val url: String, val host: String, val name: String)

    private fun clean(value: String) = value.trim().removePrefix("\uFEFF").trim()
    private fun decode(value: String) = URLDecoder.decode(value, "UTF-8")

    fun source(input: String): Source? {
        val text = clean(input)
        if (text.isEmpty() || text.length > 8192) return null
        return try {
            val wrapper = URI(text)
            val wrapped = (wrapper.scheme == "sn" && wrapper.host == "subscription") ||
                (wrapper.scheme == "sing-box" && wrapper.host == "import-remote-profile")
            val params = if (wrapped) wrapper.rawQuery.orEmpty().split('&').associate {
                it.substringBefore('=') to decode(it.substringAfter('=', ""))
            } else emptyMap()
            val address = if (wrapped) params["url"] ?: return null else text
            val uri = URI(address)
            if (uri.scheme?.lowercase() !in listOf("https", "http") || uri.rawUserInfo != null ||
                uri.host.isNullOrBlank() || uri.port == 0 || uri.port > 65535) return null
            val label = params["name"] ?: wrapper.fragment ?: uri.fragment
            val name = label?.trim()?.takeIf { it.isNotEmpty() && it.length <= 96 && it.none(Char::isISOControl) }
            Source(address.substringBefore('#'), uri.host, name ?: uri.host)
        } catch (_: Exception) {
            null
        }
    }

    @OptIn(ExperimentalEncodingApi::class)
    private fun decodeList(text: String): String {
        if ("://" in text) return text
        val compact = text.filterNot(Char::isWhitespace).replace('-', '+').replace('_', '/')
        val padded = compact + "=".repeat((4 - compact.length % 4) % 4)
        return clean(Base64.Default.decode(padded).decodeToString(throwOnInvalidSequence = true))
    }

    /** Existing sing-box JSON stays intact. A 3x-ui feed can contain other protocols as well. */
    fun convert(body: String, parse: (String) -> String = HydraImporter::parse): String {
        val text = clean(body)
        if (text.startsWith("{") || text.startsWith("//") || text.startsWith("/*")) {
            require(text != "{}")
            return text
        }
        require(text.length in 1..4_194_304)
        val links = decodeList(text).lineSequence().map(String::trim)
            .filter(HydraImporter::isShareLink).distinct().take(129).toList()
        require(links.size in 1..128)
        // Unsupported transports in a mixed subscription must not hide valid nodes.
        val nodes = links.mapNotNull { link ->
            try {
                link to parse(link)
            } catch (_: IllegalArgumentException) {
                null
            }
        }
        require(nodes.isNotEmpty())
        if (nodes.size == 1) return nodes.first().second
        val config = JSONObject(nodes.first().second)
        val tags = JSONArray()
        val outbounds = JSONArray()
        for ((i, parsed) in nodes.withIndex()) {
            val (link, content) = parsed
            val item = if (i == 0) config else JSONObject(content)
            val node = item.getJSONArray("outbounds").getJSONObject(0)
            val label = runCatching { URI(link).fragment }.getOrNull()?.trim()
                ?.takeIf { it.isNotEmpty() && it.none(Char::isISOControl) } ?: node.getString("server")
            val tag = "${i + 1} · ${label.take(96)}"
            tags.put(tag)
            outbounds.put(node.put("tag", tag))
        }
        outbounds.put(JSONObject().put("type", "selector").put("tag", "VPN")
            .put("outbounds", tags).put("default", tags.getString(0)))
        return config.put("outbounds", outbounds).toString()
    }

    // Same-directory rename leaves the last validated profile intact on interrupted writes.
    fun replaceIfChanged(file: File, content: String): Boolean {
        if (file.exists() && file.readText() == content) return false
        val next = File.createTempFile("hydra-", ".tmp", file.absoluteFile.parentFile)
        try {
            next.writeText(content)
            check(next.renameTo(file))
        } finally {
            next.delete()
        }
        return true
    }
}
