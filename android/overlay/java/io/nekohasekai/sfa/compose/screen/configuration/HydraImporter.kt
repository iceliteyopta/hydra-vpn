package io.nekohasekai.sfa.compose.screen.configuration

internal object HydraImporter {
    fun isShareLink(link: String): Boolean {
        val text = link.trimStart()
        return text.startsWith("hy2://", ignoreCase = true) || text.startsWith("hysteria2://", ignoreCase = true) ||
            text.startsWith("vless://", ignoreCase = true) || text.startsWith("trojan://", ignoreCase = true)
    }

    fun defaultName(link: String): String = when (link.trimStart().substringBefore(':').lowercase()) {
        "vless" -> "VLESS"
        "trojan" -> "Trojan"
        else -> "Hysteria2"
    }

    fun parse(link: String): String = HydraNativeImporter.parse(link.trim())
}

private object HydraNativeImporter {
    init { System.loadLibrary("hydra_import") }
    @JvmStatic external fun parse(link: String): String
}
