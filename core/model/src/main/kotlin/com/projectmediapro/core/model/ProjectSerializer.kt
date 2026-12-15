package com.projectmediapro.core.model

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class UnsupportedSchemaVersionException(
    val version: Int,
) : SerializationException("Unsupported project schema version: $version")

object ProjectSerializer {
    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        coerceInputValues = true
        encodeDefaults = true
    }

    fun serialize(project: Project): String {
        if (project.schemaVersion != Project.CURRENT_SCHEMA_VERSION) {
            throw UnsupportedSchemaVersionException(project.schemaVersion)
        }
        return json.encodeToString(Project.serializer(), project)
    }

    fun deserialize(rawJson: String): Project {
        peekSchemaVersion(rawJson)?.let { version ->
            if (version != Project.CURRENT_SCHEMA_VERSION) {
                throw UnsupportedSchemaVersionException(version)
            }
        }
        val project = json.decodeFromString(Project.serializer(), rawJson)
        if (project.schemaVersion != Project.CURRENT_SCHEMA_VERSION) {
            throw UnsupportedSchemaVersionException(project.schemaVersion)
        }
        return project
    }

    /**
     * Lightweight schema version probe for project JSON files that fail [deserialize]
     * due to a newer or unsupported schema version. Returns null for malformed JSON.
     */
    fun peekSchemaVersion(rawJson: String): Int? = try {
        json.parseToJsonElement(rawJson)
            .jsonObject["schemaVersion"]
            ?.jsonPrimitive
            ?.intOrNull
    } catch (ignored: Exception) {
        null
    }
}
