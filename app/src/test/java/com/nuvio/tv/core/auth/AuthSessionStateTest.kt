package com.nuvio.tv.core.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AuthSessionStateTest {
    @Test
    fun `loading preserves a session but signing out or switching accounts invalidates it`() {
        val auth = AuthSessionState()
        auth.authenticated("user", "user@example.org")
        val first = requireNotNull(auth.state.value.session)
        auth.loading()
        assertNull(auth.state.value.session)
        assertEquals(first, auth.localSession())
        auth.authenticated("user", "changed@example.org")
        assertEquals(first, auth.state.value.session)
        auth.signedOut()
        assertNull(auth.localSession())
        auth.authenticated("user", "changed@example.org")
        val second = requireNotNull(auth.state.value.session)
        assertNotEquals(first, second)
        auth.authenticated("other", "other@example.org")
        auth.authenticated("user", "changed@example.org")
        assertNotEquals(second, auth.state.value.session)
    }
}
