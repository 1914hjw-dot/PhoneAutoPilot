package com.phoneautopilot.core.nlu

import com.phoneautopilot.core.model.TimeResolution
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters

/**
 * Parses Korean recurring schedule expressions into RFC 5545 RRULEs and first occurrence instants.
 */
internal object KoreanRecurrenceParser {
    private val regexBiweekly = Regex("""격주\s*([월화수목금토일])""")
    private val regexWeekly = Regex("""매주""")
    private val regexMonthlyLastWeekday = Regex("""매(?:달|월)\s*마지막\s*([월화수목금토일])(?:요일)?""")
    private val regexMonthlyLastDay = Regex("""매(?:달|월)\s*말일""")
    private val regexMonthlyDay = Regex("""매(?:달|월)\s*(\d{1,2})일""")
    private val regexYearlyMd = Regex("""매년\s*(\d{1,2})월\s*(\d{1,2})일""")
    private val regexWeekdayChars =
        Regex("""(?<![가-힣0-9])([월화수목금토일])(?:\s*,\s*([월화수목금토일]))*(?:\s*요일)?(?![가-힣0-9])""")

    private data class RecurrenceSpec(
        val rrule: String,
        val targetDays: List<DayOfWeek> = emptyList(),
        val targetDayOfMonth: Int? = null,
        val targetMonthDay: Pair<Int, Int>? = null,
        val isLastDayOfMonth: Boolean = false,
        val lastWeekdayInMonth: DayOfWeek? = null,
    )

    fun parse(
        norm: String,
        now: ZonedDateTime,
        zoneId: ZoneId,
        defaultDurationMinutes: Int,
        durationMinutesExtractor: (String) -> Int?,
    ): TimeResolution.Recurrence? {
        val spec = matchRecurrenceSpec(norm) ?: return null
        val today = now.toLocalDate()
        val timeMatch = KoreanDateExtractor.extractTime(norm, today, today, now.toLocalTime())
        val isAllDay = norm.contains("종일") || timeMatch == null
        val localTime = timeMatch?.time ?: LocalTime.MIDNIGHT

        val firstDate = computeFirstDate(today, now.toLocalTime(), localTime, isAllDay, spec)
        val firstStartZdt =
            if (isAllDay) {
                firstDate.atStartOfDay(ZoneOffset.UTC)
            } else {
                ZonedDateTime.of(firstDate, localTime, zoneId)
            }
        val durationMin = durationMinutesExtractor(norm) ?: defaultDurationMinutes
        val durationIso = if (isAllDay) "P1D" else minutesToIsoDuration(durationMin)

        return TimeResolution.Recurrence(
            rrule = spec.rrule,
            firstStartEpochMillis = firstStartZdt.toInstant().toEpochMilli(),
            firstStartIso = firstStartZdt.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME),
            durationIso = durationIso,
            isAllDay = isAllDay,
            ambiguity = timeMatch?.ambiguity ?: false,
        )
    }

    private fun matchRecurrenceSpec(norm: String): RecurrenceSpec? {
        return matchWeeklyOrDailyRecurrence(norm) ?: matchMonthlyOrYearlyRecurrence(norm)
    }

    private fun matchWeeklyOrDailyRecurrence(norm: String): RecurrenceSpec? =
        when {
            norm.contains("매일") || norm.contains("날마다") -> RecurrenceSpec("FREQ=DAILY")
            norm.contains("평일마다") || norm.contains("주중마다") -> {
                val days = listOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)
                RecurrenceSpec("FREQ=WEEKLY;BYDAY=MO,TU,WE,TH,FR", targetDays = days)
            }
            norm.contains("주말마다") -> {
                val days = listOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY)
                RecurrenceSpec("FREQ=WEEKLY;BYDAY=SA,SU", targetDays = days)
            }
            regexBiweekly.containsMatchIn(norm) -> {
                val days = extractWeekdayList(norm)
                if (days.isNotEmpty()) {
                    RecurrenceSpec("FREQ=WEEKLY;INTERVAL=2;BYDAY=${days.joinToString(",") { it.toRRuleCode() }}", targetDays = days)
                } else {
                    null
                }
            }
            regexWeekly.containsMatchIn(norm) -> {
                val days = extractWeekdayList(norm)
                val rrule =
                    if (days.isNotEmpty()) {
                        "FREQ=WEEKLY;BYDAY=${days.joinToString(",") { it.toRRuleCode() }}"
                    } else {
                        "FREQ=WEEKLY"
                    }
                RecurrenceSpec(rrule, targetDays = days)
            }
            else -> null
        }

    private fun matchMonthlyOrYearlyRecurrence(norm: String): RecurrenceSpec? {
        regexMonthlyLastWeekday.find(norm)?.let { match ->
            val ch = match.groupValues[1].firstOrNull()
            val dow = ch?.let { KoreanDateExtractor.charToDayOfWeek(it) }
            if (dow != null) {
                return RecurrenceSpec("FREQ=MONTHLY;BYDAY=-1${dow.toRRuleCode()}", lastWeekdayInMonth = dow)
            }
        }
        if (regexMonthlyLastDay.containsMatchIn(norm)) {
            return RecurrenceSpec("FREQ=MONTHLY;BYMONTHDAY=-1", isLastDayOfMonth = true)
        }
        regexMonthlyDay.find(norm)?.let { match ->
            val day = match.groupValues[1].toIntOrNull()
            if (day != null && day in 1..31) {
                return RecurrenceSpec("FREQ=MONTHLY;BYMONTHDAY=$day", targetDayOfMonth = day)
            }
        }
        regexYearlyMd.find(norm)?.let { match ->
            val m = match.groupValues[1].toIntOrNull()
            val d = match.groupValues[2].toIntOrNull()
            if (isValidMonthDay(m, d)) {
                return RecurrenceSpec("FREQ=YEARLY;BYMONTH=$m;BYMONTHDAY=$d", targetMonthDay = (m ?: 1) to (d ?: 1))
            }
        }
        return null
    }

    private fun isValidMonthDay(
        month: Int?,
        day: Int?,
    ): Boolean {
        return month != null && day != null && month in 1..12 && day in 1..31
    }

    private fun computeFirstDate(
        today: LocalDate,
        nowTime: LocalTime,
        targetTime: LocalTime,
        isAllDay: Boolean,
        spec: RecurrenceSpec,
    ): LocalDate {
        val startCandidate = if (!isAllDay && !targetTime.isAfter(nowTime)) today.plusDays(1) else today
        return when {
            spec.targetDays.isNotEmpty() -> {
                (0L..13L).map { startCandidate.plusDays(it) }.firstOrNull { it.dayOfWeek in spec.targetDays } ?: startCandidate
            }
            spec.lastWeekdayInMonth != null -> nextLastWeekdayInMonth(startCandidate, spec.lastWeekdayInMonth)
            spec.isLastDayOfMonth -> nextLastDayOfMonth(startCandidate)
            spec.targetDayOfMonth != null -> nextDayOfMonth(startCandidate, spec.targetDayOfMonth)
            spec.targetMonthDay != null -> nextYearlyMonthDay(startCandidate, spec.targetMonthDay)
            else -> startCandidate
        }
    }

    private fun nextLastWeekdayInMonth(
        start: LocalDate,
        dow: DayOfWeek,
    ): LocalDate {
        val candidate = start.with(TemporalAdjusters.lastInMonth(dow))
        return if (candidate.isBefore(start)) start.plusMonths(1).with(TemporalAdjusters.lastInMonth(dow)) else candidate
    }

    private fun nextLastDayOfMonth(start: LocalDate): LocalDate {
        val candidate = start.withDayOfMonth(start.lengthOfMonth())
        if (!candidate.isBefore(start)) return candidate
        val nextM = start.plusMonths(1)
        return nextM.withDayOfMonth(nextM.lengthOfMonth())
    }

    private fun nextDayOfMonth(
        start: LocalDate,
        day: Int,
    ): LocalDate {
        var ym = start
        repeat(12) {
            val candidate = ym.withDayOfMonth(minOf(day, ym.lengthOfMonth()))
            if (!candidate.isBefore(start)) return candidate
            ym = ym.plusMonths(1).withDayOfMonth(1)
        }
        return start
    }

    private fun nextYearlyMonthDay(
        start: LocalDate,
        monthDay: Pair<Int, Int>,
    ): LocalDate {
        val (m, day) = monthDay
        val c1 = LocalDate.of(start.year, m, minOf(day, LocalDate.of(start.year, m, 1).lengthOfMonth()))
        if (!c1.isBefore(start)) return c1
        val nextY = start.year + 1
        return LocalDate.of(nextY, m, minOf(day, LocalDate.of(nextY, m, 1).lengthOfMonth()))
    }

    private fun extractWeekdayList(norm: String): List<DayOfWeek> {
        val list = mutableListOf<DayOfWeek>()
        for (m in regexWeekdayChars.findAll(norm)) {
            val cleaned = m.value.replace(Regex("""\s*요일$"""), "")
            for (ch in cleaned) {
                KoreanDateExtractor.charToDayOfWeek(ch)?.let { dow -> if (dow !in list) list += dow }
            }
        }
        return list
    }

    private fun DayOfWeek.toRRuleCode(): String =
        when (this) {
            DayOfWeek.MONDAY -> "MO"
            DayOfWeek.TUESDAY -> "TU"
            DayOfWeek.WEDNESDAY -> "WE"
            DayOfWeek.THURSDAY -> "TH"
            DayOfWeek.FRIDAY -> "FR"
            DayOfWeek.SATURDAY -> "SA"
            DayOfWeek.SUNDAY -> "SU"
        }

    private fun minutesToIsoDuration(minutes: Int): String {
        val h = minutes / 60
        val m = minutes % 60
        return buildString {
            append("PT")
            if (h > 0) append("${h}H")
            if (m > 0 || h == 0) append("${m}M")
        }
    }
}
