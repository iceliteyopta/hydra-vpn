package io.nekohasekai.sfa.bg

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

internal object HydraCatalog {
    private const val base = "hydra-routing/"
    private const val url = "https://raw.githubusercontent.com/iceliteyopta/hydra-vpn/hydra-routing-data/"

    private var vpnStore: HydraCatalogStore? = null

    private fun store(context: Context, kind: CatalogKind): HydraCatalogStore {
        if (kind != CatalogKind.VPN) return createStore(context, kind)
        return synchronized(this) { vpnStore ?: createStore(context, kind).also { vpnStore = it } }
    }

    private fun createStore(context: Context, kind: CatalogKind) = HydraCatalogStore(context.filesDir,
        context.assets.open(base + "catalog-public-key.der").use { it.readCatalogBytes(1024) },
        context.assets.open(base + (if (kind == CatalogKind.APPS) "apps.txt" else kind.filename))
            .use { it.readCatalogBytes(kind.byteLimit) }, kind)

    fun vpnRulePath(context: Context) = store(context, CatalogKind.VPN).vpnRulePath()

    fun info(context: Context, kind: CatalogKind = CatalogKind.DOMAINS): VerifiedCatalog? = try {
        store(context, kind).current()
    } catch (e: Exception) {
        Log.w("HydraCatalog", "No verified supplemental catalog", e)
        null
    }

    fun domains(context: Context): List<String> = info(context)?.entries.orEmpty()

    suspend fun refreshIfDue(context: Context, force: Boolean = false,
        kind: CatalogKind = CatalogKind.DOMAINS): CatalogRefresh = withContext(Dispatchers.IO) {
        try {
            val catalog = store(context, kind)
            val status = catalog.refresh(force, System.currentTimeMillis()) {
                val deadline = System.nanoTime() + 20_000_000_000L
                val conn = URL(url + kind.filename).openConnection() as HttpURLConnection
                try {
                    conn.useCaches = false
                    conn.instanceFollowRedirects = false
                    conn.connectTimeout = 5_000
                    conn.readTimeout = 5_000
                    conn.setRequestProperty("User-Agent", "Hydra-Android")
                    if (conn.responseCode != HttpURLConnection.HTTP_OK) throw IOException("Catalog HTTP ${conn.responseCode}")
                    conn.inputStream.use { input -> input.readCatalogBytes(kind.byteLimit) {
                        if (System.nanoTime() - deadline >= 0) throw IOException("Catalog request timed out")
                    } }
                } finally { conn.disconnect() }
            }
            if (status == CatalogRefresh.UPDATED && kind == CatalogKind.VPN) catalog.vpnRulePath()
            status
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            Log.w("HydraCatalog", "Catalog refresh failed", e)
            CatalogRefresh.FAILED
        }
    }
}
