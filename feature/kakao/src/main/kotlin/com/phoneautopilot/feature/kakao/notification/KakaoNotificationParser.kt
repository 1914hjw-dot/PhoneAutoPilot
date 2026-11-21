package com.phoneautopilot.feature.kakao.notification

import android.app.Notification
import android.os.Bundle
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import com.phoneautopilot.core.database.entity.KakaoMessageEntity
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Result of parsing an incoming KakaoTalk notification (§12.2).
 */
data class ParsedKakaoNotification(
    val messages: List<KakaoMessageEntity>,
    val roomKey: String,
    val roomName: String,
    val isGroup: Boolean,
    val replyAction: Notification.Action?,
)

/**
 * Extracts sender, room name, group flag, message body, hidden-preview state, deduplication hash,
 * and inline RemoteInput action from KakaoTalk notifications.
 */
@Singleton
class KakaoNotificationParser @Inject constructor() {

    fun parse(sbn: StatusBarNotification, primaryUserId: Int = 0): ParsedKakaoNotification? {
        if (sbn.packageName != KAKAOTALK_PACKAGE) return null
        val notification = sbn.notification ?: return null
        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return null
        if (isSecondaryProfileNotification(sbn, primaryUserId)) return null

        val extras = notification.extras ?: Bundle.EMPTY
        val rawRoomKey = sbn.key ?: sbn.tag ?: sbn.id.toString()
        val replyAction = findReplyAction(notification)

        return parseMessagingStyle(notification, extras, rawRoomKey, sbn.postTime, replyAction)
            ?: parseStandardExtras(extras, rawRoomKey, sbn.postTime, replyAction)
    }

    private fun isSecondaryProfileNotification(sbn: StatusBarNotification, primaryUserId: Int): Boolean {
        val user = sbn.user ?: return false
        val userString = user.toString()
        val isHandleString = userString.contains("UserHandle{")
        val matchesPrimary = userString.contains("UserHandle{$primaryUserId}")
        return primaryUserId == 0 && user.hashCode() != 0 && isHandleString && !matchesPrimary
    }

    private fun parseMessagingStyle(
        notification: Notification,
        extras: Bundle,
        rawRoomKey: String,
        postTime: Long,
        replyAction: Notification.Action?,
    ): ParsedKakaoNotification? {
        val messagingStyle = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)
            ?: return null
        if (messagingStyle.messages.isEmpty()) return null

        val isGroup = messagingStyle.isGroupConversation ||
            extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false)
        val convTitle = messagingStyle.conversationTitle?.toString()
            ?: extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()
            ?: extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
            ?: "카카오톡"

        val entities = messagingStyle.messages.mapNotNull { msg ->
            val sender = msg.person?.name?.toString()?.takeIf { it.isNotBlank() }
                ?: extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
                ?: convTitle
            val text = msg.text?.toString().orEmpty().trim()
            if (text.isEmpty()) return@mapNotNull null
            buildEntity(
                roomKey = normalizeRoomKey(rawRoomKey, convTitle),
                roomName = convTitle,
                isGroup = isGroup,
                sender = sender,
                text = text,
                postedAt = msg.timestamp.takeIf { it > 0 } ?: postTime,
                contentHidden = isPreviewHiddenText(text),
            )
        }
        if (entities.isEmpty()) return null
        return ParsedKakaoNotification(
            messages = entities,
            roomKey = entities.first().roomKey,
            roomName = convTitle,
            isGroup = isGroup,
            replyAction = replyAction,
        )
    }

    private fun parseStandardExtras(
        extras: Bundle,
        rawRoomKey: String,
        postTime: Long,
        replyAction: Notification.Action?,
    ): ParsedKakaoNotification? {
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim()
        val text = (bigText ?: extras.getCharSequence(Notification.EXTRA_TEXT)?.toString())?.trim().orEmpty()
        if (text.isEmpty() && title.isEmpty()) return null

        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim()
        val convTitle = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()?.trim()
        val hasSeparateSub = !subText.isNullOrBlank() && subText != title
        val isGroup = extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false) ||
            !convTitle.isNullOrBlank() || hasSeparateSub

        val roomName = convTitle?.takeIf { it.isNotBlank() }
            ?: subText?.takeIf { it.isNotBlank() && !it.contains("개의 안 읽은 메시지") }
            ?: title.ifBlank { "카카오톡" }
        val sender = if (isGroup && title.contains(":")) title.substringBefore(":").trim() else title.ifBlank { roomName }
        val bodyText = text.ifBlank { title }
        val roomKey = normalizeRoomKey(rawRoomKey, roomName)

        val entity = buildEntity(
            roomKey = roomKey,
            roomName = roomName,
            isGroup = isGroup,
            sender = sender,
            text = bodyText,
            postedAt = postTime,
            contentHidden = isPreviewHiddenText(bodyText),
        )
        return ParsedKakaoNotification(
            messages = listOf(entity),
            roomKey = roomKey,
            roomName = roomName,
            isGroup = isGroup,
            replyAction = replyAction,
        )
    }

    private fun findReplyAction(notification: Notification): Notification.Action? {
        val actions = notification.actions ?: return null
        return actions.firstOrNull { action ->
            action.remoteInputs?.any { !it.resultKey.isNullOrBlank() } == true
        }
    }

    private fun isPreviewHiddenText(text: String): Boolean {
        return text == "메시지가 도착했습니다." ||
            text == "새 메시지가 도착했습니다." ||
            text == "메시지가 도착했습니다" ||
            text.contains("내용을 확인할 수 없습니다")
    }

    private fun normalizeRoomKey(sbnKey: String, roomName: String): String {
        val cleanName = roomName.trim()
        return if (cleanName.isNotBlank()) "room:$cleanName" else sbnKey
    }

    private fun buildEntity(
        roomKey: String,
        roomName: String,
        isGroup: Boolean,
        sender: String,
        text: String,
        postedAt: Long,
        contentHidden: Boolean,
    ): KakaoMessageEntity {
        val raw = "$roomKey|$sender|$text|$postedAt"
        val hash = MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return KakaoMessageEntity(
            roomKey = roomKey,
            roomName = roomName,
            isGroup = isGroup,
            sender = sender,
            text = text,
            postedAtEpochMs = postedAt,
            contentHidden = contentHidden,
            readByAssistant = false,
            dedupHash = hash,
        )
    }

    companion object {
        const val KAKAOTALK_PACKAGE = "com.kakao.talk"
    }
}
