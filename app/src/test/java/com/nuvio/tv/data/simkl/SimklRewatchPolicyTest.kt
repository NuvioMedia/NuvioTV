package com.nuvio.tv.data.simkl

import com.nuvio.tv.core.tracking.TrackingEpisode
import com.nuvio.tv.core.tracking.TrackingExternalIds
import com.nuvio.tv.core.tracking.TrackingHistoryItem
import com.nuvio.tv.core.tracking.TrackingMediaKind
import com.nuvio.tv.core.tracking.TrackingMediaReference
import com.nuvio.tv.core.tracking.TrackingScrobbleAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The settings this feature adds and what each combination of them does: the completion threshold, the
 * rewatch mode and the plan it needs.
 *
 * The write on the scrobble and the question raised before a playback are the two places a rewatch can
 * be recorded, so both are covered here as the gates they are: the mode, the plan, the action, whether
 * the playback finished, and whether the item is a repeat viewing at all.
 */
class SimklRewatchPolicyTest {

    @Test
    fun `the threshold is kept inside the range the account accepts`() {
        assertEquals(80, coerceSimklWatchedThresholdPercent(70))
        assertEquals(80, coerceSimklWatchedThresholdPercent(80))
        assertEquals(85, coerceSimklWatchedThresholdPercent(85))
        assertEquals(95, coerceSimklWatchedThresholdPercent(95))
        assertEquals(99, coerceSimklWatchedThresholdPercent(99))
        assertEquals(100, coerceSimklWatchedThresholdPercent(100))
        assertEquals(100, coerceSimklWatchedThresholdPercent(140))
        assertEquals(80, SimklWatchedThresholdRange.first)
        assertEquals(100, SimklWatchedThresholdRange.last)
    }

    @Test
    fun `a start above the completion bar does not ask`() {
        val watched = SimklPriorWatch(wasWatched = true, watchedAtEpochMs = 1_000_000L)

        // Below the bar the question is the normal one: a viewing of something already watched is
        // beginning, and the answer decides whether the stop asks Simkl for a rewatch.
        assertTrue(
            ask(
                mode = SimklRewatchMode.SEMI_AUTOMATIC,
                accountType = "pro",
                priorWatch = watched,
                nowEpochMs = watched.watchedAtEpochMs!! + SIMKL_REWATCH_MIN_GAP_MS,
                progressPercent = 0.0,
            )
        )
        // Above the bar the start only says the playback is running again: the question was asked
        // when this viewing began, and a second one in the middle of it would be noise.
        assertFalse(
            ask(
                mode = SimklRewatchMode.SEMI_AUTOMATIC,
                accountType = "pro",
                priorWatch = watched,
                nowEpochMs = watched.watchedAtEpochMs!! + SIMKL_REWATCH_MIN_GAP_MS,
                progressPercent = 85.0,
            )
        )
    }

    @Test
    fun `a playback that never had a session is not a repeat viewing`() {
        // Above the bar there is no session to repeat: the stop ends a viewing the account already
        // has, so neither the automatic mode nor an open run may open a session for it.
        assertFalse(
            record(
                mode = SimklRewatchMode.AUTOMATIC,
                accountType = "pro",
                hasPlaybackSession = false,
            )
        )
        assertFalse(
            record(
                mode = SimklRewatchMode.SEMI_AUTOMATIC,
                accountType = "pro",
                hasRunningSession = true,
                hasPlaybackSession = false,
            )
        )
        assertTrue(record(mode = SimklRewatchMode.AUTOMATIC, accountType = "pro"))
    }

    @Test
    fun `a resume below the Simkl threshold keeps the viewing that started`() {
        // The player's bar is 80 and the completion point is 87: a pause at 82 is still unfinished.
        assertTrue(simklPlaybackHadSession(false, 82.0, 87.0))
        assertFalse(simklPlaybackHadSession(false, 90.0, 87.0))
        assertFalse(simklPlaybackHadSession(false, 87.0, 87.0))
        assertTrue(simklPlaybackHadSession(true, 90.0, 87.0))
        assertFalse(simklPlaybackHadSession(false, null, 87.0))

        // The derived session is what the policy sees: the same stop writes or stays out by it.
        assertTrue(
            record(
                mode = SimklRewatchMode.AUTOMATIC,
                accountType = "pro",
                progressPercent = 100.0,
                completionThresholdPercent = 87.0,
                hasPlaybackSession = simklPlaybackHadSession(false, 82.0, 87.0),
            )
        )
        assertFalse(
            record(
                mode = SimklRewatchMode.AUTOMATIC,
                accountType = "pro",
                progressPercent = 100.0,
                completionThresholdPercent = 87.0,
                hasPlaybackSession = simklPlaybackHadSession(false, 90.0, 87.0),
            )
        )
    }

    @Test
    fun `the threshold Simkl is told is a whole number inside its own range`() {
        // Simkl drops the decimals, so the client decides with the same floored number it sends.
        assertEquals(96, simklMinProgressPercent(96.0))
        assertEquals(96, simklMinProgressPercent(96.7))
        assertEquals(90, simklMinProgressPercent(90.5))
        // The bounds Simkl documents: 1 to 49 counts as 50, above 100 counts as 100.
        assertEquals(50, simklMinProgressPercent(20.0))
        assertEquals(100, simklMinProgressPercent(140.0))
        // No usable number falls back to the bar Simkl needs to record a watch at all.
        assertEquals(80, simklMinProgressPercent(Double.NaN))
    }

    @Test
    fun `a scrobble query carries the threshold and asks for a rewatch only where it may`() {
        assertEquals(mapOf("min_progress" to "90"), simklScrobbleQuery(90.0, recordRewatch = false))
        assertEquals(
            mapOf("min_progress" to "90", "allow_rewatch" to "yes"),
            simklScrobbleQuery(90.0, recordRewatch = true),
        )
    }

    @Test
    fun `rewatch bookkeeping is off until the user asks for it`() {
        assertEquals(SimklRewatchMode.OFF, SimklRewatchMode.Default)
        assertEquals(SimklRewatchMode.OFF, SimklRewatchMode.fromStorage(null))
        assertEquals(SimklRewatchMode.OFF, SimklRewatchMode.fromStorage("nonsense"))
        assertEquals(SimklRewatchMode.AUTOMATIC, SimklRewatchMode.fromStorage("automatic"))
        assertEquals(SimklRewatchMode.SEMI_AUTOMATIC, SimklRewatchMode.fromStorage("semi_automatic"))
    }

    @Test
    fun `automatic mode writes on every finished stop, semi only where the user said so`() {
        assertTrue(record(SimklRewatchMode.AUTOMATIC, "pro"))
        assertTrue(record(SimklRewatchMode.AUTOMATIC, " VIP "))

        // The plan decides, and every mode leaves the flag off without one.
        assertFalse(record(SimklRewatchMode.AUTOMATIC, "free"))
        assertFalse(record(SimklRewatchMode.AUTOMATIC, null))
        assertFalse(record(SimklRewatchMode.AUTOMATIC, "unconfirmed"))
        assertFalse(record(SimklRewatchMode.SEMI_AUTOMATIC, "pro"))
        assertFalse(record(SimklRewatchMode.OFF, "pro"))

        // Semi-automatic writes in two cases, and only those: the account runs the item already, or
        // the user answered the question before the playback with yes. Never as a guess of its own.
        assertTrue(record(SimklRewatchMode.SEMI_AUTOMATIC, "pro", hasRunningSession = true))
        assertTrue(record(SimklRewatchMode.SEMI_AUTOMATIC, "pro", consented = true))

        // The gates every mode shares still hold for both of them.
        assertFalse(record(SimklRewatchMode.SEMI_AUTOMATIC, "pro", consented = true, progressPercent = 79.0))
        assertFalse(record(SimklRewatchMode.SEMI_AUTOMATIC, "free", consented = true))
        assertFalse(record(SimklRewatchMode.SEMI_AUTOMATIC, "pro", consented = true, action = TrackingScrobbleAction.PAUSE))
    }

    @Test
    fun `only a finished stop carries the flag`() {
        assertFalse(record(SimklRewatchMode.AUTOMATIC, "pro", action = TrackingScrobbleAction.PAUSE))
        assertFalse(record(SimklRewatchMode.AUTOMATIC, "pro", action = TrackingScrobbleAction.START))
        assertFalse(record(SimklRewatchMode.AUTOMATIC, "pro", progressPercent = 79.0))
        assertFalse(record(SimklRewatchMode.SEMI_AUTOMATIC, "pro", consented = true, action = TrackingScrobbleAction.START))
        assertTrue(record(SimklRewatchMode.AUTOMATIC, "pro", progressPercent = 80.0))

        // The threshold is a parameter, not a constant: the same stop passes or fails with it.
        assertFalse(
            record(
                mode = SimklRewatchMode.AUTOMATIC,
                accountType = "pro",
                progressPercent = 89.0,
                completionThresholdPercent = 90.0,
            ),
        )
        assertTrue(
            record(
                mode = SimklRewatchMode.AUTOMATIC,
                accountType = "pro",
                progressPercent = 90.0,
                completionThresholdPercent = 90.0,
            ),
        )
    }

    @Test
    fun `a stop before both the credits and the user bar is not a finished stop`() {
        // The credits start at 93, before the 95 the user set, so the playback is over from 93 on and
        // no rewatch is written for a stop before that.
        val completion = resolvedSimklCompletionPercent(userThresholdPercent = 95.0, contentEndPercent = 93.0)

        assertEquals(93.0, completion, 0.0001)
        assertFalse(
            record(
                mode = SimklRewatchMode.AUTOMATIC,
                accountType = "pro",
                progressPercent = 85.0,
                completionThresholdPercent = completion,
            ),
        )
        assertFalse(
            record(
                mode = SimklRewatchMode.AUTOMATIC,
                accountType = "pro",
                progressPercent = 92.0,
                completionThresholdPercent = completion,
            ),
        )
        assertTrue(
            record(
                mode = SimklRewatchMode.AUTOMATIC,
                accountType = "pro",
                progressPercent = 93.0,
                completionThresholdPercent = completion,
            ),
        )
    }

    @Test
    fun `a credits marker past the user bar does not hold a stop back`() {
        // The marker sits at 99 percent of this release although its credits start earlier, so a stop
        // during the credits comes before it. The user bar was reached, and that finishes the playback.
        val completion = simklCompletionThresholdPercent(userThresholdPercent = 80, contentEndPercent = 99.6)

        assertEquals(80.0, completion, 0.0)
        assertTrue(
            record(
                mode = SimklRewatchMode.AUTOMATIC,
                accountType = "pro",
                progressPercent = 94.0,
                completionThresholdPercent = completion,
            ),
        )
    }

    @Test
    fun `whichever comes first, the credits marker or the user bar, decides`() {
        // Marker above the user bar: the user bar decides.
        assertEquals(
            80.0,
            resolvedSimklCompletionPercent(userThresholdPercent = 80.0, contentEndPercent = 93.0),
            0.0001,
        )
        // Marker below the user bar but above what Simkl needs: the marker decides.
        assertEquals(
            85.0,
            resolvedSimklCompletionPercent(userThresholdPercent = 92.0, contentEndPercent = 85.0),
            0.0001,
        )
        // A user bar under the Simkl bar is raised to it.
        assertEquals(
            80.0,
            resolvedSimklCompletionPercent(userThresholdPercent = 40.0, contentEndPercent = null),
            0.0001,
        )
    }

    @Test
    fun `a marker under the Simkl bar is dropped`() {
        // A marker the account would not count a stop against, because Simkl records a watch only from
        // its own bar up: the user bar decides instead of a marker that could never record anything.
        assertEquals(
            85.0,
            resolvedSimklCompletionPercent(userThresholdPercent = 85.0, contentEndPercent = 79.5),
            0.0001,
        )
        // On the bar it is usable.
        assertEquals(
            80.0,
            resolvedSimklCompletionPercent(userThresholdPercent = 85.0, contentEndPercent = 80.0),
            0.0001,
        )
        assertEquals(
            81.0,
            resolvedSimklCompletionPercent(userThresholdPercent = 95.0, contentEndPercent = 81.0),
            0.0001,
        )
        // No marker at all: the user bar is the completion point.
        assertEquals(
            90.0,
            resolvedSimklCompletionPercent(userThresholdPercent = 90.0, contentEndPercent = null),
            0.0001,
        )
    }

    @Test
    fun `a nonsense threshold falls back to the Simkl bar`() {
        // A threshold that cannot be read is replaced by the bar itself, which is the percentage a
        // stop has to reach for Simkl to count the watch at all.
        assertEquals(80.0, resolvedSimklCompletionPercent(Double.NaN, null), 0.0001)
        assertEquals(80.0, resolvedSimklCompletionPercent(Double.POSITIVE_INFINITY, 79.0), 0.0001)
        assertEquals(80.0, resolvedSimklCompletionPercent(Double.NEGATIVE_INFINITY, 79.0), 0.0001)
        // The bar that replaces it is a threshold like any other, so a later marker cannot raise it.
        assertEquals(80.0, resolvedSimklCompletionPercent(Double.POSITIVE_INFINITY, 93.0), 0.0001)
        assertEquals(80.0, resolvedSimklCompletionPercent(Double.NEGATIVE_INFINITY, 93.0), 0.0001)
        // A marker that cannot be read is dropped and the user bar decides instead.
        assertEquals(90.0, resolvedSimklCompletionPercent(90.0, Double.NaN), 0.0001)
        assertEquals(90.0, resolvedSimklCompletionPercent(90.0, Double.POSITIVE_INFINITY), 0.0001)
    }

    @Test
    fun `the completion bar is the whole number a stop is sent with`() {
        // The marker decides and is floored, the way Simkl reads `min_progress`.
        assertEquals(96.0, simklCompletionThresholdPercent(userThresholdPercent = 100, contentEndPercent = 96.5), 0.0)
        // Without a marker the user's threshold decides.
        assertEquals(95.0, simklCompletionThresholdPercent(userThresholdPercent = 95, contentEndPercent = null), 0.0)
        // A marker under Simkl's own bar cannot be used, so the threshold decides there too.
        assertEquals(88.0, simklCompletionThresholdPercent(userThresholdPercent = 88, contentEndPercent = 70.0), 0.0)
    }

    @Test
    fun `only semi-automatic mode asks, and only before a playback that opens a run`() {
        val nowEpochMs = 10_000_000_000L
        val olderThanTheGap = nowEpochMs - SIMKL_REWATCH_MIN_GAP_MS - 1L
        val insideTheGap = nowEpochMs - SIMKL_REWATCH_MIN_GAP_MS + 1L
        val exactlyOnTheGap = nowEpochMs - SIMKL_REWATCH_MIN_GAP_MS
        val watchedLongAgo = SimklPriorWatch(wasWatched = true, watchedAtEpochMs = olderThanTheGap)

        assertTrue(ask(mode = SimklRewatchMode.SEMI_AUTOMATIC, accountType = "pro", priorWatch = watchedLongAgo))
        assertTrue(
            ask(
                mode = SimklRewatchMode.SEMI_AUTOMATIC,
                accountType = "pro",
                priorWatch = SimklPriorWatch(wasWatched = true, watchedAtEpochMs = exactlyOnTheGap),
            ),
        )

        // The other modes never ask, and neither does a plan that cannot record a rewatch.
        assertFalse(ask(mode = SimklRewatchMode.OFF, accountType = "pro", priorWatch = watchedLongAgo))
        assertFalse(ask(mode = SimklRewatchMode.AUTOMATIC, accountType = "pro", priorWatch = watchedLongAgo))
        assertFalse(ask(mode = SimklRewatchMode.SEMI_AUTOMATIC, accountType = "free", priorWatch = watchedLongAgo))
        assertFalse(ask(mode = SimklRewatchMode.SEMI_AUTOMATIC, accountType = null, priorWatch = watchedLongAgo))

        // An item the account does not hold is not a repeat viewing at all.
        assertFalse(
            ask(mode = SimklRewatchMode.SEMI_AUTOMATIC, accountType = "pro", priorWatch = SimklPriorWatch.None),
        )

        // Simkl folds a watch from the last two days into the session it already has, so a yes would
        // do nothing. A row with no timestamp is asked about, since nothing says otherwise.
        assertFalse(
            ask(
                mode = SimklRewatchMode.SEMI_AUTOMATIC,
                accountType = "pro",
                priorWatch = SimklPriorWatch(wasWatched = true, watchedAtEpochMs = insideTheGap),
            ),
        )
        assertTrue(
            ask(
                mode = SimklRewatchMode.SEMI_AUTOMATIC,
                accountType = "pro",
                priorWatch = SimklPriorWatch(wasWatched = true, watchedAtEpochMs = null),
            ),
        )
    }

    @Test
    fun `rewatches need a plan that allows them, and a free account keeps the picker on off`() {
        assertTrue(isSimklRewatchPlanEligible("pro"))
        assertTrue(isSimklRewatchPlanEligible(" VIP "))
        assertFalse(isSimklRewatchPlanEligible("free"))
        assertFalse(isSimklRewatchPlanEligible(""))
        assertFalse(isSimklRewatchPlanEligible(null))

        // Off is always available, because turning it off never needs the plan.
        assertTrue(isSimklRewatchModeSelectable(SimklRewatchMode.OFF, "free"))
        assertTrue(isSimklRewatchModeSelectable(SimklRewatchMode.OFF, null))
        assertFalse(isSimklRewatchModeSelectable(SimklRewatchMode.SEMI_AUTOMATIC, "free"))
        assertFalse(isSimklRewatchModeSelectable(SimklRewatchMode.AUTOMATIC, null))
        assertTrue(isSimklRewatchModeSelectable(SimklRewatchMode.SEMI_AUTOMATIC, "pro"))
        assertTrue(isSimklRewatchModeSelectable(SimklRewatchMode.AUTOMATIC, "vip"))
    }

    private fun record(
        mode: SimklRewatchMode,
        accountType: String?,
        action: TrackingScrobbleAction = TrackingScrobbleAction.STOP,
        progressPercent: Double = 95.0,
        completionThresholdPercent: Double = SIMKL_REWATCH_MIN_PROGRESS_PERCENT,
        hasRunningSession: Boolean = false,
        consented: Boolean = false,
        hasPlaybackSession: Boolean = true,
    ): Boolean = shouldRecordSimklRewatchOnStop(
        mode = mode,
        accountType = accountType,
        action = action,
        progressPercent = progressPercent,
        completionThresholdPercent = completionThresholdPercent,
        hasRunningSession = hasRunningSession,
        consented = consented,
        hasPlaybackSession = hasPlaybackSession,
    )

    private fun ask(
        mode: SimklRewatchMode,
        accountType: String?,
        priorWatch: SimklPriorWatch,
        nowEpochMs: Long = 10_000_000_000L,
        progressPercent: Double = 0.0,
    ): Boolean = shouldAskToStartSimklRewatch(
        mode = mode,
        accountType = accountType,
        priorWatch = priorWatch,
        nowEpochMs = nowEpochMs,
        progressPercent = progressPercent,
    )
    @Test
    fun `a manual mark is written as a rewatch only where the account can take one`() {
        // The mode and the plan are the gates the scrobble path uses.
        assertFalse(shouldRecordSimklRewatchOnMark(SimklRewatchMode.OFF, "pro", isRepeatViewing = true))
        assertFalse(shouldRecordSimklRewatchOnMark(SimklRewatchMode.AUTOMATIC, "free", isRepeatViewing = true))
        assertFalse(shouldRecordSimklRewatchOnMark(SimklRewatchMode.AUTOMATIC, null, isRepeatViewing = true))

        // An item the account watched before, on a plan that takes rewatches.
        assertTrue(shouldRecordSimklRewatchOnMark(SimklRewatchMode.AUTOMATIC, "pro", isRepeatViewing = true))
        assertTrue(shouldRecordSimklRewatchOnMark(SimklRewatchMode.SEMI_AUTOMATIC, "vip", isRepeatViewing = true))

        // A first watch stays a plain add, even when a run is open elsewhere.
        assertFalse(shouldRecordSimklRewatchOnMark(SimklRewatchMode.AUTOMATIC, "pro", isRepeatViewing = false))
        assertFalse(shouldRecordSimklRewatchOnMark(SimklRewatchMode.SEMI_AUTOMATIC, "pro", isRepeatViewing = false))

        // The explicit action asks for one even where the local history does not know the item.
        assertTrue(
            shouldRecordSimklRewatchOnMark(
                SimklRewatchMode.AUTOMATIC,
                "pro",
                isRepeatViewing = false,
                explicitRewatch = true
            )
        )
        assertFalse(
            shouldRecordSimklRewatchOnMark(
                SimklRewatchMode.OFF,
                "pro",
                isRepeatViewing = false,
                explicitRewatch = true
            )
        )
    }

    @Test
    fun `only a rewatch with an added episode is recorded`() {
        // The three states a history write reports for a session it actually opened or extended.
        assertTrue(simklHistoryRewatchWasRecorded("active", addedCount = 1))
        assertTrue(simklHistoryRewatchWasRecorded("COMPLETED", addedCount = 1))
        assertTrue(simklHistoryRewatchWasRecorded(" closed ", addedCount = 1))

        // An already running session can be named in the answer even when the episode was folded
        // into the original watch. The zero added count is what says the write did nothing.
        assertFalse(simklHistoryRewatchWasRecorded("active", addedCount = 0))
        assertFalse(simklHistoryRewatchWasRecorded("completed", addedCount = 0))

        // A history write inside the 2-day gap is a silent no-op and carries no status at all.
        assertFalse(simklHistoryRewatchWasRecorded(null, addedCount = 0))
        assertFalse(simklHistoryRewatchWasRecorded("", addedCount = 1))
        assertFalse(simklHistoryRewatchWasRecorded("too_soon", addedCount = 1))
        assertFalse(simklHistoryRewatchWasRecorded("first_watch", addedCount = 1))
        assertFalse(simklHistoryRewatchWasRecorded("pro_required", addedCount = 1))
        assertFalse(simklHistoryRewatchWasRecorded("not_eligible", addedCount = 1))
        assertFalse(simklHistoryRewatchWasRecorded("something_new", addedCount = 1))
    }

    private fun historyMark(
        episode: Int,
        wasWatched: Boolean,
        isRewatch: Boolean = false,
        rewatchId: Long? = null,
        imdb: String = "tt1520211"
    ) = SimklHistoryMark(
        item = TrackingHistoryItem(
            media = TrackingMediaReference(
                kind = TrackingMediaKind.SHOW,
                title = "The Walking Dead",
                ids = TrackingExternalIds(imdb = imdb),
                episode = TrackingEpisode(season = 1, number = episode)
            ),
            isRewatch = isRewatch,
            rewatchId = rewatchId
        ),
        wasWatched = wasWatched
    )

    private fun List<TrackingHistoryItem>.numbers() = map { it.media.episode?.number }

    @Test
    fun `marking several episodes leaves out the ones Simkl already has`() {
        val writes = simklHistoryWrites(
            listOf(
                historyMark(1, wasWatched = true),
                historyMark(2, wasWatched = true, isRewatch = true),
                historyMark(3, wasWatched = false)
            )
        )

        assertEquals(listOf<Int?>(3), writes.numbers())
        assertFalse(writes.single().isRewatch)
    }

    @Test
    fun `marking several watched episodes does not open a rewatch`() {
        val writes = simklHistoryWrites(
            listOf(
                historyMark(1, wasWatched = true, isRewatch = true),
                historyMark(2, wasWatched = true, isRewatch = true)
            )
        )

        assertTrue(writes.isEmpty())
    }

    @Test
    fun `marking several watched episodes still continues a running rewatch`() {
        val marks = listOf(
            historyMark(1, wasWatched = true, isRewatch = true, rewatchId = 7482L),
            historyMark(2, wasWatched = true, isRewatch = true, rewatchId = 7482L)
        )

        assertEquals(marks.map { it.item }, simklHistoryWrites(marks))
    }

    @Test
    fun `a new episode marked together with a running rewatch goes as a first watch on its own`() {
        val writes = simklHistoryWrites(
            listOf(
                historyMark(1, wasWatched = true, isRewatch = true, rewatchId = 7482L),
                historyMark(2, wasWatched = false)
            )
        )

        assertEquals(listOf<Int?>(2), writes.numbers())
        assertFalse(writes.single().isRewatch)
    }

    @Test
    fun `a single watched episode is always sent`() {
        val mark = historyMark(1, wasWatched = true)

        assertEquals(listOf(mark.item), simklHistoryWrites(listOf(mark)))
    }
}
