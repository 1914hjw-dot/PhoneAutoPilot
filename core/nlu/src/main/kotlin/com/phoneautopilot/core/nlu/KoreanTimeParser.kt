package com.phoneautopilot.core.nlu

import com.phoneautopilot.core.model.TimeResolution
import java.time.Clock
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import javax.inject.Inject

/**
 * Deterministic Korean temporal parser converting spoken/written time expressions into
 * [TimeResolution] instances using an injected [Clock] (default Asia/Seoul).
 */
class KoreanTimeParser(
    private val zoneId: ZoneId,
) {
    @Inject
    constructor() : this(DEFAULT_ZONE)

    /**
     * Parses a Korean date, time, range, duration, or recurrence [expression] relative to [clock].
     */
    fun parse(
        expression: String,
        clock: Clock = Clock.system(zoneId),
        defaultDurationMinutes: Int = 60,
    ): TimeResolution {
        val raw = expression.trim()
        if (raw.isEmpty()) return TimeResolution.Unresolved("EMPTY_EXPRESSION")
        if (raw.contains("음력")) return TimeResolution.Unresolved("LUNAR_NOT_SUPPORTED")

        val now = ZonedDateTime.now(clock).withZoneSameInstant(zoneId)
        val normalized = KoreanTokenNormalizer.normalize(raw)

        KoreanRecurrenceParser.parse(normalized, now, zoneId, defaultDurationMinutes, ::extractDurationMinutes)
            ?.let { return it }

        parseRelativeOffset(normalized, now)?.let { return it }

        if (!hasDateOrClockAnchor(normalized)) {
            parsePureDuration(normalized)?.let { return it }
        }

        parseRange(normalized, now, defaultDurationMinutes)?.let { return it }

        return parseSingleDateTimeOrAllDay(normalized, now)
    }

    /**
     * Parses a query period expression such as "오늘", "이번 주", "다음 주", "이번 달" into a Range.
     */
    fun parseQueryRange(
        rangeExpr: String,
        clock: Clock = Clock.system(zoneId),
    ): TimeResolution {
        val raw = rangeExpr.trim()
        if (raw.isEmpty()) return TimeResolution.Unresolved("EMPTY_RANGE")
        if (raw.contains("음력")) return TimeResolution.Unresolved("LUNAR_NOT_SUPPORTED")

        val now = ZonedDateTime.now(clock).withZoneSameInstant(zoneId)
        val today = now.toLocalDate()
        val norm = KoreanTokenNormalizer.normalize(raw)

        val (startDate, endDate) =
            resolveQueryDatePair(norm, today)
                ?: return TimeResolution.Unresolved("UNRECOGNIZED_RANGE")

        val startZdt = startDate.atStartOfDay(zoneId)
        val endZdt = endDate.atTime(LocalTime.MAX).atZone(zoneId)
        return TimeResolution.Range(
            startEpochMillis = startZdt.toInstant().toEpochMilli(),
            endEpochMillis = endZdt.toInstant().toEpochMilli(),
            startIso = startZdt.format(ISO_OFFSET),
            endIso = endZdt.format(ISO_OFFSET),
            ambiguity = false,
        )
    }

    private fun resolveQueryDatePair(
        norm: String,
        today: LocalDate,
    ): Pair<LocalDate, LocalDate>? {
        val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        return when {
            norm.contains("오늘") -> today to today
            norm.contains("내일") -> today.plusDays(1) to today.plusDays(1)
            norm.contains("모레") -> today.plusDays(2) to today.plusDays(2)
            norm.contains("어제") -> today.minusDays(1) to today.minusDays(1)
            norm.contains("다다음 주") || norm.contains("다다음주") -> monday.plusWeeks(2).let { it to it.plusDays(6) }
            norm.contains("다음 주") || norm.contains("다음주") -> monday.plusWeeks(1).let { it to it.plusDays(6) }
            norm.contains("이번 주") || norm.contains("이번주") -> monday to monday.plusDays(6)
            norm.contains("이번 주말") -> monday.plusDays(5).let { it to it.plusDays(1) }
            norm.contains("다음 주말") -> monday.plusWeeks(1).plusDays(5).let { it to it.plusDays(1) }
            norm.contains("다음 달") || norm.contains("다음달") -> {
                val first = today.plusMonths(1).withDayOfMonth(1)
                first to first.withDayOfMonth(first.lengthOfMonth())
            }
            norm.contains("이번 달") || norm.contains("이번달") -> {
                today.withDayOfMonth(1) to today.withDayOfMonth(today.lengthOfMonth())
            }
            else -> KoreanDateExtractor.extractDate(norm, today)?.let { it.date to it.date }
        }
    }

    private fun parseRelativeOffset(
        norm: String,
        now: ZonedDateTime,
    ): TimeResolution.Instant? {
        val target =
            regexRelHourMin.find(norm)?.let { m ->
                val h = m.groupValues[1].toLong()
                val min = m.groupValues[2].toLongOrNull() ?: if (norm.contains("시간 반")) 30L else 0L
                now.plusHours(h).plusMinutes(min)
            } ?: regexRelHourHalf.find(norm)?.let { m ->
                now.plusHours(m.groupValues[1].toLong()).plusMinutes(30)
            } ?: regexRelHour.find(norm)?.let { m ->
                now.plusHours(m.groupValues[1].toLong())
            } ?: regexRelMin.find(norm)?.let { m ->
                now.plusMinutes(m.groupValues[1].toLong())
            } ?: return null

        return TimeResolution.Instant(
            epochMillis = target.toInstant().toEpochMilli(),
            isoDateTime = target.format(ISO_OFFSET),
            ambiguity = false,
        )
    }

    private fun parsePureDuration(norm: String): TimeResolution.Duration? {
        var totalSeconds = 0L
        var matched = false
        regexDurHourHalf.find(norm)?.let {
            totalSeconds += it.groupValues[1].toLong() * 3600L + 1800L
            matched = true
        }
        if (!matched) {
            regexDurHour.find(norm)?.let {
                totalSeconds += it.groupValues[1].toLong() * 3600L
                matched = true
            }
            regexDurMin.find(norm)?.let {
                totalSeconds += it.groupValues[1].toLong() * 60L
                matched = true
            }
            regexDurSec.find(norm)?.let {
                totalSeconds += it.groupValues[1].toLong()
                matched = true
            }
        }
        return if (matched && totalSeconds > 0L) TimeResolution.Duration(totalSeconds, ambiguity = false) else null
    }

    private fun parseRange(
        norm: String,
        now: ZonedDateTime,
        defaultDurationMinutes: Int,
    ): TimeResolution.Range? {
        val today = now.toLocalDate()
        val baseDate = KoreanDateExtractor.extractDate(norm, today)?.date ?: today

        if (norm.contains("오후 내내")) {
            return buildRange(baseDate, LocalTime.of(13, 0), baseDate, LocalTime.of(18, 0), ambiguity = true)
        }
        if (norm.contains("오전 내내")) {
            return buildRange(baseDate, LocalTime.of(9, 0), baseDate, LocalTime.of(12, 0), ambiguity = true)
        }
        parseExplicitRange(norm, today, baseDate, now.toLocalTime())?.let { return it }
        return parseDurationAttachedRange(norm, baseDate, today, now.toLocalTime(), defaultDurationMinutes)
    }

    private fun parseExplicitRange(
        norm: String,
        today: LocalDate,
        fallbackDate: LocalDate,
        nowTime: LocalTime,
    ): TimeResolution.Range? {
        val sepMatch = regexRangeSeparators.find(norm) ?: return null
        val leftPart = norm.substring(0, sepMatch.range.first).trim()
        val rightPart = norm.substring(sepMatch.range.last + 1).trim()
        val startDate = KoreanDateExtractor.extractDate(leftPart, today)?.date ?: fallbackDate
        val endDate = KoreanDateExtractor.extractDate(rightPart, startDate)?.date ?: startDate

        val leftTime = KoreanDateExtractor.extractTime(leftPart, startDate, today, nowTime) ?: return null
        val inheritedMeridiem = KoreanDateExtractor.extractMeridiemToken(leftPart)
        val rightInput =
            if (KoreanDateExtractor.extractMeridiemToken(rightPart) == null && inheritedMeridiem != null) {
                "$inheritedMeridiem $rightPart"
            } else {
                rightPart
            }
        val rightTime = KoreanDateExtractor.extractTime(rightInput, endDate, today, leftTime.time) ?: return null

        val s = ZonedDateTime.of(startDate, leftTime.time, zoneId)
        var e = ZonedDateTime.of(endDate, rightTime.time, zoneId)
        if (!e.isAfter(s)) {
            if (rightTime.ambiguity && rightTime.time.hour < 12) {
                val pm = ZonedDateTime.of(endDate, rightTime.time.plusHours(12), zoneId)
                if (pm.isAfter(s)) e = pm
            }
            if (!e.isAfter(s)) e = e.plusDays(1)
        }
        return TimeResolution.Range(
            startEpochMillis = s.toInstant().toEpochMilli(),
            endEpochMillis = e.toInstant().toEpochMilli(),
            startIso = s.format(ISO_OFFSET),
            endIso = e.format(ISO_OFFSET),
            ambiguity = leftTime.ambiguity || rightTime.ambiguity,
        )
    }

    private fun parseDurationAttachedRange(
        norm: String,
        baseDate: LocalDate,
        today: LocalDate,
        nowTime: LocalTime,
        defaultDurationMinutes: Int,
    ): TimeResolution.Range? {
        val durMatch = regexDurKeyword.find(norm) ?: return null
        val withoutDur = norm.removeRange(durMatch.range).trim()
        val startTime = KoreanDateExtractor.extractTime(withoutDur, baseDate, today, nowTime) ?: return null
        val durMinutes = extractDurationMinutes(durMatch.value) ?: defaultDurationMinutes
        val s = ZonedDateTime.of(baseDate, startTime.time, zoneId)
        val e = s.plusMinutes(durMinutes.toLong())
        return TimeResolution.Range(
            startEpochMillis = s.toInstant().toEpochMilli(),
            endEpochMillis = e.toInstant().toEpochMilli(),
            startIso = s.format(ISO_OFFSET),
            endIso = e.format(ISO_OFFSET),
            ambiguity = startTime.ambiguity,
        )
    }

    private fun buildRange(
        startDate: LocalDate,
        startTime: LocalTime,
        endDate: LocalDate,
        endTime: LocalTime,
        ambiguity: Boolean,
    ): TimeResolution.Range {
        val s = ZonedDateTime.of(startDate, startTime, zoneId)
        val e = ZonedDateTime.of(endDate, endTime, zoneId)
        return TimeResolution.Range(
            startEpochMillis = s.toInstant().toEpochMilli(),
            endEpochMillis = e.toInstant().toEpochMilli(),
            startIso = s.format(ISO_OFFSET),
            endIso = e.format(ISO_OFFSET),
            ambiguity = ambiguity,
        )
    }

    private fun parseSingleDateTimeOrAllDay(
        norm: String,
        now: ZonedDateTime,
    ): TimeResolution {
        val today = now.toLocalDate()
        val hasExplicitAllDay = norm.contains("하루 종일") || norm.contains("하루종일") || norm.contains("종일")
        val dateRes = KoreanDateExtractor.extractDate(norm, today)
        val effectiveDate = dateRes?.date ?: today
        val timeRes = if (hasExplicitAllDay) null else KoreanDateExtractor.extractTime(norm, effectiveDate, today, now.toLocalTime())

        if (hasExplicitAllDay || (dateRes != null && timeRes == null)) {
            val targetDate = dateRes?.date ?: today
            val utcStart = targetDate.atStartOfDay(ZoneOffset.UTC)
            val utcEnd = targetDate.plusDays(1).atStartOfDay(ZoneOffset.UTC)
            return TimeResolution.AllDay(
                dateIso = targetDate.toString(),
                utcStartMillis = utcStart.toInstant().toEpochMilli(),
                utcEndMillis = utcEnd.toInstant().toEpochMilli(),
                ambiguity = dateRes?.ambiguity ?: false,
            )
        }
        if (timeRes != null) {
            return resolveInstantCandidate(norm, now, dateRes, effectiveDate, timeRes)
        }
        return TimeResolution.Unresolved("NO_DATE_OR_TIME_FOUND")
    }

    private fun resolveInstantCandidate(
        norm: String,
        now: ZonedDateTime,
        dateRes: DateMatch?,
        effectiveDate: LocalDate,
        timeRes: TimeMatch,
    ): TimeResolution.Instant {
        var targetDate = effectiveDate
        if (dateRes == null && norm.contains("자정") && now.hour >= 12) {
            targetDate = now.toLocalDate().plusDays(1)
        }
        var candidate = ZonedDateTime.of(targetDate, timeRes.time, zoneId)
        if (dateRes?.isBareWeekday == true && candidate.isBefore(now)) {
            candidate = candidate.plusWeeks(1)
        } else if (dateRes == null && candidate.isBefore(now)) {
            candidate = adjustPassedStandaloneTime(norm, now, candidate)
        }
        return TimeResolution.Instant(
            epochMillis = candidate.toInstant().toEpochMilli(),
            isoDateTime = candidate.format(ISO_OFFSET),
            ambiguity = timeRes.ambiguity || (dateRes?.ambiguity == true),
        )
    }

    private fun adjustPassedStandaloneTime(
        norm: String,
        now: ZonedDateTime,
        candidate: ZonedDateTime,
    ): ZonedDateTime {
        if (norm.contains("이따") && candidate.hour < 12) {
            val pm = candidate.plusHours(12)
            return if (pm.isAfter(now)) pm else candidate.plusDays(1)
        }
        if (norm.contains("새벽") || norm.contains("아침") || norm.contains("오전")) {
            return candidate.plusDays(1)
        }
        return candidate
    }

    private fun extractDurationMinutes(norm: String): Int? {
        regexDurHourHalf.find(norm)?.let { return it.groupValues[1].toInt() * 60 + 30 }
        var totalMin = 0
        var found = false
        regexDurHour.find(norm)?.let {
            totalMin += it.groupValues[1].toInt() * 60
            found = true
        }
        regexDurMin.find(norm)?.let {
            totalMin += it.groupValues[1].toInt()
            found = true
        }
        return if (found && totalMin > 0) totalMin else null
    }

    private fun hasDateOrClockAnchor(norm: String): Boolean {
        val withoutDurationHour = norm.replace("시간", "")
        val anchorTokens = listOf("뒤", "후", "오늘", "내일", "모레", "글피", "시", ":", "요일", "월", "말일", "정오", "자정", "이따", "종일")
        return anchorTokens.any { withoutDurationHour.contains(it) }
    }

    companion object {
        val DEFAULT_ZONE: ZoneId = ZoneId.of("Asia/Seoul")
        private val ISO_OFFSET: DateTimeFormatter = DateTimeFormatter.ISO_OFFSET_DATE_TIME

        private val regexRelHourMin = Regex("""(\d+)\s*시간\s*(\d+)\s*분\s*(?:후|뒤)""")
        private val regexRelHourHalf = Regex("""(\d+)\s*시간\s*반\s*(?:후|뒤)""")
        private val regexRelHour = Regex("""(\d+)\s*시간\s*(?:후|뒤)""")
        private val regexRelMin = Regex("""(\d+)\s*분\s*(?:후|뒤)""")

        private val regexDurHourHalf = Regex("""(\d+)\s*시간\s*반""")
        private val regexDurHour = Regex("""(\d+)\s*시간""")
        private val regexDurMin = Regex("""(\d+)\s*분""")
        private val regexDurSec = Regex("""(\d+)\s*초""")
        private val regexDurKeyword =
            Regex(
                """(\d+)\s*시간(?:\s*(\d+)\s*분)?\s*(?:동안|간)|(\d+)\s*분\s*(?:동안|간)|(\d+)\s*시간\s*반\s*(?:동안|간)""",
            )
        private val regexRangeSeparators = Regex("""부터|~|-|에서""")
    }
}
