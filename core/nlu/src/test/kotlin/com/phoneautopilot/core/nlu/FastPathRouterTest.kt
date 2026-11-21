package com.phoneautopilot.core.nlu

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test

class FastPathRouterTest {
    private val router = FastPathRouter()

    @Test fun `routes timer and alarm expressions`() {
        val timer1 = router.route("5분 타이머 맞춰줘")!!
        assertThat(timer1.calls.single().tool).isEqualTo("timer.set")
        assertThat(timer1.calls.single().args["duration_expr"]?.jsonPrimitive?.content).isEqualTo("5분")

        val timer2 = router.route("타이머 10분 설정해줘")!!
        assertThat(timer2.calls.single().tool).isEqualTo("timer.set")

        val alarm = router.route("내일 아침 7시 알람 맞춰줘")!!
        assertThat(alarm.calls.single().tool).isEqualTo("alarm.set")
        assertThat(alarm.calls.single().args["time_expr"]?.jsonPrimitive?.content).isEqualTo("내일 아침 7시")
    }

    @Test fun `routes kakao fast paths`() {
        val unread = router.route("안 읽은 카톡 요약해줘")!!
        assertThat(unread.calls.single().tool).isEqualTo("kakao.read_unread")
        assertThat(unread.calls.single().args["summarize"]?.jsonPrimitive?.content).isEqualTo("true")

        val open = router.route("개발팀 카톡방 열어줘")!!
        assertThat(open.calls.single().tool).isEqualTo("kakao.open_chat")

        val readChat = router.route("가족방 최근 카톡 읽어줘")!!
        assertThat(readChat.calls.single().tool).isEqualTo("kakao.read_chat")

        val send = router.route("엄마한테 '오늘 좀 늦어요' 카톡 보내줘")!!
        assertThat(send.calls.single().tool).isEqualTo("kakao.send_message")
        assertThat(send.calls.single().args["recipient"]?.jsonPrimitive?.content).isEqualTo("엄마")
        assertThat(send.calls.single().args["message"]?.jsonPrimitive?.content).isEqualTo("오늘 좀 늦어요")
    }

    @Test fun `routes calendar task memory and app open`() {
        assertThat(router.route("오늘 일정 알려줘")!!.calls.single().tool).isEqualTo("calendar.query_events")
        assertThat(router.route("내일 오후 3시 치과 일정 잡아줘")!!.calls.single().tool).isEqualTo("calendar.create_event")
        assertThat(router.route("오늘 할 일 뭐야?")!!.calls.single().tool).isEqualTo("task.query")
        assertThat(router.route("밀린 할 일 보여줘")!!.calls.single().tool).isEqualTo("task.query")
        assertThat(router.route("우유 사기 할 일 완료 처리해줘")!!.calls.single().tool).isEqualTo("task.complete")
        assertThat(router.route("내일까지 할 일에 보고서 제출 추가해줘")!!.calls.single().tool).isEqualTo("task.create")
        assertThat(router.route("엄마는 우리엄마❤️야 기억해줘")!!.calls.single().tool).isEqualTo("memory.remember")
        assertThat(router.route("엄마 기억 지워줘")!!.calls.single().tool).isEqualTo("memory.forget")
        assertThat(router.route("유튜브 열어줘")!!.calls.single().tool).isEqualTo("app.open")
    }

    @Test fun `defers compound utterances to LLM planner`() {
        assertThat(router.route("내일 3시 회의 잡고 팀방에 공유해줘")).isNull()
        assertThat(router.route("할 일 등록하고 엄마한테 카톡 보내줘")).isNull()
    }
}
