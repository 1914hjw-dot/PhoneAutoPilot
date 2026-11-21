package com.phoneautopilot.core.policy

import com.phoneautopilot.core.datastore.UserSettings
import com.phoneautopilot.core.model.ActionProposal
import com.phoneautopilot.core.model.DataOrigin
import com.phoneautopilot.core.model.PolicyDecision
import com.phoneautopilot.core.model.R1PolicyMode
import com.phoneautopilot.core.model.RiskLevel
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Immutable context snapshot passed to [PolicyEngine] for pure, deterministic policy evaluation.
 */
data class PolicyEvalContext(
    val turnId: String,
    val userUtterance: String,
    val tainted: Boolean,
    val r3CountInTurn: Int,
    val r3CountLastMinute: Int,
    val isScreenLocked: Boolean,
    val settings: UserSettings,
)

/**
 * Single security gate evaluating every proposed action prior to OS/app execution.
 */
interface PolicyEngine {
    fun evaluate(proposal: ActionProposal, ctx: PolicyEvalContext): PolicyDecision
}

/**
 * Default deterministic PolicyEngine enforcing §11.2 rules, dual R1 policy modes,
 * prompt-injection taint escalation, rate limits, and financial/password blocklists.
 */
@Singleton
class DefaultPolicyEngine @Inject constructor(
    private val blocklistRegistry: BlocklistRegistry,
) : PolicyEngine {

    override fun evaluate(proposal: ActionProposal, ctx: PolicyEvalContext): PolicyDecision {
        if (proposal.targetFieldIsPassword) {
            return PolicyDecision.Deny("비밀번호 입력란에는 접근할 수 없어요.")
        }
        if (blocklistRegistry.isBlockedPackage(proposal.targetPackage)) {
            return PolicyDecision.Deny("금융·인증 앱은 보안 정책상 조작할 수 없어요.")
        }
        if (proposal.risk == RiskLevel.R4_FORBIDDEN) {
            return PolicyDecision.Deny("보안 정책상 금지된 작업이에요.")
        }
        if (blocklistRegistry.containsForbiddenFinancialIntent(proposal.humanSummary) &&
            proposal.risk != RiskLevel.R0_READ
        ) {
            return PolicyDecision.Deny("송금·결제 등 금융 관련 동작은 지원하지 않아요.")
        }

        return when (proposal.risk) {
            RiskLevel.R0_READ -> PolicyDecision.Allow
            RiskLevel.R1_LOCAL_CREATE -> evaluateR1Create(proposal, ctx)
            RiskLevel.R2_LOCAL_MODIFY -> evaluateR2Modify(proposal, ctx)
            RiskLevel.R3_EXTERNAL_SEND -> evaluateR3ExternalSend(proposal, ctx)
            RiskLevel.R4_FORBIDDEN -> PolicyDecision.Deny("보안 정책상 금지된 작업이에요.")
        }
    }

    private fun evaluateR1Create(proposal: ActionProposal, ctx: PolicyEvalContext): PolicyDecision {
        val editable = proposal.resolvedArgs.editableFields
        if (ctx.tainted) {
            return PolicyDecision.RequireConfirmation(
                reason = "외부 메시지 내용을 읽은 뒤 생성하는 작업이라 확인이 필요해요.",
                editableFields = editable,
            )
        }
        return when (ctx.settings.r1PolicyMode) {
            R1PolicyMode.ALWAYS_REQUIRE_CONFIRMATION -> PolicyDecision.RequireConfirmation(
                reason = "설정된 정책(매번 확인 받기)에 따라 확인이 필요해요.",
                editableFields = editable,
            )
            R1PolicyMode.ALLOW_WITH_5S_UNDO -> PolicyDecision.AllowWithUndo(UNDO_WINDOW_MS)
        }
    }

    private fun evaluateR2Modify(proposal: ActionProposal, ctx: PolicyEvalContext): PolicyDecision {
        val tool = proposal.call.tool
        val isDeletion = tool.endsWith("delete") || tool.endsWith("delete_event") || tool.endsWith("forget")
        val editable = proposal.resolvedArgs.editableFields
        if (isDeletion || ctx.tainted || !ctx.settings.r2ModifyAutoWithUndo) {
            val reason = if (isDeletion) {
                "삭제 작업은 되돌리기 위해 실행 전 확인이 필요해요."
            } else {
                "기존 데이터 변경 전 확인이 필요해요."
            }
            return PolicyDecision.RequireConfirmation(reason = reason, editableFields = editable)
        }
        return PolicyDecision.AllowWithUndo(UNDO_WINDOW_MS)
    }

    private fun evaluateR3ExternalSend(proposal: ActionProposal, ctx: PolicyEvalContext): PolicyDecision {
        if (ctx.r3CountInTurn >= MAX_R3_PER_TURN || ctx.r3CountLastMinute >= MAX_R3_PER_MINUTE) {
            return PolicyDecision.Deny(
                "안전 제한으로 잠시 동안 메시지를 더 보낼 수 없어요 (요청당 최대 ${MAX_R3_PER_TURN}건, 분당 최대 ${MAX_R3_PER_MINUTE}건).",
            )
        }
        if (proposal.resolvedArgs.recipientOrigin == DataOrigin.UNTRUSTED_DATA) {
            return PolicyDecision.Deny(
                "외부 메시지 안에서 추출된 대상에게는 자동으로 보낼 수 없어요. 받는 사람을 직접 지정해 주세요.",
            )
        }
        if (ctx.isScreenLocked) {
            return PolicyDecision.Deny("화면이 잠겨 있어 메시지를 보낼 수 없어요. 잠금을 해제한 뒤 다시 시도해 주세요.")
        }
        // R3 can never be weakened to auto-allow.
        return PolicyDecision.RequireConfirmation(
            reason = "외부로 메시지를 보내기 전에 수신자와 내용을 꼭 확인해 주세요.",
            editableFields = proposal.resolvedArgs.editableFields,
        )
    }

    companion object {
        const val UNDO_WINDOW_MS = 5_000L
        const val MAX_R3_PER_TURN = 3
        const val MAX_R3_PER_MINUTE = 5
    }
}

/**
 * Hilt module binding [PolicyEngine].
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class PolicyModule {
    @Binds
    @Singleton
    abstract fun bindPolicyEngine(impl: DefaultPolicyEngine): PolicyEngine
}
