package com.nuvio.tv.data.repository

import com.nuvio.tv.BuildConfig
import com.nuvio.tv.core.auth.AuthManager
import com.nuvio.tv.data.remote.api.SupportersApi
import com.nuvio.tv.data.remote.api.TvCheckoutResponse
import com.nuvio.tv.domain.model.AuthState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

private const val CheckoutRequestTimeoutMs = 6_000L

data class MembershipLink(val url: String, val reference: String? = null)

class MembershipCheckoutRepository @Inject constructor(
    private val authManager: AuthManager,
    private val api: SupportersApi
) {
    private val supportUrl = BuildConfig.SUPPORT_URL.trimEnd('/')
    private val hosted = supportUrl == "https://nuvio.tv/support" &&
        BuildConfig.SUPPORTERS_API_BASE_URL.trimEnd('/') == "https://nuvio.tv"

    @OptIn(ExperimentalCoroutinesApi::class)
    val links: Flow<MembershipLink?> = authManager.authState.transformLatest { account ->
        emit(null)
        if (account is AuthState.Loading) return@transformLatest
        while (hosted && account is AuthState.FullAccount) {
            val token = authManager.hostedAccessToken(account.userId) ?: break
            val checkout = createCheckout(token) ?: break
            emit(MembershipLink("$supportUrl/tv#${checkout.code}", checkout.reference))
            delay(checkout.expiresIn * 1000L - CheckoutRequestTimeoutMs)
            emit(null)
        }
        emit(MembershipLink(supportUrl))
    }

    private suspend fun createCheckout(token: String): TvCheckoutResponse? = try {
        withTimeoutOrNull(CheckoutRequestTimeoutMs) {
            api.createCheckout("Bearer $token").body()?.takeIf {
                it.code.matches(Regex("[A-Za-z0-9_-]{43}")) &&
                    it.reference.matches(Regex("[0-9]{4}")) && it.expiresIn in 30..120
            }
        }
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        null
    }
}
