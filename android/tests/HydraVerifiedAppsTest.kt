import android.content.pm.verify.domain.DomainVerificationUserState
import io.nekohasekai.sfa.bg.HydraVerifiedApps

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
