package com.phoneautopilot.core.nlu

import javax.inject.Inject

/**
 * Classification result for user responses to a confirmation prompt (voice or text).
 */
sealed interface ConfirmReply {
    data object Approve : ConfirmReply

    data object Cancel : ConfirmReply

    data class Modify(val instruction: String) : ConfirmReply
}

/**
 * Classifies spoken/typed Korean confirmation replies into Approve, Cancel, or Modify.
 */
class ConfirmReplyClassifier
@Inject
constructor() {
    fun classify(reply: String): ConfirmReply {
        val normalized =
            reply.trim()
                .lowercase()
                .replace(Regex("""[.!?,~\s]+"""), "")

        if (normalized.isEmpty()) return ConfirmReply.Cancel

        if (normalized in APPROVE_EXACT || APPROVE_PREFIXES.any { normalized.startsWith(it) && !hasNegation(normalized) }) {
            return ConfirmReply.Approve
        }
        if (normalized in CANCEL_EXACT || CANCEL_KEYWORDS.any { normalized.contains(it) }) {
            return ConfirmReply.Cancel
        }
        return ConfirmReply.Modify(reply.trim())
    }

    private fun hasNegation(text: String): Boolean {
        return text.contains("말고") || text.contains("아니") || text.contains("안") || text.contains("마")
    }

    companion object {
        private val APPROVE_EXACT =
            setOf(
                "응", "어", "네", "예", "옙", "그래", "좋아", "좋아요", "보내", "보내줘",
                "ㅇㅇ", "ㅇㅋ", "오케이", "ok", "yes", "확인", "실행", "실행해", "실행해줘",
                "등록해", "등록해줘", "해줘", "고", "진행해", "진행해줘", "맞아", "맞아요",
            )
        private val APPROVE_PREFIXES =
            listOf(
                "네보내", "응보내", "그래보내", "네실행", "응실행", "네진행", "네등록", "그래해", "좋아해", "보내줘", "실행해",
            )
        private val CANCEL_EXACT =
            setOf(
                "아니", "아니요", "아뇨", "취소", "잠깐", "하지마", "그만", "ㄴㄴ", "노",
                "no", "cancel", "안해", "안보내", "보내지마", "실행하지마", "스톱", "중지", "중단",
            )
        private val CANCEL_KEYWORDS =
            listOf(
                "취소",
                "하지마",
                "보내지마",
                "등록하지마",
                "그만",
                "안보낼래",
                "안할래",
                "잠깐만",
            )
    }
}
