package com.nuvio.tv.baselineprofile

import android.util.Log
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import java.util.regex.Pattern

private const val LOG_TAG = "NuvioJourneys"

/** The user journeys that are compiled into the baseline profile and measured by the benchmark. */
internal enum class Journey(val key: String) {
    /** Home screen: vertical rows plus a long horizontal poster scroll. */
    HOME_SCROLL("home-scroll"),

    /** Home screen: rapid focus fling used as the fast-scroll guard rail. */
    FAST_SCROLL("fast-scroll"),

    /** Home to detail to episodes and back. */
    NAVIGATION("navigation"),

    /** Detail screen to player, including the overlay show/hide cycle. */
    PLAYER("player"),

    /** Drawer walk over the library and the settings screens. */
    SETTINGS_LIBRARY("settings-library")
}

/** Outcome of a journey, used to report how much of the journey was actually reachable. */
internal data class JourneyResult(
    val journey: Journey,
    val reachedDetail: Boolean = false,
    val reachedPlayer: Boolean = false,
    val degraded: Boolean = false,
    val note: String = ""
)

/**
 * Runs [journey] on the device, preparation included.
 *
 * Every journey is tolerant: a missing catalog, an absent player or an empty row only marks
 * the journey as degraded instead of throwing, so one slow screen never fails the whole run.
 */
internal fun UiDevice.runJourney(journey: Journey, packageName: String): JourneyResult {
    return try {
        prepareForJourney(packageName)
        performJourney(journey)
    } catch (e: Exception) {
        JourneyResult(journey, degraded = true, note = "exception: ${e.message}")
    }
}

/**
 * Brings the app into the state the journeys expect: content seeded, onboarding skipped,
 * a profile picked and the focus parked on the content grid.
 */
internal fun UiDevice.prepareForJourney(packageName: String) {
    prepareHome(packageName)
    focusContentGrid()
}

/**
 * Runs the measured part of [journey]. The device is expected to be on the home screen with
 * the focus inside the content grid.
 */
internal fun UiDevice.performJourney(journey: Journey): JourneyResult {
    return when (journey) {
        Journey.HOME_SCROLL -> homeScrollJourney()
        Journey.FAST_SCROLL -> fastScrollJourney()
        Journey.NAVIGATION -> navigationJourney()
        Journey.PLAYER -> playerJourney()
        Journey.SETTINGS_LIBRARY -> settingsLibraryJourney()
    }
}

/** Moves focus out of the drawer into the content grid. */
internal fun UiDevice.focusContentGrid() {
    pressDPadRight()
    waitForIdle()
    Thread.sleep(300)
}

/**
 * Home scroll: 20+ horizontal poster steps plus a vertical pass over the rows.
 */
internal fun UiDevice.homeScrollJourney(): JourneyResult {
    // Horizontal poster scroll, well past 20 items so the lazy rows keep composing.
    dpad("right", steps = 24, delayMs = 130L)
    // Vertical pass over the rows.
    dpad("down", steps = 10, delayMs = 160L)
    dpad("up", steps = 4, delayMs = 160L)
    // One more horizontal sweep on a different row.
    dpad("right", steps = 12, delayMs = 130L)
    waitForIdle()
    Thread.sleep(500)
    return JourneyResult(Journey.HOME_SCROLL)
}

/**
 * Fast scroll: the same horizontal travel without waiting for the UI to settle between the
 * D-pad events, which is the closest equivalent of a fast drag on a touch device.
 *
 * The journey is D-pad only: a TV user has no touch screen, and a touch fling would leave the
 * window in touch mode, which changes the focus behaviour of the D-pad navigation.
 */
private fun UiDevice.fastScrollJourney(): JourneyResult {
    // Rapid focus travel without idle waits: the deterministic part of the fast scroll.
    repeat(18) {
        runCatching { pressDPadRight() }
        Thread.sleep(35)
    }
    waitForIdle()
    Thread.sleep(600)

    return JourneyResult(
        journey = Journey.FAST_SCROLL,
        degraded = false,
        note = "rapid d-pad only"
    )
}

/**
 * Navigation: home to a detail screen, into the episodes list and back to home.
 */
private fun UiDevice.navigationJourney(): JourneyResult {
    val opened = openDetail()
    if (!opened) {
        return JourneyResult(Journey.NAVIGATION, degraded = true, note = "no title could be opened")
    }

    dpad("right", steps = 4, delayMs = 200L)
    val seriesAttempt = focusSeriesDetail()
    val series = seriesAttempt >= 0
    if (series) {
        dpad("right", steps = 8, delayMs = 250L)
        dpad("left", steps = 5, delayMs = 250L)
        dpad("down", steps = 1, delayMs = 400L)
        dpad("right", steps = 10, delayMs = 250L)
        dpad("left", steps = 10, delayMs = 250L)
        dpad("up", steps = 1, delayMs = 400L)
        dpad("right", steps = 1, delayMs = 600L)
        dpad("down", steps = 1, delayMs = 400L)
        dpad("right", steps = 6, delayMs = 250L)
        dpad("left", steps = 3, delayMs = 250L)
        dpad("up", steps = 3, delayMs = 300L)
    }
    dpad("down", steps = 3, delayMs = 200L)
    dpad("up", steps = 2, delayMs = 200L)

    repeat(3) {
        if (awaitDetailScreen(timeoutMs = 1_000)) goBack(steps = 1)
    }
    if (seriesAttempt != 0) {
        pressDPadUp()
        waitForIdle()
    }
    return JourneyResult(
        Journey.NAVIGATION,
        reachedDetail = true,
        note = "episodes=$series"
    )
}

private fun UiDevice.focusSeriesDetail(attempts: Int = 4): Int {
    repeat(attempts) { attempt ->
        repeat(2) {
            pressDPadDown()
            waitForIdle()
            if (awaitSeasonTabs(timeoutMs = 4_000)) return attempt
        }
        dpad("up", steps = 2, delayMs = 300L)
        goBack(steps = 1)
        if (attempt == 0) pressDPadDown() else pressDPadRight()
        waitForIdle()
        Thread.sleep(400)
        pressDPadCenter()
        waitForIdle()
        if (!awaitDetailScreen(timeoutMs = 12_000)) return -1
    }
    return -1
}

private fun UiDevice.awaitPlayLabel(timeoutMs: Long): String? {
    val pattern = Pattern.compile("^(${Pattern.quote(Labels.PLAY)}|${Pattern.quote(Labels.RESUME)})( S\\d+ E\\d+)?$")
    val deadline = System.currentTimeMillis() + timeoutMs
    do {
        val label = runCatching {
            findObject(By.text(pattern))?.text ?: findObject(By.desc(pattern))?.contentDescription
        }.getOrNull()
        if (label != null) return label
        Thread.sleep(200)
    } while (System.currentTimeMillis() < deadline)
    return null
}

private fun UiDevice.awaitSeasonTabs(timeoutMs: Long): Boolean {
    val deadline = System.currentTimeMillis() + timeoutMs
    do {
        val found = runCatching {
            findObject(By.textStartsWith("Season ")) != null || findObject(By.text("Specials")) != null
        }.getOrDefault(false)
        if (found) return true
        Thread.sleep(200)
    } while (System.currentTimeMillis() < deadline)
    return false
}

/**
 * Player: opens the detail screen and starts playback.
 *
 * The full stream sources are not available in every environment, so the trailer of the
 * detail screen is used as the playback surface. When neither is reachable the journey
 * degrades: no D-pad press is sent, because a press on whatever happens to be focused would
 * toggle the library or the playback state and the measured frames would not be player frames.
 */
private fun UiDevice.playerJourney(): JourneyResult {
    if (!openDetail()) {
        return JourneyResult(Journey.PLAYER, degraded = true, note = "no title could be opened")
    }

    var inPlayer = false
    // Prefer the real playback button, fall back to the trailer player. Both buttons carry
    // their label as content-desc on the emulator (no text node), so both accessors are checked.
    val playLabel = awaitPlayLabel(timeoutMs = 3_500)
    if (playLabel != null) {
        focusAndSelect(playLabel, maxSteps = 8, requireGone = false)
        inPlayer = playFromStreamPicker() || awaitPlayerSurface()
    }
    if (!inPlayer && (awaitExactText(Labels.PLAY_TRAILER, timeoutMs = 2_000) || awaitExactDesc(Labels.PLAY_TRAILER, timeoutMs = 1_500))) {
        focusAndSelect(Labels.PLAY_TRAILER, maxSteps = 12, requireGone = false)
        inPlayer = awaitPlayerSurface()
    }

    if (inPlayer) {
        // Let the surface play for a few seconds.
        Thread.sleep(5_000)
        toggleOverlay()
        // Leave the player again.
        goBack(steps = 1)
        return JourneyResult(Journey.PLAYER, reachedDetail = true, reachedPlayer = true)
    }

    // Degraded path: no playable surface. No D-pad press is sent here on purpose.
    // DEBUG: dump what the journey actually saw, so the degradation is diagnosable.
    runCatching {
        val hasPlayDesc = findObject(By.desc("Play")) != null
        val hasPlayText = findObject(By.text("Play")) != null
        val hasUnavailable = findObject(By.textContains("navailable")) != null
        Log.w(LOG_TAG, "Player diag: playDesc=$hasPlayDesc playText=$hasPlayText unavailable=$hasUnavailable")
    }
    return JourneyResult(
        journey = Journey.PLAYER,
        reachedDetail = true,
        degraded = true,
        note = "no playable surface, player journey not measurable"
    )
}

/**
 * Waits for the player surface.
 *
 * The detail screen carries a transport-like button row of its own (Seek bar, Subtitles,
 * Audio tracks, Chapters, Sources, Watch party) as content descriptions, so the player is
 * recognised only by markers that cannot exist on the detail screen:
 * - the `Pause` content description, which exists only while media is actually playing;
 * - the trailer overlay's `Press back to exit trailer` text;
 * - the stream picker's `Sources` **title**, which is a text node - the detail screen's
 *   `Sources` is a content description on a button.
 */
private fun UiDevice.awaitPlayerSurface(timeoutMs: Long = 20_000): Boolean {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < deadline) {
        if (awaitExactDesc("Pause", timeoutMs = 500L)) return true
        if (awaitExactText("Press back to exit trailer", timeoutMs = 500L)) return true
        if (awaitExactText(Labels.SOURCES_TITLE, timeoutMs = 500L)) return true
    }
    return false
}

private fun UiDevice.playFromStreamPicker(): Boolean {
    val pickerShown = awaitExactDesc(Labels.STREAM_PICKER_REFRESH, timeoutMs = CONTENT_TIMEOUT_MS) &&
        awaitExactText(Labels.STREAM_PICKER_ALL, timeoutMs = 2_000)
    if (!pickerShown) return false
    Thread.sleep(3_000)
    pressDPadDown()
    waitForIdle()
    Thread.sleep(600)
    pressDPadCenter()
    waitForIdle()
    val left = wait(Until.gone(By.text(Labels.STREAM_PICKER_ALL)), 30_000) == true
    Log.i(LOG_TAG, "Stream picker: second stream selected, picker closed=$left")
    if (left) Thread.sleep(10_000)
    return left
}

/** Shows the player overlay and hides it again. */
private fun UiDevice.toggleOverlay() {
    // Center shows the transport controls.
    runCatching { pressDPadCenter() }
    waitForIdle()
    Thread.sleep(1_500)
    // Center again hides them again.
    runCatching { pressDPadCenter() }
    waitForIdle()
    Thread.sleep(1_000)
}

/**
 * Settings and library walk over the drawer entries.
 */
private fun UiDevice.settingsLibraryJourney(): JourneyResult {
    val libraryOpened = openDrawerItem(Labels.LIBRARY)
    if (libraryOpened) {
        Thread.sleep(2_000)
        dpad("down", steps = 3, delayMs = 200L)
        goBack(steps = 1)
    }

    val settingsOpened = openDrawerItem(Labels.SETTINGS)
    if (settingsOpened) {
        Thread.sleep(2_000)
        dpad("down", steps = 3, delayMs = 200L)
        goBack(steps = 1)
    }

    return JourneyResult(
        journey = Journey.SETTINGS_LIBRARY,
        degraded = !(libraryOpened && settingsOpened),
        note = "library=$libraryOpened settings=$settingsOpened"
    )
}

/**
 * Opens a detail screen by activating the focused poster.
 * Returns false when the home screen has no title to open.
 */
internal fun UiDevice.openDetail(): Boolean {
    // The detail screen exposes its own actions, the home screen does not.
    if (awaitDetailScreen(timeoutMs = 1_000)) return true

    // Walk into the grid and pick the first focused title.
    repeat(4) {
        pressDPadRight()
        waitForIdle()
        Thread.sleep(250)
    }
    pressDPadCenter()
    waitForIdle()
    if (awaitDetailScreen(timeoutMs = 12_000)) return true
    if (!awaitExactDesc(Labels.STREAM_PICKER_REFRESH, timeoutMs = 1_000)) return false

    goBack(steps = 1)
    pressDPadDown()
    waitForIdle()
    Thread.sleep(600)
    pressDPadCenter()
    waitForIdle()
    return awaitDetailScreen(timeoutMs = 12_000)
}

private fun UiDevice.awaitDetailScreen(timeoutMs: Long): Boolean {
    val markers = Labels.DETAIL_MARKERS.toTypedArray()
    val deadline = System.currentTimeMillis() + timeoutMs
    do {
        if (awaitAnyExactText(*markers, timeoutMs = 300) || awaitAnyExactDesc(*markers, timeoutMs = 300)) return true
    } while (System.currentTimeMillis() < deadline)
    return false
}

/**
 * Opens a drawer entry by label.
 *
 * The drawer sits on the left edge, so the focus is first pushed left and then walked down
 * until the requested entry owns the focus.
 */
internal fun UiDevice.openDrawerItem(label: String): Boolean {
    for (step in 0 until 6) {
        pressDPadLeft()
        waitForIdle()
        Thread.sleep(150)
        if (isFocusOnSidebar()) break
    }
    repeat(10) {
        if (focusedTextEquals(label)) {
            pressDPadCenter()
            waitForIdle()
            Thread.sleep(2_000)
            return true
        }
        pressDPadDown()
        waitForIdle()
        Thread.sleep(200)
    }
    // Fall back to the generic search when the drawer could not be focused directly.
    val selected = focusAndSelect(label, maxSteps = 12)
    if (selected) Thread.sleep(2_000)
    return selected
}

/** True when the focus currently sits on one of the drawer entries. */
private fun UiDevice.isFocusOnSidebar(): Boolean =
    isFocusOn("Home") || isFocusOn("Search") || isFocusOn("Library") || isFocusOn("Settings")

/** True when the currently focused node carries [label] as its text. */
private fun UiDevice.focusedTextEquals(label: String): Boolean = isFocusOn(label)

/**
 * Logs the outcome of a journey, so a degraded journey is visible in the test log even when
 * the collection itself succeeds.
 */
internal fun logJourneyOutcome(result: JourneyResult) {
    if (result.degraded) {
        Log.w(LOG_TAG, "Journey ${result.journey.key} degraded: ${result.note}")
    } else {
        Log.i(LOG_TAG, "Journey ${result.journey.key} ok: ${result.note}")
    }
}
