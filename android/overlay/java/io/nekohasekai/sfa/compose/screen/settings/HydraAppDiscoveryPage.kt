package io.nekohasekai.sfa.compose.screen.settings

import android.os.Build
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.nekohasekai.sfa.R
import io.nekohasekai.sfa.bg.HydraAppDiscovery
import io.nekohasekai.sfa.bg.CatalogKind
import io.nekohasekai.sfa.bg.CatalogRefresh
import io.nekohasekai.sfa.bg.HydraCatalog
import io.nekohasekai.sfa.bg.HydraVerifiedApps.Signal
import io.nekohasekai.sfa.bg.HydraSmartPolicy
import io.nekohasekai.sfa.compose.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
internal fun RussianAppDiscovery(initial: HydraSmartPolicy, close: () -> Unit, done: (HydraSmartPolicy) -> Unit) {
    val context = LocalContext.current.applicationContext
    var attempt by remember { mutableIntStateOf(0) }
    var results by remember(attempt) { mutableStateOf<HydraAppDiscovery.Scan?>(null) }
    var refresh by remember(attempt) { mutableStateOf<CatalogRefresh?>(null) }
    var failed by remember(attempt) { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var showAll by rememberSaveable { mutableStateOf(false) }
    var chosen by rememberSaveable { mutableStateOf(HashMap(initial.book.discoveredApps)) }
    val policy = remember(initial) { initial.copy(mode = "ru") }
    val preset = remember(policy) { policy.presetCandidates() }
    val reserved = remember(policy) { policy.assignedApps() + preset }

    LaunchedEffect(context, attempt) {
        try {
            suspend fun scan() = withContext(Dispatchers.IO) { HydraAppDiscovery(context).scan() }
            results = scan()
            var status = HydraCatalog.refreshIfDue(context, force = attempt > 0, kind = CatalogKind.APPS)
            // The dashboard may already be fetching the same snapshot.
            for (retry in 1..40) {
                if (status != CatalogRefresh.IN_PROGRESS) break
                delay(500)
                status = HydraCatalog.refreshIfDue(context, kind = CatalogKind.APPS)
            }
            val current = withContext(Dispatchers.IO) { HydraCatalog.info(context, CatalogKind.APPS) }
            if (current != null && current.version != results?.version) results = scan()
            refresh = status
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
    }

    val matches = results?.apps.orEmpty()
    val available = remember(matches, reserved) { matches.filterNot { it.id in reserved } }
    val listed = remember(available) { available.filter { it.reason.signal == Signal.LISTED } }
    val visible = remember(matches, showAll, query, chosen) {
        val text = query.trim()
        matches.filter {
            if (text.isNotEmpty()) it.id.contains(text, true) || it.label.contains(text, true)
            else showAll || it.reason.signal != Signal.OTHER || chosen[it.id] == it.signer
        }.groupBy {
            when (it.reason.signal) {
                Signal.LISTED, Signal.VERIFIED -> R.string.hydra_find_matches
                Signal.OTHER -> R.string.hydra_find_other
                else -> R.string.hydra_find_possible
            }
        }
    }
    val selected = available.count { chosen[it.id] == it.signer }
    RoutingPage(stringResource(R.string.hydra_find_title), stringResource(android.R.string.cancel), close,
        action = stringResource(R.string.hydra_smart_done), canCommit = results != null, commit = {
            done(initial.withDiscovery(chosen, available.associate { it.id to it.signer }))
        }) {
        if (failed) {
            Text(stringResource(R.string.hydra_smart_apps_error), color = HydraWarn, modifier = Modifier.padding(top = 16.dp))
            TextButton(onClick = { attempt++ }) { Text(stringResource(R.string.hydra_smart_retry)) }
        } else if (results == null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(stringResource(R.string.hydra_find_scanning), modifier = Modifier.padding(vertical = 16.dp))
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.hydra_find_count, visible.values.sumOf { it.size }, selected), Modifier.weight(1f),
                    color = HydraCyan, style = MaterialTheme.typography.titleSmall)
                IconButton(onClick = { attempt++ }) {
                    Icon(Icons.Outlined.Refresh, stringResource(R.string.hydra_find_again))
                }
            }
            OutlinedTextField(value = query, onValueChange = { query = it }, singleLine = true,
                modifier = Modifier.fillMaxWidth(), placeholder = { Text(stringResource(R.string.hydra_smart_search)) })
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                FilterChip(selected = showAll, onClick = { showAll = !showAll; query = "" },
                    label = { Text(stringResource(R.string.hydra_find_all)) })
                Spacer(Modifier.width(10.dp))
                val count = results?.size ?: 0
                Text(stringResource(when {
                    refresh == CatalogRefresh.FAILED -> R.string.hydra_find_offline
                    refresh == null -> R.string.hydra_find_updating
                    else -> R.string.hydra_find_total
                }, count), style = MaterialTheme.typography.bodySmall, color = HydraMuted)
            }
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 16.dp)) {
                item {
                    if (query.isBlank()) HydraGlassCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(stringResource(if (Build.VERSION.SDK_INT >= 31) R.string.hydra_find_method
                                else R.string.hydra_find_legacy), style = MaterialTheme.typography.bodySmall, color = HydraMuted)
                            Text(stringResource(R.string.hydra_find_preview), style = MaterialTheme.typography.bodyMedium)
                            if (initial.mode != "ru") Text(stringResource(R.string.hydra_route_mode),
                                style = MaterialTheme.typography.bodySmall, color = HydraWarn)
                            if (selected > 0) Text(stringResource(R.string.hydra_route_preset_warn),
                                style = MaterialTheme.typography.bodySmall, color = HydraWarn)
                        }
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        if (query.isBlank() && listed.isNotEmpty()) TextButton(onClick = {
                            chosen = HashMap(chosen).apply { for (app in listed) put(app.id, app.signer) }
                        }, enabled = listed.any { chosen[it.id] != it.signer }, modifier = Modifier.weight(1f, fill = false)) {
                            Text(stringResource(R.string.hydra_find_select, listed.size))
                        }
                        if (chosen.isNotEmpty()) TextButton(onClick = { chosen = hashMapOf() }) {
                            Text(stringResource(R.string.hydra_find_clear))
                        }
                    }
                    if (visible.isEmpty()) Text(stringResource(R.string.hydra_smart_no_matches),
                        Modifier.padding(vertical = 16.dp), color = HydraMuted)
                }
                for ((heading, group) in visible) {
                    item(key = heading) {
                        Text(stringResource(heading), Modifier.padding(vertical = 10.dp), color = HydraCyan,
                            style = MaterialTheme.typography.titleSmall)
                    }
                    items(group, key = { it.id }) { app ->
                        val locked = app.id in reserved
                        val checked = !locked && chosen[app.id] == app.signer
                        val reason = when {
                            app.id in preset -> stringResource(R.string.hydra_route_auto)
                            locked -> stringResource(R.string.hydra_find_assigned)
                            else -> when (app.reason.signal) {
                                Signal.LISTED -> stringResource(R.string.hydra_find_listed)
                                Signal.VERIFIED -> stringResource(R.string.hydra_find_verified, app.reason.host.orEmpty())
                                Signal.DECLARED -> stringResource(R.string.hydra_find_declared, app.reason.host.orEmpty())
                                Signal.RUSTORE -> stringResource(R.string.hydra_find_store)
                                Signal.PACKAGE -> stringResource(R.string.hydra_find_package)
                                Signal.CYRILLIC -> stringResource(R.string.hydra_find_cyrillic)
                                Signal.OTHER -> stringResource(R.string.hydra_find_manual)
                            }
                        }
                        HorizontalDivider(color = HydraBorder)
                        Row(Modifier.fillMaxWidth().toggleable(checked, enabled = !locked, role = Role.Checkbox) { check ->
                            chosen = HashMap(chosen).apply { if (check) put(app.id, app.signer) else remove(app.id) }
                        }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(app.label, style = MaterialTheme.typography.titleMedium, maxLines = 2,
                                    overflow = TextOverflow.Ellipsis)
                                Text(app.id, style = MaterialTheme.typography.bodySmall, color = HydraMuted)
                                Text(reason, style = MaterialTheme.typography.labelMedium,
                                    color = if (locked) HydraMuted else if (app.reason.signal == Signal.LISTED) HydraGood else HydraCyan)
                            }
                            if (!locked) Checkbox(checked, onCheckedChange = null)
                        }
                    }
                }
            }
        }
    }
}
