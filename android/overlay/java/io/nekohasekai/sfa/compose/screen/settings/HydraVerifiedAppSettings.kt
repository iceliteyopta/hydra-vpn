package io.nekohasekai.sfa.compose.screen.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.nekohasekai.sfa.R
import io.nekohasekai.sfa.bg.HydraVerifiedApps
import io.nekohasekai.sfa.compose.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun VerifiedAppsDialog(close: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var data by remember { mutableStateOf<HydraVerifiedApps.Choices?>(null) }
    var readError by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var currentId by rememberSaveable { mutableStateOf<String?>(null) }
    var search by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf(false) }
    LaunchedEffect(context, reload) {
        try {
            data = withContext(Dispatchers.IO) { HydraVerifiedApps.choices(context) }
            readError = false
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { readError = true }
    }
    fun back() {
        if (busy) return
        if (currentId == null) close() else { currentId = null; saveError = false }
    }
    val choices = data
    val id = currentId
    if (!readError && id != null && choices != null) {
        val previous = choices.grants[id]
        key(id) {
            VerifiedAppEditor(id, choices.apps[id], previous, busy, saveError, ::back) { next ->
                busy = true
                saveError = false
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) { HydraVerifiedApps.save(context, id, previous, next) }
                        val grants = if (next == null) choices.grants - id else choices.grants + (id to next)
                        data = choices.copy(grants = grants)
                        currentId = null
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { saveError = true; reload++ }
                    finally { busy = false }
                }
            }
        }
        return
    }
    RoutingPage(stringResource(R.string.hydra_verified_title), stringResource(R.string.hydra_verified_close), ::back) {
        Spacer(Modifier.height(12.dp))
        if (readError) {
            Text(stringResource(R.string.hydra_verified_read_error))
            TextButton(onClick = { reload++ }) { Text(stringResource(R.string.hydra_smart_retry)) }
        } else if (choices == null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        } else {
            OutlinedTextField(value = search, onValueChange = { search = it }, singleLine = true,
                modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.hydra_smart_search)) })
            val ids = remember(choices, search) {
                (choices.apps.keys + choices.grants.keys)
                    .filter { it.contains(search.trim(), true) || choices.apps[it]?.label?.contains(search.trim(), true) == true }
                    .sortedWith(compareBy<String> { it !in choices.grants }.thenBy { choices.apps[it]?.label?.lowercase() ?: it })
            }
            LazyColumn(contentPadding = PaddingValues(vertical = 12.dp)) {
                if (search.isBlank()) item {
                    Text(stringResource(R.string.hydra_verified_intro), Modifier.padding(bottom = 12.dp),
                        style = MaterialTheme.typography.bodyMedium, color = HydraMuted)
                }
                if (ids.isEmpty()) item { Text(stringResource(R.string.hydra_verified_none), color = HydraMuted) }
                items(ids, key = { it }) { packageId ->
                    val saved = packageId in choices.grants
                    RoutingLink(if (saved) Icons.Outlined.VerifiedUser else Icons.Outlined.Apps,
                        choices.apps[packageId]?.label ?: packageId, if (saved) {
                            stringResource(R.string.hydra_verified_saved) + " · " + packageId
                        } else packageId) { currentId = packageId }
                    HorizontalDivider(color = HydraBorder)
                }
            }
        }
    }
}

@Composable
private fun VerifiedAppEditor(id: String, app: HydraVerifiedApps.App?, previous: HydraVerifiedApps.Grant?,
                              busy: Boolean, failed: Boolean, back: () -> Unit, save: (HydraVerifiedApps.Grant?) -> Unit) {
    val valid = previous?.takeIf { it.signer == app?.signer }
    var all by rememberSaveable(app?.signer) { mutableStateOf(valid?.all ?: false) }
    var hosts by rememberSaveable(app?.signer) { mutableStateOf(ArrayList(valid?.hosts.orEmpty().intersect(app?.hosts.orEmpty()))) }
    val selected = hosts.intersect(app?.hosts.orEmpty())
    val draft = if (app == null || (!all && selected.isEmpty())) null else
        HydraVerifiedApps.Grant(app.signer, all, if (all) emptySet() else selected)
    RoutingPage(app?.label ?: id, stringResource(R.string.hydra_verified_back), back, enabled = !busy,
        action = stringResource(R.string.hydra_save), commit = { save(draft) }, canCommit = draft != previous) {
        LazyColumn(contentPadding = PaddingValues(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item { Text(id, style = MaterialTheme.typography.bodySmall, color = HydraMuted) }
            if (failed) item { Text(stringResource(R.string.hydra_verified_save_error), color = MaterialTheme.colorScheme.error) }
            if (valid == null && previous != null) item { Text(stringResource(R.string.hydra_verified_stale)) }
            if (app != null) {
                item {
                    HydraGlassCard(Modifier.fillMaxWidth()) {
                        Row(Modifier.fillMaxWidth().toggleable(all, enabled = !busy, role = Role.Switch) { all = it }.padding(14.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(stringResource(R.string.hydra_verified_all), style = MaterialTheme.typography.titleMedium)
                                Text(stringResource(R.string.hydra_verified_future), color = HydraMuted, style = MaterialTheme.typography.bodySmall)
                            }
                            Switch(checked = all, onCheckedChange = null)
                        }
                    }
                }
                items(app.hosts.sorted(), key = { it }) { host ->
                    Row(Modifier.fillMaxWidth().toggleable(all || host in selected, enabled = !all && !busy, role = Role.Checkbox) {
                        hosts = ArrayList(if (it) selected + host else selected - host)
                    }.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(host, Modifier.weight(1f))
                        Checkbox(checked = all || host in selected, onCheckedChange = null)
                    }
                    HorizontalDivider(color = HydraBorder)
                }
            }
        }
    }
}
