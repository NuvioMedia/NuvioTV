package com.nuvio.tv.domain.model

/** In-memory identity for one login. Refreshing the token keeps the same generation. */
data class AccountSession(val userId: String, val generation: Long)

sealed class AuthState {
    open val session: AccountSession? get() = null

    data object SignedOut : AuthState()
    data object Loading : AuthState()
    data class FullAccount(val userId: String, val email: String, val sessionGeneration: Long = 0L) : AuthState() {
        override val session = AccountSession(userId, sessionGeneration)
    }
}
