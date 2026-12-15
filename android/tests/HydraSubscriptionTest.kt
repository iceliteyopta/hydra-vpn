package io.nekohasekai.sfa.compose.screen.configuration

import java.io.File
import java.net.URLEncoder
import java.util.Base64
import org.json.JSONObject

fun main() {
    val sub = HydraSubscription
    val https = "https://vpn.example.org:443/sub/secret?x=1&test=a%2Bb"
    val escaped = URLEncoder.encode(https, "UTF-8")
    check(sub.source(https)?.name == "vpn.example.org")
    check(sub.source(https)?.url == https)
    check(sub.source("sn://subscription?url=$escaped&name=Test+Node")?.name == "Test Node")
    check(sub.source("sn://subscription?url=$escaped&name=Test")?.url == https)
    check(sub.source("sing-box://import-remote-profile?url=$escaped#Name")?.url == https)
    check(sub.source("sing-box://import-remote-profile?url=$escaped#Name")?.name == "Name")
    check(sub.source("file:///data/example") == null)
    check(sub.source("sn://subscription?url=file%3A%2F%2F%2Fetc") == null)
    check(sub.source("https://user:pass@example.com/") == null)
    check(sub.source("https://example.com/\nmore") == null)
    check(sub.source("http://example.org/a#My%20Profile")?.name == "My Profile")

    check(HydraImporter.isShareLink("VLESS://example") && HydraImporter.isShareLink("trojan://example"))
    check(HydraImporter.defaultName("VLESS://example") == "VLESS")
    val a = "hysteria2://dummy@a.example.org:26257?alpn=h3&security=tls&fp=chrome#Node"
    val b = "hy2://dummy@b.example.org#Node"
    val original = """{"outbounds":[{"type":"hysteria2","server":"a.example.org","tag":"VPN"}]}"""
    val parse: (String) -> String = { link ->
        require(link == a || link == b)
        if (link == a) original else original.replace("a.example", "b.example")
    }
    val raw = "\uFEFF$a\r\n"
    val encoded = Base64.getEncoder().encodeToString(raw.toByteArray())
    check(sub.convert(original, parse) == original)
    check(sub.convert(raw, parse) == original)
    check(sub.convert(encoded.chunked(13).joinToString("\r\n"), parse) == original)
    check(sub.convert(Base64.getUrlEncoder().withoutPadding().encodeToString(raw.toByteArray()), parse) == original)
    check(sub.convert("vless://unused\n$a\n$a", parse) == original)
    val multi = JSONObject(sub.convert("$a\n$b", parse)).getJSONArray("outbounds")
    check(multi.length() == 3)
    check(multi.getJSONObject(0).getString("tag") != multi.getJSONObject(1).getString("tag"))
    check(multi.getJSONObject(2).getString("type") == "selector")
    check(multi.getJSONObject(2).getString("default") == multi.getJSONObject(0).getString("tag"))
    val file = File.createTempFile("hydra", ".json")
    try {
        check(sub.replaceIfChanged(file, sub.convert(encoded, parse)))
        check(!sub.replaceIfChanged(file, original))
        for (invalid in listOf("", "{}", "bad base64!", "<html>error</html>", "vless://unavailable", "hy2://broken")) {
            check(runCatching { sub.replaceIfChanged(file, sub.convert(invalid, parse)) }.isFailure)
            check(file.readText() == original)
        }
        check(sub.replaceIfChanged(file, sub.convert(b, parse)))
        check("b.example.org" in file.readText())
    } finally { file.delete() }
    println("Hydra subscriptions: QR, raw/base64, multiple outbounds, rotation and failed refresh passed")
}
