package com.nuvio.tv.ui.screens.settings

import com.nuvio.tv.data.local.InternalPlayerEngine
import com.nuvio.tv.data.local.NextEpisodeThresholdMode
import com.nuvio.tv.data.local.PlayerPreference
import com.nuvio.tv.data.local.PlayerSettings
import com.nuvio.tv.data.local.StreamAutoPlayMode
import com.nuvio.tv.data.local.StreamAutoPlaySource
import com.nuvio.tv.data.local.SubtitleStyleSettings
import com.nuvio.tv.data.local.VodCacheSizeMode
import com.nuvio.tv.domain.model.DiscoverLocation
import com.nuvio.tv.domain.model.HomeLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.lang.reflect.Modifier

class SettingsSearchCoverageTest {

    private val stubStrings = SettingsStringResolver { resId, args ->
        if (args.isEmpty()) "res_$resId" else "res_${resId}_${args.joinToString("_")}"
    }

    private fun declaredSearchKeyConstants(): Set<String> =
        SettingsSearchKeys::class.java.declaredFields
            .filter { field ->
                Modifier.isStatic(field.modifiers) &&
                    field.type == String::class.java
            }
            .mapNotNull { field ->
                field.isAccessible = true
                field.get(null) as? String
            }
            .toSet()

    private fun visibilityProfiles(): List<SettingsSearchVisibility> = listOf(
        // 1. Signed-out, Modern layout, ExoPlayer, Regex auto-play, Manual VOD cache, all integrations enabled
        SettingsSearchVisibility(
            isPrimaryProfile = true,
            isEssentialMode = false,
            isDebugBuild = true,
            isWatchPartyAvailable = true,
            pluginsEnabled = true,
            inAppUpdatesEnabled = true,
            supportNuvioEnabled = true,
            inAppTrailerPlaybackEnabled = true,
            youTubeTrailerPlaybackEnabled = true,
            isAndroidSPlus = true,
            usesEmailPasswordLogin = false,
            isSignedIn = false,
            amoledMode = true,
            ambientModeEnabled = true,
            selectedHomeLayout = HomeLayout.MODERN,
            heroSectionEnabled = true,
            hasAvailableCatalogs = true,
            modernSidebarEnabled = true,
            discoverLocation = DiscoverLocation.IN_SEARCH,
            continueWatchingEnabled = true,
            useEpisodeThumbnailsInCw = true,
            focusedPosterBackdropExpandEnabled = true,
            focusedPosterBackdropTrailerEnabled = true,
            modernLandscapePostersEnabled = false,
            cardDepthEnabled = true,
            customPosterActive = true,
            detailPageTrailerAutoplayEnabled = true,
            detailPageTrailerPlayInBackground = true,
            streamBadgeShowInPlayer = true,
            streamBadgeHasImport = true,
            playerSettings = PlayerSettings(
                playerPreference = PlayerPreference.INTERNAL,
                internalPlayerEngine = InternalPlayerEngine.EXOPLAYER,
                streamAutoPlayMode = StreamAutoPlayMode.REGEX_MATCH,
                streamAutoPlaySource = StreamAutoPlaySource.ALL_SOURCES,
                streamAutoPlayFallbackOnFailure = true,
                streamAutoPlayNextEpisodeEnabled = true,
                nextEpisodeThresholdMode = NextEpisodeThresholdMode.PERCENTAGE,
                stillWatchingEnabled = true,
                streamAutoPlayPreferBingeGroupForNextEpisode = true,
                postPlayRecommendationsEnabled = true,
                streamReuseLastLinkEnabled = true,
                useLibass = true,
                bufferEngineEnabled = true,
                vodCacheEnabled = true,
                vodCacheSizeMode = VodCacheSizeMode.MANUAL,
                parallelNetworkEnabled = true,
                useParallelConnections = true,
                decoderPriority = 2,
                downmixEnabled = true,
                subtitleStyle = SubtitleStyleSettings(hdrStyleEnabled = true)
            ),
            autoSyncEnabled = true,
            audioSyncFallbackEnabled = true,
            p2pEnabled = true,
            debridHasResolverProvider = true,
            debridEnabled = true,
            debridHasMultipleResolvers = true,
            debridInstantPlaybackLimit = 2,
            usenetHoleFilling = true,
            tmdbEnabled = true,
            mdbListEnabled = true,
            animeSkipEnabled = true,
            traktConnected = true,
            simklConnected = true,
            mdbListConnected = true,
            traktWatchProgressActive = true,
            hasAvailableRatingSources = true,
            optimizeDuringInstallSupported = true,
            autoInstallSupported = true,
            autoInstallEnabled = true
        ),
        // 2. Signed-in, Classic layout, External player, Manual next-episode fallback, Minutes threshold
        SettingsSearchVisibility(
            isPrimaryProfile = true,
            isEssentialMode = false,
            isDebugBuild = false,
            isWatchPartyAvailable = false,
            isSignedIn = true,
            selectedHomeLayout = HomeLayout.CLASSIC,
            heroSectionEnabled = true,
            playerSettings = PlayerSettings(
                playerPreference = PlayerPreference.EXTERNAL,
                internalPlayerEngine = InternalPlayerEngine.AUTO,
                streamAutoPlayMode = StreamAutoPlayMode.MANUAL,
                streamAutoPlayNextEpisodeEnabled = true,
                nextEpisodeThresholdMode = NextEpisodeThresholdMode.MINUTES_BEFORE_END
            )
        ),
        // 3. MPV player engine + Modern Landscape posters disabled trailer expand check
        SettingsSearchVisibility(
            isPrimaryProfile = true,
            isEssentialMode = false,
            selectedHomeLayout = HomeLayout.MODERN,
            modernLandscapePostersEnabled = true,
            focusedPosterBackdropTrailerEnabled = true,
            playerSettings = PlayerSettings(
                playerPreference = PlayerPreference.INTERNAL,
                internalPlayerEngine = InternalPlayerEngine.MVP_PLAYER
            )
        ),
        // 4. Essential Mode
        SettingsSearchVisibility(
            isPrimaryProfile = true,
            isEssentialMode = true,
            pluginsEnabled = true
        )
    )

    @Test
    fun `SettingsSearchBinding validates keys and reasons`() {
        val key = SettingsSearchBinding.Key(SettingsSearchKeys.APPEARANCE_AMOLED)
        assertEquals(SettingsSearchKeys.APPEARANCE_AMOLED, key.key)

        val unsearchable = SettingsSearchBinding.Unsearchable("Modal slider inside dialog")
        assertEquals("Modal slider inside dialog", unsearchable.reason)

        for (blank in listOf("", "   ")) {
            try {
                SettingsSearchBinding.Key(blank)
                fail("Expected IllegalArgumentException for blank Key")
            } catch (_: IllegalArgumentException) {
            }

            try {
                SettingsSearchBinding.Unsearchable(blank)
                fail("Expected IllegalArgumentException for blank Unsearchable reason")
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    @Test
    fun `every declared SettingsSearchKeys constant is produced by catalog across visibility states`() {
        val declaredKeys = declaredSearchKeyConstants()
        assertTrue(declaredKeys.isNotEmpty())

        val producedKeys = mutableSetOf<String>()
        visibilityProfiles().forEach { visibility ->
            val entries = buildSettingsSearchEntries(visibility = visibility, strings = stubStrings)
            val keys = entries.map { it.key }
            assertEquals("Duplicate keys in single visibility profile", keys.size, keys.toSet().size)
            entries.forEach { entry ->
                assertTrue("Entry key must not be blank", entry.key.isNotBlank())
                assertTrue("Entry title must not be blank for ${entry.key}", entry.title.isNotBlank())
                assertTrue("Entry categoryLabel must not be blank for ${entry.key}", entry.categoryLabel.isNotBlank())
            }
            producedKeys.addAll(keys)
        }

        val missingKeys = declaredKeys - producedKeys
        assertEquals("All declared SettingsSearchKeys constants should exist in SettingsSearchCatalog", emptySet<String>(), missingKeys)
    }
}
