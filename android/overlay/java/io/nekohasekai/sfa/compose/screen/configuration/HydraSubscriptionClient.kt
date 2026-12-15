package io.nekohasekai.sfa.compose.screen.configuration

import io.nekohasekai.libbox.Libbox
import io.nekohasekai.sfa.Application
import io.nekohasekai.sfa.R
import io.nekohasekai.sfa.utils.HTTPClient
import kotlinx.coroutines.CancellationException
import java.io.File

internal object HydraSubscriptionClient {
    fun load(input: String): String {
        val source = HydraSubscription.source(input)
            ?: error(Application.application.getString(R.string.hydra_invalid_subscription))
        // Network and decoder exceptions can contain the entire URL or credentials.
        val body = try {
            HTTPClient().use { it.getString(source.url) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            error(Application.application.getString(R.string.hydra_download_failed))
        }
        return try {
            HydraSubscription.convert(body).also { Libbox.checkConfig(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            error(Application.application.getString(R.string.hydra_subscription_format))
        }
    }

    fun refresh(url: String, file: File) = HydraSubscription.replaceIfChanged(file, load(url))
}
