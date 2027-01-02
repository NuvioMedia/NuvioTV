package com.nuvio.tv.core.sync

import com.nuvio.tv.core.usenet.UsenetSourceConfiguration
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

@Serializable
internal data class UsenetSyncLink(
    val userId: String,
    val profileUuid: String? = null,
    val revision: Long = 0,
    val baseline: JsonObject? = null,
    val backendUrl: String = "",
    val connected: Boolean = true
) {
    override fun toString() = "UsenetSyncLink(revision=$revision)"
}

@Serializable
internal class RemoteUsenetSettings(
    @SerialName("profile_uuid") val profileUuid: String,
    val revision: Long,
    @SerialName("settings_json") val settings: JsonObject?
)

internal sealed interface UsenetSyncPlan {
    class Upload(val settings: JsonObject) : UsenetSyncPlan
    class Accept(val sources: UsenetSourceConfiguration) : UsenetSyncPlan
    data object Conflict : UsenetSyncPlan
    data object Disconnect : UsenetSyncPlan
}

internal enum class UsenetResolution { LOCAL, CLOUD }

private val wireJson = Json {
    encodeDefaults = true
    ignoreUnknownKeys = true
}
private val sourceId = Regex("[A-Za-z0-9_.-]{1,128}")
private val localKeys = setOf("firstUseAccepted", "addonsAbove", "engine", "localSync", "sync", "version", "sorting")
private val sourceLists = listOf("providers", "indexers")
private val schemaVersion = JsonPrimitive(1)

private fun JsonObject.sourcesFor(device: UsenetSourceConfiguration): UsenetSourceConfiguration {
    require(get("schemaVersion") == schemaVersion && keys.none { it in localKeys })
    for (key in sourceLists) {
        getValue(key).jsonArray.forEach {
            val id = it.jsonObject["id"] as? JsonPrimitive
            require(id != null && id.isString && sourceId.matches(id.content))
        }
    }
    val sources = wireJson.decodeFromJsonElement<UsenetSourceConfiguration>(this)
    return sources.copy(
        enabled = sources.enabled && device.firstUseAccepted,
        firstUseAccepted = device.firstUseAccepted,
        addonsAbove = device.addonsAbove
    ).normalized().also { it.validate() }
}

internal fun UsenetSourceConfiguration.forSync(previous: JsonObject? = null): JsonObject {
    validate()
    val fields = wireJson.encodeToJsonElement(this).jsonObject
    val result = previous.orEmpty().toMutableMap()
    result.putAll(fields)
    result.keys.removeAll(localKeys)
    result["schemaVersion"] = schemaVersion
    if (!firstUseAccepted && !enabled) previous?.get("enabled")?.let { result["enabled"] = it }
    val ranking = previous?.get("ranking") as? JsonObject
    if (ranking != null) result["ranking"] = JsonObject(ranking + fields.getValue("ranking").jsonObject)
    for (key in sourceLists) {
        val saved = previous?.get(key)?.jsonArray.orEmpty().associateBy { it.jsonObject.getValue("id") }
        result[key] = JsonArray(fields.getValue(key).jsonArray.map { entry ->
            val source = entry.jsonObject
            JsonObject(saved[source.getValue("id")]?.jsonObject.orEmpty() + source)
        })
    }
    return JsonObject(result)
}

internal fun planUsenetSync(
    link: UsenetSyncLink,
    local: UsenetSourceConfiguration,
    remote: RemoteUsenetSettings,
    resolution: UsenetResolution? = null
): UsenetSyncPlan {
    require(remote.profileUuid.isNotBlank() && remote.revision >= 0)
    require(remote.revision > 0 || remote.settings == null)
    if (link.profileUuid != null && link.profileUuid != remote.profileUuid) return UsenetSyncPlan.Disconnect
    require(remote.revision >= link.revision)
    val established = link.profileUuid != null
    val changed = remote.revision != link.revision
    if (established && changed && remote.settings == null) return UsenetSyncPlan.Disconnect
    val cloud = remote.settings?.sourcesFor(local)
    if (resolution == UsenetResolution.CLOUD) return UsenetSyncPlan.Accept(requireNotNull(cloud))
    if (resolution == UsenetResolution.LOCAL) return UsenetSyncPlan.Upload(local.forSync(remote.settings))
    if (cloud == local) return UsenetSyncPlan.Accept(local)
    val original = link.baseline?.sourcesFor(local)
        ?: UsenetSourceConfiguration(firstUseAccepted = local.firstUseAccepted, addonsAbove = local.addonsAbove)
    return when {
        local == original -> UsenetSyncPlan.Accept(cloud ?: local)
        cloud != null && (link.baseline == null || changed) -> UsenetSyncPlan.Conflict
        else -> UsenetSyncPlan.Upload(local.forSync(remote.settings))
    }
}
