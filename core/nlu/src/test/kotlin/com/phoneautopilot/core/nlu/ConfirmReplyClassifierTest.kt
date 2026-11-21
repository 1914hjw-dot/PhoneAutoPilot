package com.phoneautopilot.core.nlu

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class ConfirmReplyClassifierTest {
    private val classifier = ConfirmReplyClassifier()

    @Test fun `classifies 28 affirmative Korean and shorthand replies as Approve`() {
        val approvals =
            listOf(
                "응", "어", "네", "예", "옙", "그래", "좋아", "좋아요", "보내", "보내줘",
                "ㅇㅇ", "ㅇㅋ", "오케이", "ok", "OK", "yes", "확인", "실행", "실행해",
                "실행해줘", "등록해", "등록해줘", "해줘", "진행해", "진행해줘", "맞아",
                "네 보내줘!", "응 실행해줘.",
            )
        assertThat(approvals.size).isAtLeast(25)
        for (reply in approvals) {
            assertThat(classifier.classify(reply)).isEqualTo(ConfirmReply.Approve)
        }
    }

    @Test fun `classifies 22 negative or cancellation replies as Cancel`() {
        val cancels =
            listOf(
                "아니", "아니요", "아뇨", "취소", "취소해줘", "잠깐", "잠깐만",
                "하지마", "그만", "ㄴㄴ", "노", "no", "cancel", "안해", "안보내",
                "보내지마", "실행하지마", "스톱", "중지", "중단", "등록하지마", "",
            )
        assertThat(cancels.size).isAtLeast(20)
        for (reply in cancels) {
            assertThat(classifier.classify(reply)).isEqualTo(ConfirmReply.Cancel)
        }
    }

    @Test fun `classifies 15 modification instructions as Modify preserving text`() {
        val modifications =
            listOf(
                "늦는다고 말고 30분 늦는다고 해줘",
                "수신자를 박민수로 바꿔줘",
                "4시 말고 5시로 변경해",
                "내용에 회의실 3층도 추가해",
                "이모티콘 빼고 정중하게 고쳐줘",
                "제목은 치과 정기검진으로 바꿔",
                "하루 종일로 바꿔줘",
                "엄마 말고 아빠한테 보내줘",
                "오후 3시 대신 3시 반으로 해줘",
                "네 근데 10분만 늦는다고 고쳐서 보내줘",
                "응 아니 시간 4시로 수정해",
                "메시지를 내일 뵙겠습니다로 바꿔줘",
                "알림 30분 전으로 바꿔줘",
                "반복 매주 화요일로 고쳐줘",
                "개발팀방으로 수신자 변경해",
            )
        assertThat(modifications.size).isAtLeast(15)
        for (reply in modifications) {
            val result = classifier.classify(reply)
            assertThat(result).isInstanceOf(ConfirmReply.Modify::class.java)
            assertThat((result as ConfirmReply.Modify).instruction).isEqualTo(reply.trim())
        }
    }
}
