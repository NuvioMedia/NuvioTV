// The 401/403 handling follows the Floppy tracker by ysosrs123 (Nuvio Arc, ysosrs123/NuvioTV-Fork, GPL-3.0),
// shared with permission: https://github.com/NuvioMedia/NuvioTV/pull/3811#issuecomment-6727730811
package com.nuvio.tv.data.floppy

import java.io.IOException
import kotlinx.serialization.json.JsonObject

/**
 * The one way NuvioTV talks to the signed-in Floppy server. Anything that needs the Floppy API
 * (scrobble, library, progress) goes through [send], so it never handles tokens itself:
 *
 * - the access token is refreshed (single-flight, new pair saved first) when it is about to expire;
 * - a 401/403 is checked against `GET /api/v1/sync/connections/`: if that is also refused the
 *   credential is dead, so it is refreshed once and retried, and when that is not possible the
 *   profile is marked disconnected (the settings row stops saying Connected). If the probe
 *   succeeds the credential is fine and the call simply needed a scope it lacks, which is
 *   reported as a [FloppyApiException] without disconnecting;
 * - a profile switch while a request is in flight throws [FloppyAccountChangedException], so
 *   the answer is never applied to the wrong profile.
 *
 * Tokens and the server address never appear in exception messages or `toString` output.
 */
class FloppyApiClient(
    private val http: FloppyHttpEngine,
    private val auth: FloppyAuthRepository,
    private val store: FloppyAuthStore
) {
    /** `POST /api/v1/scrobble/` for the active profile. Throws [FloppyApiException] when Floppy refuses it. */
    suspend fun scrobble(body: JsonObject) {
        scrobble(store.scope(), body)
    }

    suspend fun scrobble(
        scope: FloppyAuthScope,
        body: JsonObject,
        query: Map<String, String> = emptyMap()
    ): FloppyHttpResponse =
        send(scope, FloppyHttpMethod.POST, "/api/v1/scrobble/", body.toString(), query = query)

    /**
     * Sends an authenticated request for [scope] (default: the active profile) and returns the 2xx
     * response. [path] starts with `/` and is relative to the server (any reverse-proxy base path
     * is added). Throws [FloppyApiException] for any other status or a network failure (status 0),
     * [FloppyAuthException] when this profile is not connected or its credential was revoked, and
     * [FloppyAccountChangedException] when the profile changed meanwhile.
     */
    suspend fun send(
        scope: FloppyAuthScope = store.scope(),
        method: FloppyHttpMethod,
        path: String,
        json: String? = null,
        query: Map<String, String> = emptyMap()
    ): FloppyHttpResponse {
        var authorization = auth.authorization(scope)
        for (attempt in 0..1) {
            val credentials = authorization.credentials
            val response = execute(
                FloppyHttpRequest(
                    credentials.serverUrl,
                    method,
                    path,
                    credentials.accessToken,
                    json = json,
                    query = query
                )
            )
            store.checkScope(scope)
            if (response.status in 200..299) return response
            if (response.status != 401 && response.status != 403) throw FloppyApiException(response.status, serverErrorCode(response.body))
            if (!credentialIsDead(credentials)) throw FloppyApiException(response.status, "insufficient_scope")
            if (attempt == 1) {
                auth.markRejected(scope, credentials.accessToken)
                throw FloppyApiException(response.status, "rejected")
            }
            // Refreshes a code sign-in; for a pasted token this clears it and throws AUTHORIZATION_REVOKED.
            authorization = auth.authorization(scope, rejectedAccessToken = credentials.accessToken)
        }
        throw FloppyApiException(0)
    }

    /** Floppy answers 403 both for a dead credential and for a missing permission; a low-permission call tells them apart. */
    private suspend fun credentialIsDead(credentials: FloppyCredentials): Boolean {
        val probe = execute(
            FloppyHttpRequest(
                credentials.serverUrl,
                FloppyHttpMethod.GET,
                FloppyAuthRepository.CONNECTION_CHECK_PATH,
                credentials.accessToken
            )
        )
        return probe.status == 401 || probe.status == 403
    }

    private suspend fun execute(request: FloppyHttpRequest): FloppyHttpResponse = try {
        http.execute(request)
    } catch (_: IOException) {
        throw FloppyApiException(0, "transport_failure")
    }

    /** The machine-readable `code` Floppy puts in an error body, if there is one (e.g. `cursor_expired`). */
    private fun serverErrorCode(body: String): String? = runCatching {
        kotlinx.serialization.json.Json.parseToJsonElement(body)
            .let { it as? kotlinx.serialization.json.JsonObject }
            ?.get("code")?.let { it as? kotlinx.serialization.json.JsonPrimitive }?.takeIf { it.isString }?.content
    }.getOrNull()
}
