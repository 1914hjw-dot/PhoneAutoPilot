package com.phoneautopilot.core.agent

import com.google.common.truth.Truth.assertThat
import com.phoneautopilot.core.prompt.ToolCatalogSchemas
import org.junit.jupiter.api.Test

class ToolSelectorTest {
    private val selector = ToolSelector()

    @Test fun `selects every tool of the matched calendar family and pads to the minimum`() {
        val selection = selector.select("내일 오후 3시 치과 예약 일정 잡아줘")
        assertThat(selection.uncertain).isFalse()
        assertThat(selection.categories).containsExactly(ToolCategory.CALENDAR)
        assertThat(selection.toolNames).containsAtLeast(
            "calendar.create_event",
            "calendar.query_events",
            "calendar.update_event",
            "calendar.delete_event",
        )
        assertThat(selection.tools.size).isAtLeast(ToolSelector.MIN_CANDIDATES)
        assertThat(selection.padded).isTrue()
        assertThat(selection.tools.size).isLessThan(ToolCatalogSchemas.all.size)
    }

    @Test fun `kakao family alone needs no padding`() {
        val selection = selector.select("엄마한테 '오늘 늦어요' 카톡 보내줘")
        assertThat(selection.categories).containsExactly(ToolCategory.KAKAO)
        assertThat(selection.padded).isFalse()
        assertThat(selection.toolNames).contains("kakao.send_message")
        assertThat(selection.toolNames).contains("kakao.read_unread")
        assertThat(selection.toolNames).doesNotContain("calendar.create_event")
    }

    @Test fun `compound utterance unions both families`() {
        val selection = selector.select("내일 3시 회의 잡고 팀방에 공유해줘")
        assertThat(selection.categories).containsExactly(ToolCategory.CALENDAR, ToolCategory.KAKAO)
        assertThat(selection.toolNames).containsAtLeast("calendar.create_event", "kakao.send_message")
    }

    @Test fun `unmatched utterance keeps the full catalog as the safe default`() {
        val selection = selector.select("그거 취소해줘")
        assertThat(selection.uncertain).isTrue()
        assertThat(selection.tools).hasSize(ToolCatalogSchemas.all.size)
        assertThat(selection.matchedKeywords).isEmpty()
    }

    @Test fun `single tool family still yields a usable candidate set`() {
        val selection = selector.select("유튜브 앱 열어줘")
        assertThat(selection.categories).containsExactly(ToolCategory.APP)
        assertThat(selection.toolNames).contains("app.open")
        assertThat(selection.tools.size).isAtLeast(ToolSelector.MIN_CANDIDATES)
    }

    @Test fun `respects a restricted catalog and never crashes`() {
        val restricted = ToolCatalogSchemas.all.filter { !it.toolName.startsWith("kakao.") }
        val selection = selector.select("엄마한테 카톡 보내줘", catalog = restricted)
        assertThat(selection.toolNames).doesNotContain("kakao.send_message")
        assertThat(selection.tools).isNotEmpty()
        assertThat(selection.tools.all { it.toolName in restricted.map { r -> r.toolName } }).isTrue()
    }

    @Test fun `selection is deterministic and follows catalog order`() {
        val first = selector.select("내일 회의 일정 잡아줘").toolNames
        val second = selector.select("내일 회의 일정 잡아줘").toolNames
        assertThat(first).isEqualTo(second)
        val catalogOrder = ToolCatalogSchemas.all.map { it.toolName }.filter { it in first }
        assertThat(first).isEqualTo(catalogOrder)
    }

    @Test fun `ignores whitespace and case differences`() {
        val spaced = selector.select("안  읽은  카톡  요약해줘")
        assertThat(spaced.categories).containsExactly(ToolCategory.KAKAO)
    }
}
