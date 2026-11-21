package com.phoneautopilot.core.nlu

import com.phoneautopilot.core.model.ToolCall
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject

/**
 * Deterministic FastPath result before invoking the on-device LLM.
 */
data class FastPathMatch(
    val calls: List<ToolCall>,
    val confidence: Double,
    val ruleName: String,
)

private data class FastPathRule(
    val name: String,
    val regex: Regex,
    val build: (MatchResult) -> FastPathMatch?,
)

/**
 * High-precision rule-based router covering 15+ frequent single-intent Korean commands
 * within < 300ms (no LLM required).
 */
class FastPathRouter
@Inject
constructor() {
    private val rules: List<FastPathRule> =
        listOf(
            FastPathRule(
                name = "fastpath_timer_1",
                regex = Regex("""^(.+?)\s*타이머\s*(?:맞춰|설정해|켜|시작해)(?:줘|라)?$"""),
            ) { m -> singleCall("fastpath_timer_1", "timer.set") { put("duration_expr", m.groupValues[1].trim()) } },
            FastPathRule(
                name = "fastpath_timer_2",
                regex = Regex("""^타이머\s*(.+?)\s*(?:맞춰|설정해|켜|시작해)(?:줘|라)?$"""),
            ) { m -> singleCall("fastpath_timer_2", "timer.set") { put("duration_expr", m.groupValues[1].trim()) } },
            FastPathRule(
                name = "fastpath_alarm",
                regex = Regex("""^(.+?)\s*알람(?:\s*(.+?))?\s*(?:맞춰|설정해|켜|해)(?:줘|라)?$"""),
            ) { m ->
                val timeExpr = m.groupValues[1].trim()
                val label = m.groupValues[2].trim()
                if (timeExpr.isEmpty()) {
                    null
                } else {
                    singleCall("fastpath_alarm", "alarm.set") {
                        put("time_expr", timeExpr)
                        if (label.isNotEmpty()) put("label", label)
                    }
                }
            },
            FastPathRule(
                name = "fastpath_kakao_unread",
                regex = Regex("""^(?:안\s*읽은\s*)?(?:카톡|카카오톡)\s*(?:온\s*거|메시지)?\s*(?:읽어|보여|확인해|요약해)(?:줘|라)?$"""),
            ) { m ->
                singleCall("fastpath_kakao_unread", "kakao.read_unread") {
                    put("summarize", m.value.contains("요약"))
                }
            },
            FastPathRule(
                name = "fastpath_kakao_open",
                regex = Regex("""^(.+?)\s*(?:카톡방|카카오톡\s*방|채팅방)\s*(?:열어|띄워)(?:줘|라)?$"""),
            ) { m -> singleCall("fastpath_kakao_open", "kakao.open_chat") { put("room_or_person", m.groupValues[1].trim()) } },
            FastPathRule(
                name = "fastpath_kakao_read_chat",
                regex = Regex("""^(.+?)\s*(?:방|채팅방|톡방)\s*최근\s*(?:카톡|메시지|대화)\s*(?:읽어|요약해)(?:줘|라)?$"""),
            ) { m ->
                singleCall("fastpath_kakao_read_chat", "kakao.read_chat") {
                    put("room_or_person", m.groupValues[1].trim())
                    put("last_n", 20)
                }
            },
            FastPathRule(
                name = "fastpath_kakao_self",
                regex = Regex("""^(?:나와의\s*채팅|나한테|내게)\s*(?:에)?\s*['"]?(.+?)['"]?\s*(?:메모해|카톡\s*보내|보내)(?:줘|라)?$"""),
            ) { m ->
                singleCall("fastpath_kakao_self", "kakao.send_message") {
                    put("recipient", "나와의 채팅")
                    put("message", m.groupValues[1].trim())
                    put("recipient_type", "self")
                }
            },
            FastPathRule(
                name = "fastpath_kakao_send",
                regex = Regex("""^(.+?)\s*(?:한테|에게)\s*['"](.+?)['"]\s*(?:라고\s*)?(?:카톡|카카오톡|톡)?\s*(?:보내|전송해)(?:줘|라)?$"""),
            ) { m ->
                singleCall("fastpath_kakao_send", "kakao.send_message") {
                    put("recipient", m.groupValues[1].trim())
                    put("message", m.groupValues[2].trim())
                    put("recipient_type", "friend")
                }
            },
            FastPathRule(
                name = "fastpath_calendar_query",
                regex =
                Regex(
                    """^(오늘|내일|모레|이번\s*주|다음\s*주|이번\s*달)\s*(?:일정|스케줄|캘린더)\s*(?:알려|보여|확인해|뭐\s*있어|있어\??)(?:줘|라)?\??$""",
                ),
            ) { m -> singleCall("fastpath_calendar_query", "calendar.query_events") { put("range_expr", m.groupValues[1].trim()) } },
            FastPathRule(
                name = "fastpath_calendar_create",
                regex =
                Regex(
                    """^((?:오늘|내일|모레|글피|이번\s*주\s*[월화수목금토일]요일|""" +
                        """다음\s*주\s*[월화수목금토일]요일|[월화수목금토일]요일|\d{1,2}월\s*\d{1,2}일)\s*""" +
                        """(?:(?:오전|오후|아침|저녁|새벽|밤)?\s*(?:\d{1,2}:\d{2}|\d{1,2}시(?:\s*\d{1,2}분|\s*반)?))?)\s*""" +
                        """(?:에)?\s*(.+?)\s*일정\s*(?:잡아|등록해|추가해)(?:줘|라)?$""",
                ),
            ) { m ->
                val timeExpr = m.groupValues[1].trim()
                val title = m.groupValues[2].trim()
                if (timeExpr.isEmpty() || title.isEmpty()) {
                    null
                } else {
                    singleCall("fastpath_calendar_create", "calendar.create_event") {
                        put("title", title)
                        put("start_expr", timeExpr)
                    }
                }
            },
            FastPathRule(
                name = "fastpath_task_query_today",
                regex = Regex("""^오늘\s*할\s*일\s*(?:알려|보여|뭐야|뭐\s*있어)(?:줘)?\??$"""),
            ) { _ -> singleCall("fastpath_task_query_today", "task.query") { put("filter", "today") } },
            FastPathRule(
                name = "fastpath_task_query_overdue",
                regex = Regex("""^(?:밀린|지난)\s*할\s*일\s*(?:알려|보여)(?:줘)?$"""),
            ) { _ -> singleCall("fastpath_task_query_overdue", "task.query") { put("filter", "overdue") } },
            FastPathRule(
                name = "fastpath_task_query_all",
                regex = Regex("""^(?:전체|모든)?\s*할\s*일\s*(?:목록|리스트)?\s*(?:알려|보여)(?:줘)?$"""),
            ) { _ -> singleCall("fastpath_task_query_all", "task.query") { put("filter", "all") } },
            FastPathRule(
                name = "fastpath_task_complete",
                regex = Regex("""^['"]?(.+?)['"]?\s*할\s*일\s*(?:완료|끝냈어|완료\s*처리해)(?:줘)?$"""),
            ) { m -> singleCall("fastpath_task_complete", "task.complete") { put("target", m.groupValues[1].trim()) } },
            FastPathRule(
                name = "fastpath_task_create",
                regex = Regex("""^(?:(오늘|내일|모레)\s*까지\s*)?할\s*일에\s*['"]?(.+?)['"]?\s*(?:추가해|등록해|넣어)(?:줘|라)?$"""),
            ) { m ->
                val due = m.groupValues[1].trim()
                val title = m.groupValues[2].trim()
                singleCall("fastpath_task_create", "task.create") {
                    put("title", title)
                    if (due.isNotEmpty()) put("due_expr", due)
                }
            },
            FastPathRule(
                name = "fastpath_memory_remember",
                regex = Regex("""^(.+?)(?:은|는)\s*(.+?)(?:야|이야|으로|로)\s*기억해(?:줘)?$"""),
            ) { m ->
                singleCall("fastpath_memory_remember", "memory.remember") {
                    put("key", m.groupValues[1].trim().trim('\'', '"'))
                    put("value", m.groupValues[2].trim().trim('\'', '"'))
                }
            },
            FastPathRule(
                name = "fastpath_memory_forget",
                regex = Regex("""^(.+?)\s*기억\s*(?:지워|삭제해|잊어)(?:줘)?$"""),
            ) { m -> singleCall("fastpath_memory_forget", "memory.forget") { put("key", m.groupValues[1].trim().trim('\'', '"')) } },
            FastPathRule(
                name = "fastpath_app_open",
                regex = Regex("""^(.+?)\s*(?:앱)?\s*(?:열어|실행해|켜)(?:줘|라)?$"""),
            ) { m ->
                val appName = m.groupValues[1].trim()
                if (appName.contains("카톡방") || appName.contains("채팅방")) {
                    null
                } else {
                    singleCall("fastpath_app_open", "app.open") { put("app_name", appName) }
                }
            },
        )

    /** Matches single-intent Korean commands deterministically, or returns null for LLM planning. */
    fun route(utterance: String): FastPathMatch? {
        val text = utterance.trim()
        if (text.isEmpty() || looksCompound(text)) return null
        for (rule in rules) {
            val match = rule.regex.find(text) ?: continue
            val result = rule.build(match)
            if (result != null) return result
        }
        return null
    }

    private fun looksCompound(text: String): Boolean {
        return text.contains("하고 ") || text.contains("잡고 ") || text.contains("그리고 ") ||
            (text.contains("일정") && text.contains("카톡")) ||
            (text.contains("공유") && (text.contains("잡") || text.contains("등록")))
    }

    private fun singleCall(
        ruleName: String,
        toolName: String,
        block: JsonObjectBuilder.() -> Unit,
    ): FastPathMatch =
        FastPathMatch(
            calls = listOf(ToolCall(id = "c1", tool = toolName, args = buildJsonObject { block() })),
            confidence = 0.95,
            ruleName = ruleName,
        )
}
