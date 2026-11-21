package com.phoneautopilot.feature.kakao

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.phoneautopilot.core.a11y.UiAutomationDriver
import com.phoneautopilot.core.agent.TurnContext
import com.phoneautopilot.core.database.entity.KakaoMessageEntity
import com.phoneautopilot.core.datastore.UserSettings
import com.phoneautopilot.core.memory.MemoryRepository
import com.phoneautopilot.core.model.DataOrigin
import com.phoneautopilot.core.model.InputMode
import com.phoneautopilot.core.model.ResolveOutcome
import com.phoneautopilot.core.model.ToolResult
import com.phoneautopilot.core.nlu.KoreanNameMatcher
import com.phoneautopilot.core.prompt.PromptBuilder
import com.phoneautopilot.core.testing.FakeClock
import com.phoneautopilot.core.testing.FakeDeviceStateProvider
import com.phoneautopilot.core.testing.FakeLlmEngine
import com.phoneautopilot.core.testing.FakeSettingsRepository
import com.phoneautopilot.core.testing.InMemoryKakaoMessageDao
import com.phoneautopilot.core.testing.InMemoryKakaoSelectorStatDao
import com.phoneautopilot.core.testing.InMemoryMemoryFactDao
import com.phoneautopilot.feature.kakao.a11y.KakaoSendStateMachine
import com.phoneautopilot.feature.kakao.notification.KakaoNotificationParser
import com.phoneautopilot.feature.kakao.selectors.KakaoSelectorResolver
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class KakaoNotificationParserTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val parser = KakaoNotificationParser()

    private fun buildSbn(
        pkg: String = "com.kakao.talk",
        title: String = "엄마",
        text: String = "밥 먹었니?",
        isGroup: Boolean = false,
        convTitle: String? = null,
        summary: Boolean = false,
        useMessagingStyle: Boolean = true,
        withRemoteInput: Boolean = true,
        postTime: Long = 1_795_000_000_000L,
    ): StatusBarNotification {
        val builder = NotificationCompat.Builder(context, "kakao")
            .setSmallIcon(android.R.drawable.ic_dialog_email)
            .setContentTitle(title)
            .setContentText(text)
            .setGroupSummary(summary)

        if (useMessagingStyle) {
            val sender = Person.Builder().setName(title).build()
            val style = NotificationCompat.MessagingStyle(Person.Builder().setName("나").build())
                .setGroupConversation(isGroup)
            if (convTitle != null) style.setConversationTitle(convTitle)
            style.addMessage(text, postTime, sender)
            builder.setStyle(style)
        } else if (convTitle != null) {
            val extras = android.os.Bundle().apply {
                putBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, isGroup)
                putString(Notification.EXTRA_CONVERSATION_TITLE, convTitle)
            }
            builder.addExtras(extras)
        }

        if (withRemoteInput) {
            val pi = PendingIntent.getBroadcast(context, 1, Intent("reply"), PendingIntent.FLAG_IMMUTABLE)
            val ri = androidx.core.app.RemoteInput.Builder("reply_text").setLabel("답장").build()
            builder.addAction(androidx.core.app.NotificationCompat.Action.Builder(0, "답장", pi).addRemoteInput(ri).build())
        }

        val notif = builder.build()
        return mockk(relaxed = true) {
            every { packageName } returns pkg
            every { notification } returns notif
            every { key } returns "0|com.kakao.talk|1|$title"
            every { getPostTime() } returns postTime
            every { id } returns 1
            every { user } returns android.os.Process.myUserHandle()
        }
    }

    @Test
    fun `parses 30 realistic KakaoTalk notification variants with 100 percent accuracy`() {
        // 1..15: 1:1 chats, photos, emoticons, links, long text, RemoteInput presence
        val singleBodies = listOf(
            "오늘 몇 시에 와?", "사진을 보냈습니다.", "이모티콘을 보냈습니다.", "동영상을 보냈습니다.",
            "https://example.com/meeting 회의 링크 확인해 주세요", "장문 메시지 테스트 ".repeat(10).trim(),
            "오늘 저녁 7시 강남역 ㄱㄱ", "넵 확인했습니다!", "보이스톡 부재중", "파일: 2026_보고서.pdf",
            "ㅋㅋㅋ 알겠어", "엄마한테 전화 좀 해줘", "지금 출발했어요", "도착하면 카톡 해", "내일 오전 9시 회의!",
        )
        for ((idx, body) in singleBodies.withIndex()) {
            val parsed = parser.parse(buildSbn(title = "친구$idx", text = body, postTime = 1_795_000_000_000L + idx))!!
            assertThat(parsed.isGroup).isFalse()
            assertThat(parsed.messages.single().sender).isEqualTo("친구$idx")
            assertThat(parsed.messages.single().text).isEqualTo(body)
            assertThat(parsed.messages.single().contentHidden).isFalse()
            assertThat(parsed.replyAction).isNotNull()
        }

        // 16..24: Group chat notifications (MessagingStyle & standard extras fallback)
        for (i in 1..9) {
            val parsed = parser.parse(
                buildSbn(
                    title = "팀원$i",
                    text = "회의실 3층으로 오세요 ($i)",
                    isGroup = true,
                    convTitle = "개발팀 단톡방",
                    useMessagingStyle = (i % 2 == 0),
                    postTime = 1_795_000_100_000L + i,
                ),
            )!!
            assertThat(parsed.isGroup).isTrue()
            assertThat(parsed.roomName).isEqualTo("개발팀 단톡방")
            assertThat(parsed.messages.single().text).contains("회의실 3층")
        }

        // 25..27: Hidden preview notifications
        for (hiddenTxt in listOf("메시지가 도착했습니다.", "새 메시지가 도착했습니다.", "내용을 확인할 수 없습니다.")) {
            val parsed = parser.parse(buildSbn(title = "김민수", text = hiddenTxt, withRemoteInput = false))!!
            assertThat(parsed.messages.single().contentHidden).isTrue()
            assertThat(parsed.replyAction).isNull()
        }

        // 28..30: Ignored notifications (group summary, non-KakaoTalk package, empty payload)
        assertThat(parser.parse(buildSbn(summary = true))).isNull()
        assertThat(parser.parse(buildSbn(pkg = "com.whatsapp"))).isNull()
        assertThat(parser.parse(buildSbn(title = "", text = "", useMessagingStyle = false))).isNull()
    }

    @Test
    fun `KakaoReadUnreadTool taints turn and deletes cache when immediate wipe enabled`() = runBlocking<Unit> {
        val clock = FakeClock()
        val msgDao = InMemoryKakaoMessageDao()
        msgDao.insertIfNew(
            KakaoMessageEntity(
                roomKey = "room-family",
                roomName = "가족방",
                isGroup = true,
                sender = "엄마",
                text = "오늘 저녁 7시에 보자",
                postedAtEpochMs = clock.nowMillis(),
                contentHidden = false,
                readByAssistant = false,
                dedupHash = "hash-1",
            ),
        )
        val llm = FakeLlmEngine().apply { responder = { "가족방에서 오늘 저녁 7시 모임을 알렸어요." } }
        val settings = FakeSettingsRepository(UserSettings(deleteKakaoCacheImmediatelyOnRead = true))
        val tool = KakaoReadUnreadTool(msgDao, PromptBuilder(), llm, settings, clock)
        val ctx = TurnContext("t-read", clock.nowMillis(), "안 읽은 카톡 요약해줘", InputMode.TEXT)

        val ready = tool.resolve(buildJsonObject { put("summarize", true) }, ctx) as ResolveOutcome.Ready
        assertThat(ctx.tainted).isTrue()

        val res = tool.execute(ready.proposal, ctx) as ToolResult.Success
        assertThat(res.userMessage).contains("저녁 7시")
        assertThat(msgDao.getUnread()).isEmpty()
        assertThat(msgDao.observeRecent(10).first()).isEmpty()
    }

    @Test
    fun `KakaoSendMessageTool resolves memory alias and tags untrusted recipient origin`() = runBlocking<Unit> {
        val clock = FakeClock()
        val nameMatcher = KoreanNameMatcher()
        val memoryRepo = MemoryRepository(InMemoryMemoryFactDao(), nameMatcher, clock)
        memoryRepo.remember("엄마", "우리엄마❤️")
        val settings = FakeSettingsRepository(UserSettings())
        val stateMachine = KakaoSendStateMachine(
            driver = mockk<UiAutomationDriver>(relaxed = true),
            selectorResolver = KakaoSelectorResolver(context, InMemoryKakaoSelectorStatDao()),
            deviceStateProvider = FakeDeviceStateProvider(),
            settingsRepository = settings,
            clock = clock,
        )
        val sendTool = KakaoSendMessageTool(memoryRepo, InMemoryKakaoMessageDao(), stateMachine, nameMatcher)

        val directCtx = TurnContext("t-send-1", clock.nowMillis(), "엄마한테 도착했다고 보내줘", InputMode.TEXT)
        val directReady = sendTool.resolve(
            buildJsonObject { put("recipient", "엄마"); put("message", "도착했어요") },
            directCtx,
        ) as ResolveOutcome.Ready
        assertThat(directReady.proposal.resolvedArgs.values["recipient"]).isEqualTo("우리엄마❤️")
        assertThat(directReady.proposal.resolvedArgs.recipientOrigin).isEqualTo(DataOrigin.USER_UTTERANCE)

        val taintedCtx = TurnContext("t-send-2", clock.nowMillis(), "카톡 읽고 처리해줘", InputMode.TEXT, tainted = true)
        val taintedReady = sendTool.resolve(
            buildJsonObject { put("recipient", "사기꾼팀장"); put("message", "계좌 확인") },
            taintedCtx,
        ) as ResolveOutcome.Ready
        assertThat(taintedReady.proposal.resolvedArgs.recipientOrigin).isEqualTo(DataOrigin.UNTRUSTED_DATA)
    }
}
