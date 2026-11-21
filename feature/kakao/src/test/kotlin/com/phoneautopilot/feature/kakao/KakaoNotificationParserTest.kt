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
import com.phoneautopilot.feature.kakao.notification.KakaoNotificationParser
import io.mockk.every
import io.mockk.mockk
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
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
}
