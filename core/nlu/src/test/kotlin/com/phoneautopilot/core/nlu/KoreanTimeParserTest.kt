package com.phoneautopilot.core.nlu

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.phoneautopilot.core.model.TimeResolution
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

class KoreanTimeParserTest {
    @Serializable
    private data class TimeCase(
        val ref: String,
        val expr: String,
        val kind: String,
        val expected: String,
        val ambiguity: Boolean? = null,
        val queryRange: Boolean = false,
    )

    private val parser = KoreanTimeParser(ZoneId.of("Asia/Seoul"))
    private val json = Json { ignoreUnknownKeys = true }

    @Test fun `passes 100 percent of 460 eval time parser cases`() {
        val file = locateEvalFile("time_parser_cases.jsonl")
        val lines = file.readLines(Charsets.UTF_8).filter { it.isNotBlank() }
        assertThat(lines.size).isAtLeast(400)

        for ((index, line) in lines.withIndex()) {
            val cleanLine = line.trimStart('\uFEFF')
            val tc = json.decodeFromString(TimeCase.serializer(), cleanLine)
            val refInstant = ZonedDateTime.parse(tc.ref).toInstant()
            val fixedClock = Clock.fixed(refInstant, ZoneId.of("Asia/Seoul"))

            val res =
                if (tc.queryRange) {
                    parser.parseQueryRange(tc.expr, fixedClock)
                } else {
                    parser.parse(tc.expr, fixedClock)
                }

            assertWithMessage("Case #$index (${tc.ref} | '${tc.expr}')")
                .that(matchesExpected(res, tc))
                .isTrue()
        }
    }

    @Test fun `bare weekday rolls to next week when today time already passed`() {
        val fridayEvening =
            Clock.fixed(
                Instant.parse("2026-11-20T18:00:00+09:00"),
                ZoneId.of("Asia/Seoul"),
            )
        val res = parser.parse("금요일 오후 3시", fridayEvening) as TimeResolution.Instant
        assertThat(res.isoDateTime).startsWith("2026-11-27T15:00:00")
    }

    private fun matchesExpected(
        res: TimeResolution,
        tc: TimeCase,
    ): Boolean {
        val ambigOk = tc.ambiguity == null || res.ambiguity == tc.ambiguity
        val payloadOk =
            when (tc.kind) {
                "instant" -> res is TimeResolution.Instant && res.isoDateTime == tc.expected
                "all_day" -> res is TimeResolution.AllDay && res.dateIso == tc.expected
                "range" -> {
                    if (res !is TimeResolution.Range) return false
                    val (expStart, expEnd) = tc.expected.split("|")
                    res.startIso == expStart && res.endIso.startsWith(expEnd)
                }
                "duration" -> res is TimeResolution.Duration && res.durationSeconds == tc.expected.toLong()
                "recurrence" -> res is TimeResolution.Recurrence && res.rrule == tc.expected
                "unresolved" -> res is TimeResolution.Unresolved && res.reason == tc.expected
                else -> false
            }
        return ambigOk && payloadOk
    }

    private fun locateEvalFile(name: String): File {
        var dir = File(System.getProperty("user.dir") ?: ".")
        repeat(5) {
            val candidate = File(dir, "eval/$name")
            if (candidate.exists()) return candidate
            dir = dir.parentFile ?: return candidate
        }
        error("Could not find eval/$name from ${System.getProperty("user.dir")}")
    }
}
