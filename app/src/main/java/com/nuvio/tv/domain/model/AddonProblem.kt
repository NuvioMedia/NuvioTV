package com.nuvio.tv.domain.model

/** Why an addon's manifest could not be loaded when the addon list checked it. */
sealed interface AddonProblem {
    /** No HTTP answer: unknown host, refused connection or timeout. */
    data object NotResponding : AddonProblem

    data class HttpError(val code: Int) : AddonProblem {
        /** The server is up and may only be refusing this device or this many requests. */
        val mayBeTemporary: Boolean
            get() = code == 401 || code == 403 || code == 408 || code == 429
    }

    /** The address answers with something other than an addon manifest, such as a parked domain. */
    data object InvalidManifest : AddonProblem
}
