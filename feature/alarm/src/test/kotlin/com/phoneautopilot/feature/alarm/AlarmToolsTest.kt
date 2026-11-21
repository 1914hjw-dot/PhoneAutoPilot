package com.phoneautopilot.feature.alarm

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.phoneautopilot.core.agent.TurnContext
import com.phoneautopilot.core.model.InputMode
import com.phoneautopilot.core.model.ResolveOutcome
import com.phoneautopilot.core.nlu.KoreanTimeParser
import com.phoneautopilot.core.testing.FakeClock
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AlarmToolsTest {

    @Test
    fun `resolves alarm and timer expressions into exact clock parameters`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val clock = FakeClock()
        val parser = KoreanTimeParser()
        val ctx = TurnContext("t1", clock.nowMillis(), "테스트", InputMode.TEXT)

        val alarmRes = SetAlarmTool(context, parser, clock).resolve(buildJsonObject { put("time_expr", "내일 아침 7시 반") }, ctx)
        assertThat(alarmRes).isInstanceOf(ResolveOutcome.Ready::class.java)
        val alarmValues = (alarmRes as ResolveOutcome.Ready).proposal.resolvedArgs.values
        assertThat(alarmValues["hour"]).isEqualTo("7")
        assertThat(alarmValues["minute"]).isEqualTo("30")

        val timerRes = SetTimerTool(context, parser, clock).resolve(buildJsonObject { put("duration_expr", "5분") }, ctx)
        assertThat(timerRes).isInstanceOf(ResolveOutcome.Ready::class.java)
        assertThat((timerRes as ResolveOutcome.Ready).proposal.resolvedArgs.values["seconds"]).isEqualTo("300")
    }
}
