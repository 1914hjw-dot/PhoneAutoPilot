package com.phoneautopilot.core.agent

import com.phoneautopilot.core.model.ToolArgsSchema
import com.phoneautopilot.core.prompt.ToolCatalogSchemas
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Deterministic keyword categories used to narrow the tool catalog shown to the on-device model.
 *
 * [toolNames] is the full tool family of the category; [keywords] are matched against the
 * whitespace-stripped user utterance. A category deliberately owns *all* CRUD tools of its
 * family (create/query/update/delete) because "일정 취소해줘" must still see `calendar.delete_event`.
 */
enum class ToolCategory(
    val toolNames: Set<String>,
    val keywords: List<String>,
) {
    CALENDAR(
        toolNames =
        setOf(
            "calendar.create_event",
            "calendar.query_events",
            "calendar.update_event",
            "calendar.delete_event",
        ),
        keywords = listOf("일정", "스케줄", "캘린더", "약속", "회의", "모임", "예약", "미팅"),
    ),
    TASK(
        toolNames = setOf("task.create", "task.query", "task.complete", "task.update", "task.delete"),
        keywords = listOf("할일", "할일목록", "투두", "체크리스트", "마감", "완료처리", "과제", "업무"),
    ),
    ALARM_TIMER(
        toolNames = setOf("alarm.set", "timer.set"),
        keywords = listOf("알람", "타이머", "시계", "모닝콜", "분뒤", "시간재"),
    ),
    KAKAO(
        toolNames =
        setOf(
            "kakao.read_unread",
            "kakao.read_chat",
            "kakao.reply",
            "kakao.send_message",
            "kakao.share",
            "kakao.open_chat",
        ),
        keywords = listOf("카톡", "카카오톡", "톡방", "채팅", "채팅방", "답장", "메시지", "공유", "안읽은"),
    ),
    MEMORY(
        toolNames = setOf("memory.remember", "memory.forget"),
        keywords = listOf("기억", "별칭", "호칭", "앞으로", "잊어"),
    ),
    APP(
        toolNames = setOf("app.open"),
        keywords = listOf("앱", "실행해", "열어"),
    ),
}

/**
 * Outcome of deterministic tool selection for one user turn.
 *
 * [uncertain] means no category keyword matched, so the full catalog was kept as the safe
 * default (the model may still need any tool). [padded] means the matched categories produced
 * fewer than [ToolSelector.MIN_CANDIDATES] tools and a fixed core order was added.
 */
data class ToolSelection(
    val tools: List<ToolArgsSchema>,
    val categories: List<ToolCategory>,
    val matchedKeywords: List<String>,
    val uncertain: Boolean,
    val padded: Boolean,
) {
    val toolNames: List<String> = tools.map { it.toolName }
}

/**
 * Deterministic category/keyword tool selector (TinyAgent ToolRAG / Hammer irrelevance idea,
 * without training or embeddings): only the tool families a turn plausibly needs are rendered
 * into the planning prompt.
 *
 * Safety rules:
 * - No keyword matched -> return the full catalog (`uncertain = true`), never a smaller guess.
 * - Matched subset smaller than [MIN_CANDIDATES] -> pad from [PADDING_ORDER] so common tools
 *   (`task.query`, `calendar.query_events`, …) stay available.
 * - A turn touching several families (e.g. "회의 잡고 팀방에 공유") unions the categories.
 * - Selection only narrows the prompt; schema validation still accepts every catalog tool, and
 *   the orchestrator retries with the full catalog when the model names an unseen tool.
 */
@Singleton
class ToolSelector
@Inject
constructor() {
    /** Selects the candidate tools for [utterance] out of [catalog]. */
    fun select(
        utterance: String,
        catalog: List<ToolArgsSchema> = ToolCatalogSchemas.all,
    ): ToolSelection {
        val normalized = normalize(utterance)
        val matched = mutableListOf<ToolCategory>()
        val matchedKeywords = mutableListOf<String>()
        for (category in ToolCategory.entries) {
            val hits = category.keywords.filter { normalized.contains(it) }
            if (hits.isNotEmpty()) {
                matched += category
                matchedKeywords += hits
            }
        }

        if (matched.isEmpty()) {
            return ToolSelection(
                tools = catalog,
                categories = emptyList(),
                matchedKeywords = emptyList(),
                uncertain = true,
                padded = false,
            )
        }

        val catalogNames = catalog.mapTo(LinkedHashSet()) { it.toolName }
        val wanted = LinkedHashSet<String>()
        matched.forEach { wanted += it.toolNames }
        var padded = false
        if (wanted.count { it in catalogNames } < MIN_CANDIDATES) {
            for (name in PADDING_ORDER) {
                if (wanted.count { it in catalogNames } >= MIN_CANDIDATES) break
                if (name in catalogNames) {
                    wanted += name
                    padded = true
                }
            }
        }

        val selected = catalog.filter { it.toolName in wanted }
        return ToolSelection(
            tools = selected,
            categories = matched,
            matchedKeywords = matchedKeywords.distinct(),
            uncertain = false,
            padded = padded,
        )
    }

    private fun normalize(utterance: String): String = utterance.replace(WHITESPACE, "").lowercase()

    companion object {
        /** Minimum number of tools kept in a narrowed prompt. */
        const val MIN_CANDIDATES = 6

        /** Deterministic padding order for narrow categories such as APP (single tool). */
        val PADDING_ORDER: List<String> =
            listOf(
                "task.query",
                "calendar.query_events",
                "memory.remember",
                "memory.forget",
                "app.open",
                "timer.set",
                "alarm.set",
                "task.create",
                "calendar.create_event",
                "kakao.read_unread",
                "kakao.send_message",
            )

        private val WHITESPACE = "\\s".toRegex()
    }
}
