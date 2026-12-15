package io.nekohasekai.sfa.bg

import org.json.JSONArray
import org.json.JSONObject
import java.net.IDN
import java.net.InetAddress
import java.util.Locale

// Exact Android IDs only. Never infer ownership from a prefix, language or a display name.
// Browsers, system components and general purpose VPN clients are deliberately absent.
internal val russianApps = setOf(
    "ru.rostel", "ru.gosuslugi.auto", "ru.gosuslugi.goskey", "ru.gosuslugi.pos", "ru.gosuslugi.school",
    "ru.altarix.mos.pgu", "ru.mos.app", "ru.mos.ed", "ru.fns.lkfl", "ru.fns.billchecker",
    "ru.sberbankmobile", "ru.sberbank_sbbol", "ru.sberbank.sberkids", "ru.sberbank.investor",
    "ru.alfabank.mobile.android", "com.idamob.tinkoff.android", "ru.vtb24.mobilebanking.android",
    "ru.vtb.invest", "ru.vtb.smb", "ru.raiffeisennews", "ru.rshb.dbo", "ru.gazprombank.android.mobilebank.app",
    "ru.sovcomcard.halva.v1", "ru.nspk.mirpay", "ru.nspk.sbpay", "com.yandex.bank", "ru.ozon.fintech.finance",
    "ru.domclick.mortgage", "ru.rzd.pass", "ru.russianpost.pechkin", "ru.dublgis.dgismobile",
    "ru.yandex.taxi", "ru.yandex.yandexmaps", "ru.yandex.yandexnavi", "ru.yandex.metro", "com.yandex.mobile.drive",
    "ru.yandex.mobile.gasstations", "ru.yandex.music", "ru.yandex.disk", "ru.yandex.mail", "ru.kinopoisk",
    "ru.mail.mailapp", "ru.mail.cloud", "com.vkontakte.android", "com.vk.im", "com.vk.vkvideo", "ru.ok.android",
    "ru.oneme.app", "ru.vk.store", "ru.rutube.app", "com.avito.android", "com.wildberries.ru", "ru.ozon.app.android",
    "ru.beru.android", "ru.cian.main", "ru.lenta.lentochka", "ru.perekrestok.app", "ru.tander.magnit",
    "ru.vkusvill", "ru.foodfox.client", "com.yandex.lavka", "ru.dodopizza.app", "ru.mts.mymts",
    "ru.megafon.mlk", "ru.tele2.mytele2", "ru.beeline.services",
)

data class HydraRule(val kind: String, val values: List<String>, val target: String, val enabled: Boolean = true) {
    fun json(): JSONObject = JSONObject().put("kind", kind).put("values", JSONArray(values))
        .put("target", target).put("enabled", enabled)

    companion object {
        val kinds = listOf("domain_suffix", "domain", "domain_keyword", "ip_cidr", "package_name", "port", "geosite", "geoip")

        fun parse(kind: String, text: String, target: String, enabled: Boolean = true): HydraRule {
            require(kind in kinds && validTarget(target, true))
            val values = text.split(',', ';', '\r', '\n').map { it.trim() }.filter { it.isNotEmpty() }.map { raw ->
                require(raw.length <= 2048 && raw.none { it.isWhitespace() || it.isISOControl() })
                val lower = raw.lowercase(Locale.ROOT)
                when (kind) {
                    "domain", "domain_suffix" -> {
                        val host = lower.removePrefix("https://").removePrefix("http://")
                            .substringBefore('/').substringBefore('?').substringBefore('#').trimEnd('.')
                        val name = if (kind == "domain_suffix") host.removePrefix("*.").removePrefix(".") else host
                        IDN.toASCII(name, IDN.USE_STD3_ASCII_RULES).also {
                            require(it.isNotBlank() && it.length <= 253 && !it.startsWith('.') && !it.endsWith('.'))
                        }
                    }
                    "ip_cidr" -> {
                        val ip = raw.substringBefore('/')
                        val v6 = ':' in ip
                        if (v6) {
                            require(ip.matches(Regex("[0-9a-fA-F:]+")) && InetAddress.getByName(ip).address.size == 16)
                        } else {
                            val parts = ip.split('.')
                            require(parts.size == 4 && parts.all { it.toIntOrNull() in 0..255 && it.toInt().toString() == it })
                        }
                        val bits = if (v6) 128 else 32
                        val prefix = raw.substringAfter('/', bits.toString()).toInt()
                        require(prefix in 0..bits)
                        "$ip/$prefix"
                    }
                    "port" -> raw.toInt().also { require(it in 1..65535) }.toString()
                    "package_name" -> raw.also { require(it.matches(Regex("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+"))) }
                    "geoip", "geosite" -> lower.also { require(it.matches(Regex("[a-z0-9][a-z0-9_@.-]{0,100}"))) }
                    else -> lower
                }
            }.distinct()
            require(values.isNotEmpty())
            return HydraRule(kind, values, target, enabled)
        }

        fun validTarget(value: String, allowBlock: Boolean = false) =
            value == "vpn" || value == "direct" || (allowBlock && value == "block") ||
                (value.startsWith("tag:") && value.length > 4)
    }
}

data class HydraRuleBook(
    val rules: List<HydraRule> = emptyList(),
    val fallback: String = "vpn",
    // Only confirmed packages, bound to the signing certificates seen in the preview.
    val discoveredApps: Map<String, String> = emptyMap(),
    // Local to the profile. A VPN preference never grants a bypass to a replacement app.
    val protectedApps: Set<String> = emptySet(),
) {
    fun json(): JSONObject = JSONObject().put("fallback", fallback).put("rules", JSONArray(rules.map { it.json() }))
        .put("discoveredApps", JSONObject(discoveredApps))
        .put("protectedApps", JSONArray(protectedApps.sorted()))

    companion object {
        fun read(data: JSONObject): HydraRuleBook {
            val entries = data.getJSONArray("rules")
            val fallback = data.getString("fallback")
            require(HydraRule.validTarget(fallback))
            val saved = data.optJSONObject("discoveredApps")
            val confirmed = saved?.keys()?.asSequence()?.associateWith { saved.getString(it) }.orEmpty()
            val protected = data.optJSONArray("protectedApps")?.let { a ->
                (0 until a.length()).mapTo(mutableSetOf(), a::getString)
            }.orEmpty()
            return HydraRuleBook((0 until entries.length()).map { i ->
                val item = entries.getJSONObject(i)
                val values = item.getJSONArray("values")
                HydraRule.parse(item.getString("kind"), (0 until values.length()).joinToString(",") { values.getString(it) },
                    item.getString("target"), item.getBoolean("enabled"))
            }, fallback, confirmed, protected)
        }
    }
}
