package com.nuvio.tv.core.tracking

import android.util.Log
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.data.local.TraktSettingsDataStore
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

interface TrackingRatingProvider {
    val providerId: TrackingProviderId
    val changes: Flow<Any?>

    fun supports(media: TrackingMediaReference): Boolean

    fun rating(media: TrackingMediaReference): Double?

    suspend fun rate(profileId: Int, media: TrackingMediaReference, rating: Int?): TrackingMutationResult

    fun onEnabled() = Unit
}

data class TrackingRatingState(
    val provider: TrackingProviderId? = null,
    val rating: Double? = null,
    /** The other connected services a rating given here is also written to, in display order. */
    val mirrors: List<TrackingProviderId> = emptyList()
) {
    val isAvailable: Boolean
        get() = provider != null
}

/**
 * What one rating write did.
 *
 * [saved] follows the service the rating is shown from, since that is the value the screen shows.
 * [failed] names every service the write did not reach, that one first when it failed too.
 */
data class TrackingRatingWrite(
    val saved: Boolean,
    val failed: List<TrackingProviderId> = emptyList()
)

@Singleton
class TrackingRatings @Inject constructor(
    providers: Set<@JvmSuppressWildcards TrackingRatingProvider>,
    private val trackingProviders: TrackingProviderRegistry,
    private val settings: TraktSettingsDataStore,
    private val profiles: ProfileManager
) {
    private val providersById = providers.associateBy(TrackingRatingProvider::providerId)
    private val recent = MutableStateFlow<Map<String, Double?>>(emptyMap())
    private val mirrorScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val source: StateFlow<TrackingProviderId?> = settings.ratingSource
    val rateOnAllServices: StateFlow<Boolean> = settings.rateOnAllServices

    fun observe(media: TrackingMediaReference): Flow<TrackingRatingState> =
        combine(
            listOf(source, rateOnAllServices, recent) +
                trackingProviders.providers().map(TrackingProvider::isAuthenticated) +
                providersById.values.map(TrackingRatingProvider::changes)
        ) { current(media) }.distinctUntilChanged()

    fun current(media: TrackingMediaReference): TrackingRatingState {
        val provider = provider(media) ?: return TrackingRatingState()
        val key = media.ratingKey(provider.providerId)
        val stored = provider.rating(media)
        val overrides = recent.value
        val rating = if (key in overrides) {
            if (overrides[key] == stored) recent.update { it - key }
            overrides[key]
        } else {
            stored
        }
        return TrackingRatingState(provider.providerId, rating, mirrors(provider, media).map(TrackingRatingProvider::providerId))
    }

    suspend fun rate(media: TrackingMediaReference, rating: Int?): TrackingRatingWrite = withContext(NonCancellable) {
        require(rating == null || rating in 1..MAX)
        val provider = provider(media) ?: return@withContext TrackingRatingWrite(saved = false)
        val result = writeTrackingRating(
            primary = provider,
            mirrors = mirrors(provider, media),
            profileId = profiles.activeProfileId.value,
            media = media,
            rating = rating,
            mirrorScope = mirrorScope,
            mirrorWaitMs = MIRROR_WAIT_MS
        )
        if (result.saved) recent.update { it + (media.ratingKey(provider.providerId) to rating?.toDouble()) }
        result
    }

    suspend fun setSource(source: TrackingProviderId?) {
        settings.setRatingSource(source)
        withTimeoutOrNull(SOURCE_APPLY_TIMEOUT_MS) { this@TrackingRatings.source.first { it == source } }
        source?.let(providersById::get)?.onEnabled()
    }

    suspend fun setRateOnAllServices(enabled: Boolean) {
        settings.setRateOnAllServices(enabled)
        withTimeoutOrNull(SOURCE_APPLY_TIMEOUT_MS) { rateOnAllServices.first { it == enabled } }
    }

    fun availableSources(connected: Set<TrackingProviderId>): List<TrackingProviderId> =
        providersById.keys.filter { it in connected }.sortedBy { it.ordinal }

    private fun provider(media: TrackingMediaReference): TrackingRatingProvider? {
        val source = source.value ?: return null
        if (!trackingProviders.isAuthenticated(source)) return null
        return providersById[source]?.takeIf { it.supports(media) }
    }

    private fun mirrors(primary: TrackingRatingProvider, media: TrackingMediaReference): List<TrackingRatingProvider> {
        if (!rateOnAllServices.value) return emptyList()
        return providersById.values
            .filter { it !== primary && trackingProviders.isAuthenticated(it.providerId) && it.supports(media) }
            .sortedBy { it.providerId.ordinal }
    }

    private fun TrackingMediaReference.ratingKey(provider: TrackingProviderId): String = buildString {
        append(profiles.activeProfileId.value)
        append(':')
        append(provider.storageId)
        append(':')
        append(stableKey)
        episode?.let {
            append(':')
            append(it.season ?: -1)
            append(':')
            append(it.number)
        }
    }

    companion object {
        const val MAX = 10
        private const val SOURCE_APPLY_TIMEOUT_MS = 2_000L
        private const val MIRROR_WAIT_MS = 3_000L
    }
}

/**
 * Writes one rating to the service it is shown from and, at the same time, to [mirrors].
 *
 * Only [primary] decides [TrackingRatingWrite.saved], because the rating on screen is read from it.
 * A mirror that already holds the new value is left alone.
 *
 * A removal goes to every mirror, even one that shows no rating: a service can hold a rating it has
 * not read yet, such as an episode whose Trakt numbering is still being resolved. Its failure is only
 * reported where a rating was known to exist, because a service may answer the removal of something
 * it never rated as an item it could not find.
 *
 * Mirrors get [mirrorWaitMs] past the end of the primary write, so a slow service cannot hold the
 * rating panel open. A mirror still running then finishes in [mirrorScope], and only its outcome goes
 * unreported.
 */
internal suspend fun writeTrackingRating(
    primary: TrackingRatingProvider,
    mirrors: List<TrackingRatingProvider>,
    profileId: Int,
    media: TrackingMediaReference,
    rating: Int?,
    mirrorScope: CoroutineScope,
    mirrorWaitMs: Long
): TrackingRatingWrite {
    val mirrorWrites = mirrors.mapNotNull { mirror ->
        val stored = mirror.rating(media)
        if (rating != null && stored == rating.toDouble()) return@mapNotNull null
        MirrorWrite(
            providerId = mirror.providerId,
            reportsFailure = rating != null || stored != null,
            result = mirrorScope.async { mirror.save(profileId, media, rating) }
        )
    }
    val saved = primary.save(profileId, media, rating)
    withTimeoutOrNull(mirrorWaitMs) { mirrorWrites.map(MirrorWrite::result).awaitAll() }
    val failed = buildList {
        if (!saved) add(primary.providerId)
        mirrorWrites.forEach { write ->
            if (write.reportsFailure && write.result.isCompleted && !write.result.await()) add(write.providerId)
        }
    }
    return TrackingRatingWrite(saved, failed)
}

private class MirrorWrite(
    val providerId: TrackingProviderId,
    val reportsFailure: Boolean,
    val result: Deferred<Boolean>
)

private suspend fun TrackingRatingProvider.save(
    profileId: Int,
    media: TrackingMediaReference,
    rating: Int?
): Boolean = try {
    rate(profileId, media, rating).isComplete
} catch (error: CancellationException) {
    throw error
} catch (error: Exception) {
    Log.w(TRACKING_RATINGS_TAG, "Rating write to ${providerId.storageId} failed", error)
    false
}

private const val TRACKING_RATINGS_TAG = "TrackingRatings"
