package com.nuvio.tv.ui.screens.settings

import com.nuvio.tv.R
import com.nuvio.tv.core.debrid.DebridProviders
import com.nuvio.tv.data.local.InternalPlayerEngine
import com.nuvio.tv.data.local.PlayerPreference
import com.nuvio.tv.data.local.PlayerSettings
import com.nuvio.tv.data.local.SubtitleStyleSettings
import com.nuvio.tv.domain.model.HomeLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSearchVisibilityTest {

    private val stubStrings = SettingsStringResolver { resId, args ->
        if (args.isEmpty()) "res_$resId" else "res_${resId}_${args.joinToString("_")}"
    }

    private fun keysFor(visibility: SettingsSearchVisibility): List<String> =
        buildSettingsSearchEntries(visibility = visibility, strings = stubStrings).map { it.key }

    @Test
    fun `all generated keys are unique even when all optional sections are enabled`() {
        val fullVisibility = SettingsSearchVisibility(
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
            isSignedIn = true,
            amoledMode = true,
            ambientModeEnabled = true,
            selectedHomeLayout = HomeLayout.CLASSIC,
            heroSectionEnabled = true,
            hasAvailableCatalogs = true,
            modernSidebarEnabled = true,
            continueWatchingEnabled = true,
            useEpisodeThumbnailsInCw = true,
            focusedPosterBackdropExpandEnabled = true,
            focusedPosterBackdropTrailerEnabled = true,
            cardDepthEnabled = true,
            customPosterActive = true,
            detailPageTrailerAutoplayEnabled = true,
            detailPageTrailerPlayInBackground = true,
            streamBadgeShowInPlayer = true,
            streamBadgeHasImport = true,
            playerSettings = PlayerSettings(
                playerPreference = PlayerPreference.INTERNAL,
                internalPlayerEngine = InternalPlayerEngine.AUTO,
                useLibass = true,
                bufferEngineEnabled = true,
                vodCacheEnabled = true,
                parallelNetworkEnabled = true,
                useParallelConnections = true,
                subtitleStyle = SubtitleStyleSettings(hdrStyleEnabled = true),
                streamReuseLastLinkEnabled = true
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
        )

        val entries = buildSettingsSearchEntries(fullVisibility, stubStrings)
        val keys = entries.map { it.key }
        assertEquals(keys.size, keys.toSet().size)
        assertTrue(keys.isNotEmpty())
    }

    @Test
    fun `secondary profile omits account and profiles categories`() {
        val keys = keysFor(
            SettingsSearchVisibility(
                isPrimaryProfile = false,
                isEssentialMode = false,
                isDebugBuild = false
            )
        )
        assertFalse(SettingsSearchKeys.ACCOUNT_SIGN_IN in keys)
        assertFalse(SettingsSearchKeys.ACCOUNT_SIGN_OUT in keys)
        assertFalse(SettingsSearchKeys.PROFILES_MANAGE in keys)
        assertTrue(SettingsSearchKeys.ADVANCED_SWITCH_TO_ESSENTIAL in keys)
        assertTrue(SettingsSearchKeys.ADVANCED_SPEED_TEST in keys)
        assertTrue(SettingsSearchKeys.APPEARANCE_COLOR_THEME in keys)
    }

    @Test
    fun `essential mode swaps playback entries and restricts layout and discovery`() {
        val keys = keysFor(
            SettingsSearchVisibility(
                isPrimaryProfile = true,
                isEssentialMode = true,
                pluginsEnabled = true
            )
        )

        assertTrue(SettingsSearchKeys.ESSENTIAL_STREAM_SELECTION in keys)
        assertTrue(SettingsSearchKeys.ESSENTIAL_SUBTITLE_LANG in keys)
        assertTrue(SettingsSearchKeys.ADVANCED_SWITCH_TO_ADVANCED in keys)

        assertFalse(SettingsSearchKeys.PLAYBACK_DEFAULT_PLAYER in keys)
        assertFalse(SettingsSearchKeys.PLAYBACK_BUF_CUSTOM in keys)
        assertFalse(SettingsSearchKeys.DISCOVERY_PLUGINS in keys)
        assertFalse(SettingsSearchKeys.DISCOVERY_CATALOG_ORDER in keys)
        assertFalse(SettingsSearchKeys.DISCOVERY_COLLECTIONS in keys)
        assertFalse(SettingsSearchKeys.ADVANCED_FAST_HORIZONTAL in keys)
    }

    @Test
    fun `playstore flavor flags hide plugins updates support and youtube trailers`() {
        val keys = keysFor(
            SettingsSearchVisibility(
                isPrimaryProfile = true,
                isEssentialMode = false,
                pluginsEnabled = false,
                inAppUpdatesEnabled = false,
                supportNuvioEnabled = false,
                inAppTrailerPlaybackEnabled = false,
                youTubeTrailerPlaybackEnabled = false
            )
        )

        assertFalse(SettingsSearchKeys.DISCOVERY_PLUGINS in keys)
        assertFalse(SettingsSearchKeys.PLAYBACK_ALLOWED_PLUGINS in keys)
        assertFalse(SettingsSearchKeys.ABOUT_UPDATE_CHANNEL in keys)
        assertFalse(SettingsSearchKeys.ABOUT_CHECK_UPDATES in keys)
        assertFalse(SettingsSearchKeys.ABOUT_SUPPORT_NUVIO in keys)
        assertFalse(SettingsSearchKeys.TMDB_TRAILERS in keys)
        assertFalse(SettingsSearchKeys.LAYOUT_DETAIL_TRAILER_4K in keys)
        assertTrue(SettingsSearchKeys.ABOUT_PRIVACY_POLICY in keys)
        assertTrue(SettingsSearchKeys.ABOUT_LICENSES in keys)
    }

    @Test
    fun `watch party and debug follow availability flags`() {
        val hiddenKeys = keysFor(SettingsSearchVisibility(isDebugBuild = false, isWatchPartyAvailable = false))
        assertFalse(SettingsSearchKeys.WATCH_PARTY_OPEN in hiddenKeys)
        assertFalse(SettingsSearchKeys.DEBUG_PLAYBACK_ERROR in hiddenKeys)

        val shownKeys = keysFor(SettingsSearchVisibility(isDebugBuild = true, isWatchPartyAvailable = true))
        assertTrue(SettingsSearchKeys.WATCH_PARTY_OPEN in shownKeys)
        assertTrue(SettingsSearchKeys.DEBUG_PLAYBACK_ERROR in shownKeys)
    }

    @Test
    fun `player engine gates exoplayer mpv and buffer sections`() {
        val mpvKeys = keysFor(
            SettingsSearchVisibility(
                playerSettings = PlayerSettings(internalPlayerEngine = InternalPlayerEngine.MVP_PLAYER)
            )
        )
        assertTrue(SettingsSearchKeys.PLAYBACK_VIDEO_MPV_HWDEC in mpvKeys)
        assertFalse(SettingsSearchKeys.PLAYBACK_VIDEO_DV7 in mpvKeys)
        assertFalse(SettingsSearchKeys.PLAYBACK_BUF_CUSTOM in mpvKeys)
        assertFalse(SettingsSearchKeys.ADVANCED_DV7_CONVERSION_MODE in mpvKeys)

        val exoKeys = keysFor(
            SettingsSearchVisibility(
                playerSettings = PlayerSettings(internalPlayerEngine = InternalPlayerEngine.EXOPLAYER)
            )
        )
        assertFalse(SettingsSearchKeys.PLAYBACK_VIDEO_MPV_HWDEC in exoKeys)
        assertTrue(SettingsSearchKeys.PLAYBACK_VIDEO_DV7 in exoKeys)
        assertTrue(SettingsSearchKeys.PLAYBACK_BUF_CUSTOM in exoKeys)
        assertTrue(SettingsSearchKeys.ADVANCED_DV7_CONVERSION_MODE in exoKeys)
    }

    @Test
    fun `home layout and parent toggles control child options`() {
        val gridKeys = keysFor(
            SettingsSearchVisibility(
                selectedHomeLayout = HomeLayout.GRID,
                amoledMode = false,
                ambientModeEnabled = false,
                cardDepthEnabled = false
            )
        )
        assertFalse(SettingsSearchKeys.LAYOUT_FULLSCREEN_HERO in gridKeys)
        assertTrue(SettingsSearchKeys.LAYOUT_SHOW_HERO in gridKeys)
        assertFalse(SettingsSearchKeys.LAYOUT_FOCUSED_EXPAND in gridKeys)
        assertFalse(SettingsSearchKeys.APPEARANCE_AMOLED_SURFACES in gridKeys)
        assertFalse(SettingsSearchKeys.APPEARANCE_AMBIENT_TIMEOUT in gridKeys)
        assertFalse(SettingsSearchKeys.LAYOUT_CARD_DEPTH_EDGE in gridKeys)

        val modernKeys = keysFor(
            SettingsSearchVisibility(
                selectedHomeLayout = HomeLayout.MODERN,
                amoledMode = true,
                ambientModeEnabled = true,
                cardDepthEnabled = true
            )
        )
        assertTrue(SettingsSearchKeys.LAYOUT_FULLSCREEN_HERO in modernKeys)
        assertFalse(SettingsSearchKeys.LAYOUT_SHOW_HERO in modernKeys)
        assertTrue(SettingsSearchKeys.LAYOUT_FOCUSED_EXPAND in modernKeys)
        assertTrue(SettingsSearchKeys.APPEARANCE_AMOLED_SURFACES in modernKeys)
        assertTrue(SettingsSearchKeys.APPEARANCE_AMBIENT_TIMEOUT in modernKeys)
        assertTrue(SettingsSearchKeys.LAYOUT_CARD_DEPTH_EDGE in modernKeys)
    }

    @Test
    fun `sign in vs sign out switches with auth state and debrid rules follow resolver`() {
        val signedOutKeys = keysFor(
            SettingsSearchVisibility(
                isSignedIn = false,
                debridHasResolverProvider = false,
                debridEnabled = false
            )
        )
        assertTrue(SettingsSearchKeys.ACCOUNT_SIGN_IN in signedOutKeys)
        assertFalse(SettingsSearchKeys.ACCOUNT_SIGN_OUT in signedOutKeys)
        DebridProviders.visible().forEach { provider ->
            assertTrue(SettingsSearchKeys.debridProvider(provider.id) in signedOutKeys)
        }
        assertFalse(SettingsSearchKeys.DEBRID_MAX_RESULTS in signedOutKeys)

        val signedInKeys = keysFor(
            SettingsSearchVisibility(
                isSignedIn = true,
                debridHasResolverProvider = true,
                debridEnabled = true
            )
        )
        assertFalse(SettingsSearchKeys.ACCOUNT_SIGN_IN in signedInKeys)
        assertTrue(SettingsSearchKeys.ACCOUNT_SIGN_OUT in signedInKeys)
        assertTrue(SettingsSearchKeys.DEBRID_MAX_RESULTS in signedInKeys)
    }

    @Test
    fun `licenses and attribution is indexed once as an external destination`() {
        val entries = buildSettingsSearchEntries(SettingsSearchVisibility(), stubStrings)
        val licenseEntries = entries.filter { it.key == SettingsSearchKeys.ABOUT_LICENSES }
        assertEquals(1, licenseEntries.size)
        val entry = licenseEntries.single()
        assertEquals("res_${R.string.about_licenses_attributions}", entry.title)
        assertEquals(SettingsSearchTarget.LicensesAttributions, entry.target)
        assertTrue(entry.isExternalTarget)
    }
}
