package com.nuvio.tv

import com.nuvio.tv.ui.navigation.Screen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DrawerNavigationTest {

    @Test
    fun `navigating to Search uses live destination over stale optimistic route without resetting search`() {
        val navigatedRoutes = mutableListOf<String>()
        val optimisticUpdates = mutableListOf<String?>()
        var openSearchCount = 0

        val result = executeDrawerNavigation(
            liveRoute = Screen.Discover.route,
            fallbackRoute = Screen.Search.route,
            targetRoute = Screen.Search.route,
            onNavigate = { optimisticUpdates += it },
            onOpenSearchBar = { openSearchCount++ },
            onHomeReselect = {},
            performNavigate = { navigatedRoutes += it }
        )

        assertEquals(DrawerRouteResult.NAVIGATED, result)
        assertEquals(listOf(Screen.Search.route), navigatedRoutes)
        assertEquals(listOf<String?>(Screen.Search.route), optimisticUpdates)
        assertEquals(0, openSearchCount)
    }

    @Test
    fun `clicking Search while already on Search opens search bar without content focus hijack`() {
        val navigatedRoutes = mutableListOf<String>()
        var openSearchCount = 0

        val result = executeDrawerNavigation(
            liveRoute = Screen.Search.route,
            fallbackRoute = Screen.Search.route,
            targetRoute = Screen.Search.route,
            onNavigate = {},
            onOpenSearchBar = { openSearchCount++ },
            onHomeReselect = {},
            performNavigate = { navigatedRoutes += it }
        )

        assertEquals(DrawerRouteResult.STAYED_HANDLED, result)
        assertEquals(emptyList<String>(), navigatedRoutes)
        assertEquals(1, openSearchCount)
    }

    @Test
    fun `clicking Home while already on Home scrolls to top and requests content focus`() {
        var homeReselected = 0
        var openSearchCount = 0

        val result = executeDrawerNavigation(
            liveRoute = Screen.Home.route,
            fallbackRoute = Screen.Home.route,
            targetRoute = Screen.Home.route,
            onNavigate = {},
            onOpenSearchBar = { openSearchCount++ },
            onHomeReselect = { homeReselected++ },
            performNavigate = {}
        )

        assertEquals(DrawerRouteResult.STAYED_FOCUS_CONTENT, result)
        assertEquals(1, homeReselected)
        assertEquals(0, openSearchCount)
    }

    @Test
    fun `failed navigation clears optimistic route`() {
        val optimisticUpdates = mutableListOf<String?>()
        var openSearchCount = 0

        val result = executeDrawerNavigation(
            liveRoute = Screen.Home.route,
            fallbackRoute = Screen.Home.route,
            targetRoute = Screen.Search.route,
            onNavigate = { optimisticUpdates += it },
            onOpenSearchBar = { openSearchCount++ },
            onHomeReselect = {},
            performNavigate = { throw IllegalArgumentException("missing") }
        )

        assertEquals(DrawerRouteResult.FAILED, result)
        assertEquals(listOf<String?>(Screen.Search.route, null), optimisticUpdates)
        assertEquals(0, openSearchCount)
    }

    @Test
    fun `navigating with unknown live route still navigates instead of being swallowed`() {
        val navigatedRoutes = mutableListOf<String>()

        val result = executeDrawerNavigation(
            liveRoute = null,
            fallbackRoute = Screen.Discover.route,
            targetRoute = Screen.Discover.route,
            onNavigate = {},
            onOpenSearchBar = {},
            onHomeReselect = {},
            performNavigate = { navigatedRoutes += it }
        )

        assertEquals(DrawerRouteResult.NAVIGATED, result)
        assertEquals(listOf(Screen.Discover.route), navigatedRoutes)
    }

    @Test
    fun `Search Library and Settings preserve saved state while Home save and Discover skip it`() {
        assertFalse(shouldSaveDrawerState(Screen.Home.route))
        assertTrue(shouldSaveDrawerState(Screen.Search.route))
        assertTrue(shouldSaveDrawerState(Screen.Library.route))
        assertTrue(shouldSaveDrawerState(Screen.Settings.route))
        assertFalse(shouldSaveDrawerState(Screen.Discover.route))

        assertTrue(shouldRestoreDrawerState(Screen.Home.route))
        assertTrue(shouldRestoreDrawerState(Screen.Search.route))
        assertTrue(shouldRestoreDrawerState(Screen.Library.route))
        assertTrue(shouldRestoreDrawerState(Screen.Settings.route))
        assertFalse(shouldRestoreDrawerState(Screen.Discover.route))
    }
}
