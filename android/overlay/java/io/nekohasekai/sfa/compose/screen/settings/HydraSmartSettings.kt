package io.nekohasekai.sfa.compose.screen.settings

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.Color
import io.nekohasekai.sfa.R
import io.nekohasekai.sfa.bg.HydraSmartPolicy
import io.nekohasekai.sfa.bg.HydraSmartPrefs
import io.nekohasekai.sfa.compose.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun modeLabel(mode: String): Int = when (mode) {
    "ru" -> R.string.hydra_smart_ru
    "selective" -> R.string.hydra_smart_selective
    else -> R.string.hydra_smart_profile
}

private val policySaver = listSaver<HydraSmartPolicy, Any>(
    save = { listOf(it.mode, it.vpnApps.toTypedArray(), it.directApps.toTypedArray(), it.selectedApps.toTypedArray(), it.outsideApps.toTypedArray()) },
    restore = {
        HydraSmartPolicy(mode = it[0] as String,
            vpnApps = (it[1] as Array<*>).filterIsInstance<String>().toSet(),
            directApps = (it[2] as Array<*>).filterIsInstance<String>().toSet(),
            selectedApps = (it[3] as Array<*>).filterIsInstance<String>().toSet(),
            outsideApps = (it.getOrNull(4) as? Array<*>)?.filterIsInstance<String>()?.toSet().orEmpty())
    },
)

@Composable
internal fun HydraSmartSettings() {
    val context = LocalContext.current.applicationContext
    var saved by remember { mutableStateOf<HydraSmartPolicy?>(null) }
    var failedRead by remember { mutableStateOf(false) }
    var open by rememberSaveable { mutableStateOf(false) }
    var readAttempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(context, readAttempt) {
        try {
            saved = withContext(Dispatchers.IO) { HydraSmartPrefs.read(context) }
            failedRead = false
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failedRead = true }
    }
    HydraGlassCard(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        RoutingLink(Icons.Outlined.Tune, stringResource(R.string.hydra_smart_title),
            saved?.let { stringResource(modeLabel(it.mode)) }, enabled = saved != null && !failedRead) { open = true }
        if (failedRead) {
            Column(Modifier.padding(horizontal = 16.dp)) {
                Text(stringResource(R.string.hydra_smart_read_error), color = MaterialTheme.colorScheme.error)
                Row {
                    TextButton(onClick = { readAttempt++ }) { Text(stringResource(R.string.hydra_smart_retry)) }
                    TextButton(onClick = { open = true }) { Text(stringResource(R.string.hydra_smart_replace)) }
                }
            }
        }
    }
    val initial = saved ?: if (failedRead && open) HydraSmartPolicy() else null
    if (open && initial != null) SmartPolicyDialog(initial, failedRead, { open = false }) {
        saved = it
        failedRead = false
        open = false
    }
}

@Composable
private fun SmartPolicyDialog(initial: HydraSmartPolicy, replacing: Boolean, close: () -> Unit, saved: (HydraSmartPolicy) -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var draft by rememberSaveable(stateSaver = policySaver) { mutableStateOf(initial) }
    var showApps by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var saveFailed by remember { mutableStateOf(false) }
    var showVerified by rememberSaveable { mutableStateOf(false) }
    if (showApps) {
        SmartAppPicker(draft, { showApps = false }) { draft = it; showApps = false }
        return
    }
    if (showVerified) {
        VerifiedAppsDialog { showVerified = false }
        return
    }
    RoutingPage(stringResource(R.string.hydra_smart_title), stringResource(android.R.string.cancel), close,
        enabled = !busy, action = stringResource(R.string.hydra_save), commit = {
            busy = true
            val policy = draft
            scope.launch {
                try {
                    withContext(Dispatchers.IO) { HydraSmartPrefs.save(context, policy) }
                    saved(policy)
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { saveFailed = true } finally { busy = false }
            }
        }) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (replacing) Text(stringResource(R.string.hydra_smart_read_error), color = MaterialTheme.colorScheme.error)
            HydraGlassCard(Modifier.fillMaxWidth()) {
                Column(Modifier.selectableGroup()) {
                    for (mode in listOf("profile", "ru", "selective")) {
                        val selected = draft.mode == mode
                        Row(Modifier.fillMaxWidth().background(if (selected) HydraViolet.copy(alpha = .10f) else Color.Transparent)
                            .selectable(selected, enabled = !busy, role = Role.RadioButton) { draft = draft.copy(mode = mode) }
                            .padding(horizontal = 14.dp, vertical = 11.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            RoutingIcon(when (mode) {
                                "ru" -> Icons.Outlined.Public
                                "selective" -> Icons.Outlined.Apps
                                else -> Icons.Outlined.Description
                            })
                            Column(Modifier.weight(1f)) {
                                Text(stringResource(modeLabel(mode)), style = MaterialTheme.typography.titleMedium)
                                Text(stringResource(when (mode) {
                                    "ru" -> R.string.hydra_smart_ru_hint
                                    "selective" -> R.string.hydra_smart_selective_hint
                                    else -> R.string.hydra_smart_profile_hint
                                }), style = MaterialTheme.typography.bodySmall, color = HydraMuted)
                            }
                            RadioButton(selected, onClick = null,
                                colors = RadioButtonDefaults.colors(selectedColor = HydraViolet))
                        }
                        if (mode != "selective") HorizontalDivider(Modifier.padding(start = 62.dp), color = HydraBorder)
                    }
                }
            }
            if (draft.mode != "profile") {
                val count = if (draft.mode == "ru") stringResource(R.string.hydra_smart_counts, draft.vpnApps.size, draft.directApps.size, draft.outsideApps.size)
                    else stringResource(R.string.hydra_smart_selected_count, (draft.selectedApps - context.packageName).size)
                HydraGlassCard(Modifier.fillMaxWidth()) {
                    RoutingLink(Icons.Outlined.Apps, stringResource(R.string.hydra_smart_apps), count, !busy) { showApps = true }
                    if (draft.mode == "ru" && Build.VERSION.SDK_INT >= 31) {
                        HorizontalDivider(Modifier.padding(start = 62.dp), color = HydraBorder)
                        RoutingLink(Icons.Outlined.VerifiedUser, stringResource(R.string.hydra_verified_title),
                            stringResource(R.string.hydra_verified_subtitle), !busy) { showVerified = true }
                    }
                }
            }
            if (draft.mode == "ru") HydraCatalogControl(autoRefresh = initial.mode == "ru")
            if (saveFailed) Text(stringResource(R.string.hydra_smart_save_error), color = MaterialTheme.colorScheme.error)
            Text(stringResource(R.string.hydra_smart_next), color = HydraMuted, style = MaterialTheme.typography.bodySmall)
        }
    }
}

private data class SmartApp(val id: String, val label: String?, val canExclude: Boolean = false)

@Composable
private fun SmartAppPicker(initial: HydraSmartPolicy, close: () -> Unit, done: (HydraSmartPolicy) -> Unit) {
    val context = LocalContext.current.applicationContext
    val selective = initial.mode == "selective"
    var draft by rememberSaveable(stateSaver = policySaver) { mutableStateOf(initial) }
    var query by rememberSaveable { mutableStateOf("") }
    var onlySelected by rememberSaveable { mutableStateOf(false) }
    var installed by remember { mutableStateOf<List<SmartApp>?>(null) }
    var loadFailed by remember { mutableStateOf(false) }
    LaunchedEffect(context) {
        try {
            installed = withContext(Dispatchers.IO) {
                val pm = context.packageManager
                pm.getInstalledPackages(0).mapNotNull { info ->
                    val app = info.applicationInfo ?: return@mapNotNull null
                    val label = runCatching { app.loadLabel(pm).toString() }.getOrDefault(app.packageName)
                    SmartApp(app.packageName, label, !selective && HydraSmartPrefs.canExclude(context, info))
                }
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { loadFailed = true; installed = emptyList() }
    }
    // Keep unavailable saved packages in the list until the user finishes editing.
    val apps = remember(installed, initial) {
        val known = installed.orEmpty().associateBy { it.id }
        val stored = if (selective) initial.selectedApps else initial.vpnApps + initial.directApps + initial.outsideApps
        val missing = (stored - known.keys).map { SmartApp(it, null) }
        (known.values + missing).filterNot { selective && it.id == context.packageName }
            .sortedWith(compareBy<SmartApp> { (it.label ?: it.id).lowercase() }.thenBy { it.id })
    }
    val matches = remember(apps, query, onlySelected, draft) {
        val search = query.trim()
        apps.filter { app ->
            val selected = if (selective) app.id in draft.selectedApps else
                app.id in draft.vpnApps || app.id in draft.directApps || app.id in draft.outsideApps
            (!onlySelected || selected) &&
                (app.id.contains(search, ignoreCase = true) || app.label?.contains(search, ignoreCase = true) == true)
        }
    }
    fun applyRoute(id: String, route: Int) {
        val vpn = if (route == R.string.hydra_smart_vpn) draft.vpnApps + id else draft.vpnApps - id
        val direct = if (route == R.string.hydra_smart_direct) draft.directApps + id else draft.directApps - id
        val outside = if (route == R.string.hydra_smart_outside) draft.outsideApps + id else draft.outsideApps - id
        draft = draft.copy(vpnApps = vpn, directApps = direct, outsideApps = outside)
    }
    RoutingPage(stringResource(R.string.hydra_smart_apps), stringResource(android.R.string.cancel), close,
        action = stringResource(R.string.hydra_smart_done), commit = { done(draft) }) {
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(value = query, onValueChange = { query = it }, singleLine = true,
            modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.hydra_smart_search)) })
        FilterChip(selected = onlySelected, onClick = { onlySelected = !onlySelected }, label = {
            Text(stringResource(if (selective) R.string.hydra_smart_only_selected else R.string.hydra_smart_only_overrides))
        })
        Text(stringResource(if (selective) R.string.hydra_smart_selective_apps_hint else R.string.hydra_smart_ru_priority),
            color = HydraMuted, style = MaterialTheme.typography.bodySmall)
        if (loadFailed) Text(stringResource(R.string.hydra_smart_apps_error), color = MaterialTheme.colorScheme.error)
        if (installed == null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        } else if (matches.isEmpty()) {
            Text(stringResource(R.string.hydra_smart_no_matches), color = HydraMuted)
        } else LazyColumn(Modifier.weight(1f)) {
            items(matches, key = { it.id }) { app ->
                val route = when {
                    app.id in draft.vpnApps -> R.string.hydra_smart_vpn
                    !selective && app.id in draft.directApps -> R.string.hydra_smart_direct
                    !selective && app.id in draft.outsideApps -> R.string.hydra_smart_outside
                    else -> R.string.hydra_smart_default
                }
                var menu by remember { mutableStateOf(false) }
                val selected = app.id in draft.selectedApps
                val click = if (selective) Modifier.toggleable(selected, role = Role.Checkbox) { checked ->
                    draft = draft.copy(selectedApps = if (checked) draft.selectedApps + app.id else draft.selectedApps - app.id)
                } else Modifier.clickable { menu = true }
                Row(Modifier.fillMaxWidth().then(click).heightIn(min = 56.dp).padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(app.label ?: app.id, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (app.label != null || !loadFailed) Text(app.label?.let { app.id } ?: stringResource(R.string.hydra_smart_uninstalled),
                            style = MaterialTheme.typography.bodySmall, color = HydraMuted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (!selective && route == R.string.hydra_smart_outside && !app.canExclude)
                            Text(stringResource(R.string.hydra_smart_outside_inactive), style = MaterialTheme.typography.bodySmall)
                    }
                    Spacer(Modifier.width(8.dp))
                    if (selective) Checkbox(checked = selected, onCheckedChange = null)
                    else Box {
                        Text(stringResource(route), color = if (route == R.string.hydra_smart_default) HydraMuted else HydraCyan,
                            style = MaterialTheme.typography.labelLarge)
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            for (option in listOf(R.string.hydra_smart_default, R.string.hydra_smart_vpn, R.string.hydra_smart_direct, R.string.hydra_smart_outside)) {
                                val available = option != R.string.hydra_smart_outside || app.canExclude
                                DropdownMenuItem(enabled = available, text = {
                                    Column {
                                        Text(stringResource(option))
                                        if (!available) Text(stringResource(R.string.hydra_smart_outside_unavailable), style = MaterialTheme.typography.bodySmall)
                                    }
                                }, onClick = { applyRoute(app.id, option); menu = false })
                            }
                        }
                    }
                }
            }
        }
    }
}
