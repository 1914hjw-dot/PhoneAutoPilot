package com.phoneautopilot.feature.kakao.notification

import android.app.Notification
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle
import com.phoneautopilot.core.nlu.KoreanNameMatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

data class CachedReplyHandle(
    val roomKey: String,
    val roomName: String,
    val action: Notification.Action,
    val postedAtEpochMs: Long,
)

/**
 * Memory-only cache of active KakaoTalk notification RemoteInput reply actions (§12.2).
 * Cleared immediately when notifications are dismissed or read.
 */
@Singleton
class RemoteInputCache @Inject constructor(
    @ApplicationContext private val context: Context,
    private val nameMatcher: KoreanNameMatcher,
) {
    private val cache = ConcurrentHashMap<String, CachedReplyHandle>()
    private val sbnKeyToRoomKey = ConcurrentHashMap<String, String>()

    fun put(sbnKey: String, roomKey: String, roomName: String, action: Notification.Action, postedAt: Long) {
        sbnKeyToRoomKey[sbnKey] = roomKey
        cache[roomKey] = CachedReplyHandle(roomKey, roomName, action, postedAt)
    }

    fun removeBySbnKey(sbnKey: String) {
        val roomKey = sbnKeyToRoomKey.remove(sbnKey) ?: return
        cache.remove(roomKey)
    }

    fun findBestHandle(roomOrPerson: String): CachedReplyHandle? {
        val all = cache.values.toList()
        if (all.isEmpty()) return null
        val exact = all.firstOrNull { it.roomName.equals(roomOrPerson.trim(), ignoreCase = true) }
        if (exact != null) return exact
        return nameMatcher.match(roomOrPerson, all, { it.roomName }, minScore = 0.65).firstOrNull()?.item
    }

    fun sendDirectReply(handle: CachedReplyHandle, message: String): Boolean {
        val remoteInputs = handle.action.remoteInputs ?: return false
        val primaryInput = remoteInputs.firstOrNull { !it.resultKey.isNullOrBlank() } ?: return false
        return runCatching {
            val bundle = Bundle().apply {
                putCharSequence(primaryInput.resultKey, message)
            }
            val intent = Intent()
            RemoteInput.addResultsToIntent(remoteInputs, intent, bundle)
            handle.action.actionIntent.send(context, 0, intent)
            true
        }.getOrDefault(false)
    }

    fun clearAll() {
        cache.clear()
        sbnKeyToRoomKey.clear()
    }
}
