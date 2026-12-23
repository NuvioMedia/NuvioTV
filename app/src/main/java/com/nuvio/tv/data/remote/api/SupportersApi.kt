package com.nuvio.tv.data.remote.api

import com.nuvio.tv.data.remote.dto.ContributorsResponseDto
import com.nuvio.tv.data.remote.dto.SupportersWallResponseDto
import com.squareup.moshi.JsonClass
import retrofit2.Response
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST

@JsonClass(generateAdapter = true)
data class TvCheckoutResponse(val code: String, val reference: String, val expiresIn: Int)

interface SupportersApi {
    @GET("api/community/contributors")
    suspend fun getContributors(): Response<ContributorsResponseDto>

    @GET("api/supporters/wall")
    suspend fun getSupportersWall(): Response<SupportersWallResponseDto>

    @POST("api/supporter/tv-checkout")
    suspend fun createCheckout(@Header("Authorization") authorization: String): Response<TvCheckoutResponse>
}
