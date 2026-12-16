import android.content.pm.verify.domain.DomainVerificationUserState
import io.nekohasekai.sfa.bg.HydraVerifiedApps
import io.nekohasekai.sfa.bg.HydraVerifiedApps.Signal

// Model the entry cursor used by Android ArrayMap, which the JVM SDK stub cannot execute.
private fun cursorMap(source: Map<String, Int>): Map<String, Int> = object : AbstractMap<String, Int>() {
    override val entries: Set<Map.Entry<String, Int>> = object : AbstractSet<Map.Entry<String, Int>>() {
        override val size = source.size
        override fun iterator(): Iterator<Map.Entry<String, Int>> {
            val rows = source.entries.iterator()
            return object : Iterator<Map.Entry<String, Int>>, Map.Entry<String, Int> {
                private lateinit var row: Map.Entry<String, Int>
                override val key get() = row.key
                override val value get() = row.value
                override fun hasNext() = rows.hasNext()
                override fun next(): Map.Entry<String, Int> {
                    row = rows.next()
                    return this
                }
            }
        }
    }
}

fun main() {
    val first = "one.example.com"
    val next = "two.example.com"
    val verified = DomainVerificationUserState.DOMAIN_STATE_VERIFIED
    val selected = DomainVerificationUserState.DOMAIN_STATE_SELECTED
    val none = DomainVerificationUserState.DOMAIN_STATE_NONE
    val observed = mapOf("ONE.Example.com." to verified, next to verified,
        "user.example.com" to selected, "pending.example.com" to none)
    check(HydraVerifiedApps.verifiedHosts(observed) == setOf(first, next))
    check(HydraVerifiedApps.verifiedHosts(cursorMap(observed)) == setOf(first, next))
    listOf("*.example.com", "https://example.com", "127.0.0.1", "localhost", "co.uk", "site.invalid",
        "K.example.com", "foo..com", "foo.example.com..", "tenant.github.io", "pages.dev", "tenant.pages.dev",
        "tenant.s3.amazonaws.com", "assets.akamaiedge.net", "tenant.cloudfront.net").forEach {
        check(HydraVerifiedApps.exactHost(it) == null) { "Accepted ineligible domain $it" }
    }
    check(HydraVerifiedApps.exactHost("shop.Example.co.uk") == "shop.example.co.uk")

    val regional = mapOf("Bank.Example.RU." to verified, "fake.ru.attacker.com" to verified,
        "ignored.ru" to selected, "unverified.ru" to none, "shop.xn--p1ai" to verified,
        "www.catalog.com" to verified, "catalog.com" to verified)
    val regionalHosts = HydraVerifiedApps.verifiedHosts(cursorMap(regional))
    check(HydraVerifiedApps.regionalHost(regionalHosts, emptySet()) == "bank.example.ru")
    check(HydraVerifiedApps.regionalHost(regionalHosts - "bank.example.ru", emptySet()) == "shop.xn--p1ai")
    val nonRegional = regionalHosts - setOf("bank.example.ru", "shop.xn--p1ai")
    check(HydraVerifiedApps.regionalHost(nonRegional, emptySet()) == null)
    check(HydraVerifiedApps.regionalHost(nonRegional, setOf("catalog.com")) == "catalog.com")
    check(HydraVerifiedApps.regionalHost(nonRegional - "catalog.com", setOf("catalog.com")) == null)
    println("Verified discovery by Android-verified .ru, .рф and exact catalog hosts only.")
    fun reason(id: String, label: String = "Neutral", installer: String? = null,
               states: Map<String, Int> = emptyMap()) =
        HydraVerifiedApps.reason(id, label, setOf("ru.rzd.pass"), emptySet(), states, installer).signal
    check(reason("ru.rzd.pass") == Signal.LISTED)
    check(reason("ru.rzd.pass.control") == Signal.PACKAGE)
    check(reason("com.control.ru") == Signal.PACKAGE)
    check(reason("com.rustudio.app") == Signal.OTHER)
    check(reason("com.local", installer = "ru.vk.store") == Signal.RUSTORE)
    check(reason("com.local", installer = "ru.vk.store.fake") == Signal.OTHER)
    check(reason("com.local", label = "Доставка") == Signal.CYRILLIC)
    check(reason("com.local", states = mapOf("service.ru" to none)) == Signal.DECLARED)
    check(reason("com.local", states = mapOf("service.ru" to verified)) == Signal.VERIFIED)
    check(reason("com.local", states = mapOf("service.ru.example.org" to verified)) == Signal.OTHER)
    println("Discovery hints, lookalikes and unclassified manual choices passed")

    val protectedClients = listOf("com.google.android.youtube", "com.google.android.apps.youtube.music",
        "com.google.android.youtube.tv", "app.revanced.android.youtube", "org.schabi.newpipe",
        "com.openai.chatgpt", "org.telegram.messenger", "org.telegram.messenger.web",
        "org.thunderdog.challegram", "org.telegram.plus", "tw.nekomimi.nekogram",
        "org.forkclient.messenger", "com.exteragram.messenger", "com.whatsapp", "com.instagram.android")
    fun smart(id: String, title: String, domains: Map<String, Int>, list: Set<String> = emptySet()) =
        HydraVerifiedApps.reason(id, title, list, emptySet(), domains, "ru.vk.store")
    val verifiedRu = mapOf("news.example.ru" to verified)
    check(HydraVerifiedApps.reason("ru.local", "Медиа", setOf("ru.local"), emptySet(), verifiedRu, null)
        { it == "news.example.ru" }.signal == Signal.PROTECTED)
    for (id in protectedClients) {
        val result = smart(id, "Транспорт", verifiedRu, protectedClients.toSet())
        check(result.signal == Signal.PROTECTED && !result.automatic) { id }
    }
    for (title in listOf("YouTube Music", "Chat GPT", "Чат-ГПТ", "Telegram X", "Телеграм", "Ютуб")) {
        check(smart("ru.local.app", title, verifiedRu).signal == Signal.PROTECTED)
    }
    for (domain in listOf("t.me", "web.telegram.org", "youtu.be", "chat.openai.com", "chatgpt.com")) {
        check(smart("ru.local.app", "Доставка", verifiedRu + (domain to none)).signal == Signal.PROTECTED)
    }
    check(smart("ru.rzd.pass", "РЖД", emptyMap(), setOf("ru.rzd.pass")).automatic)
    check(smart("com.local", "Neutral", verifiedRu).automatic)
    check(smart("ru.local", "Доставка", emptyMap()).automatic)
    check(smart("ru.local", "Neutral", mapOf("example.ru" to none)).automatic)
    check(!smart("com.local", "Русский язык", emptyMap()).automatic)
    check(!smart("ru.local", "Neutral", emptyMap()).automatic)
    check(!smart("ru.local", "Доставка", verifiedRu + ("example.com" to verified)).automatic)
    check(!smart("ru.local", "Доставка", mapOf("example.com" to verified)).automatic)
    check(!HydraVerifiedApps.reason("ru.local", "Доставка", emptySet(), emptySet(), emptyMap(), null).automatic)
    println("Smart selection kept protected clients and ambiguous regional signals out of bulk bypass")

    val a = byteArrayOf(1, 2)
    val b = byteArrayOf(3, 4)
    check(HydraVerifiedApps.signerId(listOf(a, b)) == HydraVerifiedApps.signerId(listOf(b, a)))
    check(HydraVerifiedApps.signerId(listOf(a)) != HydraVerifiedApps.signerId(listOf(b)))
    check(HydraVerifiedApps.signerId(emptyList()) == null)
    val app = HydraVerifiedApps.App("app.one", "one", HydraVerifiedApps.signerId(listOf(a))!!, setOf(first))
    val all = HydraVerifiedApps.Grant(app.signer, true, emptySet())
    val specific = HydraVerifiedApps.Grant(app.signer, false, setOf(first))
    val future = app.copy(hosts = setOf(first, next))
    check(HydraVerifiedApps.effective(future, all) == setOf(first, next))
    check(HydraVerifiedApps.effective(future, specific) == setOf(first))
    check(HydraVerifiedApps.effective(app.copy(hosts = setOf(next)), specific).isEmpty())
    check(HydraVerifiedApps.effective(future.copy(signer = HydraVerifiedApps.signerId(listOf(b))!!), all).isEmpty())
    check(HydraVerifiedApps.effective(null, all).isEmpty())
    val other = future.copy(id = "app.other")
    val installed = listOf(other, future).associateBy { it.id }
    check(HydraVerifiedApps.resolve(mapOf(app.id to specific), installed::get) == mapOf(app.id to setOf(first)))
    check(HydraVerifiedApps.resolve(mapOf(app.id to specific)) { other }.isEmpty())
    check(HydraVerifiedApps.resolve(emptyMap(), installed::get).isEmpty())
    println("Android verified domain, package, signer and opt-in checks passed")
}
