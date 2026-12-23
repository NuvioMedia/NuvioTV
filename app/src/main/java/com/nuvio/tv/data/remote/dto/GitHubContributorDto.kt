package com.nuvio.tv.data.remote.dto

import com.squareup.moshi.JsonClass

@JsonClass(generateAdapter = true)
data class ContributorsResponseDto(
    val contributors: List<GitHubContributorDto>
)

@JsonClass(generateAdapter = true)
data class GitHubContributorDto(
    val id: String? = null,
    val login: String? = null,
    val avatarUrl: String? = null,
    val profileUrl: String? = null,
    val contributions: Int = 0,
    val repoContributions: Map<String, Int> = emptyMap()
)
