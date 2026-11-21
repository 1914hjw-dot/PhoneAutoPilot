package com.phoneautopilot.core.a11y

import com.google.common.truth.Truth.assertThat
import com.phoneautopilot.core.model.KakaoSelectorConfig
import com.phoneautopilot.core.model.NodeBounds
import com.phoneautopilot.core.model.SelectorCandidate
import com.phoneautopilot.core.model.UiNodeSnapshot
import com.phoneautopilot.core.model.UiTree
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import java.io.File

class SelectorMatcherTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `matches all 8 selector candidate strategies and respects preferredOrder`() {
        val tree = UiTree(
            packageName = "com.kakao.talk",
            timestampEpochMs = 1000L,
            root = UiNodeSnapshot(
                id = "root",
                children = listOf(
                    UiNodeSnapshot(id = "v1", viewId = "com.kakao.talk:id/a", text = "정확", contentDesc = "전송 버튼", clickable = true),
                    UiNodeSnapshot(
                        id = "v2",
                        viewId = "com.kakao.talk:id/b",
                        hint = "검색어",
                        className = "android.widget.EditText",
                        editable = true,
                    ),
                    UiNodeSnapshot(id = "v3", className = "androidx.recyclerview.widget.RecyclerView", scrollable = true),
                    UiNodeSnapshot(id = "pw", viewId = "com.kakao.talk:id/passcode_view", text = "암호 입력", password = true),
                ),
            ),
        )

        val candidates = listOf(
            SelectorCandidate("viewId", "com.kakao.talk:id/a"),
            SelectorCandidate("contentDesc", "전송 버튼"),
            SelectorCandidate("contentDescContains", "전송"),
            SelectorCandidate("text", "정확"),
            SelectorCandidate("textContains", "정"),
            SelectorCandidate("hint", "검색어"),
            SelectorCandidate("className+editable", "android.widget.EditText"),
            SelectorCandidate("className+scrollable", "androidx.recyclerview.widget.RecyclerView"),
        )
        candidates.forEach { cand ->
            assertThat(SelectorMatcher.findFirst(tree, listOf(cand))).isNotNull()
        }

        val ordered = SelectorMatcher.findFirst(
            tree = tree,
            candidates = listOf(
                SelectorCandidate("text", "없음"),
                SelectorCandidate("viewId", "com.kakao.talk:id/b"),
                SelectorCandidate("viewId", "com.kakao.talk:id/a"),
            ),
            preferredOrder = listOf(2, 1, 0),
        )
        assertThat(ordered?.node?.id).isEqualTo("v1")
        assertThat(ordered?.candidateIndex).isEqualTo(2)

        assertThat(SelectorMatcher.findFirst(tree, listOf(SelectorCandidate("textContains", "암호")))).isNull()
        assertThat(SelectorMatcher.findAllByPredicate(tree) { it.password }).hasSize(1)
    }

    @Test
    fun `kakao_selectors config matches serialized chat_room and search_results fixtures`() {
        val selectorsFile = locateRepoFile("feature/kakao/src/main/assets/kakao_selectors.json")
        val chatRoomFile = locateRepoFile("eval/kakao_fixtures/base/chat_room.json")
        val searchFile = locateRepoFile("eval/kakao_fixtures/base/search_results.json")

        val config = json.decodeFromString(KakaoSelectorConfig.serializer(), selectorsFile.readText(Charsets.UTF_8))
        val chatTree = json.decodeFromString(UiTree.serializer(), chatRoomFile.readText(Charsets.UTF_8))
        val searchTree = json.decodeFromString(UiTree.serializer(), searchFile.readText(Charsets.UTF_8))

        listOf("chat_input", "send_button", "message_list", "message_bubble").forEach { key ->
            val match = SelectorMatcher.findFirst(chatTree, config.targets.getValue(key))
            assertThat(match).isNotNull()
        }
        assertThat(SelectorMatcher.findFirst(searchTree, config.targets.getValue("search_input"))).isNotNull()
        assertThat(SelectorMatcher.findAll(searchTree, config.targets.getValue("search_result_item"))).hasSize(2)
        assertThat(NodeBounds(0, 0, 100, 200).centerX).isEqualTo(50)
    }

    private fun locateRepoFile(relPath: String): File {
        var dir = File(System.getProperty("user.dir") ?: ".")
        repeat(5) {
            val candidate = File(dir, relPath)
            if (candidate.exists()) return candidate
            dir = dir.parentFile ?: return candidate
        }
        error("Could not locate $relPath")
    }
}
