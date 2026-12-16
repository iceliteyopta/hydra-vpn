package io.nekohasekai.sfa.compose.screen.settings

import android.text.format.DateFormat
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import io.nekohasekai.sfa.R
import io.nekohasekai.sfa.bg.CatalogRefresh
import io.nekohasekai.sfa.bg.CatalogKind
import io.nekohasekai.sfa.bg.HydraCatalog
import io.nekohasekai.sfa.bg.VerifiedCatalog
import io.nekohasekai.sfa.compose.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Date

@Composable
internal fun HydraCatalogControl(autoRefresh: Boolean, kind: CatalogKind = CatalogKind.DOMAINS) {
    val context = LocalContext.current.applicationContext
    val vpn = kind == CatalogKind.VPN
    var current by remember { mutableStateOf<VerifiedCatalog?>(null) }
    var result by remember { mutableStateOf<CatalogRefresh?>(null) }
    var checking by remember { mutableStateOf(true) }
    var requests by remember { mutableIntStateOf(0) }
    LaunchedEffect(context, requests, kind) {
        checking = true
        try {
            current = withContext(Dispatchers.IO) { HydraCatalog.info(context, kind) }
            result = if (autoRefresh || requests > 0) HydraCatalog.refreshIfDue(context, force = requests > 0, kind = kind) else null
            // A different process may have completed a refresh while this screen was opening.
            if (result == CatalogRefresh.UPDATED || result == CatalogRefresh.NOT_DUE)
                current = withContext(Dispatchers.IO) { HydraCatalog.info(context, kind) }
        } finally { checking = false }
    }
    val message = when {
        checking -> null
        current == null -> R.string.hydra_catalog_missing
        result == CatalogRefresh.IN_PROGRESS -> R.string.hydra_catalog_busy
        result == CatalogRefresh.FAILED -> R.string.hydra_catalog_failed
        result == CatalogRefresh.UPDATED -> if (vpn) R.string.hydra_vpn_updated else R.string.hydra_catalog_updated
        result == CatalogRefresh.UNCHANGED && requests > 0 -> R.string.hydra_catalog_current
        else -> null
    }
    HydraGlassCard(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            RoutingIcon(Icons.Outlined.Storage)
            Column(Modifier.weight(1f)) {
                Text(stringResource(if (vpn) R.string.hydra_vpn_catalog else R.string.hydra_catalog_title), style = MaterialTheme.typography.titleMedium)
                val catalog = current
                if (catalog != null) {
                    val date = DateFormat.getMediumDateFormat(context).format(Date(catalog.version * 1000))
                    Text(stringResource(R.string.hydra_catalog_version, date, catalog.entries.size),
                        color = HydraMuted, style = MaterialTheme.typography.bodySmall)
                }
                if (message != null) Text(stringResource(message), color = HydraMuted, style = MaterialTheme.typography.bodySmall)
            }
            if (checking) CircularProgressIndicator(Modifier.padding(12.dp).size(20.dp), strokeWidth = 2.dp)
            else IconButton(onClick = { requests++ }) {
                Icon(Icons.Outlined.Refresh, stringResource(if (vpn) R.string.hydra_vpn_refresh else R.string.hydra_catalog_refresh), tint = HydraViolet)
            }
        }
    }
}
