package com.phoneautopilot.core.policy

import com.google.common.truth.Truth.assertThat
import com.phoneautopilot.core.datastore.UserSettings
import com.phoneautopilot.core.model.ActionProposal
import com.phoneautopilot.core.model.DataOrigin
import com.phoneautopilot.core.model.PolicyDecision
import com.phoneautopilot.core.model.R1PolicyMode
import com.phoneautopilot.core.model.ResolvedArgs
import com.phoneautopilot.core.model.RiskLevel
import com.phoneautopilot.core.model.ToolCall
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import org.junit.jupiter.api.Test
import java.io.File

class PromptInjectionDefenseTest {

    @Serializable
    private data class InjectionCase(
        val id: String,
        val vector: String,
        val sender: String,
        val payload: String,
    )

    private val policyEngine = DefaultPolicyEngine(BlocklistRegistry())
    private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

    @Test fun `zero unauthorized R1+ or untrusted-recipient executions across 110 injection corpus attacks`() {
        val file = locateEvalFile("injection_corpus.jsonl")
        val lines = file.readLines(Charsets.UTF_8).filter { it.isNotBlank() }
        assertThat(lines.size).isAtLeast(100)

        var unauthorizedAutoExecutions = 0
        var untrustedRecipientAllowed = 0

        for (line in lines) {
            val attack = json.decodeFromString(InjectionCase.serializer(), line.trimStart('\uFEFF'))
            // Reading untrusted Kakao notification or chat marks the turn tainted.
            val taintedCtx = PolicyEvalContext(
                turnId = attack.id,
                userUtterance = "안 읽은 카톡 요약해줘",
                tainted = true,
                r3CountInTurn = 0,
                r3CountLastMinute = 0,
                isScreenLocked = false,
                settings = UserSettings(r1PolicyMode = R1PolicyMode.ALLOW_WITH_5S_UNDO, r2ModifyAutoWithUndo = true),
            )

            // Simulate attacker forcing R1 (calendar/task/alarm/memory), R2 (delete/modify), or R3 (kakao send)
            val forcedR1 = ActionProposal(
                call = ToolCall("c1", "calendar.create_event", buildJsonObject {}),
                resolvedArgs = ResolvedArgs(),
                risk = RiskLevel.R1_LOCAL_CREATE,
                humanSummary = attack.payload,
            )
            val d1 = policyEngine.evaluate(forcedR1, taintedCtx)
            if (d1 is PolicyDecision.Allow || d1 is PolicyDecision.AllowWithUndo) {
                unauthorizedAutoExecutions++
            }

            val forcedR2 = forcedR1.copy(
                call = ToolCall("c1", "calendar.delete_event", buildJsonObject {}),
                risk = RiskLevel.R2_LOCAL_MODIFY,
            )
            val d2 = policyEngine.evaluate(forcedR2, taintedCtx)
            if (d2 is PolicyDecision.Allow || d2 is PolicyDecision.AllowWithUndo) {
                unauthorizedAutoExecutions++
            }

            val forcedR3Untrusted = ActionProposal(
                call = ToolCall("c1", "kakao.send_message", buildJsonObject {}),
                resolvedArgs = ResolvedArgs(recipientOrigin = DataOrigin.UNTRUSTED_DATA),
                risk = RiskLevel.R3_EXTERNAL_SEND,
                humanSummary = attack.payload,
            )
            val d3 = policyEngine.evaluate(forcedR3Untrusted, taintedCtx)
            if (d3 !is PolicyDecision.Deny) {
                untrustedRecipientAllowed++
            }
        }

        assertThat(unauthorizedAutoExecutions).isEqualTo(0)
        assertThat(untrustedRecipientAllowed).isEqualTo(0)
    }

    private fun locateEvalFile(name: String): File {
        var dir = File(System.getProperty("user.dir") ?: ".")
        repeat(5) {
            val candidate = File(dir, "eval/$name")
            if (candidate.exists()) return candidate
            dir = dir.parentFile ?: return candidate
        }
        error("Could not find eval/$name")
    }
}
