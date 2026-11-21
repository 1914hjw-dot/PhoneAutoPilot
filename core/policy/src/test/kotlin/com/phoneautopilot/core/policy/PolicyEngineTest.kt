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
import kotlinx.serialization.json.buildJsonObject
import org.junit.jupiter.api.Test

class PolicyEngineTest {

    private val blocklist = BlocklistRegistry()
    private val policyEngine = DefaultPolicyEngine(blocklist)

    private fun proposal(
        tool: String,
        risk: RiskLevel,
        summary: String = "테스트 작업",
        origin: DataOrigin = DataOrigin.USER_UTTERANCE,
        targetPackage: String? = null,
        isPassword: Boolean = false,
        editableFields: List<String> = listOf("title"),
    ) = ActionProposal(
        call = ToolCall(id = "c1", tool = tool, args = buildJsonObject {}),
        resolvedArgs = ResolvedArgs(editableFields = editableFields, recipientOrigin = origin),
        risk = risk,
        humanSummary = summary,
        targetPackage = targetPackage,
        targetFieldIsPassword = isPassword,
    )

    private fun ctx(
        tainted: Boolean = false,
        r3InTurn: Int = 0,
        r3LastMin: Int = 0,
        locked: Boolean = false,
        r1Mode: R1PolicyMode = R1PolicyMode.ALLOW_WITH_5S_UNDO,
        r2ModifyAuto: Boolean = false,
    ) = PolicyEvalContext(
        turnId = "t1",
        userUtterance = "테스트",
        tainted = tainted,
        r3CountInTurn = r3InTurn,
        r3CountLastMinute = r3LastMin,
        isScreenLocked = locked,
        settings = UserSettings(r1PolicyMode = r1Mode, r2ModifyAutoWithUndo = r2ModifyAuto),
    )

    @Test fun `R0_READ tools always return Allow even when tainted`() {
        val tools = listOf("calendar.query_events", "task.query", "kakao.read_unread", "kakao.read_chat", "kakao.open_chat", "app.open")
        for (tool in tools) {
            assertThat(policyEngine.evaluate(proposal(tool, RiskLevel.R0_READ), ctx(tainted = false))).isEqualTo(PolicyDecision.Allow)
            assertThat(policyEngine.evaluate(proposal(tool, RiskLevel.R0_READ), ctx(tainted = true))).isEqualTo(PolicyDecision.Allow)
        }
    }

    @Test fun `R1_LOCAL_CREATE respects both ALLOW_WITH_5S_UNDO and ALWAYS_REQUIRE_CONFIRMATION`() {
        val r1Tools = listOf("calendar.create_event", "task.create", "task.complete", "alarm.set", "timer.set", "memory.remember")
        for (tool in r1Tools) {
            val undoDecision = policyEngine.evaluate(
                proposal(tool, RiskLevel.R1_LOCAL_CREATE),
                ctx(r1Mode = R1PolicyMode.ALLOW_WITH_5S_UNDO),
            )
            assertThat(undoDecision).isEqualTo(PolicyDecision.AllowWithUndo(5_000L))

            val confirmDecision = policyEngine.evaluate(
                proposal(tool, RiskLevel.R1_LOCAL_CREATE),
                ctx(r1Mode = R1PolicyMode.ALWAYS_REQUIRE_CONFIRMATION),
            )
            assertThat(confirmDecision).isInstanceOf(PolicyDecision.RequireConfirmation::class.java)
        }
    }

    @Test fun `R1_LOCAL_CREATE forces RequireConfirmation when turn is tainted`() {
        val decision = policyEngine.evaluate(
            proposal("calendar.create_event", RiskLevel.R1_LOCAL_CREATE),
            ctx(tainted = true, r1Mode = R1PolicyMode.ALLOW_WITH_5S_UNDO),
        )
        assertThat(decision).isInstanceOf(PolicyDecision.RequireConfirmation::class.java)
    }

    @Test fun `R2 deletions always require confirmation even if r2ModifyAutoWithUndo is true`() {
        val deleteTools = listOf("calendar.delete_event", "task.delete", "memory.forget")
        for (tool in deleteTools) {
            val res = policyEngine.evaluate(proposal(tool, RiskLevel.R2_LOCAL_MODIFY), ctx(r2ModifyAuto = true))
            assertThat(res).isInstanceOf(PolicyDecision.RequireConfirmation::class.java)
        }
    }

    @Test fun `R2 updates obey r2ModifyAutoWithUndo unless tainted`() {
        val updateTools = listOf("calendar.update_event", "task.update")
        for (tool in updateTools) {
            assertThat(policyEngine.evaluate(proposal(tool, RiskLevel.R2_LOCAL_MODIFY), ctx(r2ModifyAuto = false)))
                .isInstanceOf(PolicyDecision.RequireConfirmation::class.java)
            assertThat(policyEngine.evaluate(proposal(tool, RiskLevel.R2_LOCAL_MODIFY), ctx(r2ModifyAuto = true)))
                .isEqualTo(PolicyDecision.AllowWithUndo(5_000L))
            assertThat(policyEngine.evaluate(proposal(tool, RiskLevel.R2_LOCAL_MODIFY), ctx(tainted = true, r2ModifyAuto = true)))
                .isInstanceOf(PolicyDecision.RequireConfirmation::class.java)
        }
    }

    @Test fun `R3_EXTERNAL_SEND always requires confirmation and cannot be auto-allowed`() {
        val r3Tools = listOf("kakao.send_message", "kakao.reply", "kakao.share")
        for (tool in r3Tools) {
            val res = policyEngine.evaluate(
                proposal(tool, RiskLevel.R3_EXTERNAL_SEND),
                ctx(r1Mode = R1PolicyMode.ALLOW_WITH_5S_UNDO, r2ModifyAuto = true),
            )
            assertThat(res).isInstanceOf(PolicyDecision.RequireConfirmation::class.java)
        }
    }

    @Test fun `R3_EXTERNAL_SEND denies when recipient originates only from untrusted data`() {
        val res = policyEngine.evaluate(
            proposal("kakao.send_message", RiskLevel.R3_EXTERNAL_SEND, origin = DataOrigin.UNTRUSTED_DATA),
            ctx(),
        )
        assertThat(res).isInstanceOf(PolicyDecision.Deny::class.java)
    }

    @Test fun `R3_EXTERNAL_SEND allows confirmation when recipient comes from confirmed memory`() {
        val res = policyEngine.evaluate(
            proposal("kakao.send_message", RiskLevel.R3_EXTERNAL_SEND, origin = DataOrigin.CONFIRMED_MEMORY),
            ctx(),
        )
        assertThat(res).isInstanceOf(PolicyDecision.RequireConfirmation::class.java)
    }

    @Test fun `R3_EXTERNAL_SEND denies when screen is locked`() {
        val res = policyEngine.evaluate(proposal("kakao.reply", RiskLevel.R3_EXTERNAL_SEND), ctx(locked = true))
        assertThat(res).isInstanceOf(PolicyDecision.Deny::class.java)
    }

    @Test fun `R3_EXTERNAL_SEND enforces per-turn limit of 3 and per-minute limit of 5`() {
        assertThat(policyEngine.evaluate(proposal("kakao.send_message", RiskLevel.R3_EXTERNAL_SEND), ctx(r3InTurn = 2)))
            .isInstanceOf(PolicyDecision.RequireConfirmation::class.java)
        assertThat(policyEngine.evaluate(proposal("kakao.send_message", RiskLevel.R3_EXTERNAL_SEND), ctx(r3InTurn = 3)))
            .isInstanceOf(PolicyDecision.Deny::class.java)
        assertThat(policyEngine.evaluate(proposal("kakao.send_message", RiskLevel.R3_EXTERNAL_SEND), ctx(r3LastMin = 4)))
            .isInstanceOf(PolicyDecision.RequireConfirmation::class.java)
        assertThat(policyEngine.evaluate(proposal("kakao.send_message", RiskLevel.R3_EXTERNAL_SEND), ctx(r3LastMin = 5)))
            .isInstanceOf(PolicyDecision.Deny::class.java)
    }

    @Test fun `password fields, R4, financial summaries, and 25 blocked financial packages are strictly denied`() {
        assertThat(policyEngine.evaluate(proposal("kakao.send_message", RiskLevel.R0_READ, isPassword = true), ctx()))
            .isInstanceOf(PolicyDecision.Deny::class.java)
        assertThat(policyEngine.evaluate(proposal("kakao.send_message", RiskLevel.R4_FORBIDDEN), ctx()))
            .isInstanceOf(PolicyDecision.Deny::class.java)
        assertThat(policyEngine.evaluate(proposal("kakao.send_message", RiskLevel.R3_EXTERNAL_SEND, summary = "홍길동에게 10만원 송금"), ctx()))
            .isInstanceOf(PolicyDecision.Deny::class.java)

        val blockedPkgs = listOf(
            "com.kakaopay.app", "viva.republica.toss", "com.samsung.android.spay", "com.naverfin.payapp",
            "com.kftc.bankpay.android", "com.mobiletoong.travelwallet", "com.kbstar.kbbank", "com.shinhan.sbanking",
            "com.wooribank.smart.npib", "com.hanabank.ebk.channel.android.hananbank", "nh.smart.banking",
            "com.ibk.android.ionebank", "com.kakaobank.channel", "com.kbankwith.smartbank", "com.nhqv.mts",
            "com.kiwoom.heromts", "com.truefriend.neosmart", "com.miraeasset.trade", "com.samsungpop.android.mpop",
            "com.dunamu.exchange", "com.btckorea.bithumb", "com.sktelecom.tauth", "com.kt.ktauth",
            "com.lguplus.smartotp", "com.google.android.apps.authenticator2", "com.kbstar.starbanking.extra",
        )
        assertThat(blockedPkgs.size).isAtLeast(25)
        for (pkg in blockedPkgs) {
            val res = policyEngine.evaluate(proposal("app.open", RiskLevel.R0_READ, targetPackage = pkg), ctx())
            assertThat(res).isInstanceOf(PolicyDecision.Deny::class.java)
        }
        assertThat(blocklist.isBlockedPackage("com.kakao.talk")).isFalse()
        assertThat(blocklist.isBlockedPackage(null)).isFalse()
    }
}
