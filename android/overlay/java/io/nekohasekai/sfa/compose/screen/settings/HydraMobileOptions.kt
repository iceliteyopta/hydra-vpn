package io.nekohasekai.sfa.compose.screen.settings

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.nekohasekai.sfa.R
import io.nekohasekai.sfa.compose.theme.GlassDialogShape
import io.nekohasekai.sfa.compose.theme.HydraPanel
import io.nekohasekai.sfa.compose.theme.hydraGlass
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun HydraReleaseCheck(manual: Boolean = false, finished: () -> Unit = {}) {
    val ctx = LocalContext.current
    val prefs = ctx.getSharedPreferences("hydra", 0)
    var url by remember { mutableStateOf("") }
    var status by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        if (!manual && !prefs.getBoolean("updates", true)) return@LaunchedEffect
        try {
            val current = ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionCode
            url = withContext(Dispatchers.IO) {
                HydraReleases.newestApk(HydraReleases.RELEASES_API, current)
            }
            if (url.isNotEmpty()) status = R.string.hydra_new else if (manual) status = R.string.hydra_latest
        } catch (e: java.util.concurrent.CancellationException) { throw e }
        catch (e: Exception) { if (manual) status = R.string.hydra_check_failed }
    }
    if (status != 0) {
        val close = {
            status = 0
            finished()
        }
        val copyLink = status == R.string.hydra_no_download_handler
        AlertDialog(
            onDismissRequest = close,
            modifier = Modifier.hydraGlass(GlassDialogShape),
            shape = GlassDialogShape,
            containerColor = HydraPanel.copy(alpha = .88f),
            text = { Text(stringResource(status)) },
            confirmButton = {
                TextButton(onClick = {
                    when {
                        copyLink -> {
                            val clipboard = ctx.getSystemService(ClipboardManager::class.java)
                            clipboard?.setPrimaryClip(ClipData.newPlainText("Hydra APK", url))
                            close()
                        }
                        url.isEmpty() -> close()
                        else -> try {
                            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
                            close()
                        } catch (_: ActivityNotFoundException) {
                            status = R.string.hydra_no_download_handler
                        } catch (_: SecurityException) {
                            status = R.string.hydra_no_download_handler
                        }
                    }
                }) {
                    Text(stringResource(when {
                        copyLink -> R.string.hydra_copy_download_link
                        url.isEmpty() -> android.R.string.ok
                        else -> R.string.hydra_download
                    }))
                }
            },
            dismissButton = {
                if (url.isNotEmpty()) TextButton(onClick = close) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }
}

@Composable
fun HydraMobileOptions() {
    val prefs = LocalContext.current.getSharedPreferences("hydra", 0)
    for ((key, label) in listOf("updates" to R.string.hydra_updates, "recover" to R.string.hydra_recover)) {
        var value by remember(key) { mutableStateOf(prefs.getBoolean(key, true)) }
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text(stringResource(label), modifier = androidx.compose.ui.Modifier.weight(1f))
            Switch(checked = value, onCheckedChange = { value = it; prefs.edit().putBoolean(key,it).apply() })
        }
    }
    var manual by remember { mutableStateOf(false) }
    TextButton(enabled = !manual, onClick = { manual = true }) { Text(stringResource(R.string.hydra_check)) }
    if (manual) HydraReleaseCheck(true) { manual = false }
}
