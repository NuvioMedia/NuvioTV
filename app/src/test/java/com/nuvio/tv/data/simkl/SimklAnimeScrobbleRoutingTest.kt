package com.nuvio.tv.data.simkl

import com.nuvio.tv.TestPreferencesStore
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.tracking.TrackingMediaKind
import com.nuvio.tv.core.tracking.TrackingMediaReference
import com.nuvio.tv.core.tracking.TrackingScrobbleAction
import com.nuvio.tv.core.tracking.TrackingScrobbleEvent
import com.nuvio.tv.core.tracking.buildTrackingMediaReference
import com.nuvio.tv.data.local.ProfileDataStoreFactory
import com.nuvio.tv.data.local.TraktSettingsDataStore
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Where an anime opened from an IMDb-based catalog is written to Simkl.
 *
 * An IMDb-form episode ID (`tt...:1:8`) carries neither an anime ID nor an anime episode number.
 * Simkl enrichment matches the library row by its IMDb ID and can turn it into an anime reference,
 * but the write still has to name the record Simkl can apply it to: the anime entry itself when the
 * title exists only in Simkl's anime catalog, or the separate TV entry when one exists.
 */
class SimklAnimeScrobbleRoutingTest {

    private val settingsDataStore = TraktSettingsDataStore(
        mockk<ProfileDataStoreFactory>().also { factory ->
            every { factory.get(any(), any()) } returns TestPreferencesStore()
        },
        mockk<ProfileManager>().also { manager ->
            every { manager.activeProfileId } returns MutableStateFlow(1)
        }
    )

    @Test
    fun `an anime-only match scrobbles the Simkl anime entry and its flat episode`() {
        val snapshot = SimklSyncSnapshot(entries = listOf(animeEntry()))
        val reference = imdbEpisodeReference()

        // The catalog names only the IMDb id, so enrichment is what turns the reference into anime.
        assertEquals(TrackingMediaKind.ANIME, snapshot.enrichMediaReference(reference).kind)

        val body = scrobbleBody(snapshot, reference)

        assertTrue("anime" in body)
        assertFalse("show" in body)
        val animeIds = body.getValue("anime").jsonObject.getValue("ids").jsonObject
        assertEquals(ANIME_SIMKL_ID, animeIds.getValue("simkl").jsonPrimitive.content.toLong())
        assertEquals(ANIME_MAL_ID, animeIds.getValue("mal").jsonPrimitive.content.toLong())
        assertEquals(ANIME_ANILIST_ID, animeIds.getValue("anilist").jsonPrimitive.content.toLong())
        assertEquals(SERIES_IMDB_ID, animeIds.getValue("imdb").jsonPrimitive.content)
        val episode = body.getValue("episode").jsonObject
        assertEquals(8, episode.getValue("number").jsonPrimitive.content.toInt())
        assertNull(episode["season"])
    }

    @Test
    fun `an anime with a separate TV entry keeps the season-based write for that TV entry`() {
        // The anime row is listed first so enrichment takes the anime reference; the separate TV
        // entry is what must keep the write on the seasonal show path.
        val animeFirst = scrobbleBody(
            SimklSyncSnapshot(entries = listOf(animeEntry(), tvEntry())),
            imdbEpisodeReference()
        )
        assertSeasonShowBody(animeFirst)
        val animeFirstIds = animeFirst.getValue("show").jsonObject.getValue("ids").jsonObject
        assertNull(animeFirstIds["simkl"])
        assertNull(animeFirstIds["mal"])
        assertNull(animeFirstIds["anilist"])

        // The ordinary order resolves to the TV row directly and names that row's Simkl entry.
        val tvFirst = scrobbleBody(
            SimklSyncSnapshot(entries = listOf(tvEntry(), animeEntry())),
            imdbEpisodeReference()
        )
        assertSeasonShowBody(tvFirst)
        val tvFirstIds = tvFirst.getValue("show").jsonObject.getValue("ids").jsonObject
        assertEquals(TV_SIMKL_ID, tvFirstIds.getValue("simkl").jsonPrimitive.content.toLong())
        assertNull(tvFirstIds["mal"])
        assertNull(tvFirstIds["anilist"])
    }

    @Test
    fun `an anime-only later season resolves to its own Simkl entry and flat episode`() {
        val seasonTwo = SimklLibraryEntry(
            mediaType = SimklMediaType.ANIME,
            animeType = "tv",
            status = SimklListStatus.WATCHING,
            show = SimklMedia(
                title = "$SERIES_TITLE Season 2",
                year = 2026,
                ids = buildJsonObject {
                    put("simkl", SECOND_ANIME_SIMKL_ID)
                    put("imdb", SERIES_IMDB_ID)
                    put("tvdb", SERIES_TVDB_ID)
                    put("mal", SECOND_ANIME_MAL_ID)
                }
            ),
            seasons = listOf(
                SimklSeason(
                    number = 1,
                    episodes = (1..12).map { number ->
                        // TVDB S2E13.. maps to flat episodes 1..12 of the second Simkl entry.
                        SimklEpisode(
                            number = number,
                            tvdb = SimklEpisodeMapping(season = 2, episode = 12 + number)
                        )
                    }
                )
            )
        )
        val snapshot = SimklSyncSnapshot(entries = listOf(animeEntry(), seasonTwo))
        val reference = buildTrackingMediaReference(
            contentType = "series",
            parentMetaId = SERIES_IMDB_ID,
            videoId = "$SERIES_IMDB_ID:2:13",
            title = SERIES_TITLE,
            releaseInfo = "2026",
            seasonNumber = 2,
            episodeNumber = 13
        )

        val body = scrobbleBody(snapshot, reference)

        assertTrue("anime" in body)
        assertFalse("show" in body)
        val animeIds = body.getValue("anime").jsonObject.getValue("ids").jsonObject
        assertEquals(SECOND_ANIME_SIMKL_ID, animeIds.getValue("simkl").jsonPrimitive.content.toLong())
        assertEquals(SECOND_ANIME_MAL_ID, animeIds.getValue("mal").jsonPrimitive.content.toLong())
        // The first season's anime-only IDs must not ride along with the second season's entry.
        assertNull(animeIds["anilist"])
        val episode = body.getValue("episode").jsonObject
        assertEquals(1, episode.getValue("number").jsonPrimitive.content.toInt())
        assertNull(episode["season"])
    }

    @Test
    fun `a split-cour season selects the Simkl row that maps the episode and its flat number`() {
        val snapshot = SimklSyncSnapshot(
            entries = listOf(animeEntry(), splitCourSecondEntry())
        )
        val reference = imdbEpisodeReference(season = 1, episode = 13)

        val body = scrobbleBody(snapshot, reference)

        assertTrue("anime" in body)
        assertFalse("show" in body)
        val animeIds = body.getValue("anime").jsonObject.getValue("ids").jsonObject
        assertEquals(SPLIT_COUR_SECOND_SIMKL_ID, animeIds.getValue("simkl").jsonPrimitive.content.toLong())
        assertEquals(SPLIT_COUR_SECOND_MAL_ID, animeIds.getValue("mal").jsonPrimitive.content.toLong())
        // The first cour's anime-only IDs must not ride along with the second cour's entry.
        assertNull(animeIds["anilist"])
        val episode = body.getValue("episode").jsonObject
        assertEquals(1, episode.getValue("number").jsonPrimitive.content.toInt())
        assertNull(episode["season"])
    }

    @Test
    fun `a split-cour episode whose Simkl row is absent keeps the season-based show write`() {
        // Only the first cour is in the user's Simkl library. Episode 13 belongs to the missing
        // second cour, so the write must not be flattened onto the first cour's entry.
        val snapshot = SimklSyncSnapshot(entries = listOf(animeEntry()))
        val reference = imdbEpisodeReference(season = 1, episode = 13)

        val body = scrobbleBody(snapshot, reference)

        assertSeasonShowBody(body, episodeNumber = 13)
        val showIds = body.getValue("show").jsonObject.getValue("ids").jsonObject
        assertNull(showIds["simkl"])
        assertNull(showIds["mal"])
        assertNull(showIds["anilist"])
    }

    @Test
    fun `an anime episode without a tvdb mapping keeps the season-based show write`() {
        val noMappingEntry = animeEntry().copy(
            seasons = listOf(
                SimklSeason(
                    number = 1,
                    episodes = (1..12).map { number -> SimklEpisode(number = number) }
                )
            )
        )
        val snapshot = SimklSyncSnapshot(entries = listOf(noMappingEntry))

        val body = scrobbleBody(snapshot, imdbEpisodeReference())

        assertSeasonShowBody(body, episodeNumber = 8)
        val showIds = body.getValue("show").jsonObject.getValue("ids").jsonObject
        assertNull(showIds["simkl"])
        assertNull(showIds["mal"])
        assertNull(showIds["anilist"])
    }

    private fun assertSeasonShowBody(body: JsonObject, episodeNumber: Int = 8) {
        assertTrue("show" in body)
        assertFalse("anime" in body)
        val showIds = body.getValue("show").jsonObject.getValue("ids").jsonObject
        assertEquals(SERIES_IMDB_ID, showIds.getValue("imdb").jsonPrimitive.content)
        assertEquals(SERIES_TVDB_ID, showIds.getValue("tvdb").jsonPrimitive.content)
        val episode = body.getValue("episode").jsonObject
        assertEquals(1, episode.getValue("season").jsonPrimitive.content.toInt())
        assertEquals(episodeNumber, episode.getValue("number").jsonPrimitive.content.toInt())
    }

    private fun scrobbleBody(
        snapshot: SimklSyncSnapshot,
        reference: TrackingMediaReference
    ): JsonObject {
        val engine = RecordingEngine(
            SimklRawHttpResponse(201, """{"id":7,"action":"scrobble","progress":92}""")
        )
        val client = SimklApiClient(
            engine = engine,
            configuration = SimklApiConfiguration("client-id", "nuvio", "1.0"),
            authorization = { testSimklAuthorization() },
            onUnauthorized = {},
            nowEpochMs = { 0L },
            sleep = {},
            retryJitterMs = { 0L }
        )
        val authRepository = mockk<SimklAuthRepository>(relaxed = true)
        every { authRepository.state } returns MutableStateFlow(
            SimklAuthState(isAuthenticated = true, accountType = "vip")
        )
        val syncRepository = mockk<SimklSyncRepository>(relaxed = true)
        every { syncRepository.state } returns MutableStateFlow(SimklSyncState(snapshot = snapshot))
        every { syncRepository.currentEntryIndex() } returns null
        val scrobbler = SimklTrackingScrobbler(
            authRepository = authRepository,
            syncRepository = syncRepository,
            mutationService = SimklMutationService(client),
            rewatchConsentRepository = mockk(relaxed = true),
            settingsDataStore = settingsDataStore
        )

        runBlocking {
            scrobbler.scrobble(
                TrackingScrobbleAction.STOP,
                TrackingScrobbleEvent(reference, 92.0)
            )
        }

        assertEquals(listOf("/scrobble/stop"), engine.paths)
        return Json.parseToJsonElement(engine.bodies.single()).jsonObject
    }

    private fun imdbEpisodeReference(
        season: Int = 1,
        episode: Int = 8
    ): TrackingMediaReference = buildTrackingMediaReference(
        contentType = "series",
        parentMetaId = SERIES_IMDB_ID,
        videoId = "$SERIES_IMDB_ID:$season:$episode",
        title = SERIES_TITLE,
        releaseInfo = "2026",
        seasonNumber = season,
        episodeNumber = episode
    )

    private fun animeEntry(): SimklLibraryEntry = SimklLibraryEntry(
        mediaType = SimklMediaType.ANIME,
        animeType = "tv",
        status = SimklListStatus.WATCHING,
        show = SimklMedia(
            title = SERIES_TITLE,
            year = 2026,
            ids = buildJsonObject {
                put("simkl", ANIME_SIMKL_ID)
                put("imdb", SERIES_IMDB_ID)
                put("tvdb", SERIES_TVDB_ID)
                put("mal", ANIME_MAL_ID)
                put("anilist", ANIME_ANILIST_ID)
            }
        ),
        seasons = listOf(
            SimklSeason(
                number = 1,
                episodes = (1..12).map { number ->
                    SimklEpisode(
                        number = number,
                        tvdb = SimklEpisodeMapping(season = 1, episode = number)
                    )
                }
            )
        )
    )

    private fun splitCourSecondEntry(): SimklLibraryEntry = SimklLibraryEntry(
        mediaType = SimklMediaType.ANIME,
        animeType = "tv",
        status = SimklListStatus.WATCHING,
        show = SimklMedia(
            title = "$SERIES_TITLE Part 2",
            year = 2026,
            ids = buildJsonObject {
                put("simkl", SPLIT_COUR_SECOND_SIMKL_ID)
                put("imdb", SERIES_IMDB_ID)
                put("tvdb", SERIES_TVDB_ID)
                put("mal", SPLIT_COUR_SECOND_MAL_ID)
            }
        ),
        seasons = listOf(
            SimklSeason(
                number = 1,
                episodes = (1..13).map { number ->
                    // TVDB S1E13.. maps to flat episodes 1..13 of the second cour's entry.
                    SimklEpisode(
                        number = number,
                        tvdb = SimklEpisodeMapping(season = 1, episode = 12 + number)
                    )
                }
            )
        )
    )

    private fun tvEntry(): SimklLibraryEntry = SimklLibraryEntry(
        mediaType = SimklMediaType.SHOWS,
        status = SimklListStatus.WATCHING,
        show = SimklMedia(
            title = SERIES_TITLE,
            year = 2026,
            ids = buildJsonObject {
                put("simkl", TV_SIMKL_ID)
                put("imdb", SERIES_IMDB_ID)
                put("tvdb", SERIES_TVDB_ID)
            }
        )
    )

    private class RecordingEngine(private val response: SimklRawHttpResponse) : SimklHttpEngine {
        val paths = mutableListOf<String>()
        val bodies = mutableListOf<String>()

        override suspend fun execute(
            method: String,
            url: String,
            headers: Map<String, String>,
            body: String
        ): SimklRawHttpResponse {
            paths += url.substringAfter("api.simkl.com").substringBefore('?')
            bodies += body
            return response
        }
    }

    private companion object {
        const val SERIES_TITLE = "Magic Knight Rayearth"
        const val SERIES_IMDB_ID = "tt36623444"
        const val SERIES_TVDB_ID = "456789"
        const val ANIME_SIMKL_ID = 1234567L
        const val ANIME_MAL_ID = 61234L
        const val ANIME_ANILIST_ID = 198765L
        const val SECOND_ANIME_SIMKL_ID = 1234568L
        const val SECOND_ANIME_MAL_ID = 61235L
        const val SPLIT_COUR_SECOND_SIMKL_ID = 1234569L
        const val SPLIT_COUR_SECOND_MAL_ID = 61236L
        const val TV_SIMKL_ID = 7654321L
    }
}
