package io.nekohasekai.sfa.compose.screen.dashboard

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import io.nekohasekai.sfa.R
import io.nekohasekai.sfa.bg.CatalogKind
import io.nekohasekai.sfa.bg.HydraCatalog
import io.nekohasekai.sfa.compose.component.qr.QRScanSheet
import io.nekohasekai.sfa.compose.navigation.NewProfileArgs
import io.nekohasekai.sfa.compose.screen.configuration.HydraImporter
import io.nekohasekai.sfa.compose.screen.configuration.HydraSubscription
import io.nekohasekai.sfa.compose.screen.configuration.ProfileImportHandler
import io.nekohasekai.sfa.compose.screen.qrscan.QRScanResult
import io.nekohasekai.sfa.compose.theme.*
import io.nekohasekai.sfa.constant.Status
import io.nekohasekai.sfa.database.TypedProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

// Keep the credential-bearing draft in memory across rotation and dashboard scrolling.
internal class HydraImportViewModel : ViewModel() {
    var link by mutableStateOf("")
    var editing by mutableStateOf(false)
    var busy by mutableStateOf(false)
        private set
    var problem by mutableStateOf<String?>(null)

    fun close() {
        editing = false
        link = ""
        problem = null
    }

    fun submit(load: suspend () -> ProfileImportHandler.ImportResult) {
        if (busy) return
        busy = true
        problem = null
        viewModelScope.launch {
            try {
                when (val result = load()) {
                    is ProfileImportHandler.ImportResult.Error -> problem = result.message
                    is ProfileImportHandler.ImportResult.Success -> close()
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { problem = e.localizedMessage ?: e.toString() }
            finally { busy = false }
        }
    }
}

@Composable
fun HydraHome(state: DashboardUiState, dashboard: DashboardViewModel, create: (NewProfileArgs) -> Unit) {
    val appContext = LocalContext.current.applicationContext
    LaunchedEffect(appContext) { HydraCatalog.refreshIfDue(appContext, kind = CatalogKind.APPS) }
    val entry = viewModel<HydraImportViewModel>()
    val idle = state.serviceStatus == Status.Stopped
    val active = state.serviceStatus == Status.Started
    val profile = state.profiles.firstOrNull { it.id == state.selectedProfileId }
    val remote = profile?.typed?.type == TypedProfile.Type.Remote
    val ready = !entry.busy && (idle || active)
    val color = when (state.serviceStatus) {
        Status.Started -> HydraGood
        Status.Starting, Status.Stopping -> HydraWarn
        Status.Stopped -> HydraCyan
    }
    val add = { entry.editing = true }
    Column(Modifier.fillMaxWidth().padding(top = 8.dp).hydraGlass(),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.fillMaxWidth().drawWithCache {
            val r = 104.dp.toPx()
            val center = androidx.compose.ui.geometry.Offset(size.width / 2f, size.height / 2f)
            val glow = Brush.radialGradient(listOf(color.copy(alpha = .18f), Color.Transparent), center, r * 1.65f)
            val strand = Brush.horizontalGradient(listOf(HydraViolet.copy(alpha = .45f), color.copy(alpha = .12f), color.copy(alpha = .48f)))
            val waves = List(12) { i ->
                val y = center.y + (i - 5.5f) * 5.dp.toPx()
                val amp = (45 + i * 3).dp.toPx()
                Path().apply {
                    moveTo(0f, y)
                    cubicTo(size.width * .28f, y - amp, size.width * .72f, y + amp, size.width, y)
                }
            }
            onDrawBehind {
                drawRect(glow)
                waves.forEach { drawPath(it, strand, style = Stroke(.8.dp.toPx())) }
            }
        }.padding(vertical = 22.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(stringResource(when (state.serviceStatus) {
                Status.Stopped -> if (profile == null) R.string.hydra_welcome else R.string.hydra_off
                Status.Starting -> R.string.hydra_starting
                Status.Started -> R.string.hydra_on
                Status.Stopping -> R.string.hydra_stopping
            }), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold,
                color = if (active || !idle) color else HydraText)
            val isNew = profile == null && idle
            val action = when {
                isNew -> R.string.add_profile
                active -> R.string.hydra_disconnect
                else -> R.string.hydra_connect
            }
            Column(Modifier.clip(RoundedCornerShape(32.dp)).clickable(
                enabled = ready, role = Role.Button, onClick = {
                    if (isNew) add() else dashboard.toggleService()
                }).padding(horizontal = 12.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.size(112.dp).border(1.dp, color.copy(alpha = .5f), CircleShape)
                    .padding(7.dp).background(HydraPanel, CircleShape)
                    .border(2.dp, Brush.linearGradient(listOf(color, color.copy(alpha = .28f))), CircleShape),
                    contentAlignment = Alignment.Center) {
                    if (ready) {
                        Icon(if (isNew) Icons.Default.Add else Icons.Outlined.PowerSettingsNew, null,
                            modifier = Modifier.size(48.dp), tint = color)
                    } else CircularProgressIndicator(modifier = Modifier.size(38.dp), color = color)
                }
                if (ready) Text(stringResource(action), color = HydraText, style = MaterialTheme.typography.titleMedium)
            }
        }
        if (profile != null || state.profiles.isNotEmpty()) {
            HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = HydraBorder)
            Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).clickable(
                    enabled = ready, role = Role.Button, onClick = dashboard::showProfilePickerSheet,
                ).padding(horizontal = 10.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(stringResource(if (remote) R.string.hydra_subscription else R.string.hydra_active_profile),
                            color = HydraMuted, style = MaterialTheme.typography.labelMedium)
                        Text(profile?.name ?: stringResource(R.string.hydra_select_profile),
                            color = HydraText, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Icon(Icons.Outlined.ExpandMore, stringResource(R.string.hydra_select_profile), tint = HydraMuted)
                }
                if (remote && profile != null) {
                    IconButton(enabled = ready && state.updatingProfileId == null, onClick = { dashboard.updateProfile(profile) }) {
                        when (profile.id) {
                            state.updatingProfileId -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            state.updatedProfileId -> Icon(Icons.Default.Check, stringResource(R.string.hydra_refreshed), tint = HydraGood)
                            else -> Icon(Icons.Default.Refresh, stringResource(R.string.update_profile), tint = HydraCyan)
                        }
                    }
                }
                if (idle) IconButton(onClick = add, enabled = ready) {
                    Icon(Icons.Default.Add, stringResource(R.string.add_profile), tint = HydraCyan)
                }
            }
        }
    }
    if (state.showProfilePickerSheet) {
        ProfilePickerSheet(state.profiles, state.selectedProfileId, { dashboard.selectProfile(it.id) },
            dashboard::editProfile, dashboard::deleteProfile, dashboard::moveProfile, dashboard::hideProfilePickerSheet)
    }
    if (entry.editing) HydraAddProfile(entry, create)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HydraAddProfile(entry: HydraImportViewModel, create: (NewProfileArgs) -> Unit) {
    val context = LocalContext.current.applicationContext
    val importer = remember(context) { ProfileImportHandler(context) }
    var scanning by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) entry.submit { importer.importFromUri(uri) }
    }
    if (scanning) {
        QRScanSheet(onDismiss = { scanning = false }, onScanResult = { result ->
            scanning = false
            entry.problem = null
            when (result) {
                is QRScanResult.RemoteProfile -> entry.link = result.uri.toString()
                is QRScanResult.QRSData -> entry.submit { importer.importFromQRSData(result.data) }
            }
        })
        return
    }
    val source = remember(entry.link) { HydraSubscription.source(entry.link) }
    val direct = HydraImporter.isShareLink(entry.link)
    val busy = entry.busy
    ModalBottomSheet(onDismissRequest = { if (!busy) entry.close() }, containerColor = HydraPanel,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.add_profile), style = MaterialTheme.typography.titleLarge, color = HydraText)
            OutlinedTextField(value = entry.link, onValueChange = { entry.link = it; entry.problem = null },
                enabled = !busy, singleLine = true, modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.hydra_link)) },
                visualTransformation = PasswordVisualTransformation(), shape = RoundedCornerShape(14.dp))
            if (source != null) {
                Text(stringResource(R.string.hydra_sub_host, source.host), color = HydraCyan, style = MaterialTheme.typography.bodyMedium)
            }
            val problem = entry.problem ?: if (entry.link.isNotBlank() && !direct && source == null)
                stringResource(R.string.hydra_invalid_subscription) else null
            if (problem != null) Text(problem, color = MaterialTheme.colorScheme.error)
            if (entry.link.isNotBlank() || busy) {
                Button(onClick = {
                    val link = entry.link.trim()
                    entry.submit { importer.importFromQRCode(link) }
                }, modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
                    enabled = !busy && (direct || source != null)) {
                    if (busy) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                    else Text(stringResource(R.string.hydra_add))
                }
            } else {
                FilledTonalButton(onClick = { scanning = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp)) {
                    Icon(Icons.Default.QrCodeScanner, null)
                    Spacer(Modifier.width(10.dp))
                    Text(stringResource(R.string.profile_add_scan_qr_code))
                }
                TextButton(onClick = { picker.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Outlined.FileUpload, null)
                    Spacer(Modifier.width(10.dp))
                    Text(stringResource(R.string.hydra_file))
                }
                TextButton(onClick = { entry.close(); create(NewProfileArgs()) }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.profile_add_create_manually), color = HydraMuted)
                }
            }
        }
    }
}
