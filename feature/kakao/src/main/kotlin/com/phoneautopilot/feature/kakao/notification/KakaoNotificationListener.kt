package com.phoneautopilot.feature.kakao.notification

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.phoneautopilot.core.database.dao.KakaoMessageDao
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Intercepts KakaoTalk notifications locally, stores deduplicated summaries in encrypted Room,
 * and caches active RemoteInput handles strictly in memory.
 */
@AndroidEntryPoint
class KakaoNotificationListener : NotificationListenerService() {

    @Inject lateinit var parser: KakaoNotificationParser

    @Inject lateinit var kakaoMessageDao: KakaoMessageDao

    @Inject lateinit var remoteInputCache: RemoteInputCache

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onListenerConnected() {
        super.onListenerConnected()
        isConnected = true
    }

    override fun onListenerDisconnected() {
        isConnected = false
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val parsed = parser.parse(sbn) ?: return
        val sbnKey = sbn.key ?: sbn.id.toString()
        parsed.replyAction?.let { action ->
            remoteInputCache.put(
                sbnKey = sbnKey,
                roomKey = parsed.roomKey,
                roomName = parsed.roomName,
                action = action,
                postedAt = sbn.postTime,
            )
        }
        scope.launch {
            for (msg in parsed.messages) {
                kakaoMessageDao.insertIfNew(msg)
            }
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        val key = sbn?.key ?: sbn?.id?.toString() ?: return
        remoteInputCache.removeBySbnKey(key)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        @Volatile
        var isConnected: Boolean = false
            private set
    }
}
