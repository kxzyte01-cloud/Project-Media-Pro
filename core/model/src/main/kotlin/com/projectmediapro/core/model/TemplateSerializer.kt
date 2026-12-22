package com.projectmediapro.core.model

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject

object TemplateSerializer {
    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        coerceInputValues = true
        encodeDefaults = true
    }

    fun serialize(template: Template): String {
        if (template.schemaVersion != Template.CURRENT_SCHEMA_VERSION) {
            throw SerializationException("Unsupported template schema version: ${template.schemaVersion}")
        }
        return json.encodeToString(Template.serializer(), template)
    }

    fun deserialize(rawJson: String): Template {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull()
        val peekedVersion = (root?.get("schemaVersion") as? JsonPrimitive)?.intOrNull
        if (peekedVersion != null && peekedVersion != Template.CURRENT_SCHEMA_VERSION) {
            throw SerializationException("Unsupported template schema version: $peekedVersion")
        }
        val template = json.decodeFromString(Template.serializer(), rawJson)
        if (template.schemaVersion != Template.CURRENT_SCHEMA_VERSION) {
            throw SerializationException("Unsupported template schema version: ${template.schemaVersion}")
        }
        return template
    }
}
