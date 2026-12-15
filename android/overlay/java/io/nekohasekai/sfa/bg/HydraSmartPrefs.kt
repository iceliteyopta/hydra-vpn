package io.nekohasekai.sfa.bg

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

/** The UI and VPN service may run in different processes. Readers see one whole policy. */
object HydraSmartPrefs {
    private const val filename = "hydra-smart-routing.json"

    fun read(context: Context, profileId: Long = 0L): HydraSmartPolicy {
        val file = File(context.filesDir, filename)
        try {
            Os.stat(file.path)
        } catch (e: ErrnoException) {
            if (e.errno == OsConstants.ENOENT) return HydraSmartPolicy(profileId = profileId)
            throw e
        }
        val policy = HydraSmartPolicy.read(JSONObject(file.readText()), profileId)
        return policy.copy(outsideApps = policy.androidExclusions(context.packageName))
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

    // Resolve package identities after the service starts watching for replacements.
    fun forVpn(context: Context, policy: HydraSmartPolicy): HydraSmartPolicy {
        if (policy.mode != "ru") return policy
        val excluded = (policy.outsideApps + policy.presetCandidates()).filterTo(mutableSetOf()) { id ->
            try {
                canExclude(context, context.packageManager.getPackageInfo(id, 0))
            } catch (_: PackageManager.NameNotFoundException) { false }
            catch (_: RuntimeException) { false }
        }
        val confirmed = HydraAppDiscovery(context).active(policy)
        return policy.copy(outsideApps = excluded + confirmed)
    }

    @Synchronized
    fun save(context: Context, policy: HydraSmartPolicy, replaceBroken: Boolean = false) {
        require(policy.mode in setOf("profile", "ru", "selective"))
        val target = File(context.filesDir, filename)
        val profiles = if (!target.exists() || replaceBroken) JSONObject()
            else JSONObject(target.readText()).optJSONObject("profiles") ?: JSONObject()
        if (policy.profileId > 0) profiles.put(policy.profileId.toString(), policy.book.json())
        val data = policy.copy(outsideApps = policy.androidExclusions(context.packageName)).json()
            .put("profiles", profiles).toString().toByteArray(Charsets.UTF_8)
        val pending = File.createTempFile("hydra-policy-", ".tmp", context.filesDir)
        try {
            FileOutputStream(pending).use { it.write(data); it.fd.sync() }
            Os.rename(pending.path, target.path)
        } finally {
            pending.delete()
        }
    }
}
