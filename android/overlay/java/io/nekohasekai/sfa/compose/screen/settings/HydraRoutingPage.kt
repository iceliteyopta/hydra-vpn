package io.nekohasekai.sfa.compose.screen.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.nekohasekai.sfa.compose.theme.*

@Composable
internal fun RoutingPage(
    title: String, back: String, dismiss: () -> Unit, enabled: Boolean = true,
    action: String? = null, commit: () -> Unit = {}, canCommit: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(onDismissRequest = { if (enabled) dismiss() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(modifier = Modifier.fillMaxSize(), color = HydraBg, contentColor = HydraText) {
            Box(Modifier.fillMaxSize().hydraBackdrop().safeDrawingPadding().imePadding(), contentAlignment = Alignment.TopCenter) {
                Column(Modifier.widthIn(max = 620.dp).fillMaxSize()) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        IconButton(enabled = enabled, onClick = dismiss) {
                            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = back)
                        }
                        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (action != null) {
                            FilledTonalButton(enabled = enabled && canCommit, onClick = commit,
                                colors = ButtonDefaults.filledTonalButtonColors(containerColor = HydraViolet.copy(alpha = .22f),
                                    contentColor = HydraText)) { Text(action) }
                        }
                    }
                    HorizontalDivider(color = HydraBorder.copy(alpha = .65f))
                    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp), content = content)
                }
            }
        }
    }
}

@Composable
internal fun RoutingIcon(icon: ImageVector) {
    Box(Modifier.size(36.dp).background(HydraViolet.copy(alpha = .13f), RoundedCornerShape(11.dp)),
        contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = null, tint = HydraViolet, modifier = Modifier.size(20.dp))
    }
}

@Composable
internal fun RoutingLink(icon: ImageVector, title: String, subtitle: String?, enabled: Boolean = true,
                         click: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = click)
        .padding(horizontal = 14.dp, vertical = 11.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        RoutingIcon(icon)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = HydraMuted)
        }
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = HydraMuted)
    }
}
