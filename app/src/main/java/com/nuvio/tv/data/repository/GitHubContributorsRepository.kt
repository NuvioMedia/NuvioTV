package com.nuvio.tv.data.repository

import android.content.Context
import com.nuvio.tv.R
import com.nuvio.tv.data.remote.api.SupportersApi
import com.nuvio.tv.data.remote.dto.GitHubContributorDto
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

data class GitHubContributor(
    val id: String,
    val login: String,
    val avatarUrl: String?,
    val profileUrl: String?,
    val totalContributions: Int,
    val repoContributions: Map<String, Int>
)

@Singleton
class GitHubContributorsRepository @Inject constructor(
    @param:ApplicationContext private val appContext: Context,
    private val supportersApi: SupportersApi
) {

    suspend fun getContributors(): Result<List<GitHubContributor>> = runCatching {
        val response = supportersApi.getContributors()
        if (!response.isSuccessful) {
            error(appContext.getString(R.string.contributors_error_api_http, response.code()))
        }

        response.body()?.contributors.orEmpty()
            .mapNotNull { it.toContributor() }
            .distinctBy { it.id }
    }

    private fun GitHubContributorDto.toContributor(): GitHubContributor? {
        val username = login?.trim().orEmpty()
        if (username.isBlank() || contributions <= 0) return null

        return GitHubContributor(
            id = id?.trim().orEmpty().ifBlank { username },
            login = username,
            avatarUrl = avatarUrl?.trim()?.takeIf { it.isNotEmpty() },
            profileUrl = profileUrl?.trim()?.takeIf { it.isNotEmpty() },
            totalContributions = contributions,
            repoContributions = repoContributions
        )
    }
}
