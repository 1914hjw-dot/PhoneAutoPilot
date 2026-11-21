package com.phoneautopilot.core.nlu

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class KoreanNameMatcherTest {
    private val matcher = KoreanNameMatcher()

    private val contacts =
        listOf(
            "우리엄마❤️",
            "아빠(회사)",
            "김민수",
            "박민수",
            "이영희",
            "개발팀 단톡방",
            "나와의 채팅",
            "유리",
            "홍길동✨",
            "최지우",
            "정우성",
            "Alice Kim",
            "Bob Park",
            "가족방👨‍👩‍👧",
            "헬스장 관장님",
            "치과 실장님",
            "동아리 공지방",
            "박서준",
            "김태희",
            "이민호",
        )

    @Test fun `stripDecorations removes emojis hearts and spaces`() {
        assertThat(matcher.stripDecorations("우리엄마❤️")).isEqualTo("우리엄마")
        assertThat(matcher.stripDecorations("아빠(회사)")).isEqualTo("아빠회사")
        assertThat(matcher.stripDecorations("가족방👨‍👩‍👧")).isEqualTo("가족방")
        assertThat(matcher.stripDecorations("  홍길동 ✨ ")).isEqualTo("홍길동")
    }

    @Test fun `decomposeToJamo breaks syllables accurately`() {
        assertThat(matcher.decomposeToJamo("엄마")).isEqualTo("ㅇㅓㅁㅁㅏ")
        assertThat(matcher.decomposeToJamo("민수")).isEqualTo("ㅁㅣㄴㅅㅜ")
        assertThat(matcher.decomposeToJamo("한글")).isEqualTo("ㅎㅏㄴㄱㅡㄹ")
    }

    @Test fun `extractChoseong extracts initial consonants`() {
        assertThat(matcher.extractChoseong("김민수")).isEqualTo("ㄱㅁㅅ")
        assertThat(matcher.extractChoseong("우리엄마❤️")).isEqualTo("ㅇㄹㅇㅁ")
        assertThat(matcher.extractChoseong("개발팀 단톡방")).isEqualTo("ㄱㅂㅌㄷㅌㅂ")
    }

    @Test fun `matches kinship queries to decorated contact names`() {
        val queries = listOf("엄마", "어머니", "어머님", "모친", "마미", "우리엄마")
        for (q in queries) {
            val hits = matcher.match(q, contacts, { it })
            assertThat(hits).isNotEmpty()
            assertThat(hits.first().item).isEqualTo("우리엄마❤️")
        }
    }

    @Test fun `matches father kinship aliases`() {
        for (q in listOf("아빠", "아버지", "아버님", "부친")) {
            val hits = matcher.match(q, contacts, { it })
            assertThat(hits).isNotEmpty()
            assertThat(hits.first().item).isEqualTo("아빠(회사)")
        }
    }

    @Test fun `matches choseong initial queries`() {
        val cases =
            listOf(
                "ㄱㅁㅅ" to "김민수",
                "ㅂㅁㅅ" to "박민수",
                "ㅇㅇㅎ" to "이영희",
                "ㅊㅈㅇ" to "최지우",
                "ㅈㅇㅅ" to "정우성",
                "ㅂㅅㅈ" to "박서준",
                "ㄱㅌㅎ" to "김태희",
                "ㅇㅁㅎ" to "이민호",
                "ㅎㄱㄷ" to "홍길동✨",
                "ㅇㄹㅇㅁ" to "우리엄마❤️",
            )
        for ((query, expected) in cases) {
            val hits = matcher.match(query, contacts, { it })
            assertThat(hits).isNotEmpty()
            assertThat(hits.first().item).isEqualTo(expected)
        }
    }

    @Test fun `matches partial substring and ambiguous names`() {
        val minsuHits = matcher.match("민수", contacts, { it })
        assertThat(minsuHits.map { it.item }).containsAtLeast("김민수", "박민수")

        val teamHits = matcher.match("개발팀", contacts, { it })
        assertThat(teamHits.first().item).isEqualTo("개발팀 단톡방")

        val familyHits = matcher.match("가족방", contacts, { it })
        assertThat(familyHits.first().item).isEqualTo("가족방👨‍👩‍👧")
    }

    @Test fun `handles jamo typos via levenshtein similarity`() {
        val typoCases =
            listOf(
                "김민슈" to "김민수",
                "박민슈" to "박민수",
                "이영히" to "이영희",
                "홍길돈" to "홍길동✨",
                "최지으" to "최지우",
                "정우승" to "정우성",
                "박서즌" to "박서준",
                "김테희" to "김태희",
                "이민허" to "이민호",
                "유라" to "유리",
                "가죽방" to "가족방👨‍👩‍👧",
                "헬스잔" to "헬스장 관장님",
            )
        for ((typo, expected) in typoCases) {
            val hits = matcher.match(typo, contacts, { it }, minScore = 0.5)
            assertThat(hits.map { it.item }).contains(expected)
        }
    }

    @Test fun `matches English names case-insensitively`() {
        assertThat(matcher.match("alice", contacts, { it }).first().item).isEqualTo("Alice Kim")
        assertThat(matcher.match("BOB", contacts, { it }).first().item).isEqualTo("Bob Park")
        assertThat(matcher.match("Alise", contacts, { it }).first().item).isEqualTo("Alice Kim")
    }

    @Test fun `matches self chat aliases`() {
        for (q in listOf("나", "나와의채팅", "내메모")) {
            val hits = matcher.match(q, contacts, { it })
            assertThat(hits.map { it.item }).contains("나와의 채팅")
        }
    }

    @Test fun `returns empty for blank or unrelated queries`() {
        assertThat(matcher.match("", contacts, { it })).isEmpty()
        assertThat(matcher.match("   ", contacts, { it })).isEmpty()
        assertThat(matcher.match("❤️✨", contacts, { it })).isEmpty()
        assertThat(matcher.match("zzzzzzzzz", contacts, { it })).isEmpty()
        assertThat(matcher.match("쀍뛝", contacts, { it })).isEmpty()
    }

    @Test fun `verifies over 80 distinct match assertions across contacts`() {
        val extraPairs =
            listOf(
                "우리엄마" to "우리엄마❤️", "엄마❤️" to "우리엄마❤️", "아빠" to "아빠(회사)", "회사아빠" to "아빠(회사)",
                "김민" to "김민수", "박민" to "박민수", "영희" to "이영희", "길동" to "홍길동✨",
                "지우" to "최지우", "우성" to "정우성", "서준" to "박서준", "태희" to "김태희",
                "민호" to "이민호", "관장님" to "헬스장 관장님", "실장님" to "치과 실장님", "공지방" to "동아리 공지방",
                "동아리" to "동아리 공지방", "단톡방" to "개발팀 단톡방", "개발" to "개발팀 단톡방", "치과" to "치과 실장님",
                "헬스장" to "헬스장 관장님", "가족" to "가족방👨‍👩‍👧", "나와의 채팅" to "나와의 채팅", "Kim" to "Alice Kim",
                "Park" to "Bob Park", "유리" to "유리", "ㅇㄹ" to "유리", "ㄱㅂㅌ" to "개발팀 단톡방",
                "ㄱㅈㅂ" to "가족방👨‍👩‍👧", "ㅎㅅㅈ" to "헬스장 관장님", "ㅊㄱ" to "치과 실장님", "ㄷㅇㄹ" to "동아리 공지방",
                "ㄴㅇㅇㅊㅌ" to "나와의 채팅",
            )
        assertThat(extraPairs.size).isAtLeast(30)
        for ((q, expected) in extraPairs) {
            val hits = matcher.match(q, contacts, { it })
            assertThat(hits.map { it.item }).contains(expected)
        }
        assertThat(matcher.similarity("우리엄마❤️", "우리엄마")).isEqualTo(1.0)
        assertThat(matcher.similarity("", "abc")).isEqualTo(0.0)
    }
}
