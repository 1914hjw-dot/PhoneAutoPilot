package com.phoneautopilot.core.prompt

import com.phoneautopilot.core.model.ArgSpec
import com.phoneautopilot.core.model.ArgType
import com.phoneautopilot.core.model.ToolArgsSchema

/**
 * Single source of truth for every tool's name, description, and argument schema (§8).
 */
object ToolCatalogSchemas {
    val all: List<ToolArgsSchema> =
        listOf(
            ToolArgsSchema(
                toolName = "calendar.create_event",
                description = "캘린더에 새 일정을 등록합니다.",
                args =
                listOf(
                    ArgSpec("title", ArgType.STRING, required = true, description = "일정 제목"),
                    ArgSpec("start_expr", ArgType.STRING, required = true, description = "시작 날짜/시간 한국어 원문"),
                    ArgSpec("end_expr", ArgType.STRING, required = false, description = "종료 날짜/시간 원문"),
                    ArgSpec("duration_min", ArgType.INTEGER, required = false, description = "기간(분)"),
                    ArgSpec("all_day", ArgType.BOOLEAN, required = false, description = "종일 일정 여부"),
                    ArgSpec("location", ArgType.STRING, required = false, description = "장소"),
                    ArgSpec("recurrence_expr", ArgType.STRING, required = false, description = "반복 표현 원문"),
                    ArgSpec("reminders_min", ArgType.INT_ARRAY, required = false, description = "알림 시간(분 전) 목록"),
                    ArgSpec("calendar_hint", ArgType.STRING, required = false, description = "대상 캘린더 이름 힌트"),
                    ArgSpec("memo", ArgType.STRING, required = false, description = "일정 메모"),
                ),
            ),
            ToolArgsSchema(
                toolName = "calendar.query_events",
                description = "지정한 기간의 일정을 조회합니다.",
                args =
                listOf(
                    ArgSpec("range_expr", ArgType.STRING, required = true, description = "조회 기간 원문 (예: 오늘, 이번 주)"),
                    ArgSpec("keyword", ArgType.STRING, required = false, description = "제목/장소 검색 키워드"),
                ),
            ),
            ToolArgsSchema(
                toolName = "calendar.update_event",
                description = "기존 일정을 수정합니다.",
                args =
                listOf(
                    ArgSpec("target", ArgType.OBJECT, required = true, description = "{keyword, time_expr}"),
                    ArgSpec("changes", ArgType.OBJECT, required = true, description = "변경할 필드 객체"),
                ),
            ),
            ToolArgsSchema(
                toolName = "calendar.delete_event",
                description = "기존 일정을 삭제합니다.",
                args =
                listOf(
                    ArgSpec("target", ArgType.OBJECT, required = true, description = "{keyword, time_expr}"),
                ),
            ),
            ToolArgsSchema(
                toolName = "task.create",
                description = "새 할 일을 등록합니다.",
                args =
                listOf(
                    ArgSpec("title", ArgType.STRING, required = true, description = "할 일 제목"),
                    ArgSpec("due_expr", ArgType.STRING, required = false, description = "마감일 원문"),
                    ArgSpec("remind_expr", ArgType.STRING, required = false, description = "리마인더 시각 원문"),
                    ArgSpec(
                        name = "priority",
                        type = ArgType.STRING,
                        required = false,
                        description = "우선순위",
                        enumValues = listOf("low", "normal", "high"),
                    ),
                    ArgSpec("list_name", ArgType.STRING, required = false, description = "목록 이름"),
                ),
            ),
            ToolArgsSchema(
                toolName = "task.query",
                description = "할 일 목록을 조회합니다.",
                args =
                listOf(
                    ArgSpec(
                        name = "filter",
                        type = ArgType.STRING,
                        required = false,
                        description = "필터",
                        enumValues = listOf("today", "overdue", "all", "completed"),
                    ),
                    ArgSpec("keyword", ArgType.STRING, required = false, description = "검색 키워드"),
                ),
            ),
            ToolArgsSchema(
                toolName = "task.complete",
                description = "할 일을 완료 처리합니다.",
                args =
                listOf(
                    ArgSpec("target", ArgType.STRING, required = true, description = "할 일 제목/키워드"),
                ),
            ),
            ToolArgsSchema(
                toolName = "task.update",
                description = "할 일을 수정합니다.",
                args =
                listOf(
                    ArgSpec("target", ArgType.STRING, required = true, description = "할 일 제목/키워드"),
                    ArgSpec("changes", ArgType.OBJECT, required = true, description = "변경할 필드 객체"),
                ),
            ),
            ToolArgsSchema(
                toolName = "task.delete",
                description = "할 일을 삭제합니다.",
                args =
                listOf(
                    ArgSpec("target", ArgType.STRING, required = true, description = "할 일 제목/키워드"),
                ),
            ),
            ToolArgsSchema(
                toolName = "alarm.set",
                description = "시계 앱에 알람을 설정합니다.",
                args =
                listOf(
                    ArgSpec("time_expr", ArgType.STRING, required = true, description = "알람 시각 원문"),
                    ArgSpec("label", ArgType.STRING, required = false, description = "알람 라벨"),
                    ArgSpec("repeat_days", ArgType.STRING_ARRAY, required = false, description = "반복 요일 목록"),
                ),
            ),
            ToolArgsSchema(
                toolName = "timer.set",
                description = "시계 앱에 타이머를 설정합니다.",
                args =
                listOf(
                    ArgSpec("duration_expr", ArgType.STRING, required = true, description = "타이머 시간 원문"),
                    ArgSpec("label", ArgType.STRING, required = false, description = "타이머 라벨"),
                ),
            ),
            ToolArgsSchema(
                toolName = "kakao.read_unread",
                description = "알림으로 받은 미확인 카카오톡 메시지를 읽고 요약합니다.",
                args =
                listOf(
                    ArgSpec("room", ArgType.STRING, required = false, description = "특정 방 이름"),
                    ArgSpec("summarize", ArgType.BOOLEAN, required = false, description = "요약 여부"),
                ),
                isUntrustedSource = true,
            ),
            ToolArgsSchema(
                toolName = "kakao.reply",
                description = "카카오톡 채팅방 또는 상대에게 답장합니다.",
                args =
                listOf(
                    ArgSpec("room_or_person", ArgType.STRING, required = true, description = "방 이름 또는 상대"),
                    ArgSpec("message", ArgType.STRING, required = true, description = "보낼 메시지"),
                ),
            ),
            ToolArgsSchema(
                toolName = "kakao.send_message",
                description = "카카오톡으로 새 메시지를 보냅니다.",
                args =
                listOf(
                    ArgSpec("recipient", ArgType.STRING, required = true, description = "수신자 또는 채팅방"),
                    ArgSpec("message", ArgType.STRING, required = true, description = "보낼 메시지"),
                    ArgSpec(
                        name = "recipient_type",
                        type = ArgType.STRING,
                        required = false,
                        description = "수신자 유형",
                        enumValues = listOf("friend", "room", "self"),
                    ),
                ),
            ),
            ToolArgsSchema(
                toolName = "kakao.open_chat",
                description = "카카오톡 채팅방을 엽니다.",
                args =
                listOf(
                    ArgSpec("room_or_person", ArgType.STRING, required = true, description = "열 채팅방/상대"),
                ),
            ),
            ToolArgsSchema(
                toolName = "kakao.read_chat",
                description = "카카오톡 채팅방의 최근 메시지를 읽습니다.",
                args =
                listOf(
                    ArgSpec("room_or_person", ArgType.STRING, required = true, description = "읽을 채팅방/상대"),
                    ArgSpec("last_n", ArgType.INTEGER, required = false, description = "읽을 메시지 개수"),
                ),
                isUntrustedSource = true,
            ),
            ToolArgsSchema(
                toolName = "kakao.share",
                description = "카카오톡으로 텍스트 또는 링크를 공유합니다.",
                args =
                listOf(
                    ArgSpec("recipient", ArgType.STRING, required = true, description = "공유 대상"),
                    ArgSpec("content", ArgType.STRING, required = true, description = "공유 내용"),
                ),
            ),
            ToolArgsSchema(
                toolName = "app.open",
                description = "설치된 앱을 실행합니다.",
                args =
                listOf(
                    ArgSpec("app_name", ArgType.STRING, required = true, description = "실행할 앱 이름"),
                ),
            ),
            ToolArgsSchema(
                toolName = "memory.remember",
                description = "호칭 매핑이나 사용자 선호를 장기 기억에 저장합니다.",
                args =
                listOf(
                    ArgSpec("key", ArgType.STRING, required = true, description = "호칭 또는 항목 키"),
                    ArgSpec("value", ArgType.STRING, required = true, description = "기억할 값"),
                ),
            ),
            ToolArgsSchema(
                toolName = "memory.forget",
                description = "장기 기억에서 항목을 삭제합니다.",
                args =
                listOf(
                    ArgSpec("key", ArgType.STRING, required = true, description = "삭제할 키"),
                ),
            ),
        )

    private val byName: Map<String, ToolArgsSchema> = all.associateBy { it.toolName }

    fun schemaFor(toolName: String): ToolArgsSchema? = byName[toolName]

    /**
     * Renders the full catalog. Kept for callers that intentionally need every tool
     * (repair prompts, diagnostics) and for backward compatibility.
     */
    fun renderCompactToolCatalog(): String = renderToolCatalog(all)

    /**
     * Renders only the given tool subset so the planning prompt grows with the tools a
     * turn actually needs instead of the whole catalog (TinyAgent/ToolRAG idea, no training).
     * Order follows [all] so the output stays deterministic regardless of input order.
     */
    fun renderToolCatalog(tools: Collection<ToolArgsSchema>): String {
        val wanted = tools.mapTo(HashSet()) { it.toolName }
        return renderToolCatalogByName(wanted)
    }

    /** Renders the tools whose names are in [names], in catalog order. */
    fun renderToolCatalogByName(names: Collection<String>): String =
        buildString {
            for (schema in all) {
                if (schema.toolName !in names) continue
                append("- ${schema.toolName}: ${schema.description} 인자: ")
                append(
                    schema.args.joinToString(", ") { arg ->
                        val req = if (arg.required) "*" else ""
                        val enumSuffix = if (arg.enumValues.isNotEmpty()) "(${arg.enumValues.joinToString("|")})" else ""
                        "$req${arg.name}$enumSuffix"
                    },
                )
                append('\n')
            }
        }

    /** Every tool name the catalog knows, in render order. */
    fun toolNames(): List<String> = all.map { it.toolName }
}
