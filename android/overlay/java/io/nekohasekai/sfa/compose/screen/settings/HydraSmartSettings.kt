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
import androidx.compose.runtime.saveable.Saver
import io.nekohasekai.sfa.database.Settings
import io.nekohasekai.sfa.bg.russianApps
import org.json.JSONObject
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
import io.nekohasekai.sfa.bg.HydraAppDiscovery
import io.nekohasekai.sfa.bg.HydraCatalog
import io.nekohasekai.sfa.bg.CatalogKind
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

internal val policySaver = Saver<HydraSmartPolicy, String>(
    save = { it.json().put("profileId", it.profileId)
        .put("profiles", JSONObject().put(it.profileId.toString(), it.book.json())).toString() },
    restore = { val data = JSONObject(it); HydraSmartPolicy.read(data, data.getLong("profileId")) },
)

@Composable
private fun RouteSwitch(title: String, hint: String, checked: Boolean, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = change)
        .padding(horizontal = 14.dp, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = if (checked) HydraGood else HydraText)
            Text(hint, style = MaterialTheme.typography.bodySmall, color = HydraMuted)
        }
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
internal fun HydraSmartSettings() {
    val context = LocalContext.current.applicationContext
    var saved by remember { mutableStateOf<HydraSmartPolicy?>(null) }
    var failedRead by remember { mutableStateOf(false) }
    var open by rememberSaveable { mutableStateOf(false) }
    var readAttempt by remember { mutableIntStateOf(0) }
    val profileId = Settings.selectedProfile
    LaunchedEffect(context, readAttempt, profileId, open) {
        if (open && saved != null) return@LaunchedEffect
        try {
            saved = withContext(Dispatchers.IO) { HydraSmartPrefs.read(context, profileId) }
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
    val initial = saved ?: if (failedRead && open) HydraSmartPolicy(profileId = profileId) else null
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
    var showRules by rememberSaveable { mutableStateOf(false) }
    var showDiscovery by rememberSaveable { mutableStateOf(false) }
    val preset = draft.mode == "ru" && draft.bypassRussianApps
    val discovered by produceState(initialValue = emptySet<String>(), draft) {
        value = withContext(Dispatchers.IO) { HydraAppDiscovery(context).active(draft) }
    }
    val candidates = remember(draft) { draft.presetCandidates() }
    val excluded by produceState(initialValue = 0, candidates) {
        value = withContext(Dispatchers.IO) {
            candidates.count { id ->
                runCatching { HydraSmartPrefs.canExclude(context, context.packageManager.getPackageInfo(id, 0)) }.getOrDefault(false)
            }
        }
    }
    if (showDiscovery) {
        RussianAppDiscovery(draft, { showDiscovery = false }) { draft = it; showDiscovery = false }
        return
    }
    if (showRules) {
        TrafficRules(draft, { showRules = false }) { draft = it; showRules = false }
        return
    }
    if (showApps) {
        SmartAppPicker(draft, discovered, { showApps = false }) { draft = it; showApps = false }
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
                    withContext(Dispatchers.IO) {
                        check(policy.profileId == Settings.selectedProfile)
                        HydraSmartPrefs.save(context, policy, replacing)
                    }
                    android.widget.Toast.makeText(context, R.string.hydra_route_ready, android.widget.Toast.LENGTH_SHORT).show()
                    saved(policy)
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { saveFailed = true } finally { busy = false }
            }
        }) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (replacing) Text(stringResource(R.string.hydra_smart_read_error), color = MaterialTheme.colorScheme.error)
            if (saveFailed) Text(stringResource(R.string.hydra_smart_save_error), color = MaterialTheme.colorScheme.error)
            HydraGlassCard(Modifier.fillMaxWidth()) {
                RouteSwitch(stringResource(R.string.hydra_route_preset),
                    stringResource(if (draft.mode == "ru") R.string.hydra_route_preview else R.string.hydra_route_mode),
                    preset, !busy) { draft = draft.copy(mode = "ru", bypassRussianApps = it) }
                if (preset) {
                    Text(stringResource(R.string.hydra_route_preset_count, excluded), color = HydraGood,
                        style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 14.dp))
                    Text(stringResource(R.string.hydra_route_preset_warn), color = HydraWarn,
                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(14.dp))
                }
                HorizontalDivider(Modifier.padding(start = 14.dp), color = HydraBorder)
                RoutingLink(Icons.Outlined.Search, stringResource(R.string.hydra_find_apps),
                    when {
                        draft.profileId <= 0 -> stringResource(R.string.hydra_empty)
                        discovered.isNotEmpty() -> stringResource(R.string.hydra_find_active, discovered.size)
                        else -> stringResource(R.string.hydra_find_hint)
                    }, !busy && draft.profileId > 0) { showDiscovery = true }
            }
            if (draft.mode != "profile") {
                val count = if (draft.mode == "ru") stringResource(R.string.hydra_smart_counts, draft.vpnApps.size + draft.protectedApps().size,
                    draft.directApps.size, draft.outsideApps.size + excluded + discovered.size)
                    else stringResource(R.string.hydra_smart_selected_count, (draft.selectedApps - context.packageName).size)
                HydraGlassCard(Modifier.fillMaxWidth()) {
                    RoutingLink(Icons.Outlined.Apps, stringResource(R.string.hydra_smart_apps), count, !busy) { showApps = true }
                    if (draft.mode == "ru") {
                        HorizontalDivider(Modifier.padding(start = 62.dp), color = HydraBorder)
                        RoutingLink(Icons.Outlined.Tune, stringResource(R.string.hydra_traffic_rules),
                            if (draft.profileId <= 0) stringResource(R.string.hydra_empty)
                            else stringResource(R.string.hydra_route_count, draft.book.rules.count { it.enabled },
                                draft.book.rules.size, routeName(draft.book.fallback)), !busy && draft.profileId > 0) { showRules = true }
                        HorizontalDivider(Modifier.padding(start = 62.dp), color = HydraBorder)
                        RouteSwitch(stringResource(R.string.hydra_route_off), stringResource(R.string.hydra_route_sites),
                            draft.regionalSites, !busy) { draft = draft.copy(regionalSites = it) }
                        HorizontalDivider(Modifier.padding(start = 62.dp), color = HydraBorder)
                        RouteSwitch(stringResource(R.string.hydra_vpn_services), stringResource(R.string.hydra_vpn_hint),
                            draft.vpnServices, !busy) { draft = draft.copy(vpnServices = it) }
                    }
                }
            }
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
            if (draft.mode == "ru" && draft.regionalSites) {
                if (Build.VERSION.SDK_INT >= 31) HydraGlassCard(Modifier.fillMaxWidth()) {
                    RoutingLink(Icons.Outlined.VerifiedUser, stringResource(R.string.hydra_verified_title),
                        stringResource(R.string.hydra_verified_subtitle), !busy) { showVerified = true }
                }
                HydraCatalogControl(autoRefresh = initial.mode == "ru" && initial.regionalSites)
            }
            if (draft.mode == "ru" && draft.vpnServices) {
                HydraCatalogControl(autoRefresh = initial.mode == "ru" && initial.vpnServices, kind = CatalogKind.VPN)
            }
            Text(stringResource(R.string.hydra_smart_next), color = HydraMuted, style = MaterialTheme.typography.bodySmall)
        }
    }
}

private data class SmartApp(val id: String, val label: String?, val canExclude: Boolean = false)

@Composable
private fun SmartAppPicker(initial: HydraSmartPolicy, discovered: Set<String>, close: () -> Unit, done: (HydraSmartPolicy) -> Unit) {
    val context = LocalContext.current.applicationContext
    val selective = initial.mode == "selective"
    var draft by rememberSaveable(stateSaver = policySaver) { mutableStateOf(initial) }
    var query by rememberSaveable { mutableStateOf("") }
    var onlyListed by rememberSaveable { mutableStateOf(false) }
    val appIds by produceState(initialValue = russianApps, context) {
        if (!selective) value = withContext(Dispatchers.IO) {
            HydraCatalog.info(context, CatalogKind.APPS)?.entries?.toSet() ?: russianApps
        }
    }
    val presetApps = remember(draft) { draft.presetCandidates() }
    val protectedApps = remember(draft) { draft.protectedApps() }
    val confirmed = discovered.intersect(draft.book.discoveredApps.keys)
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
    val apps = remember(installed, initial, appIds) {
        val known = installed.orEmpty().associateBy { it.id }
        val stored = if (selective) initial.selectedApps else initial.vpnApps + initial.directApps + initial.outsideApps
        val missing = (stored - known.keys).map { SmartApp(it, null) }
        (known.values + missing).filterNot { selective && it.id == context.packageName }
            .sortedWith(compareBy<SmartApp> { !selective && it.id !in appIds }
                .thenBy { (it.label ?: it.id).lowercase() }.thenBy { it.id })
    }
    val matches = remember(apps, query, onlySelected, onlyListed, draft, confirmed, appIds) {
        val search = query.trim()
        apps.filter { app ->
            val selected = if (selective) app.id in draft.selectedApps else
                app.id in draft.vpnApps || app.id in protectedApps || app.id in draft.directApps || app.id in draft.outsideApps ||
                    (app.canExclude && (app.id in presetApps || app.id in confirmed))
            (!onlySelected || selected) && (!onlyListed || app.id in appIds) &&
                (app.id.contains(search, ignoreCase = true) || app.label?.contains(search, ignoreCase = true) == true)
        }
    }
    fun applyRoute(id: String, route: Int) {
        val vpn = if (route == R.string.hydra_smart_vpn) draft.vpnApps + id else draft.vpnApps - id
        val direct = if (route == R.string.hydra_smart_direct) draft.directApps + id else draft.directApps - id
        val outside = if (route == R.string.hydra_smart_outside) draft.outsideApps + id else draft.outsideApps - id
        draft = draft.copy(vpnApps = vpn, directApps = direct, outsideApps = outside,
            book = draft.book.copy(discoveredApps = draft.book.discoveredApps - id,
                protectedApps = draft.book.protectedApps - id))
    }
    RoutingPage(stringResource(R.string.hydra_smart_apps), stringResource(android.R.string.cancel), close,
        action = stringResource(R.string.hydra_smart_done), commit = { done(draft) }) {
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(value = query, onValueChange = { query = it }, singleLine = true,
            modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.hydra_smart_search)) })
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = onlySelected, onClick = { onlySelected = !onlySelected }, label = {
                Text(stringResource(if (selective) R.string.hydra_smart_only_selected else R.string.hydra_smart_only_overrides))
            })
            if (!selective) FilterChip(selected = onlyListed, onClick = { onlyListed = !onlyListed },
                label = { Text(stringResource(R.string.hydra_route_pick)) })
        }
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
                    app.id in protectedApps -> R.string.hydra_find_vpn
                    !selective && app.id in draft.directApps -> R.string.hydra_smart_direct
                    !selective && app.id in draft.outsideApps -> R.string.hydra_smart_outside
                    app.id in presetApps && app.canExclude -> R.string.hydra_route_auto
                    app.id in confirmed && app.canExclude -> R.string.hydra_find_auto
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
                    else Box(Modifier.widthIn(max = 132.dp)) {
                        Text(stringResource(route), color = if (route == R.string.hydra_smart_default) HydraMuted else HydraCyan,
                            style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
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
