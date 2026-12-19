package com.projectmediapro.core.model

import kotlinx.serialization.Serializable

/**
 * Declarative editable text variable exposed by a [Template] before creating a project
 * (e.g. `{{hook_title}}`, `{{creator_handle}}`). All fields have schema-v1 safe defaults.
 */
@Serializable
data class TemplateVariable(
    val key: String,
    val label: String = "",
    val defaultValue: String = "",
    val maxLength: Int = DEFAULT_MAX_LENGTH,
) {
    fun sanitized(): TemplateVariable {
        val cleanKey = key.trim()
            .filter { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '_' }
            .take(MAX_KEY_LENGTH)
        val cleanMax = maxLength.coerceIn(MIN_MAX_LENGTH, MAX_VALUE_LENGTH)
        val cleanLabel = truncateSafe(label.trim().ifBlank { cleanKey }, MAX_LABEL_LENGTH)
        val cleanDefault = sanitizeSingleLine(defaultValue, cleanMax)
        return TemplateVariable(
            key = cleanKey,
            label = cleanLabel,
            defaultValue = cleanDefault,
            maxLength = cleanMax,
        )
    }

    companion object {
        const val MIN_MAX_LENGTH: Int = 1
        const val DEFAULT_MAX_LENGTH: Int = 60
        const val MAX_VALUE_LENGTH: Int = 160
        const val MAX_KEY_LENGTH: Int = 32
        const val MAX_LABEL_LENGTH: Int = 48
        const val MAX_VARIABLES_PER_TEMPLATE: Int = 16

        /** Sanitizes, drops empty keys, deduplicates by key (first-wins), and caps total count. */
        fun sanitizeAll(variables: List<TemplateVariable>): List<TemplateVariable> {
            if (variables.isEmpty()) return emptyList()
            return variables
                .asSequence()
                .map { it.sanitized() }
                .filter { it.key.isNotEmpty() }
                .distinctBy { it.key }
                .take(MAX_VARIABLES_PER_TEMPLATE)
                .toList()
        }

        /** Flattens line breaks and truncates without splitting UTF-16 emoji surrogate pairs. */
        fun sanitizeSingleLine(raw: String, maxChars: Int): String =
            truncateSafe(raw.replace('\r', ' ').replace('\n', ' ').trim(), maxChars)

        /** Truncates [text] to at most [maxChars] UTF-16 units without leaving an unpaired high surrogate. */
        fun truncateSafe(text: String, maxChars: Int): String {
            val limit = maxChars.coerceAtLeast(0)
            if (text.length <= limit) return text
            val cut = text.substring(0, limit)
            return if (cut.isNotEmpty() && cut.last().isHighSurrogate()) {
                cut.substring(0, cut.length - 1)
            } else {
                cut
            }
        }
    }
}

/**
 * Single-pass, non-recursive `{{key}}` resolver for [TemplateVariable] tokens inside
 * [TemplateTextClip.textContent].
 */
object TemplateVariableResolver {
    private val TOKEN_REGEX = Regex("""\{\{\s*([A-Za-z0-9_]+)\s*\}\}""")

    /**
     * Computes effective values for each sanitized variable.
     * - If [overrides] contains `variable.key`, uses the sanitized override (allowing an explicit
     *   empty/blank string so users can intentionally clear optional overlays like handles).
     * - If `variable.key` is absent from [overrides], falls back to `variable.defaultValue`.
     */
    /** Extracts distinct `{{key}}` variable names in order of appearance from [rawText]. */
    fun extractKeys(rawText: String): List<String> {
        if (rawText.isEmpty() || !rawText.contains("{{")) return emptyList()
        return TOKEN_REGEX.findAll(rawText)
            .map { it.groupValues[1] }
            .filter { it.isNotEmpty() }
            .distinct()
            .toList()
    }

    fun effectiveValues(
        variables: List<TemplateVariable>,
        overrides: Map<String, String> = emptyMap(),
    ): Map<String, String> {
        val cleanVars = TemplateVariable.sanitizeAll(variables)
        if (cleanVars.isEmpty()) return emptyMap()
        val result = LinkedHashMap<String, String>(cleanVars.size)
        for (variable in cleanVars) {
            val value = if (variable.key in overrides) {
                TemplateVariable.sanitizeSingleLine(overrides[variable.key].orEmpty(), variable.maxLength)
            } else {
                variable.defaultValue
            }
            result[variable.key] = value
        }
        return result
    }

    /**
     * Resolves all `{{key}}` placeholders in [rawText] in a single pass so substituted text
     * containing `{{other_key}}`, `$1`, or `\` is never recursively expanded or regex-interpreted.
     */
    fun resolveText(
        rawText: String,
        variables: List<TemplateVariable>,
        overrides: Map<String, String> = emptyMap(),
    ): String {
        if (rawText.isEmpty() || variables.isEmpty() || !rawText.contains("{{")) return rawText
        val resolvedMap = effectiveValues(variables, overrides)
        if (resolvedMap.isEmpty()) return rawText
        return TOKEN_REGEX.replace(rawText) { match ->
            val key = match.groupValues[1]
            resolvedMap[key] ?: match.value
        }
    }
}
