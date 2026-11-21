package com.phoneautopilot.core.nlu

/**
 * Normalizes Korean native/Sino numbers and multi-day words into canonical digits for parsing.
 */
internal object KoreanTokenNormalizer {
    private val multiDayReplacements =
        listOf(
            "내일모레" to "모레",
            "사흘 뒤" to "3일 뒤", "사흘뒤" to "3일 뒤", "사흘 후" to "3일 후",
            "나흘 뒤" to "4일 뒤", "나흘뒤" to "4일 뒤", "나흘 후" to "4일 후",
            "닷새 뒤" to "5일 뒤", "닷새 후" to "5일 후",
            "엿새 뒤" to "6일 뒤", "엿새 후" to "6일 후",
            "이레 뒤" to "7일 뒤", "이레 후" to "7일 후",
            "열흘 뒤" to "10일 뒤", "열흘뒤" to "10일 뒤", "열흘 후" to "10일 후",
            "보름 뒤" to "15일 뒤", "보름 후" to "15일 후",
            "두 시간" to "2시간", "세 시간" to "3시간", "한 시간" to "1시간",
            "이주일" to "2주", "삼주일" to "3주",
        )

    private val nativeHours =
        listOf(
            "열두 시" to "12시", "열두시" to "12시",
            "열한 시" to "11시", "열한시" to "11시",
            "열 시" to "10시", "열시" to "10시",
            "아홉 시" to "9시", "아홉시" to "9시",
            "여덟 시" to "8시", "여덟시" to "8시",
            "일곱 시" to "7시", "일곱시" to "7시",
            "여섯 시" to "6시", "여섯시" to "6시",
            "다섯 시" to "5시", "다섯시" to "5시",
            "네 시" to "4시", "네시" to "4시",
            "세 시" to "3시", "세시" to "3시",
            "두 시" to "2시", "두시" to "2시",
            "한 시" to "1시", "한시" to "1시",
        )

    private val sinoMinutes =
        listOf(
            "오십오분" to "55분", "오십오 분" to "55분",
            "오십분" to "50분", "오십 분" to "50분",
            "사십오분" to "45분", "사십오 분" to "45분",
            "사십분" to "40분", "사십 분" to "40분",
            "삼십오분" to "35분", "삼십오 분" to "35분",
            "삼십분" to "30분", "삼십 분" to "30분",
            "이십오분" to "25분", "이십오 분" to "25분",
            "이십분" to "20분", "이십 분" to "20분",
            "십오분" to "15분", "십오 분" to "15분",
            "십분" to "10분", "십 분" to "10분",
            "오분" to "5분", "오 분" to "5분",
        )

    fun normalize(raw: String): String {
        var s = raw.replace(Regex("""\s+"""), " ").trim()
        multiDayReplacements.forEach { (k, v) -> s = s.replace(k, v) }
        nativeHours.forEach { (k, v) -> s = s.replace(k, v) }
        sinoMinutes.forEach { (k, v) -> s = s.replace(k, v) }
        return s.replace(Regex("""(\d+)시\s*반"""), "$1시 30분")
    }
}
