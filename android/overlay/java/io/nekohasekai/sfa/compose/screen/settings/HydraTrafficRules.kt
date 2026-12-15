package io.nekohasekai.sfa.compose.screen.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.nekohasekai.sfa.R
import io.nekohasekai.sfa.bg.HydraRule
import io.nekohasekai.sfa.bg.HydraSmartPolicy
import io.nekohasekai.sfa.bg.HydraSmartRouting
import io.nekohasekai.sfa.compose.theme.*
import io.nekohasekai.sfa.database.ProfileManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

private val types = mapOf(
    "domain_suffix" to (R.string.hydra_route_suffix to "example.org, example.com"),
    "domain" to (R.string.hydra_route_exact to "www.example.org"),
    "domain_keyword" to (R.string.hydra_route_keyword to "example"),
    "ip_cidr" to (R.string.hydra_route_ip to "192.168.0.0/16, 2001:db8::/32"),
    "package_name" to (R.string.hydra_route_package to "com.example.app"),
    "port" to (R.string.hydra_route_port to "80, 443"),
    "geosite" to (R.string.hydra_route_geosite to "category-ads-all"),
    "geoip" to (R.string.hydra_route_geoip to "ru"),
)

@Composable
internal fun routeName(target: String) = when (target) {
    "direct" -> stringResource(R.string.hydra_smart_direct)
    "vpn" -> stringResource(R.string.hydra_smart_vpn)
    "block" -> stringResource(R.string.hydra_rule_block)
    else -> stringResource(R.string.hydra_route_via, target.removePrefix("tag:"))
}

@Composable
private fun RuleChoice(label: String, current: String, options: List<String>,
                       title: @Composable (String) -> String, choose: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Row(Modifier.fillMaxWidth().clickable { open = true }.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(label, color = HydraMuted, style = MaterialTheme.typography.labelMedium)
                Text(title(current), color = HydraCyan, style = MaterialTheme.typography.titleMedium)
            }
            Icon(Icons.Outlined.KeyboardArrowDown, null, tint = HydraMuted)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (value in options) DropdownMenuItem(text = { Text(title(value)) },
                onClick = { open = false; choose(value) })
        }
    }
}

@Composable
internal fun TrafficRules(initial: HydraSmartPolicy, close: () -> Unit, done: (HydraSmartPolicy) -> Unit) {
    var draft by rememberSaveable(stateSaver = policySaver) { mutableStateOf(initial) }
    var editing by rememberSaveable { mutableIntStateOf(-1) }
    var tunnels by remember { mutableStateOf<List<String>?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(initial.profileId) {
        try {
            tunnels = withContext(Dispatchers.IO) {
                val p = checkNotNull(ProfileManager.get(initial.profileId))
                HydraSmartRouting.tunnels(JSONObject(File(p.typed.path).readText())).map { "tag:" + it }
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
    }
    val choices = listOf("vpn", "direct") + tunnels.orEmpty()
    val book = draft.book
    val rules = book.rules
    val invalid = book.fallback !in choices || rules.any { it.enabled && it.target !in choices && it.target != "block" }
    fun change(action: MutableList<HydraRule>.() -> Unit) {
        draft = draft.copy(book = book.copy(rules = rules.toMutableList().apply(action)))
    }
    if (editing >= 0) {
        RuleEditor(rules.getOrNull(editing), choices + "block", initial.vpnApps + initial.directApps + initial.outsideApps,
            { editing = -1 }) { rule ->
            change {
                if (rule == null) removeAt(editing)
                else if (editing == size) add(rule) else set(editing, rule)
            }
            editing = -1
        }
        return
    }
    RoutingPage(stringResource(R.string.hydra_traffic_rules), stringResource(android.R.string.cancel), close,
        action = stringResource(R.string.hydra_smart_done), commit = { done(draft) },
        canCommit = tunnels != null && !invalid) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Text(stringResource(R.string.hydra_route_note), color = HydraMuted, style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(12.dp))
                Button(onClick = { editing = rules.size }, enabled = tunnels != null,
                    shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Icon(Icons.Outlined.Add, null)
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.hydra_add_rule))
                }
                if (failed) Text(stringResource(R.string.hydra_empty), color = HydraWarn)
                else if (tunnels == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                else if (invalid) Text(stringResource(R.string.hydra_route_no_tunnel), color = HydraBad)
            }
            if (rules.isEmpty()) item {
                Text(stringResource(R.string.hydra_route_desktop), color = HydraMuted, style = MaterialTheme.typography.bodyMedium)
            }
            itemsIndexed(rules) { index, rule ->
                val color = when (rule.target) { "block" -> HydraBad; "direct" -> HydraGood; else -> HydraCyan }
                HydraGlassCard(Modifier.fillMaxWidth()) {
                    Row(Modifier.fillMaxWidth().clickable { editing = index }.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).alpha(if (rule.enabled) 1f else .55f)) {
                            Text("${index + 1}   " + stringResource(types.getValue(rule.kind).first),
                                color = HydraMuted, style = MaterialTheme.typography.labelMedium)
                            Text(rule.values.joinToString(", "), maxLines = 3, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodyLarge)
                        }
                        Switch(checked = rule.enabled, onCheckedChange = { change { set(index, rule.copy(enabled = it)) } })
                    }
                    HorizontalDivider(color = HydraBorder)
                    Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) {
                            Text(routeName(rule.target), color = color, style = MaterialTheme.typography.labelLarge,
                                maxLines = 2, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.background(color.copy(alpha = .11f), RoundedCornerShape(10.dp))
                                    .clickable { editing = index }.padding(horizontal = 9.dp, vertical = 5.dp))
                        }
                        IconButton(enabled = index > 0, onClick = { change { add(index - 1, removeAt(index)) } }) {
                            Icon(Icons.Outlined.KeyboardArrowUp, stringResource(R.string.hydra_route_up))
                        }
                        IconButton(enabled = index < rules.lastIndex, onClick = { change { add(index + 1, removeAt(index)) } }) {
                            Icon(Icons.Outlined.KeyboardArrowDown, stringResource(R.string.hydra_route_down))
                        }
                        IconButton(onClick = { editing = index }) {
                            Icon(Icons.Outlined.Edit, stringResource(R.string.hydra_route_edit))
                        }
                    }
                }
            }
            item {
                HydraGlassCard(Modifier.fillMaxWidth()) {
                    RuleChoice(stringResource(R.string.hydra_route_fallback), book.fallback, choices, { routeName(it) }) {
                        draft = draft.copy(book = book.copy(fallback = it))
                    }
                }
            }
        }
    }
}

@Composable
private fun RuleEditor(original: HydraRule?, choices: List<String>, fixedApps: Set<String>,
                       close: () -> Unit, apply: (HydraRule?) -> Unit) {
    val context = LocalContext.current.applicationContext
    var kind by rememberSaveable { mutableStateOf(original?.kind ?: "domain_suffix") }
    var value by rememberSaveable { mutableStateOf(original?.values?.joinToString(", ").orEmpty()) }
    var target by rememberSaveable { mutableStateOf(original?.target ?: "direct") }
    var confirm by remember { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val parsed = remember(kind, value, target) {
        runCatching { HydraRule.parse(kind, value, target, original?.enabled ?: true) }.getOrNull()
    }
    val conflict = kind == "package_name" && parsed?.values?.any { it in fixedApps } == true
    RoutingPage(stringResource(if (original == null) R.string.hydra_add_rule else R.string.hydra_route_edit),
        stringResource(android.R.string.cancel), close, action = stringResource(R.string.hydra_smart_done),
        commit = { if (parsed != null) apply(parsed) }, canCommit = parsed != null && target in choices && !conflict) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            HydraGlassCard(Modifier.fillMaxWidth()) {
                RuleChoice(stringResource(R.string.hydra_match), kind, HydraRule.kinds,
                    { stringResource(types.getValue(it).first) }) {
                    if (kind != it) { kind = it; value = ""; query = "" }
                }
                HorizontalDivider(color = HydraBorder)
                RuleChoice(stringResource(R.string.hydra_route_target), target, choices, { routeName(it) }) { target = it }
            }
            OutlinedTextField(value, onValueChange = { value = it }, modifier = Modifier.fillMaxWidth(),
                minLines = 3, maxLines = 7, shape = RoundedCornerShape(14.dp), isError = value.isNotBlank() && parsed == null,
                label = { Text(stringResource(R.string.hydra_route_input)) },
                placeholder = { Text(types.getValue(kind).second) })
            if (value.isNotBlank() && parsed == null) Text(stringResource(R.string.hydra_route_invalid), color = HydraBad)
            if (target !in choices) Text(stringResource(R.string.hydra_route_no_tunnel), color = HydraBad)
            if (conflict) Text(stringResource(R.string.hydra_route_overridden), color = HydraWarn)
            if (kind == "geosite" || kind == "geoip") Text(stringResource(R.string.hydra_route_geo_hint), color = HydraMuted)
            if (original != null) {
                TextButton(onClick = { confirm = true }) { Text(stringResource(R.string.hydra_route_delete), color = HydraBad) }
            }
            if (kind == "package_name") {
                val apps by produceState(initialValue = emptyList<Pair<String, String>>(), context) {
                    this.value = withContext(Dispatchers.IO) {
                        val pm = context.packageManager
                        runCatching { pm.getInstalledApplications(0).map { it.loadLabel(pm).toString() to it.packageName }
                            .sortedBy { it.first.lowercase() } }.getOrDefault(emptyList())
                    }
                }
                OutlinedTextField(query, { query = it }, modifier = Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text(stringResource(R.string.hydra_find_app)) })
                val selected = parsed?.values.orEmpty()
                apps.filter { it.first.contains(query, true) || it.second.contains(query, true) }.take(12).forEach { (name, id) ->
                    val checked = id in selected
                    Row(Modifier.fillMaxWidth().clickable {
                        value = (if (checked) selected - id else selected + id).joinToString(", ")
                    }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked, null)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(name)
                            Text(id, style = MaterialTheme.typography.bodySmall, color = HydraMuted)
                        }
                    }
                }
            }
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text(stringResource(R.string.hydra_route_delete_confirm)) },
        confirmButton = { TextButton(onClick = { apply(null) }) { Text(stringResource(R.string.hydra_route_delete), color = HydraBad) } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(android.R.string.cancel)) } })
}
