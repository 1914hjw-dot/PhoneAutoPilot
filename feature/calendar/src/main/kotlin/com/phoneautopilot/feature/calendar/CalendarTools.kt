package com.phoneautopilot.feature.calendar

import com.phoneautopilot.core.agent.Tool
import com.phoneautopilot.core.agent.TurnContext
import com.phoneautopilot.core.common.AppClock
import com.phoneautopilot.core.datastore.SettingsRepository
import com.phoneautopilot.core.model.ActionProposal
import com.phoneautopilot.core.model.ErrorCode
import com.phoneautopilot.core.model.ResolveOutcome
import com.phoneautopilot.core.model.ResolvedArgs
import com.phoneautopilot.core.model.RiskLevel
import com.phoneautopilot.core.model.TimeResolution
import com.phoneautopilot.core.model.ToolArgsSchema
import com.phoneautopilot.core.model.ToolCall
import com.phoneautopilot.core.model.ToolResult
import com.phoneautopilot.core.model.UndoSpec
import com.phoneautopilot.core.nlu.KoreanTimeParser
import com.phoneautopilot.core.prompt.ToolCatalogSchemas
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject

private val DISPLAY_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("M/d(E) a h:mm", Locale.KOREAN)
private val ZONE_KST: ZoneId = ZoneId.of("Asia/Seoul")

class CreateCalendarEventTool @Inject constructor(
    private val calendarRepository: CalendarRepository,
    private val timeParser: KoreanTimeParser,
    private val settingsRepository: SettingsRepository,
    private val clock: AppClock,
) : Tool {
    override val name: String = "calendar.create_event"
    override val argsSchema: ToolArgsSchema = ToolCatalogSchemas.schemaFor(name)!!
    override val description: String = argsSchema.description
    override val baseRisk: RiskLevel = RiskLevel.R1_LOCAL_CREATE

    override suspend fun resolve(args: JsonObject, ctx: TurnContext): ResolveOutcome {
        if (!calendarRepository.hasCalendarPermissions()) {
            return ResolveOutcome.Failure(ErrorCode.PERMISSION_DENIED, ErrorCode.PERMISSION_DENIED.userMessageKo)
        }
        val title = args["title"]?.jsonPrimitive?.content?.trim().orEmpty()
        val startExpr = args["start_expr"]?.jsonPrimitive?.content?.trim().orEmpty()
        if (title.isEmpty() || startExpr.isEmpty()) {
            return ResolveOutcome.Clarify("일정 제목과 날짜/시간을 알려주세요.")
        }

        val settings = settingsRepository.current()
        val durationMin = args["duration_min"]?.jsonPrimitive?.intOrNull ?: settings.defaultEventDurationMinutes
        val explicitAllDay = args["all_day"]?.jsonPrimitive?.booleanOrNull == true
        val recurrenceExpr = args["recurrence_expr"]?.jsonPrimitive?.content?.trim()
        val parsed = timeParser.parse(recurrenceExpr ?: startExpr, clock.asJavaClock(), durationMin)

        if (parsed is TimeResolution.Unresolved) {
            val code = if (parsed.reason == "LUNAR_NOT_SUPPORTED") ErrorCode.LUNAR_NOT_SUPPORTED else ErrorCode.TIME_UNRESOLVED
            return ResolveOutcome.Failure(code, code.userMessageKo)
        }

        val timing = extractTimingFields(parsed, explicitAllDay, durationMin, args, clock)
        val calId = calendarRepository.resolveCalendarId(settings.defaultCalendarId, args["calendar_hint"]?.jsonPrimitive?.content)
            ?: return ResolveOutcome.Failure(ErrorCode.TARGET_NOT_FOUND, "쓰기 가능한 캘린더를 찾지 못했어요.")

        val location = args["location"]?.jsonPrimitive?.content?.trim().orEmpty()
        val memo = args["memo"]?.jsonPrimitive?.content?.trim().orEmpty()
        val reminders = args["reminders_min"]?.jsonArray?.mapNotNull { it.jsonPrimitive.intOrNull }
            ?: listOf(settings.defaultReminderMinutes)

        val warnings = mutableListOf<String>()
        if (!timing.allDay && timing.endMs != null) {
            val conflicts = calendarRepository.detectConflicts(timing.startMs, timing.endMs)
            if (conflicts.isNotEmpty()) {
                warnings += "⚠ 같은 시간에 '${conflicts.first().title}' 일정이 있어요."
            }
        }

        val timeDisplay = if (timing.allDay) {
            Instant.ofEpochMilli(timing.startMs).atZone(ZoneId.of("UTC")).toLocalDate().toString() + " (종일)"
        } else {
            Instant.ofEpochMilli(timing.startMs).atZone(ZONE_KST).format(DISPLAY_FMT)
        }

        val values = buildMap {
            put("calendarId", calId.toString())
            put("title", title)
            put("startMs", timing.startMs.toString())
            if (timing.endMs != null) put("endMs", timing.endMs.toString())
            put("allDay", timing.allDay.toString())
            put("location", location)
            put("memo", memo)
            if (timing.rrule != null) put("rrule", timing.rrule)
            if (timing.durationIso != null) put("durationIso", timing.durationIso)
            put("reminders", reminders.joinToString(","))
        }
        val display = buildMap {
            put("제목", title)
            put("일시", timeDisplay)
            if (location.isNotEmpty()) put("장소", location)
            if (timing.rrule != null) put("반복", timing.rrule)
        }

        return ResolveOutcome.Ready(
            ActionProposal(
                call = ToolCall("c1", name, args),
                resolvedArgs = ResolvedArgs(values, display, warnings, editableFields = listOf("title", "location")),
                risk = baseRisk,
                humanSummary = "$timeDisplay '$title' 일정 등록",
                undo = UndoSpec(name, emptyMap(), "'$title' 일정 등록 취소"),
            ),
        )
    }

    override suspend fun execute(proposal: ActionProposal, ctx: TurnContext): ToolResult {
        val v = proposal.resolvedArgs.values
        val title = v["title"].orEmpty()
        val req = CreateCalendarEventRequest(
            calendarId = v["calendarId"]?.toLongOrNull() ?: return ToolResult.Failure(ErrorCode.INVALID_ARGUMENT, "캘린더 ID 오류"),
            title = title,
            startMillis = v["startMs"]?.toLongOrNull() ?: 0L,
            endMillis = v["endMs"]?.toLongOrNull(),
            allDay = v["allDay"].toBoolean(),
            location = v["location"].orEmpty(),
            description = v["memo"].orEmpty(),
            rrule = v["rrule"],
            durationIso = v["durationIso"],
            reminderMinutes = v["reminders"]?.split(",")?.mapNotNull { it.toIntOrNull() }.orEmpty(),
        )
        val createdId = calendarRepository.createEvent(req)
            ?: return ToolResult.Failure(ErrorCode.INTERNAL_ERROR, "캘린더 일정을 등록하지 못했어요.")
        val verified = calendarRepository.getEventById(createdId)
        val deepLink = calendarRepository.buildEventViewUri(createdId)
        val summary = verified?.title ?: title
        return ToolResult.Success(
            data = buildJsonObject {
                put("eventId", createdId)
                put("title", summary)
                put("summary", proposal.humanSummary)
            },
            userMessage = "'$summary' 일정을 등록했어요.",
            deepLinkUri = deepLink,
        )
    }

    override suspend fun undo(undoParams: Map<String, String>): Boolean {
        val id = undoParams["eventId"]?.toLongOrNull() ?: return false
        return calendarRepository.deleteEvent(id)
    }

    private fun extractTimingFields(
        parsed: TimeResolution,
        explicitAllDay: Boolean,
        durationMin: Int,
        args: JsonObject,
        clock: AppClock,
    ): TimingTuple {
        val endOverride = args["end_expr"]?.jsonPrimitive?.content?.let {
            (timeParser.parse(it, clock.asJavaClock()) as? TimeResolution.Instant)?.epochMillis
        }
        return when (parsed) {
            is TimeResolution.Instant -> {
                if (explicitAllDay) {
                    val date = Instant.ofEpochMilli(parsed.epochMillis).atZone(ZONE_KST).toLocalDate()
                    val utcStart = date.atStartOfDay(ZoneId.of("UTC")).toInstant().toEpochMilli()
                    TimingTuple(utcStart, utcStart + 86_400_000L, true, null, null)
                } else {
                    TimingTuple(parsed.epochMillis, endOverride ?: (parsed.epochMillis + durationMin * 60_000L), false, null, null)
                }
            }
            is TimeResolution.Range -> TimingTuple(parsed.startEpochMillis, parsed.endEpochMillis, false, null, null)
            is TimeResolution.AllDay -> TimingTuple(parsed.utcStartMillis, parsed.utcEndMillis, true, null, null)
            is TimeResolution.Recurrence -> TimingTuple(
                parsed.firstStartEpochMillis,
                null,
                parsed.isAllDay,
                parsed.rrule,
                parsed.durationIso,
            )
            is TimeResolution.Duration -> {
                val s = clock.nowMillis()
                TimingTuple(s, s + parsed.durationSeconds * 1000L, false, null, null)
            }
            is TimeResolution.Unresolved -> TimingTuple(0L, null, false, null, null)
        }
    }

    private data class TimingTuple(
        val startMs: Long,
        val endMs: Long?,
        val allDay: Boolean,
        val rrule: String?,
        val durationIso: String?,
    )
}

class QueryCalendarEventsTool @Inject constructor(
    private val calendarRepository: CalendarRepository,
    private val timeParser: KoreanTimeParser,
    private val clock: AppClock,
) : Tool {
    override val name: String = "calendar.query_events"
    override val argsSchema: ToolArgsSchema = ToolCatalogSchemas.schemaFor(name)!!
    override val description: String = argsSchema.description
    override val baseRisk: RiskLevel = RiskLevel.R0_READ

    override suspend fun resolve(args: JsonObject, ctx: TurnContext): ResolveOutcome {
        if (!calendarRepository.hasCalendarPermissions()) {
            return ResolveOutcome.Failure(ErrorCode.PERMISSION_DENIED, ErrorCode.PERMISSION_DENIED.userMessageKo)
        }
        val rangeExpr = args["range_expr"]?.jsonPrimitive?.content?.trim() ?: "오늘"
        val keyword = args["keyword"]?.jsonPrimitive?.content?.trim().orEmpty()
        val parsed = timeParser.parseQueryRange(rangeExpr, clock.asJavaClock())
        if (parsed !is TimeResolution.Range) {
            return ResolveOutcome.Failure(ErrorCode.TIME_UNRESOLVED, ErrorCode.TIME_UNRESOLVED.userMessageKo)
        }
        val values = mapOf(
            "startMs" to parsed.startEpochMillis.toString(),
            "endMs" to parsed.endEpochMillis.toString(),
            "rangeExpr" to rangeExpr,
            "keyword" to keyword,
        )
        return ResolveOutcome.Ready(
            ActionProposal(
                call = ToolCall("c1", name, args),
                resolvedArgs = ResolvedArgs(values, mapOf("조회 기간" to rangeExpr)),
                risk = baseRisk,
                humanSummary = "$rangeExpr 일정 조회",
            ),
        )
    }

    override suspend fun execute(proposal: ActionProposal, ctx: TurnContext): ToolResult {
        val v = proposal.resolvedArgs.values
        val startMs = v["startMs"]?.toLongOrNull() ?: 0L
        val endMs = v["endMs"]?.toLongOrNull() ?: 0L
        val keyword = v["keyword"]?.takeIf { it.isNotBlank() }
        val events = calendarRepository.queryInstances(startMs, endMs, keyword)
        val rangeExpr = v["rangeExpr"].orEmpty()
        val text = if (events.isEmpty()) {
            "$rangeExpr 예정된 일정이 없어요."
        } else {
            "$rangeExpr 일정 ${events.size}건:\n" + events.take(10).joinToString("\n") { ev ->
                val whenStr = if (ev.allDay) "종일" else Instant.ofEpochMilli(ev.beginMillis).atZone(ZONE_KST).format(DISPLAY_FMT)
                "• $whenStr ${ev.title}"
            }
        }
        return ToolResult.Success(buildJsonObject { put("count", events.size) }, text)
    }
}

class UpdateCalendarEventTool @Inject constructor(
    private val calendarRepository: CalendarRepository,
    private val timeParser: KoreanTimeParser,
    private val clock: AppClock,
) : Tool {
    override val name: String = "calendar.update_event"
    override val argsSchema: ToolArgsSchema = ToolCatalogSchemas.schemaFor(name)!!
    override val description: String = argsSchema.description
    override val baseRisk: RiskLevel = RiskLevel.R2_LOCAL_MODIFY

    override suspend fun resolve(args: JsonObject, ctx: TurnContext): ResolveOutcome {
        if (!calendarRepository.hasCalendarPermissions()) {
            return ResolveOutcome.Failure(ErrorCode.PERMISSION_DENIED, ErrorCode.PERMISSION_DENIED.userMessageKo)
        }
        val targetObj = args["target"]?.jsonObject ?: return ResolveOutcome.Clarify("수정할 일정을 알려주세요.")
        val changesObj = args["changes"]?.jsonObject ?: return ResolveOutcome.Clarify("어떻게 수정할까요?")
        val keyword = targetObj["keyword"]?.jsonPrimitive?.content?.trim().orEmpty()
        val timeExpr = targetObj["time_expr"]?.jsonPrimitive?.content?.trim()

        val (startSearch, endSearch) = if (!timeExpr.isNullOrBlank()) {
            val r = timeParser.parseQueryRange(timeExpr, clock.asJavaClock())
            if (r is TimeResolution.Range) r.startEpochMillis to r.endEpochMillis else calendarRepository.defaultSearchWindow()
        } else {
            calendarRepository.defaultSearchWindow()
        }

        val matches = calendarRepository.queryInstances(startSearch, endSearch, keyword.ifEmpty { null }).distinctBy { it.eventId }
        if (matches.isEmpty()) {
            return ResolveOutcome.Failure(ErrorCode.TARGET_NOT_FOUND, "'$keyword' 일정을 찾지 못했어요.")
        }
        if (matches.size > 1 && ctx.clarifierChoice == null) {
            return ResolveOutcome.Clarify(
                "일치하는 일정이 여러 개 있어요. 어떤 일정을 수정할까요?",
                matches.take(4).map { "${it.title} (${Instant.ofEpochMilli(it.beginMillis).atZone(ZONE_KST).format(DISPLAY_FMT)})" },
            )
        }
        val chosen = if (ctx.clarifierChoice != null) {
            matches.firstOrNull { ctx.clarifierChoice!!.contains(it.title) } ?: matches.first()
        } else {
            matches.first()
        }
        val newTitle = changesObj["title"]?.jsonPrimitive?.content?.trim()
        val newStart = changesObj["start_expr"]?.jsonPrimitive?.content?.let {
            (timeParser.parse(it, clock.asJavaClock()) as? TimeResolution.Instant)?.epochMillis
        }
        val newLoc = changesObj["location"]?.jsonPrimitive?.content?.trim()
        val dur = (chosen.endMillis - chosen.beginMillis).coerceAtLeast(3_600_000L)
        val newEnd = newStart?.let { it + dur }

        val values = buildMap {
            put("eventId", chosen.eventId.toString())
            put("oldTitle", chosen.title)
            if (newTitle != null) put("newTitle", newTitle)
            if (newStart != null) put("newStart", newStart.toString())
            if (newEnd != null) put("newEnd", newEnd.toString())
            if (newLoc != null) put("newLoc", newLoc)
        }
        return ResolveOutcome.Ready(
            ActionProposal(
                call = ToolCall("c1", name, args),
                resolvedArgs = ResolvedArgs(values, mapOf("대상 일정" to chosen.title), editableFields = listOf("newTitle")),
                risk = baseRisk,
                humanSummary = "'${chosen.title}' 일정 수정",
            ),
        )
    }

    override suspend fun execute(proposal: ActionProposal, ctx: TurnContext): ToolResult {
        val v = proposal.resolvedArgs.values
        val id = v["eventId"]?.toLongOrNull() ?: return ToolResult.Failure(ErrorCode.INVALID_ARGUMENT, "일정 ID 오류")
        val ok = calendarRepository.updateEvent(
            eventId = id,
            title = v["newTitle"],
            startMillis = v["newStart"]?.toLongOrNull(),
            endMillis = v["newEnd"]?.toLongOrNull(),
            location = v["newLoc"],
        )
        return if (ok) {
            ToolResult.Success(buildJsonObject { put("eventId", id) }, "'${v["oldTitle"]}' 일정을 수정했어요.")
        } else {
            ToolResult.Failure(ErrorCode.INTERNAL_ERROR, "일정 수정에 실패했어요.")
        }
    }
}

class DeleteCalendarEventTool @Inject constructor(
    private val calendarRepository: CalendarRepository,
    private val timeParser: KoreanTimeParser,
    private val clock: AppClock,
) : Tool {
    override val name: String = "calendar.delete_event"
    override val argsSchema: ToolArgsSchema = ToolCatalogSchemas.schemaFor(name)!!
    override val description: String = argsSchema.description
    override val baseRisk: RiskLevel = RiskLevel.R2_LOCAL_MODIFY

    override suspend fun resolve(args: JsonObject, ctx: TurnContext): ResolveOutcome {
        if (!calendarRepository.hasCalendarPermissions()) {
            return ResolveOutcome.Failure(ErrorCode.PERMISSION_DENIED, ErrorCode.PERMISSION_DENIED.userMessageKo)
        }
        val targetObj = args["target"]?.jsonObject ?: return ResolveOutcome.Clarify("어떤 일정을 삭제할까요?")
        val keyword = targetObj["keyword"]?.jsonPrimitive?.content?.trim().orEmpty()
        val timeExpr = targetObj["time_expr"]?.jsonPrimitive?.content?.trim()
        val (s, e) = if (!timeExpr.isNullOrBlank()) {
            val r = timeParser.parseQueryRange(timeExpr, clock.asJavaClock())
            if (r is TimeResolution.Range) r.startEpochMillis to r.endEpochMillis else calendarRepository.defaultSearchWindow()
        } else {
            calendarRepository.defaultSearchWindow()
        }

        val matches = calendarRepository.queryInstances(s, e, keyword.ifEmpty { null }).distinctBy { it.eventId }
        if (matches.isEmpty()) {
            return ResolveOutcome.Failure(ErrorCode.TARGET_NOT_FOUND, "'$keyword' 일정을 찾지 못했어요.")
        }
        if (matches.size > 1 && ctx.clarifierChoice == null) {
            return ResolveOutcome.Clarify(
                "삭제할 일정을 선택해 주세요.",
                matches.take(4).map { "${it.title} (${Instant.ofEpochMilli(it.beginMillis).atZone(ZONE_KST).format(DISPLAY_FMT)})" },
            )
        }
        val chosen = matches.first()
        return ResolveOutcome.Ready(
            ActionProposal(
                call = ToolCall("c1", name, args),
                resolvedArgs = ResolvedArgs(
                    values = mapOf("eventId" to chosen.eventId.toString(), "title" to chosen.title),
                    displayFields = mapOf("삭제할 일정" to chosen.title),
                ),
                risk = baseRisk,
                humanSummary = "'${chosen.title}' 일정 삭제",
            ),
        )
    }

    override suspend fun execute(proposal: ActionProposal, ctx: TurnContext): ToolResult {
        val id = proposal.resolvedArgs.values["eventId"]?.toLongOrNull()
            ?: return ToolResult.Failure(ErrorCode.INVALID_ARGUMENT, "일정 ID 오류")
        val title = proposal.resolvedArgs.values["title"].orEmpty()
        val ok = calendarRepository.deleteEvent(id)
        return if (ok) {
            ToolResult.Success(buildJsonObject { put("deletedId", id) }, "'$title' 일정을 삭제했어요.")
        } else {
            ToolResult.Failure(ErrorCode.INTERNAL_ERROR, "일정 삭제에 실패했어요.")
        }
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class CalendarModule {
    @Binds @IntoSet abstract fun bindCreate(impl: CreateCalendarEventTool): Tool

    @Binds @IntoSet abstract fun bindQuery(impl: QueryCalendarEventsTool): Tool

    @Binds @IntoSet abstract fun bindUpdate(impl: UpdateCalendarEventTool): Tool

    @Binds @IntoSet abstract fun bindDelete(impl: DeleteCalendarEventTool): Tool
}
