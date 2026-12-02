package io.nekohasekai.sfa.compose.screen.dashboard

import android.app.StatusBarManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Icon
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.widget.Toast
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.nekohasekai.sfa.R
import io.nekohasekai.sfa.bg.HydraSmartPrefs
import io.nekohasekai.sfa.bg.TileService
import io.nekohasekai.sfa.compose.theme.*
import io.nekohasekai.sfa.constant.Status
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext

private data class NetworkReading(val transport: Int = R.string.hydra_diag_unknown, val validated: Int = R.string.hydra_diag_unknown)

// A VPN default can advertise the shared transports of its underlying networks. Other visible
// networks may be idle, so they cannot identify the carrier of a VPN that exposes no transport.
private fun readNetwork(manager: ConnectivityManager): NetworkReading {
    val active = manager.activeNetwork ?: return NetworkReading(R.string.hydra_diag_none)
    val caps = manager.getNetworkCapabilities(active) ?: return NetworkReading()
    val kinds = listOf(
        NetworkCapabilities.TRANSPORT_WIFI to R.string.hydra_diag_wifi,
        NetworkCapabilities.TRANSPORT_CELLULAR to R.string.hydra_diag_cellular,
        NetworkCapabilities.TRANSPORT_ETHERNET to R.string.hydra_diag_ethernet,
        NetworkCapabilities.TRANSPORT_BLUETOOTH to R.string.hydra_diag_bluetooth,
    ).filter { caps.hasTransport(it.first) }
    val transport = when (kinds.size) {
        0 -> R.string.hydra_diag_unknown
        1 -> kinds.first().second
        else -> R.string.hydra_diag_multiple
    }
    val validated = if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) R.string.hydra_diag_yes else R.string.hydra_diag_no
    return NetworkReading(transport, validated)
}

@Composable
fun HydraConnectionTools(status: Status) {
    val context = LocalContext.current
    var open by rememberSaveable { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(onClick = { open = true }, modifier = Modifier.weight(1f)) {
            Text(stringResource(R.string.hydra_diag_title))
        }
        if (Build.VERSION.SDK_INT >= 33) {
            TextButton(onClick = { requestHydraTile(context) }, modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.hydra_tile_add))
            }
        }
    }
    if (!open) return
    val reading by produceState(NetworkReading(), context) {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return@produceState
        callbackFlow<Unit> {
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) { trySend(Unit) }
                override fun onLost(network: Network) { trySend(Unit) }
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) { trySend(Unit) }
            }
            val registered = try { manager.registerDefaultNetworkCallback(callback); true } catch (_: RuntimeException) { false }
            trySend(Unit)
            awaitClose { if (registered) runCatching { manager.unregisterNetworkCallback(callback) } }
        }.conflate().collect {
            value = withContext(Dispatchers.IO) { try { readNetwork(manager) } catch (_: RuntimeException) { NetworkReading() } }
        }
    }
    val mode by produceState(R.string.hydra_diag_unknown, context) {
        value = withContext(Dispatchers.IO) {
            try {
                when (HydraSmartPrefs.read(context).mode) {
                    "profile" -> R.string.hydra_smart_profile
                    "ru" -> R.string.hydra_smart_ru
                    "selective" -> R.string.hydra_smart_selective
                    else -> R.string.hydra_diag_unknown
                }
            } catch (_: Exception) { R.string.hydra_diag_unknown }
        }
    }
    val service = when (status) {
        Status.Started -> R.string.hydra_on
        Status.Stopped -> R.string.hydra_off
        Status.Starting -> R.string.hydra_starting
        Status.Stopping -> R.string.hydra_stopping
    }
    val rows = listOf(
        stringResource(R.string.hydra_diag_service) to stringResource(service),
        stringResource(R.string.hydra_diag_transport) to stringResource(reading.transport),
        stringResource(R.string.hydra_diag_validated) to stringResource(reading.validated),
        stringResource(R.string.hydra_diag_mode) to stringResource(mode),
    )
    AlertDialog(
        onDismissRequest = { open = false }, shape = GlassDialogShape, containerColor = HydraPanel,
        title = { Text(stringResource(R.string.hydra_diag_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                rows.forEach { (label, value) -> Column {
                    Text(label, color = HydraMuted, style = MaterialTheme.typography.labelMedium)
                    Text(value, style = MaterialTheme.typography.bodyLarge)
                } }
            }
        },
        confirmButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.hydra_diag_close)) } },
        dismissButton = { TextButton(onClick = {
            val clipboard = context.getSystemService(ClipboardManager::class.java)
            clipboard?.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.hydra_diag_title),
                rows.joinToString("\n") { (label, value) -> "$label: $value" }))
            if (clipboard != null && Build.VERSION.SDK_INT < 33) Toast.makeText(context, R.string.hydra_diag_copied, Toast.LENGTH_SHORT).show()
        }) { Text(stringResource(R.string.hydra_diag_copy)) } },
    )
}

@RequiresApi(33)
private fun requestHydraTile(context: Context) {
    fun notify(message: Int) { Toast.makeText(context, message, Toast.LENGTH_SHORT).show() }
    val manager = context.getSystemService(StatusBarManager::class.java)
    if (manager == null) { notify(R.string.hydra_tile_unavailable); return }
    try {
        manager.requestAddTileService(ComponentName(context, TileService::class.java),
            context.applicationInfo.loadLabel(context.packageManager), Icon.createWithResource(context, R.drawable.hydra_status),
            context.mainExecutor) { result ->
            notify(when (result) {
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> R.string.hydra_tile_added
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> R.string.hydra_tile_present
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> R.string.hydra_tile_declined
                else -> R.string.hydra_tile_unavailable
            })
        }
    } catch (_: RuntimeException) { notify(R.string.hydra_tile_unavailable) }
}
