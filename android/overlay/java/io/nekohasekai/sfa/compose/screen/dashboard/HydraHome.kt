package io.nekohasekai.sfa.compose.screen.dashboard

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import io.nekohasekai.sfa.compose.theme.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import io.nekohasekai.sfa.R
import io.nekohasekai.sfa.compose.screen.configuration.HydraImporter
import io.nekohasekai.sfa.compose.screen.configuration.ProfileImportHandler
import io.nekohasekai.sfa.constant.Status
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

// Keep the credential-bearing draft in memory across rotation and dashboard scrolling.
internal class HydraImportViewModel : ViewModel() {
    var link by mutableStateOf("")
    var editing by mutableStateOf(false)
    var busy by mutableStateOf(false)
        private set
    var problem by mutableStateOf<String?>(null)

    fun submit(load: suspend () -> ProfileImportHandler.ImportResult) {
        if (busy) return
        busy = true
        problem = null
        viewModelScope.launch {
            try {
                when (val result = load()) {
                    is ProfileImportHandler.ImportResult.Error -> problem = result.message
                    is ProfileImportHandler.ImportResult.Success -> { editing = false; link = "" }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { problem = e.localizedMessage ?: e.toString() }
            finally { busy = false }
        }
    }
}

@Composable
fun HydraHome(state: DashboardUiState, toggle: () -> Unit, selectProfile: (Long) -> Unit) {
    val context = LocalContext.current.applicationContext
    val importer = remember(context) { ProfileImportHandler(context) }
    val entry = viewModel<HydraImportViewModel>()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) entry.submit { importer.importFromUri(uri) }
    }
    val idle = state.serviceStatus == Status.Stopped
    val active = state.serviceStatus == Status.Started
    val color = when (state.serviceStatus) {
        Status.Started -> HydraGood
        Status.Starting, Status.Stopping -> HydraWarn
        Status.Stopped -> HydraMuted
    }
    val canToggle = active || (idle && state.selectedProfileName != null && !entry.busy)
    var choose by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().padding(top = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(
            Modifier.fillMaxWidth().hydraGlass().drawWithCache {
                val light = Brush.radialGradient(listOf(HydraCyan.copy(alpha = .14f), Color.Transparent),
                    center = Offset(size.width * .94f, size.height * .18f), radius = size.width * .56f)
                val contours = List(8) { i ->
                    val dx = i * size.width * .041f
                    Path().apply {
                        moveTo(size.width * .55f + dx, -size.height * .08f)
                        cubicTo(size.width * .57f + dx, size.height * .4f,
                            size.width * .86f + dx, size.height * .18f,
                            size.width * 1.03f + dx, size.height * .80f)
                    }
                }
                onDrawBehind {
                    drawRect(light)
                    contours.forEachIndexed { index, path ->
                        drawPath(path, (if (index < 4) HydraCyan else HydraViolet).copy(alpha = .19f),
                            style = Stroke(width = 1.dp.toPx()))
                    }
                }
            }.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Outlined.Shield, null, tint = color, modifier = Modifier.size(19.dp))
                Text(stringResource(R.string.hydra_vpn_connection), style = MaterialTheme.typography.labelLarge, color = HydraText)
            }
            Text(stringResource(when (state.serviceStatus) {
                Status.Stopped -> R.string.hydra_off
                Status.Starting -> R.string.hydra_starting
                Status.Started -> R.string.hydra_on
                Status.Stopping -> R.string.hydra_stopping
            }), style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.SemiBold, color = HydraText)
            Button(onClick = toggle, enabled = canToggle, modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = if (active) HydraRaised else HydraCyan,
                    contentColor = if (active) HydraText else HydraBg)) {
                Icon(Icons.Outlined.PowerSettingsNew, null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(if (active) R.string.hydra_disconnect else R.string.hydra_connect))
            }
        }
        Box {
            Row(Modifier.fillMaxWidth().hydraGlass()
                .padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(stringResource(R.string.hydra_active_profile), color = HydraMuted, style = MaterialTheme.typography.labelMedium)
                    Text(state.selectedProfileName ?: stringResource(R.string.hydra_empty), color = HydraText,
                        style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (state.profiles.size > 1) IconButton(enabled = !entry.busy && (idle || active), onClick = { choose = true }) {
                    Icon(Icons.Outlined.ExpandMore, stringResource(R.string.hydra_select_profile), tint = HydraCyan)
                }
            }
            DropdownMenu(expanded = choose, onDismissRequest = { choose = false }) {
                state.profiles.forEach { profile ->
                    DropdownMenuItem(text = { Text(profile.name) }, onClick = { choose = false; selectProfile(profile.id) })
                }
            }
        }
        HydraConnectionTools(state.serviceStatus)
        if (idle) {
            if (entry.editing) {
                OutlinedTextField(value = entry.link, onValueChange = { entry.link = it }, enabled = !entry.busy, singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("hy2://") }, visualTransformation = PasswordVisualTransformation())
                Button(onClick = {
                    val link = entry.link.trim()
                    entry.submit { importer.importFromQRCode(link) }
                }, enabled = !entry.busy && HydraImporter.isShareLink(entry.link)) {
                    Text(stringResource(R.string.hydra_add))
                }
                TextButton(enabled = !entry.busy, onClick = {
                    entry.link = ""
                    entry.problem = null
                    entry.editing = false
                }) { Text(stringResource(android.R.string.cancel)) }
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { entry.editing = true; entry.problem = null }, enabled = !entry.busy,
                        modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) {
                        Text(stringResource(R.string.hydra_link))
                    }
                    OutlinedButton(onClick = { picker.launch(arrayOf("*/*")) }, enabled = !entry.busy,
                        modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) {
                        Text(stringResource(R.string.hydra_file))
                    }
                }
            }
        }
        entry.problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}
