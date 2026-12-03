package io.nekohasekai.sfa.bg

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

/** The UI and VPN service may run in different processes. Readers see one whole policy. */
object HydraSmartPrefs {
    private const val filename = "hydra-smart-routing.json"

    fun read(context: Context): HydraSmartPolicy {
        val file = File(context.filesDir, filename)
        try {
            Os.stat(file.path)
        } catch (e: ErrnoException) {
            if (e.errno == OsConstants.ENOENT) return HydraSmartPolicy()
            throw e
        }
        val json = JSONObject(file.readText())
        fun packages(key: String): Set<String> {
            val items = json.getJSONArray(key)
            return (0 until items.length()).mapTo(mutableSetOf()) { items.getString(it) }
        }
        val policy = HydraSmartPolicy(
            mode = json.getString("mode").also { require(it in setOf("profile", "ru", "selective")) },
            vpnApps = packages("vpnApps"), directApps = packages("directApps"),
            selectedApps = packages("selectedApps"),
            outsideApps = if (json.has("outsideApps")) packages("outsideApps") else emptySet(),
        )
        return policy.copy(directApps = policy.directApps - policy.vpnApps, outsideApps = policy.androidExclusions(context.packageName))
    }

    @Suppress("DEPRECATION")
    fun canExclude(context: Context, info: PackageInfo): Boolean {
        val uid = info.applicationInfo?.uid ?: return false
        // Android excludes a UID, so packages using a shared identity cannot be excluded individually.
        if (uid < 0 || uid == context.applicationInfo.uid || info.packageName == context.packageName || info.sharedUserId != null) return false
        return try {
            context.packageManager.getPackagesForUid(uid)?.singleOrNull() == info.packageName
        } catch (_: RuntimeException) { false }
    }

    fun readForVpn(context: Context): HydraSmartPolicy {
        val policy = read(context)
        if (policy.mode != "ru" || policy.outsideApps.isEmpty()) return policy
        val excluded = policy.outsideApps.filterTo(mutableSetOf()) { id ->
            try {
                canExclude(context, context.packageManager.getPackageInfo(id, 0))
            } catch (_: PackageManager.NameNotFoundException) { false }
            catch (_: RuntimeException) { false }
        }
        return policy.copy(outsideApps = excluded)
    }

    fun save(context: Context, policy: HydraSmartPolicy) {
        require(policy.mode in setOf("profile", "ru", "selective"))
        val data = JSONObject().put("mode", policy.mode)
            .put("vpnApps", JSONArray(policy.vpnApps.sorted()))
            .put("directApps", JSONArray((policy.directApps - policy.vpnApps).sorted()))
            .put("selectedApps", JSONArray(policy.selectedApps.sorted()))
            .put("outsideApps", JSONArray(policy.androidExclusions(context.packageName).sorted()))
            .toString().toByteArray(Charsets.UTF_8)
        val target = File(context.filesDir, filename)
        val pending = File.createTempFile("hydra-policy-", ".tmp", context.filesDir)
        try {
            FileOutputStream(pending).use { it.write(data); it.fd.sync() }
            Os.rename(pending.path, target.path)
        } finally {
            pending.delete()
        }
    }
}
