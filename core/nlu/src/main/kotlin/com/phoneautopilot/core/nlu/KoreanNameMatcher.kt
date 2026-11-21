package com.phoneautopilot.core.nlu

import javax.inject.Inject

/**
 * Match candidate returned by [KoreanNameMatcher].
 */
data class NameMatchCandidate<T>(
    val item: T,
    val displayName: String,
    val score: Double,
)

/**
 * Matches Korean contact/room names using Hangul Jamo decomposition, choseong search ("ㅇㅁ" -> "엄마"),
 * Jamo-level Levenshtein distance, kinship alias dictionary, and emoji/punctuation stripping.
 */
class KoreanNameMatcher
@Inject
constructor() {
    /**
     * Ranks [candidates] against [query] using the [nameSelector] string, returning items scoring >= [minScore].
     */
    fun <T> match(
        query: String,
        candidates: List<T>,
        nameSelector: (T) -> String,
        minScore: Double = 0.55,
    ): List<NameMatchCandidate<T>> {
        val cleanQuery = stripDecorations(query)
        if (cleanQuery.isEmpty()) return emptyList()

        val expandedQueries = expandKinship(cleanQuery)
        val isChoseongQuery = cleanQuery.all { it in CHOSEONG_SET }

        return candidates.mapNotNull { candidate ->
            val rawName = nameSelector(candidate)
            val cleanName = stripDecorations(rawName)
            if (cleanName.isEmpty()) return@mapNotNull null

            val bestScore = scoreCandidate(rawName, cleanName, expandedQueries, isChoseongQuery)
            if (bestScore >= minScore) {
                NameMatchCandidate(candidate, rawName, bestScore)
            } else {
                null
            }
        }.sortedByDescending { it.score }
    }

    private fun scoreCandidate(
        rawName: String,
        cleanName: String,
        expandedQueries: List<String>,
        isChoseongQuery: Boolean,
    ): Double {
        val fullScore = expandedQueries.maxOf { q -> scorePair(q, cleanName, isChoseongQuery) }
        val tokens = rawName.split(TOKEN_SPLIT_REGEX)
            .map { stripDecorations(it) }
            .filter { it.length >= 2 }
        val tokenScore = tokens.maxOfOrNull { token ->
            expandedQueries.maxOf { q -> scorePair(q, token, isChoseongQuery) * 0.92 }
        } ?: 0.0
        val allTokensCovered = tokens.size >= 2 &&
            expandedQueries.any { q -> tokens.all { token -> q.contains(token, ignoreCase = true) } }
        return maxOf(fullScore, tokenScore, if (allTokensCovered) 0.90 else 0.0)
    }

    /** Computes similarity in [0.0, 1.0] between two already-cleaned Korean/ASCII strings. */
    fun similarity(
        a: String,
        b: String,
    ): Double {
        val cleanA = stripDecorations(a)
        val cleanB = stripDecorations(b)
        if (cleanA.isEmpty() || cleanB.isEmpty()) return 0.0
        val isChoseong = cleanA.all { it in CHOSEONG_SET }
        return expandKinship(cleanA).maxOf { q -> scorePair(q, cleanB, isChoseong) }
    }

    private fun scorePair(
        query: String,
        target: String,
        isChoseongQuery: Boolean,
    ): Double {
        if (query.equals(target, ignoreCase = true)) return 1.0
        if (target.contains(query, ignoreCase = true)) {
            return 0.88 + (query.length.toDouble() / target.length.toDouble()) * 0.1
        }
        if (isChoseongQuery) {
            val targetChoseong = extractChoseong(target)
            if (targetChoseong == query) return 0.94
            if (targetChoseong.contains(query)) return 0.85
        }
        val jamoQ = decomposeToJamo(query.lowercase())
        val jamoT = decomposeToJamo(target.lowercase())
        val maxLen = maxOf(jamoQ.length, jamoT.length)
        if (maxLen == 0) return 0.0
        val dist = levenshtein(jamoQ, jamoT)
        return (1.0 - dist.toDouble() / maxLen.toDouble()).coerceIn(0.0, 1.0)
    }

    /** Strips emojis, hearts, whitespace, and punctuation while keeping Hangul, Jamo, and alphanumerics. */
    fun stripDecorations(text: String): String {
        val sb = StringBuilder(text.length)
        for (ch in text) {
            val code = ch.code
            val keep =
                ch.isLetterOrDigit() ||
                    code in 0xAC00..0xD7A3 ||
                    code in 0x3131..0x3163
            if (keep) sb.append(ch)
        }
        return sb.toString().trim()
    }

    /** Decomposes Hangul syllables into Jamo sequences for typo-tolerant similarity comparison. */
    fun decomposeToJamo(text: String): String {
        val sb = StringBuilder(text.length * 3)
        for (ch in text) {
            val code = ch.code
            if (code in 0xAC00..0xD7A3) {
                val base = code - 0xAC00
                val cho = base / (21 * 28)
                val jung = (base % (21 * 28)) / 28
                val jong = base % 28
                sb.append(CHOSEONG[cho])
                sb.append(JUNGSEONG[jung])
                if (jong != 0) sb.append(JONGSEONG[jong])
            } else {
                sb.append(ch)
            }
        }
        return sb.toString()
    }

    /** Extracts initial consonants (choseong) of each Hangul syllable or alphanumeric character. */
    fun extractChoseong(text: String): String {
        val sb = StringBuilder(text.length)
        for (ch in text) {
            val code = ch.code
            if (code in 0xAC00..0xD7A3) {
                val cho = (code - 0xAC00) / (21 * 28)
                sb.append(CHOSEONG[cho])
            } else if (ch in CHOSEONG_SET || ch.isLetterOrDigit()) {
                sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun expandKinship(query: String): List<String> {
        for (group in KINSHIP_GROUPS) {
            if (query in group) return group
        }
        return listOf(query)
    }

    private fun levenshtein(
        a: String,
        b: String,
    ): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        var curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = minOf(curr[j - 1] + 1, prev[j] + 1, prev[j - 1] + cost)
            }
            val tmp = prev
            prev = curr
            curr = tmp
        }
        return prev[b.length]
    }

    companion object {
        private val CHOSEONG =
            charArrayOf(
                'ㄱ', 'ㄲ', 'ㄴ', 'ㄷ', 'ㄸ', 'ㄹ', 'ㅁ', 'ㅂ', 'ㅃ', 'ㅅ',
                'ㅆ', 'ㅇ', 'ㅈ', 'ㅉ', 'ㅊ', 'ㅋ', 'ㅌ', 'ㅍ', 'ㅎ',
            )
        private val CHOSEONG_SET = CHOSEONG.toSet()

        private val JUNGSEONG =
            charArrayOf(
                'ㅏ', 'ㅐ', 'ㅑ', 'ㅒ', 'ㅓ', 'ㅔ', 'ㅕ', 'ㅖ', 'ㅗ', 'ㅘ',
                'ㅙ', 'ㅚ', 'ㅛ', 'ㅜ', 'ㅝ', 'ㅞ', 'ㅟ', 'ㅠ', 'ㅡ', 'ㅢ', 'ㅣ',
            )
        private val JONGSEONG =
            charArrayOf(
                '\u0000', 'ㄱ', 'ㄲ', 'ㄳ', 'ㄴ', 'ㄵ', 'ㄶ', 'ㄷ', 'ㄹ', 'ㄺ', 'ㄻ', 'ㄼ',
                'ㄽ', 'ㄾ', 'ㄿ', 'ㅀ', 'ㅁ', 'ㅂ', 'ㅄ', 'ㅅ', 'ㅆ', 'ㅇ', 'ㅈ', 'ㅊ', 'ㅋ', 'ㅌ', 'ㅍ', 'ㅎ',
            )

        private val KINSHIP_GROUPS =
            listOf(
                listOf("엄마", "어머니", "어머님", "모친", "마미", "우리엄마"),
                listOf("아빠", "아버지", "아버님", "부친", "파파", "우리아빠"),
                listOf("아내", "와이프", "집사람", "마누라"),
                listOf("남편", "신랑", "서방"),
                listOf("형", "오빠", "형님"),
                listOf("누나", "언니"),
                listOf("동생", "여동생", "남동생"),
                listOf("나", "내", "나와의채팅", "내메모"),
            )

        private val TOKEN_SPLIT_REGEX = Regex("""[\s()\[\]/,_·•\-]+""")
    }
}
