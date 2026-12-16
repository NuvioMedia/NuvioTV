package com.nuvio.tv.baselineprofile

import android.util.Log
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.uiautomator.By
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until

private const val LOG_TAG = "NuvioVariants"

internal object SettingsLabels {
    const val APPEARANCE = "Appearance"
    const val LAYOUT = "Layout"
    const val HOME_LAYOUT = "Home Layout"
    const val FOCUSED_POSTER = "Focused Poster"
    const val DETAIL_PAGE = "Detail Page"
    const val MODERN_VIEW = "Modern View"
    const val GRID_VIEW = "Grid View"
    const val CLASSIC_VIEW = "Classic View"
    const val FULLSCREEN_HERO = "Fullscreen Hero Backdrop"
    const val AUTOPLAY_TRAILER = "Autoplay Trailer"
    const val EXPANDED_CARD = "Expanded Card"
    const val HERO_MEDIA = "Hero Media"
    const val HERO_MEDIA_NO_EXPAND = "Hero Media (No Expand)"
    const val DETAIL_AUTOPLAY_TRAILERS = "Auto-play Trailers"
    const val PLAY_IN_BACKGROUND = "Play in Background"
    const val THEME_WHITE = "White"
    const val THEME_OCEAN = "Ocean"
    const val THEME_CUSTOM = "Custom"
    const val SAVE_THEME = "Save theme"
    const val CLOSED = "Closed"

    val LAYOUTS = listOf(MODERN_VIEW, GRID_VIEW, CLASSIC_VIEW)
    val TRAILER_TARGETS = listOf(EXPANDED_CARD, HERO_MEDIA, HERO_MEDIA_NO_EXPAND)
    val THEMES = listOf(
        THEME_CUSTOM, THEME_WHITE, "Crimson", THEME_OCEAN, "Violet", "Emerald", "Amber", "Rose"
    )
}

internal enum class Variant(val key: String) {
    THEMES("themes"),
    MODERN_FULLSCREEN("modern-fullscreen"),
    CARD_TRAILERS("card-trailers"),
    DETAIL_BACKGROUND_TRAILER("detail-background-trailer"),
    GRID("grid"),
    CLASSIC("classic"),
    RESET("reset")
}

internal fun MacrobenchmarkScope.runVariant(device: UiDevice, packageName: String, variant: Variant) {
    val outcome = runCatching {
        when (variant) {
            Variant.THEMES -> device.themesVariant(this, packageName)
            Variant.MODERN_FULLSCREEN -> device.modernFullscreenVariant(this, packageName)
            Variant.CARD_TRAILERS -> device.cardTrailersVariant(this, packageName)
            Variant.DETAIL_BACKGROUND_TRAILER -> device.detailBackgroundTrailerVariant(this, packageName)
            Variant.GRID -> device.layoutVariant(this, packageName, SettingsLabels.GRID_VIEW)
            Variant.CLASSIC -> device.layoutVariant(this, packageName, SettingsLabels.CLASSIC_VIEW)
            Variant.RESET -> device.resetVariant(this, packageName)
        }
    }
    outcome.onSuccess { ok ->
        if (ok) Log.i(LOG_TAG, "Variant ${variant.key} ok") else Log.w(LOG_TAG, "Variant ${variant.key} degraded")
    }.onFailure { Log.w(LOG_TAG, "Variant ${variant.key} failed: ${it.message}") }
}

private fun UiDevice.themesVariant(scope: MacrobenchmarkScope, packageName: String): Boolean {
    if (!openSettingsCategory(scope, packageName, SettingsLabels.APPEARANCE)) return false
    val ocean = selectTheme(SettingsLabels.THEME_OCEAN)
    val custom = selectTheme(SettingsLabels.THEME_CUSTOM)
    if (custom) {
        focusAndSelect(SettingsLabels.SAVE_THEME, maxSteps = 16, requireGone = false)
        Thread.sleep(1_000)
    }
    relaunchHome(scope, packageName)
    homeScrollJourney()
    if (openDetail()) goBack(steps = 2)
    return ocean && custom
}

private fun UiDevice.modernFullscreenVariant(scope: MacrobenchmarkScope, packageName: String): Boolean {
    if (!openSettingsCategory(scope, packageName, SettingsLabels.LAYOUT)) return false
    val layout = selectLayout(SettingsLabels.MODERN_VIEW)
    val fullscreen = setToggle(SettingsLabels.FULLSCREEN_HERO, on = true)
    relaunchHome(scope, packageName)
    homeScrollJourney()
    if (openDetail()) goBack(steps = 2)
    return layout && fullscreen
}

private fun UiDevice.cardTrailersVariant(scope: MacrobenchmarkScope, packageName: String): Boolean {
    var ok = true
    for (target in listOf(SettingsLabels.EXPANDED_CARD, SettingsLabels.HERO_MEDIA)) {
        if (!openSettingsCategory(scope, packageName, SettingsLabels.LAYOUT)) return false
        if (!expandLayoutSection(SettingsLabels.FOCUSED_POSTER)) return false
        ok = setToggle(SettingsLabels.AUTOPLAY_TRAILER, on = true) && ok
        ok = selectOption(target, SettingsLabels.TRAILER_TARGETS) && ok
        relaunchHome(scope, packageName)
        watchFocusedTrailers()
    }
    return ok
}

private fun UiDevice.detailBackgroundTrailerVariant(scope: MacrobenchmarkScope, packageName: String): Boolean {
    if (!openSettingsCategory(scope, packageName, SettingsLabels.LAYOUT)) return false
    if (!expandLayoutSection(SettingsLabels.DETAIL_PAGE)) return false
    val autoplay = setToggle(SettingsLabels.DETAIL_AUTOPLAY_TRAILERS, on = true)
    val background = setToggle(SettingsLabels.PLAY_IN_BACKGROUND, on = true)
    relaunchHome(scope, packageName)
    if (!openDetail()) return false
    Thread.sleep(DETAIL_TRAILER_WAIT_MS)
    dpad("down", steps = 3, delayMs = 400L)
    Thread.sleep(1_500)
    dpad("up", steps = 3, delayMs = 400L)
    Thread.sleep(3_000)
    goBack(steps = 2)
    return autoplay && background
}

private fun UiDevice.layoutVariant(scope: MacrobenchmarkScope, packageName: String, layout: String): Boolean {
    if (!openSettingsCategory(scope, packageName, SettingsLabels.LAYOUT)) return false
    val selected = selectLayout(layout)
    relaunchHome(scope, packageName)
    homeScrollJourney()
    if (openDetail()) goBack(steps = 2)
    return selected
}

private fun UiDevice.resetVariant(scope: MacrobenchmarkScope, packageName: String): Boolean {
    var ok = openSettingsCategory(scope, packageName, SettingsLabels.LAYOUT)
    if (ok) {
        ok = selectLayout(SettingsLabels.MODERN_VIEW)
        ok = setToggle(SettingsLabels.FULLSCREEN_HERO, on = false) && ok
    }
    if (openSettingsCategory(scope, packageName, SettingsLabels.LAYOUT) && expandLayoutSection(SettingsLabels.FOCUSED_POSTER)) {
        ok = setToggle(SettingsLabels.AUTOPLAY_TRAILER, on = false) && ok
    } else {
        ok = false
    }
    if (openSettingsCategory(scope, packageName, SettingsLabels.LAYOUT) && expandLayoutSection(SettingsLabels.DETAIL_PAGE)) {
        ok = setToggle(SettingsLabels.PLAY_IN_BACKGROUND, on = false) && ok
    } else {
        ok = false
    }
    if (openSettingsCategory(scope, packageName, SettingsLabels.APPEARANCE)) {
        ok = selectTheme(SettingsLabels.THEME_WHITE) && ok
    } else {
        ok = false
    }
    relaunchHome(scope, packageName)
    return ok
}

private fun UiDevice.watchFocusedTrailers() {
    focusContentGrid()
    dpad("down", steps = 1, delayMs = 400L)
    Thread.sleep(CARD_TRAILER_WAIT_MS)
    dpad("right", steps = 1, delayMs = 400L)
    Thread.sleep(CARD_TRAILER_WAIT_MS)
    dpad("down", steps = 1, delayMs = 400L)
    Thread.sleep(CARD_TRAILER_WAIT_MS)
}

private fun UiDevice.relaunchHome(scope: MacrobenchmarkScope, packageName: String) {
    scope.killProcess()
    scope.startActivityAndWait()
    wait(Until.hasObject(By.pkg(packageName)), 10_000)
    if (awaitText(Labels.PROFILE_SCREEN, timeoutMs = 3_000)) {
        focusAndSelect(Labels.PROFILE_FIRST)
    }
    awaitAnyText(Labels.LIBRARY, Labels.SETTINGS, timeoutMs = CONTENT_TIMEOUT_MS)
    waitForIdle()
    Thread.sleep(2_000)
}

private fun UiDevice.openSettingsCategory(
    scope: MacrobenchmarkScope,
    packageName: String,
    category: String
): Boolean {
    relaunchHome(scope, packageName)
    if (!openDrawerItem(Labels.SETTINGS)) {
        Log.w(LOG_TAG, "Settings drawer entry not opened")
        return false
    }
    Thread.sleep(1_000)
    for (step in 0 until 16) {
        if (isFocusedOn(category)) {
            pressDPadCenter()
            waitForIdle()
            Thread.sleep(1_200)
            return true
        }
        pressDPadDown()
        waitForIdle()
        Thread.sleep(250)
    }
    Log.w(LOG_TAG, "Settings category $category not reached")
    return false
}

private fun UiDevice.focusSettingsRow(label: String, maxSteps: Int = 40): Boolean {
    repeat(maxSteps) {
        if (isFocusedOn(label)) return true
        pressDPadDown()
        waitForIdle()
        Thread.sleep(250)
    }
    Log.w(LOG_TAG, "Settings row $label not reached")
    return false
}

private fun UiDevice.expandLayoutSection(section: String): Boolean {
    if (!focusSettingsRow(section)) return false
    val closed = runCatching {
        focusedNode()?.findObject(By.text(SettingsLabels.CLOSED)) != null
    }.getOrDefault(false)
    if (closed) {
        pressDPadCenter()
        waitForIdle()
        Thread.sleep(800)
    }
    return true
}

private fun UiDevice.setToggle(label: String, on: Boolean): Boolean {
    if (!focusSettingsRow(label)) return false
    val checked = try {
        focusedNode()?.isChecked
    } catch (e: StaleObjectException) {
        null
    } ?: return false
    if (checked != on) {
        pressDPadCenter()
        waitForIdle()
        Thread.sleep(800)
    }
    return true
}

private fun UiDevice.selectOption(label: String, siblings: List<String>): Boolean {
    if (!focusAnyOf(siblings, maxSteps = 40)) {
        Log.w(LOG_TAG, "Option row of $label not reached")
        return false
    }
    return selectInRow(label, siblings.size + 1)
}

private fun UiDevice.selectLayout(layout: String): Boolean {
    if (!expandLayoutSection(SettingsLabels.HOME_LAYOUT)) return false
    return selectOption(layout, SettingsLabels.LAYOUTS)
}

private fun UiDevice.selectTheme(theme: String): Boolean {
    if (!focusAnyOf(SettingsLabels.THEMES, maxSteps = 8)) {
        Log.w(LOG_TAG, "Theme row not reached")
        return false
    }
    return selectInRow(theme, SettingsLabels.THEMES.size + 6)
}

private fun UiDevice.focusAnyOf(labels: List<String>, maxSteps: Int): Boolean {
    for (step in 0 until maxSteps) {
        if (labels.any { isFocusedOn(it) }) return true
        pressDPadDown()
        waitForIdle()
        Thread.sleep(250)
    }
    return labels.any { isFocusedOn(it) }
}

private fun UiDevice.selectInRow(label: String, maxSteps: Int): Boolean {
    for (direction in listOf("right", "left")) {
        for (step in 0 until maxSteps) {
            if (isFocusedOn(label)) {
                pressDPadCenter()
                waitForIdle()
                Thread.sleep(1_200)
                return true
            }
            if (direction == "right") pressDPadRight() else pressDPadLeft()
            waitForIdle()
            Thread.sleep(250)
        }
    }
    Log.w(LOG_TAG, "Option $label not focused")
    return false
}

private fun UiDevice.isFocusedOn(label: String): Boolean = try {
    val focused = focusedNode()
    if (focused == null) {
        false
    } else if (
        focused.text == label || focused.contentDescription == label ||
        focused.hasObject(By.text(label)) || focused.hasObject(By.desc(label))
    ) {
        true
    } else {
        val bounds = focused.visibleBounds
        (findObjects(By.text(label)) + findObjects(By.desc(label))).any {
            val target = it.visibleBounds
            bounds.contains(target.centerX(), target.centerY())
        }
    }
} catch (e: StaleObjectException) {
    false
}

private const val CARD_TRAILER_WAIT_MS = 9_000L
private const val DETAIL_TRAILER_WAIT_MS = 12_000L
