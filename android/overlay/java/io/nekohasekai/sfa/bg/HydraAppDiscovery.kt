package io.nekohasekai.sfa.bg

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.net.VpnService
import android.os.Build
import io.nekohasekai.sfa.bg.HydraVerifiedApps.Reason

/** One local scan. A VPN start only looks up previously approved packages. */
@Suppress("DEPRECATION")
internal class HydraAppDiscovery(private val context: Context) {
    data class Match(val id: String, val label: String, val signer: String, val reason: Reason)
    data class Scan(val apps: List<Match>, val size: Int, val version: Long)

    private val pm = context.packageManager
    private val generalPurpose by lazy {
        // Query Android's local intent resolver. No URL is opened.
        val web = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.invalid"))
            .addCategory(Intent.CATEGORY_BROWSABLE)
        val browsers = pm.queryIntentActivities(web, PackageManager.MATCH_ALL).map { it.activityInfo.packageName }
        val vpns = pm.queryIntentServices(Intent(VpnService.SERVICE_INTERFACE), 0)
            .map { it.serviceInfo.packageName }
        (browsers + vpns).toSet()
    }

    private fun installer(id: String): String? = try {
        if (Build.VERSION.SDK_INT >= 30) pm.getInstallSourceInfo(id).installingPackageName
        else pm.getInstallerPackageName(id)
    } catch (_: PackageManager.NameNotFoundException) {
        null
    } catch (_: RuntimeException) {
        null
    }

    private fun signer(id: String): String? {
        if (id == context.packageName || id in generalPurpose) return null
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES
            else PackageManager.GET_SIGNATURES
        return try {
            val info = pm.getPackageInfo(id, flags)
            val app = info.applicationInfo ?: return null
            if (!app.enabled || app.uid < 10000 || !HydraSmartPrefs.canExclude(context, info)) return null
            val certs = if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners else info.signatures
            HydraVerifiedApps.signerId(certs.orEmpty().map { it.toByteArray() })
        } catch (_: PackageManager.NameNotFoundException) {
            null
        } catch (_: RuntimeException) {
            null
        }
    }

    fun scan(vpnServices: Boolean): Scan {
        val catalog = HydraCatalog.info(context, CatalogKind.APPS)
        val listed = catalog?.entries?.toHashSet() ?: russianApps
        val domains = if (Build.VERSION.SDK_INT >= 31) HydraCatalog.domains(context).toHashSet() else emptySet()
        val vpn = if (vpnServices && Build.VERSION.SDK_INT >= 31) HydraCatalog.info(context, CatalogKind.VPN) else null
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val visible = pm.queryIntentActivities(launcher, 0).mapTo(hashSetOf()) { it.activityInfo.packageName }
        val matches = pm.getInstalledApplications(0).mapNotNull { app ->
            val id = app.packageName
            if (!app.enabled || (app.flags and ApplicationInfo.FLAG_SYSTEM != 0 && id !in visible && id !in listed))
                return@mapNotNull null
            val signature = signer(id) ?: return@mapNotNull null
            val label = runCatching { app.loadLabel(pm).toString() }.getOrDefault(id)
            val states = if (Build.VERSION.SDK_INT >= 31)
                HydraVerifiedApps.linkStates(context, id) else emptyMap()
            val reason = HydraVerifiedApps.reason(id, label, listed, domains, states,
                if (id in listed) null else installer(id)) { host -> vpn?.matchesSuffix(host) == true }
            Match(id, label, signature, reason)
        }.sortedWith(compareBy<Match> { it.reason.signal }.thenBy { it.label.lowercase() }.thenBy { it.id })
        return Scan(matches, listed.size, catalog?.version ?: 0L)
    }

    // User consent is bound to the exact app and signer, never a hint or a future list revision.
    fun active(policy: HydraSmartPolicy): Set<String> {
        if (policy.mode != "ru" || policy.book.discoveredApps.isEmpty()) return emptySet()
        val vpn = if (policy.vpnServices && Build.VERSION.SDK_INT >= 31) HydraCatalog.info(context, CatalogKind.VPN) else null
        return policy.confirmedExclusions { id ->
            try {
                if (vpn != null && Build.VERSION.SDK_INT >= 31 &&
                    HydraVerifiedApps.verifiedHosts(HydraVerifiedApps.linkStates(context, id)).any(vpn::matchesSuffix))
                    null else signer(id)
            } catch (_: RuntimeException) { null }
        }
    }
}
