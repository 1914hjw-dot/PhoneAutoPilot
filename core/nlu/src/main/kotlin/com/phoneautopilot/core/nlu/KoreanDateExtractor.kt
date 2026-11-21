package com.phoneautopilot.core.nlu

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.temporal.TemporalAdjusters

internal data class DateMatch(
    val date: LocalDate,
    val isBareWeekday: Boolean = false,
    val ambiguity: Boolean = false,
)

internal data class TimeMatch(
    val time: LocalTime,
    val ambiguity: Boolean,
)

/**
 * Extracts calendar dates and wall-clock times from normalized Korean expressions.
 */
internal object KoreanDateExtractor {
    private val regexYmdKo = Regex("""(\d{4})\s*년\s*(\d{1,2})\s*월\s*(\d{1,2})\s*일""")
    private val regexYmdIso = Regex("""(\d{4})[-./](\d{1,2})[-./](\d{1,2})""")
    private val regexMdKo = Regex("""(\d{1,2})\s*월\s*(\d{1,2})\s*일""")
    private val regexMdSlash = Regex("""(?<!\d)(\d{1,2})/(\d{1,2})(?!\d)""")
    private val regexNDaysLater = Regex("""(\d+)\s*일\s*(?:뒤|후)""")
    private val regexNWeeksLater = Regex("""(\d+)\s*주\s*(?:뒤|후)""")
    private val regexWeekPrefixDay =
        Regex(
            """(다다음\s*주|다다음주|다음\s*주|다음주|이번\s*주|이번주)\s*([월화수목금토일])(?:요일)?""",
        )
    private val regexBareWeekday = Regex("""([월화수목금토일])요일""")
    private val regexBareDayOfMonth = Regex("""(?<!\d)(\d{1,2})일(?!\s*(?:뒤|후))""")
    private val regexColonTime = Regex("""(?<!\d)(\d{1,2}):(\d{2})(?!\d)""")
    private val regexKoTime = Regex("""(?<!\d)(\d{1,2})\s*시(?:\s*(\d{1,2})\s*분)?""")

    private val meridiemTokens = listOf("오전", "오후", "새벽", "아침", "저녁", "밤", "낮")

    fun extractDate(
        norm: String,
        today: LocalDate,
    ): DateMatch? {
        return extractAbsoluteDate(norm, today)
            ?: extractSpecialMonthEndDate(norm, today)
            ?: extractRelativeDayOrOffset(norm, today)
            ?: extractWeekdayDate(norm, today)
            ?: extractBareDayOfMonth(norm, today)
    }

    private fun extractAbsoluteDate(
        norm: String,
        today: LocalDate,
    ): DateMatch? {
        regexYmdKo.find(norm)?.let { m ->
            return safeDate(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())
        }
        regexYmdIso.find(norm)?.let { m ->
            return safeDate(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())
        }
        regexMdKo.find(norm)?.let { m ->
            return nextOccurrenceOfMonthDay(today, m.groupValues[1].toInt(), m.groupValues[2].toInt())
        }
        regexMdSlash.find(norm)?.let { m ->
            val mo = m.groupValues[1].toInt()
            val d = m.groupValues[2].toInt()
            if (mo in 1..12 && d in 1..31) {
                return nextOccurrenceOfMonthDay(today, mo, d)
            }
        }
        return null
    }

    private fun extractSpecialMonthEndDate(
        norm: String,
        today: LocalDate,
    ): DateMatch? =
        when {
            norm.contains("연말") -> DateMatch(LocalDate.of(today.year, 12, 31))
            norm.contains("다음 달 말일") || norm.contains("다음달 말일") -> {
                val nextMonth = today.plusMonths(1)
                DateMatch(nextMonth.withDayOfMonth(nextMonth.lengthOfMonth()))
            }
            norm.contains("월말") || norm.contains("말일") -> {
                DateMatch(today.withDayOfMonth(today.lengthOfMonth()))
            }
            else -> null
        }

    private fun extractRelativeDayOrOffset(
        norm: String,
        today: LocalDate,
    ): DateMatch? {
        val simpleDays =
            when {
                norm.contains("글피") -> today.plusDays(3)
                norm.contains("모레") -> today.plusDays(2)
                norm.contains("내일") -> today.plusDays(1)
                norm.contains("오늘") -> today
                norm.contains("어제") -> today.minusDays(1)
                norm.contains("그제") || norm.contains("그저께") -> today.minusDays(2)
                else -> null
            }
        if (simpleDays != null) return DateMatch(simpleDays)

        regexNDaysLater.find(norm)?.let { m ->
            return DateMatch(today.plusDays(m.groupValues[1].toLong()))
        }
        regexNWeeksLater.find(norm)?.let { m ->
            return DateMatch(today.plusWeeks(m.groupValues[1].toLong()))
        }
        if (containsAny(norm, "일주일 뒤", "일주일 후", "일주일뒤", "일주일후")) {
            return DateMatch(today.plusWeeks(1))
        }
        if (containsAny(norm, "한 달 뒤", "한 달 후", "한달 뒤", "한달 후")) {
            return DateMatch(today.plusMonths(1))
        }
        return null
    }

    private fun extractWeekdayDate(
        norm: String,
        today: LocalDate,
    ): DateMatch? {
        val thisMonday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        regexWeekPrefixDay.find(norm)?.let { m ->
            val prefix = m.groupValues[1]
            val dow = charToDayOfWeek(m.groupValues[2].first()) ?: return null
            val weekOffset =
                when {
                    prefix.contains("다다음") -> 2L
                    prefix.contains("다음") -> 1L
                    else -> 0L
                }
            return DateMatch(thisMonday.plusWeeks(weekOffset).with(dow))
        }
        if (containsAny(norm, "다다음 주말", "다다음주말")) {
            return DateMatch(thisMonday.plusWeeks(2).with(DayOfWeek.SATURDAY))
        }
        if (containsAny(norm, "다음 주말", "다음주말")) {
            return DateMatch(thisMonday.plusWeeks(1).with(DayOfWeek.SATURDAY))
        }
        if (containsAny(norm, "이번 주말", "이번주말")) {
            return DateMatch(thisMonday.with(DayOfWeek.SATURDAY))
        }
        regexBareWeekday.find(norm)?.let { m ->
            val dow = charToDayOfWeek(m.groupValues[1].first()) ?: return null
            return DateMatch(today.with(TemporalAdjusters.nextOrSame(dow)), isBareWeekday = true)
        }
        return null
    }

    private fun extractBareDayOfMonth(
        norm: String,
        today: LocalDate,
    ): DateMatch? {
        val day = regexBareDayOfMonth.find(norm)?.groupValues?.get(1)?.toIntOrNull() ?: return null
        if (day !in 1..31) return null
        var monthStart = today.withDayOfMonth(1)
        var candidate = monthStart.withDayOfMonth(minOf(day, monthStart.lengthOfMonth()))
        if (candidate.isBefore(today)) {
            monthStart = monthStart.plusMonths(1)
            candidate = monthStart.withDayOfMonth(minOf(day, monthStart.lengthOfMonth()))
        }
        return DateMatch(candidate, ambiguity = true)
    }

    fun extractTime(
        norm: String,
        targetDate: LocalDate,
        nowDate: LocalDate,
        nowTime: LocalTime,
    ): TimeMatch? {
        if (norm.contains("정오")) return TimeMatch(LocalTime.NOON, ambiguity = false)
        if (norm.contains("자정")) return TimeMatch(LocalTime.MIDNIGHT, ambiguity = false)

        extractColonTime(norm)?.let { return it }
        return extractKoreanClockTime(norm, targetDate, nowDate, nowTime)
    }

    private fun extractColonTime(norm: String): TimeMatch? {
        val m = regexColonTime.find(norm) ?: return null
        val h = m.groupValues[1].toInt()
        val min = m.groupValues[2].toInt()
        if (h !in 0..23 || min !in 0..59) return null
        val meridiem = extractMeridiemToken(norm)
        val resolvedHour = if (meridiem != null && h in 1..12) applyMeridiem(h, meridiem) else h
        return TimeMatch(LocalTime.of(resolvedHour % 24, min), ambiguity = false)
    }

    private fun extractKoreanClockTime(
        norm: String,
        targetDate: LocalDate,
        nowDate: LocalDate,
        nowTime: LocalTime,
    ): TimeMatch? {
        val m = regexKoTime.find(norm) ?: return null
        val rawHour = m.groupValues[1].toIntOrNull() ?: return null
        if (rawHour !in 0..24) return null
        val min = m.groupValues[2].toIntOrNull()?.coerceIn(0, 59) ?: 0
        val meridiem = extractMeridiemToken(norm)
        if (meridiem != null) {
            return TimeMatch(LocalTime.of(applyMeridiem(rawHour, meridiem) % 24, min), ambiguity = false)
        }
        if (rawHour >= 13) {
            return TimeMatch(LocalTime.of(rawHour % 24, min), ambiguity = false)
        }
        val resolvedHour = resolveAmbiguousHour(rawHour, min, targetDate, nowDate, nowTime)
        return TimeMatch(LocalTime.of(resolvedHour, min), ambiguity = true)
    }

    private fun resolveAmbiguousHour(
        rawHour: Int,
        min: Int,
        targetDate: LocalDate,
        nowDate: LocalDate,
        nowTime: LocalTime,
    ): Int =
        when {
            rawHour == 0 -> 0
            rawHour == 12 -> 12
            rawHour in 1..6 -> rawHour + 12
            rawHour in 7..11 && targetDate == nowDate && !LocalTime.of(rawHour, min).isAfter(nowTime) -> rawHour + 12
            else -> rawHour
        }

    fun extractMeridiemToken(text: String): String? = meridiemTokens.firstOrNull { text.contains(it) }

    fun charToDayOfWeek(ch: Char): DayOfWeek? =
        when (ch) {
            '월' -> DayOfWeek.MONDAY
            '화' -> DayOfWeek.TUESDAY
            '수' -> DayOfWeek.WEDNESDAY
            '목' -> DayOfWeek.THURSDAY
            '금' -> DayOfWeek.FRIDAY
            '토' -> DayOfWeek.SATURDAY
            '일' -> DayOfWeek.SUNDAY
            else -> null
        }

    private fun applyMeridiem(
        hour: Int,
        meridiem: String,
    ): Int =
        when (meridiem) {
            "새벽", "오전", "아침" -> if (hour == 12) 0 else hour
            "낮" -> if (hour in 1..6) hour + 12 else hour
            "오후", "저녁", "밤" ->
                when {
                    hour == 12 && meridiem == "밤" -> 0
                    hour == 12 -> 12
                    hour in 1..11 -> hour + 12
                    else -> hour
                }
            else -> hour
        }

    private fun safeDate(
        year: Int,
        month: Int,
        day: Int,
    ): DateMatch? {
        return runCatching { DateMatch(LocalDate.of(year, month, day)) }.getOrNull()
    }

    private fun nextOccurrenceOfMonthDay(
        today: LocalDate,
        month: Int,
        day: Int,
    ): DateMatch? {
        val candidate = runCatching { LocalDate.of(today.year, month, day) }.getOrNull() ?: return null
        val finalDate =
            if (candidate.isBefore(today)) {
                runCatching { LocalDate.of(today.year + 1, month, day) }.getOrNull() ?: candidate
            } else {
                candidate
            }
        return DateMatch(finalDate)
    }

    private fun containsAny(
        text: String,
        vararg tokens: String,
    ): Boolean = tokens.any { text.contains(it) }
}
