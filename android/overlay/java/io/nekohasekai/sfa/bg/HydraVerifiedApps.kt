package io.nekohasekai.sfa.bg

import android.annotation.TargetApi
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.verify.domain.DomainVerificationManager
import android.content.pm.verify.domain.DomainVerificationUserState
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import com.google.common.net.InternetDomainName
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale

internal object HydraVerifiedApps {
    data class App(val id: String, val label: String, val signer: String, val hosts: Set<String>)
    data class Grant(val signer: String, val all: Boolean, val hosts: Set<String>)
    data class Choices(val apps: Map<String, App>, val grants: Map<String, Grant>)

    private val labelPattern = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")
    // Some shared infrastructure providers have not registered every CDN zone in the private PSL.
    private val shared = setOf("akamai.net", "akamaihd.net", "akamaiedge.net", "edgekey.net",
        "edgesuite.net", "fastly.net", "cloudflare.net", "cloudflare.com", "googleapis.com",
        "googleusercontent.com", "gstatic.com", "amazonaws.com", "cloudfront.net", "azureedge.net",
        "doubleclick.net")

    internal fun exactHost(raw: String): String? {
        if (raw.any { it.code > 127 }) return null
        val host = raw.lowercase(Locale.ROOT).removeSuffix(".")
        if (host.length > 253 || !host.split('.').all(labelPattern::matches)) return null
        val parsed = try { InternetDomainName.from(host) } catch (_: IllegalArgumentException) { return null }
        if (!parsed.isUnderRegistrySuffix || parsed.publicSuffix() != parsed.registrySuffix()) return null
        if (shared.any { host == it || host.endsWith(".$it") }) return null
        return host
    }

    internal fun verifiedHosts(states: Map<String, Int>): Set<String> {
        val hosts = sortedSetOf<String>()
        // Android ArrayMap reuses one mutable Map.Entry while iterating. Copy each host immediately.
        for ((host, state) in states) {
            if (state == DomainVerificationUserState.DOMAIN_STATE_VERIFIED) exactHost(host)?.let(hosts::add)
        }
        return hosts
    }

    // Input is already restricted to Android-verified, exact, non-shared hosts.
    private fun isRegional(host: String, catalog: Set<String>) =
        host.endsWith(".ru") || host.endsWith(".xn--p1ai") || host in catalog

    internal fun regionalHost(hosts: Set<String>, catalog: Set<String>): String? =
        hosts.firstOrNull { isRegional(it, catalog) }

    enum class Signal { LISTED, VERIFIED, CORROBORATED, MIXED, DECLARED, RUSTORE, PACKAGE, CYRILLIC, PROTECTED, OTHER }
    data class Reason(val signal: Signal, val host: String? = null) {
        val automatic get() = signal == Signal.LISTED || signal == Signal.VERIFIED || signal == Signal.CORROBORATED
    }

    // These rules can only keep an app in the tunnel. A catalog update cannot override them.
    private val protectedPackages = setOf(
        "org.telegram", "org.thunderdog.challegram", "org.forkclient.messenger", "tw.nekomimi.nekogram",
        "com.exteragram", "com.cool2645.nekolite", "it.owlgram.android", "com.openai", "com.anthropic",
        "com.google.android.youtube", "com.google.android.apps.youtube", "com.google.android.apps.bard",
        "com.google.android.apps.gemini", "app.revanced", "com.vanced.android", "org.schabi.newpipe",
        "com.instagram", "com.facebook", "com.whatsapp", "com.twitter", "com.discord", "org.thoughtcrime.securesms",
        "com.zhiliaoapp.musically", "com.reddit.frontpage", "ai.perplexity.app", "ai.x.grok"
    )
    private val protectedBrands = listOf("telegram", "телеграм", "challegram", "nekogram", "exteragram",
        "ayugram", "cherrygram", "plusmessenger", "youtube", "ютуб", "ютьюб", "newpipe", "revanced",
        "chatgpt", "чатgpt", "чатгпт", "openai", "whatsapp", "instagram", "discord")
    private val protectedDomains = setOf("t.me", "telegram.me", "telegram.org", "telegram.dog", "telegra.ph",
        "youtube.com", "youtube.ru", "youtu.be", "youtube-nocookie.com", "chatgpt.com", "openai.com",
        "claude.ai", "gemini.google.com", "instagram.com", "whatsapp.com", "discord.com")

    private fun protected(id: String, label: String, hosts: Set<String>): Boolean {
        val pkg = id.lowercase(Locale.ROOT)
        if (protectedPackages.any { pkg == it || pkg.startsWith("$it.") }) return true
        val name = label.lowercase(Locale.ROOT).filter(Char::isLetterOrDigit)
        val compactId = pkg.filter(Char::isLetterOrDigit)
        if (protectedBrands.any { it in name || it in compactId }) return true
        return hosts.any { raw ->
            val host = raw.lowercase(Locale.ROOT).removeSuffix(".")
            protectedDomains.any { host == it || host.endsWith(".$it") }
        }
    }

    internal fun reason(id: String, label: String, listed: Set<String>, domains: Set<String>,
                        states: Map<String, Int>, installer: String?, viaVpn: (String) -> Boolean = { false }): Reason {
        if (protected(id, label, states.keys)) return Reason(Signal.PROTECTED)
        val verified = verifiedHosts(states)
        if (verified.any(viaVpn)) return Reason(Signal.PROTECTED)
        if (id in listed) return Reason(Signal.LISTED)
        val regional = regionalHost(verified, domains)
        val hasForeignHost = verified.any { !isRegional(it, domains) }
        if (regional != null) return Reason(if (hasForeignHost) Signal.MIXED else Signal.VERIFIED, regional)
        val declared = states.keys.mapNotNull { exactHost(it.removePrefix("*.")) }.toSortedSet()
        val host = regionalHost(declared, domains)
        val cyrillic = label.count { it in 'А'..'я' || it == 'Ё' || it == 'ё' } >= 3
        // Never bulk-select by language, installer, a package fragment or a declared link alone.
        if (!hasForeignHost && id.startsWith("ru.") && installer == "ru.vk.store" && (cyrillic || host != null))
            return Reason(Signal.CORROBORATED)
        if (host != null) return Reason(Signal.DECLARED, host)
        if (installer == "ru.vk.store") return Reason(Signal.RUSTORE)
        if (id.split('.').any { it == "ru" }) return Reason(Signal.PACKAGE)
        if (cyrillic) return Reason(Signal.CYRILLIC)
        return Reason(Signal.OTHER)
    }

    @TargetApi(31)
    internal fun linkStates(context: Context, id: String): Map<String, Int> = try {
        context.getSystemService(DomainVerificationManager::class.java)
            ?.getDomainVerificationUserState(id)?.hostToStateMap.orEmpty()
    } catch (_: PackageManager.NameNotFoundException) {
        emptyMap()
    } catch (_: RuntimeException) {
        emptyMap()
    }

    internal fun signerId(certificates: List<ByteArray>): String? {
        if (certificates.isEmpty() || certificates.any { it.isEmpty() }) return null
        val digest = MessageDigest.getInstance("SHA-256")
        return certificates.map { cert ->
            digest.digest(cert).joinToString("") { "%02x".format(Locale.ROOT, it) }
        }.toSortedSet().joinToString("+")
    }

    internal fun effective(app: App?, grant: Grant?): Set<String> {
        if (app == null || grant == null || app.signer != grant.signer) return emptySet()
        return if (grant.all) app.hosts else app.hosts.intersect(grant.hosts)
    }

    @TargetApi(31)
    private fun installed(context: Context, id: String): App? {
        val pm = context.packageManager
        return try {
            val verifier = context.getSystemService(DomainVerificationManager::class.java) ?: return null
            val state = verifier.getDomainVerificationUserState(id) ?: return null
            if (!state.isLinkHandlingAllowed) return null
            val hosts = verifiedHosts(state.hostToStateMap)
            if (hosts.isEmpty()) return null
            val info = pm.getPackageInfo(id, PackageManager.GET_SIGNING_CERTIFICATES)
            val app = info.applicationInfo ?: return null
            // Android reports socket ownership by UID. Two packages sharing it cannot be distinguished.
            if (pm.getPackagesForUid(app.uid)?.singleOrNull() != id) return null
            val certs = info.signingInfo?.apkContentsSigners ?: return null
            val signer = signerId(certs.map { it.toByteArray() }) ?: return null
            // Package replacement changes the Android domain-set identity. Never combine two installs.
            val current = verifier.getDomainVerificationUserState(id) ?: return null
            if (current != state) return null
            App(id, app.loadLabel(pm).toString(), signer, hosts)
        } catch (_: PackageManager.NameNotFoundException) {
            null
        } catch (_: RuntimeException) {
            null
        }
    }

    private fun file(context: Context) = File(context.noBackupFilesDir, "hydra-verified-app-domains.json")

    private fun read(context: Context): Map<String, Grant> {
        val path = file(context)
        try { Os.stat(path.path) } catch (e: ErrnoException) {
            if (e.errno == OsConstants.ENOENT) return emptyMap()
            throw e
        }
        val json = JSONObject(path.readText())
        return json.keys().asSequence().associateWith { id ->
            val item = json.getJSONObject(id)
            val names = item.getJSONArray("hosts")
            Grant(item.getString("signer"), item.getBoolean("all"),
                (0 until names.length()).mapNotNullTo(mutableSetOf()) { exactHost(names.getString(it)) })
        }
    }

    fun routes(context: Context): Map<String, Set<String>> {
        if (Build.VERSION.SDK_INT < 31) return emptyMap()
        val grants = try { read(context) } catch (_: Exception) { return emptyMap() }
        return resolve(grants) { installed(context, it) }
    }

    internal fun resolve(grants: Map<String, Grant>, lookup: (String) -> App?) = buildMap<String, Set<String>> {
        for ((id, grant) in grants) {
            val app = lookup(id) ?: continue
            if (app.id != id) continue
            val hosts = effective(app, grant)
            if (hosts.isNotEmpty()) put(id, hosts)
        }
    }

    fun choices(context: Context): Choices {
        val grants = read(context)
        val apps = if (Build.VERSION.SDK_INT < 31) emptyList() else
            context.packageManager.getInstalledApplications(0).mapNotNull { installed(context, it.packageName) }
        return Choices(apps.associateBy { it.id }, grants)
    }

    @Synchronized
    fun save(context: Context, id: String, previous: Grant?, next: Grant?) {
        val grants = read(context).toMutableMap()
        check(grants[id] == previous || grants[id] == next) { "Settings changed" }
        if (next == null) grants.remove(id) else {
            check(Build.VERSION.SDK_INT >= 31)
            val current = installed(context, id)
            check(current != null && current.signer == next.signer)
            check(next.all || (next.hosts.isNotEmpty() && current.hosts.containsAll(next.hosts)))
            grants[id] = next
        }
        val data = JSONObject()
        for ((key, grant) in grants) {
            data.put(key, JSONObject().put("signer", grant.signer).put("all", grant.all)
                .put("hosts", JSONArray(grant.hosts.sorted())))
        }
        val pending = File.createTempFile("hydra-verified-", ".tmp", context.noBackupFilesDir)
        try {
            FileOutputStream(pending).use { it.write(data.toString().toByteArray(Charsets.UTF_8)); it.fd.sync() }
            Os.rename(pending.path, file(context).path)
        } finally {
            pending.delete()
        }
    }

    class Watcher(private val context: Context, private val changed: () -> Unit) {
        private val handler = Handler(Looper.getMainLooper())
        private var packages = emptySet<String>()
        private val notifyChange = Runnable { changed() }
        private val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                synchronized(this@Watcher) {
                    if (intent.data?.schemeSpecificPart !in packages) return
                    handler.removeCallbacks(notifyChange)
                    handler.postDelayed(notifyChange, 100)
                }
            }
        }

        @Synchronized fun watch(active: Set<String>) {
            if (active.isEmpty()) { stop(); return }
            if (packages.isEmpty()) {
                val filter = IntentFilter(Intent.ACTION_PACKAGE_REMOVED).apply {
                    addAction(Intent.ACTION_PACKAGE_REPLACED)
                    addDataScheme("package")
                }
                if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
                else context.registerReceiver(receiver, filter)
            }
            packages = active.toSet()
        }

        @Synchronized fun stop() {
            handler.removeCallbacks(notifyChange)
            if (packages.isNotEmpty()) context.unregisterReceiver(receiver)
            packages = emptySet()
        }
    }
}
