package com.projectmediapro.app.data.project

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

internal object CaptionFontRemapper {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun extractFontPath(captionJson: String?): String? {
        val root = parseObject(captionJson ?: return null) ?: return null
        val style = root["style"] as? JsonObject ?: return null
        val path = style["customFontPath"] as? JsonPrimitive ?: return null
        if (!path.isString) return null
        return path.content.takeIf { it.isNotBlank() }
    }

    fun withFontPath(captionJson: String, newPath: String?): String {
        val root = parseObject(captionJson) ?: return captionJson
        val style = root["style"] as? JsonObject ?: return captionJson
        val updatedStyle = JsonObject(
            style.toMutableMap().apply {
                put("customFontPath", if (newPath == null) JsonNull else JsonPrimitive(newPath))
            },
        )
        return encode(JsonObject(root.toMutableMap().apply { put("style", updatedStyle) }))
    }

    fun withProjectId(captionJson: String, projectId: String): String {
        val root = parseObject(captionJson) ?: return captionJson
        return encode(JsonObject(root.toMutableMap().apply { put("projectId", JsonPrimitive(projectId)) }))
    }

    private fun encode(obj: JsonObject): String = json.encodeToString(JsonObject.serializer(), obj)

    private fun parseObject(raw: String): JsonObject? = try {
        json.parseToJsonElement(raw).jsonObject
    } catch (ignored: IllegalArgumentException) {
        null
    } catch (ignored: SerializationException) {
        null
    }
}
