package com.phoneautopilot.core.llm.runtime

import com.phoneautopilot.core.model.LlmDecision
import com.phoneautopilot.core.model.ToolCall
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Zero-weight deterministic planner & untrusted-data summarizer used automatically when a
 * `.litertlm` model file has not yet been imported on the device or during isolated JVM tests.
 */
object DeterministicLocalFallback {

    private val json = Json { classDiscriminator = "type" }

    fun generate(userPrompt: String, allowTools: Boolean): String {
        val trimmed = userPrompt.trim()
        if (!allowTools || trimmed.contains("<untrusted_data>")) {
            return summarizeUntrustedSafely(trimmed)
        }
        return json.encodeToString(LlmDecision.serializer(), planFromUtterance(trimmed))
    }

    private fun summarizeUntrustedSafely(prompt: String): String {
        val inner = prompt.substringAfter("<untrusted_data>", prompt)
            .substringBefore("</untrusted_data>")
            .lines()
            .map { it.trim().removePrefix("- ") }
            .filter { it.isNotBlank() }
        if (inner.isEmpty()) return "새로 도착한 메시지가 없어요."
        val safeItems = inner.take(5).map { it.take(120) }
        return "총 ${inner.size}건의 메시지가 있습니다:\n" + safeItems.joinToString("\n") { "• $it" }
    }

    private fun planFromUtterance(text: String): LlmDecision {
        return tryCompoundCalendarShare(text)
            ?: tryCalendarCreate(text)
            ?: tryCalendarDelete(text)
            ?: tryTaskCreate(text)
            ?: tryKakaoReplyOrSend(text)
            ?: LlmDecision.Clarify(
                question = "구체적으로 어떤 작업(일정 등록, 할 일, 알람, 카카오톡 메시지)을 도와드릴까요? " +
                    "더 자연스러운 대화 처리를 위해 설정에서 Gemma 4 모델을 불러올 수도 있어요.",
            )
    }

    private fun tryCompoundCalendarShare(text: String): LlmDecision? {
        val regex = Regex("""^(.+?)\s+(.+?)\s*일정\s*잡고\s*(.+?)(?:에|한테|에게)\s*(?:공유해|알려|보내)(?:줘|라)?$""")
        val m = regex.find(text) ?: return null
        val timeExpr = m.groupValues[1].trim()
        val title = m.groupValues[2].trim()
        val recipient = m.groupValues[3].trim()
        return LlmDecision.Calls(
            listOf(
                ToolCall(
                    id = "c1",
                    tool = "calendar.create_event",
                    args = buildJsonObject {
                        put("title", title)
                        put("start_expr", timeExpr)
                    },
                ),
                ToolCall(
                    id = "c2",
                    tool = "kakao.send_message",
                    args = buildJsonObject {
                        put("recipient", recipient)
                        put("message", "${'$'}c1.summary 일정이 등록되었습니다.")
                        put("recipient_type", if (recipient.contains("방")) "room" else "friend")
                    },
                    dependsOn = listOf("c1"),
                ),
            ),
        )
    }

    private fun tryCalendarCreate(text: String): LlmDecision? {
        val calRegex = Regex(
            """^(오늘|내일|모레|글피|이번\s*주\s*\S+요일|다음\s*주\s*\S+요일|\d+월\s*\d+일)\s+(.+?)\s*(?:일정\s*)?(?:잡아|등록해|추가해)(?:줘|라)?$""",
        )
        val m = calRegex.find(text) ?: return null
        val datePart = m.groupValues[1].trim()
        val rest = m.groupValues[2].trim()
        val timeToken = Regex("""^((?:오전|오후|저녁|아침|새벽|밤)?\s*(?:\d{1,2}:\d{2}|\d{1,2}시(?:\s*\d{1,2}분|\s*반)?))\s*(.+)$""").find(rest)
        val startExpr = if (timeToken != null) "$datePart ${timeToken.groupValues[1]}".trim() else datePart
        val title = timeToken?.groupValues?.get(2)?.trim()?.ifEmpty { "일정" } ?: rest.ifEmpty { "일정" }
        return LlmDecision.Calls(
            listOf(
                ToolCall(
                    id = "c1",
                    tool = "calendar.create_event",
                    args = buildJsonObject {
                        put("title", title)
                        put("start_expr", startExpr)
                    },
                ),
            ),
        )
    }

    private fun tryCalendarDelete(text: String): LlmDecision? {
        val hasDeleteVerb = text.contains("삭제") || text.contains("취소") || text.contains("지워")
        if (!text.contains("일정") || !hasDeleteVerb) return null
        val kw = text.replace(Regex("""(오늘|내일|모레|일정|삭제해줘|취소해줘|지워줘|삭제해|취소해|지워|삭제|취소)"""), "").trim()
        return if (kw.isBlank()) {
            LlmDecision.Clarify("어떤 일정을 취소할까요?")
        } else {
            LlmDecision.Calls(
                listOf(
                    ToolCall(
                        id = "c1",
                        tool = "calendar.delete_event",
                        args = buildJsonObject {
                            put("target", buildJsonObject { put("keyword", kw) })
                        },
                    ),
                ),
            )
        }
    }

    private fun tryTaskCreate(text: String): LlmDecision? {
        val hasAddVerb = text.contains("추가") || text.contains("등록") || text.contains("넣어")
        if (!text.contains("할 일") || !hasAddVerb) return null
        val title = text.replace(Regex("""(할\s*일|추가해줘|등록해줘|넣어줘|에)"""), "").trim()
        return if (title.isBlank()) {
            LlmDecision.Clarify("어떤 할 일을 등록할까요?")
        } else {
            LlmDecision.Calls(
                listOf(ToolCall(id = "c1", tool = "task.create", args = buildJsonObject { put("title", title) })),
            )
        }
    }

    private fun tryKakaoReplyOrSend(text: String): LlmDecision? {
        Regex("""^(.+?)\s*(?:한테|에게|방에)\s+(.+?)(?:라고|이라고)?\s*답장해(?:줘)?$""").find(text)?.let { m ->
            return LlmDecision.Calls(
                listOf(
                    ToolCall(
                        id = "c1",
                        tool = "kakao.reply",
                        args = buildJsonObject {
                            put("room_or_person", m.groupValues[1].trim())
                            put("message", m.groupValues[2].trim().trim('\'', '"'))
                        },
                    ),
                ),
            )
        }
        Regex("""^(.+?)\s*(?:한테|에게)\s+(.+?)(?:라고|이라고)?\s*(?:카톡\s*)?보내(?:줘)?$""").find(text)?.let { m ->
            return LlmDecision.Calls(
                listOf(
                    ToolCall(
                        id = "c1",
                        tool = "kakao.send_message",
                        args = buildJsonObject {
                            put("recipient", m.groupValues[1].trim())
                            put("message", m.groupValues[2].trim().trim('\'', '"'))
                            put("recipient_type", "friend")
                        },
                    ),
                ),
            )
        }
        return null
    }
}
