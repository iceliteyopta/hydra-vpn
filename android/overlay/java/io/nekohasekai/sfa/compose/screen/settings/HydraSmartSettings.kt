package io.nekohasekai.sfa.compose.screen.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.nekohasekai.sfa.R
import io.nekohasekai.sfa.bg.HydraSmartPolicy
import io.nekohasekai.sfa.bg.HydraSmartPrefs
import io.nekohasekai.sfa.compose.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val smartModes = listOf("profile", "ru", "selective")
private fun modeLabel(mode: String): Int = when (mode) {
    "ru" -> R.string.hydra_smart_ru
    "selective" -> R.string.hydra_smart_selective
    else -> R.string.hydra_smart_profile
}

private val policySaver = listSaver<HydraSmartPolicy, Any>(
    save = { listOf(it.mode, it.inferRussian, it.vpnApps.toTypedArray(), it.directApps.toTypedArray(), it.selectedApps.toTypedArray()) },
    restore = {
        HydraSmartPolicy(mode = it[0] as String, inferRussian = it[1] as Boolean,
            vpnApps = (it[2] as Array<*>).filterIsInstance<String>().toSet(),
            directApps = (it[3] as Array<*>).filterIsInstance<String>().toSet(),
            selectedApps = (it[4] as Array<*>).filterIsInstance<String>().toSet())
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
        val edit = if (saved != null && !failedRead) Modifier.clickable { open = true } else Modifier
        Column(Modifier.fillMaxWidth().then(edit).padding(16.dp)) {
            Text(stringResource(R.string.hydra_smart_title), style = MaterialTheme.typography.titleMedium)
            if (failedRead) {
                Text(stringResource(R.string.hydra_smart_read_error), color = MaterialTheme.colorScheme.error)
                Row {
                    TextButton(onClick = { readAttempt++ }) { Text(stringResource(R.string.hydra_smart_retry)) }
                    TextButton(onClick = { open = true }) { Text(stringResource(R.string.hydra_smart_replace)) }
                }
            } else saved?.let { Text(stringResource(modeLabel(it.mode)), color = HydraCyan) }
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
    val labels = mapOf("profile" to stringResource(modeLabel("profile")), "ru" to stringResource(modeLabel("ru")),
        "selective" to stringResource(modeLabel("selective")))
    if (showApps) {
        SmartAppPicker(draft, { showApps = false }) { draft = it; showApps = false }
        return
    }
    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        shape = GlassDialogShape, containerColor = HydraPanel,
        title = { Text(stringResource(R.string.hydra_smart_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (replacing) Text(stringResource(R.string.hydra_smart_read_error), color = MaterialTheme.colorScheme.error)
                Choice(stringResource(R.string.hydra_smart_mode), draft.mode, smartModes, enabled = !busy,
                    display = { labels.getValue(it) }) { draft = draft.copy(mode = it) }
                Text(stringResource(when (draft.mode) {
                    "ru" -> R.string.hydra_smart_ru_hint
                    "selective" -> R.string.hydra_smart_selective_hint
                    else -> R.string.hydra_smart_profile_hint
                }))
                if (draft.mode == "ru") {
                    Row(Modifier.fillMaxWidth().toggleable(draft.inferRussian, enabled = !busy, role = Role.Switch) {
                        draft = draft.copy(inferRussian = it)
                    }, verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.hydra_smart_local_model), Modifier.weight(1f))
                        Switch(checked = draft.inferRussian, onCheckedChange = null)
                    }
                    Text(stringResource(R.string.hydra_smart_model_hint), style = MaterialTheme.typography.bodySmall)
                    Text(stringResource(R.string.hydra_smart_ru_priority), style = MaterialTheme.typography.bodySmall)
                }
                if (draft.mode != "profile") {
                    OutlinedButton(enabled = !busy, onClick = { showApps = true }) { Text(stringResource(R.string.hydra_smart_apps)) }
                    val count = if (draft.mode == "ru") {
                        stringResource(R.string.hydra_smart_counts, draft.vpnApps.size, draft.directApps.size)
                    } else stringResource(R.string.hydra_smart_selected_count, (draft.selectedApps - context.packageName).size)
                    Text(count, color = HydraCyan, style = MaterialTheme.typography.bodySmall)
                    Text(stringResource(R.string.hydra_smart_overrides), style = MaterialTheme.typography.bodySmall)
                }
                Text(stringResource(R.string.hydra_smart_next), color = HydraMuted, style = MaterialTheme.typography.bodySmall)
                if (saveFailed) Text(stringResource(R.string.hydra_smart_save_error), color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                busy = true
                val policy = draft
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) { HydraSmartPrefs.save(context, policy) }
                        saved(policy)
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { saveFailed = true } finally { busy = false }
                }
            }) { Text(stringResource(R.string.hydra_save)) }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = close) { Text(stringResource(android.R.string.cancel)) } },
    )
}

private data class SmartApp(val id: String, val label: String?)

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
                pm.getInstalledApplications(0).map { app ->
                    val label = runCatching { app.loadLabel(pm).toString() }.getOrDefault(app.packageName)
                    SmartApp(app.packageName, label)
                }
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { loadFailed = true; installed = emptyList() }
    }
    // Keep unavailable saved packages in the list until the user finishes editing.
    val apps = remember(installed, initial) {
        val known = installed.orEmpty().associateBy { it.id }
        val stored = if (selective) initial.selectedApps else initial.vpnApps + initial.directApps
        val missing = (stored - known.keys).map { SmartApp(it, null) }
        (known.values + missing).filterNot { selective && it.id == context.packageName }
            .sortedWith(compareBy<SmartApp> { (it.label ?: it.id).lowercase() }.thenBy { it.id })
    }
    val matches = remember(apps, query, onlySelected, draft) {
        val search = query.trim()
        apps.filter { app ->
            val selected = if (selective) app.id in draft.selectedApps else app.id in draft.vpnApps || app.id in draft.directApps
            (!onlySelected || selected) &&
                (app.id.contains(search, ignoreCase = true) || app.label?.contains(search, ignoreCase = true) == true)
        }
    }
    fun applyRoute(id: String, route: Int) {
        val vpn = if (route == R.string.hydra_smart_vpn) draft.vpnApps + id else draft.vpnApps - id
        val direct = if (route == R.string.hydra_smart_direct) draft.directApps + id else draft.directApps - id
        draft = draft.copy(vpnApps = vpn, directApps = direct)
    }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(modifier = Modifier.fillMaxSize(), color = HydraBg, contentColor = HydraText) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal = 16.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = close) { Text(stringResource(android.R.string.cancel)) }
                    TextButton(onClick = { done(draft) }) { Text(stringResource(R.string.hydra_smart_done)) }
                }
                Text(stringResource(R.string.hydra_smart_apps), style = MaterialTheme.typography.titleLarge)
                OutlinedTextField(value = query, onValueChange = { query = it }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.hydra_smart_search)) })
                FilterChip(selected = onlySelected, onClick = { onlySelected = !onlySelected }, label = {
                    Text(stringResource(if (selective) R.string.hydra_smart_only_selected else R.string.hydra_smart_only_overrides))
                })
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
                            }
                            Spacer(Modifier.width(8.dp))
                            if (selective) Checkbox(checked = selected, onCheckedChange = null)
                            else Box {
                                Text(stringResource(route), color = if (route == R.string.hydra_smart_default) HydraMuted else HydraCyan,
                                    style = MaterialTheme.typography.labelLarge)
                                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                    for (option in listOf(R.string.hydra_smart_default, R.string.hydra_smart_vpn, R.string.hydra_smart_direct)) {
                                        DropdownMenuItem(text = { Text(stringResource(option)) }, onClick = { applyRoute(app.id, option); menu = false })
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
