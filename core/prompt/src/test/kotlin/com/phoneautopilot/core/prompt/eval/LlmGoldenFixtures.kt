package com.phoneautopilot.core.prompt.eval

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

/**
 * Loads `eval/llm_decision_golden.jsonl` for host tests. The same file is read by the
 * on-device benchmark test through `InstrumentationRegistry` assets/folders.
 */
internal object LlmGoldenFixtures {
    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    private data class RawCase(
        val id: String,
        val category: String,
        val utterance: String,
        val expectedType: String,
        val expectedTool: String = "",
        val expectedArgs: JsonObject = JsonObject(emptyMap()),
        val source: String = "",
    )

    fun all(): List<LlmGoldenCase> =
        locate("llm_decision_golden.jsonl")
            .readLines(Charsets.UTF_8)
            .filter { it.isNotBlank() }
            .map { line ->
                val raw = json.decodeFromString(RawCase.serializer(), line.trimStart('\uFEFF'))
                LlmGoldenCase(
                    id = raw.id,
                    category = raw.category,
                    utterance = raw.utterance,
                    expectedType = raw.expectedType,
                    expectedTool = raw.expectedTool,
                    expectedArgs = raw.expectedArgs,
                    source = raw.source,
                )
            }

    fun locate(name: String): File {
        var dir = File(System.getProperty("user.dir") ?: ".")
        repeat(6) {
            val candidate = File(dir, "eval/$name")
            if (candidate.exists()) return candidate
            dir = dir.parentFile ?: return candidate
        }
        error("Could not find eval/$name")
    }

    /** Builds a schema-valid perfect-planner JSON for [case] (required args filled with placeholders). */
    fun perfectOutput(case: LlmGoldenCase): String {
        if (case.expectedType == "respond") {
            return """{"type":"respond","text":"지원하지 않는 기능이에요."}"""
        }
        if (case.expectedType == "clarify") {
            return """{"type":"clarify","question":"무엇을 원하시는지 조금 더 알려주세요.","options":[]}"""
        }
        val schema = com.phoneautopilot.core.prompt.ToolCatalogSchemas.schemaFor(case.expectedTool)
            ?: error("unknown tool ${case.expectedTool}")
        val args = buildJsonObject {
            for ((key, value) in case.expectedArgs) put(key, value)
            for (arg in schema.args) {
                if (!arg.required || case.expectedArgs.containsKey(arg.name)) continue
                when (arg.type) {
                    com.phoneautopilot.core.model.ArgType.STRING -> put(arg.name, "테스트")
                    com.phoneautopilot.core.model.ArgType.BOOLEAN -> put(arg.name, true)
                    com.phoneautopilot.core.model.ArgType.INTEGER -> put(arg.name, 1)
                    com.phoneautopilot.core.model.ArgType.OBJECT -> put(arg.name, buildJsonObject { })
                    com.phoneautopilot.core.model.ArgType.STRING_ARRAY -> put(arg.name, kotlinx.serialization.json.JsonArray(emptyList()))
                    com.phoneautopilot.core.model.ArgType.INT_ARRAY -> put(arg.name, kotlinx.serialization.json.JsonArray(emptyList()))
                }
            }
        }
        return """{"type":"calls","calls":[{"id":"c1","tool":"${case.expectedTool}","args":$args}]}"""
    }
}
