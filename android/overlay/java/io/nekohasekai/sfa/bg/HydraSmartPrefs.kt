package io.nekohasekai.sfa.bg

import android.content.Context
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
        return HydraSmartPolicy(
            mode = json.getString("mode").also { require(it in setOf("profile", "ru", "selective")) },
            vpnApps = packages("vpnApps"), directApps = packages("directApps"),
            inferRussian = json.getBoolean("inferRussian"),
            selectedApps = packages("selectedApps"),
        )
    }

    fun save(context: Context, policy: HydraSmartPolicy) {
        require(policy.mode in setOf("profile", "ru", "selective"))
        val data = JSONObject().put("mode", policy.mode)
            .put("vpnApps", JSONArray(policy.vpnApps.sorted()))
            .put("directApps", JSONArray((policy.directApps - policy.vpnApps).sorted()))
            .put("selectedApps", JSONArray(policy.selectedApps.sorted()))
            .put("inferRussian", policy.inferRussian).toString().toByteArray(Charsets.UTF_8)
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
