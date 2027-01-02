package com.nuvio.tv

import com.nuvio.tv.ui.navigation.Screen
import org.junit.Assert.assertEquals
import org.junit.Test

class DrawerNavigationTest {

    @Test
    fun `navigating to Search uses live destination over stale optimistic route without resetting search`() {
        val navigatedRoutes = mutableListOf<String>()
        val optimisticUpdates = mutableListOf<String?>()

        val result = executeDrawerNavigation(
            liveRoute = Screen.Discover.route,
            fallbackRoute = Screen.Search.route,
            targetRoute = Screen.Search.route,
            onNavigate = { optimisticUpdates += it },
            onHomeReselect = {},
            performNavigate = { navigatedRoutes += it }
        )

        assertEquals(DrawerRouteResult.NAVIGATED, result)
        assertEquals(listOf(Screen.Search.route), navigatedRoutes)
        assertEquals(listOf<String?>(Screen.Search.route), optimisticUpdates)
    }

    @Test
    fun `clicking Search while already on Search preserves results and restores content focus`() {
        val navigatedRoutes = mutableListOf<String>()

        val result = executeDrawerNavigation(
            liveRoute = Screen.Search.route,
            fallbackRoute = Screen.Search.route,
            targetRoute = Screen.Search.route,
            onNavigate = {},
            onHomeReselect = {},
            performNavigate = { navigatedRoutes += it }
        )

        assertEquals(DrawerRouteResult.STAYED_FOCUS_CONTENT, result)
        assertEquals(emptyList<String>(), navigatedRoutes)
    }

    @Test
    fun `clicking Home while already on Home scrolls to top and requests content focus`() {
        var homeReselected = 0

        val result = executeDrawerNavigation(
            liveRoute = Screen.Home.route,
            fallbackRoute = Screen.Home.route,
            targetRoute = Screen.Home.route,
            onNavigate = {},
            onHomeReselect = { homeReselected++ },
            performNavigate = {}
        )

        assertEquals(DrawerRouteResult.STAYED_FOCUS_CONTENT, result)
        assertEquals(1, homeReselected)
    }

    @Test
    fun `failed navigation clears optimistic route`() {
        val optimisticUpdates = mutableListOf<String?>()

        val result = executeDrawerNavigation(
            liveRoute = Screen.Home.route,
            fallbackRoute = Screen.Home.route,
            targetRoute = Screen.Search.route,
            onNavigate = { optimisticUpdates += it },
            onHomeReselect = {},
            performNavigate = { throw IllegalArgumentException("missing") }
        )

        assertEquals(DrawerRouteResult.FAILED, result)
        assertEquals(listOf<String?>(Screen.Search.route, null), optimisticUpdates)
    }

    @Test
    fun `navigating with unknown live route still navigates instead of being swallowed`() {
        val navigatedRoutes = mutableListOf<String>()

        val result = executeDrawerNavigation(
            liveRoute = null,
            fallbackRoute = Screen.Discover.route,
            targetRoute = Screen.Discover.route,
            onNavigate = {},
            onHomeReselect = {},
            performNavigate = { navigatedRoutes += it }
        )

        assertEquals(DrawerRouteResult.NAVIGATED, result)
        assertEquals(listOf(Screen.Discover.route), navigatedRoutes)
    }
}
