package com.nuvio.tv.data.repository

import com.nuvio.tv.data.remote.api.AddonApi
import com.nuvio.tv.domain.model.AddonProblem
import com.squareup.moshi.JsonDataException
import com.squareup.moshi.JsonEncodingException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

/**
 * Asks each addon for its manifest to find the ones that no longer work. The installed list cannot
 * tell: it keeps showing a cached manifest after the server is gone.
 */
class AddonHealthChecker @Inject constructor(
    private val api: AddonApi
) {
    private sealed interface Probe {
        data object Healthy : Probe
        data class Failed(val problem: AddonProblem) : Probe
    }

    /**
     * Emits the problems found, by base URL. Failures a sleeping server would also give are tried
     * once more with a longer timeout, and only appear in the second emission. Until then those
     * addons keep what [known] says about them, so a repeated check does not make badges flicker.
     */
    fun check(
        baseUrls: Collection<String>,
        known: Map<String, AddonProblem> = emptyMap()
    ): Flow<Map<String, AddonProblem>> = flow {
        val urls = baseUrls.distinct()
        val first = probeAll(urls, FIRST_TIMEOUT_MS)
        val retry = first.filterValues { it.isWorthRetrying() }.keys
        emit(problems(first - retry) + known.filterKeys { it in retry })
        if (retry.isNotEmpty()) {
            emit(problems(first + probeAll(retry, RETRY_TIMEOUT_MS)))
        }
    }

    /** When no addon answers at all, the device is most likely offline, so none is blamed. */
    private fun problems(probes: Map<String, Probe>): Map<String, AddonProblem> {
        val failed = probes.mapNotNull { (url, probe) -> (probe as? Probe.Failed)?.let { url to it.problem } }.toMap()
        val offline = failed.size == probes.size && failed.values.all { it == AddonProblem.NotResponding }
        return if (offline) emptyMap() else failed
    }

    private fun Probe.isWorthRetrying(): Boolean = when (val problem = (this as? Probe.Failed)?.problem) {
        AddonProblem.NotResponding -> true
        is AddonProblem.HttpError -> problem.code >= 500
        else -> false
    }

    private suspend fun probeAll(urls: Collection<String>, timeoutMs: Long): Map<String, Probe> = coroutineScope {
        val permits = Semaphore(MAX_CONCURRENT)
        urls.map { url ->
            async { permits.withPermit { url to probe(url, timeoutMs) } }
        }.awaitAll().toMap()
    }

    private suspend fun probe(baseUrl: String, timeoutMs: Long): Probe = try {
        val response = withTimeoutOrNull(timeoutMs) { api.getManifestUncached(addonManifestUrl(baseUrl)) }
        when {
            response == null -> Probe.Failed(AddonProblem.NotResponding)
            !response.isSuccessful -> Probe.Failed(AddonProblem.HttpError(response.code()))
            response.body() == null -> Probe.Failed(AddonProblem.InvalidManifest)
            else -> Probe.Healthy
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: JsonDataException) {
        Probe.Failed(AddonProblem.InvalidManifest)
    } catch (e: JsonEncodingException) {
        // An IOException too, but one that means the server did answer.
        Probe.Failed(AddonProblem.InvalidManifest)
    } catch (e: Exception) {
        Probe.Failed(AddonProblem.NotResponding)
    }

    private companion object {
        const val MAX_CONCURRENT = 6
        const val FIRST_TIMEOUT_MS = 15_000L
        const val RETRY_TIMEOUT_MS = 30_000L
    }
}
