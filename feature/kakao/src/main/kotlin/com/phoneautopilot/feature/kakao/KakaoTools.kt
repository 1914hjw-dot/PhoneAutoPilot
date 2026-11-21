package com.phoneautopilot.feature.kakao

import android.content.Context
import android.content.Intent
import com.phoneautopilot.core.a11y.AutoPilotAccessibilityService
import com.phoneautopilot.core.a11y.KakaoHealthChecker
import com.phoneautopilot.core.agent.Tool
import com.phoneautopilot.core.agent.TurnContext
import com.phoneautopilot.core.common.AppClock
import com.phoneautopilot.core.database.dao.KakaoMessageDao
import com.phoneautopilot.core.datastore.SettingsRepository
import com.phoneautopilot.core.llm.api.LlmEngine
import com.phoneautopilot.core.memory.MemoryRepository
import com.phoneautopilot.core.model.ActionProposal
import com.phoneautopilot.core.model.DataOrigin
import com.phoneautopilot.core.model.ErrorCode
import com.phoneautopilot.core.model.LlmRequest
import com.phoneautopilot.core.model.ResolveOutcome
import com.phoneautopilot.core.model.ResolvedArgs
import com.phoneautopilot.core.model.RiskLevel
import com.phoneautopilot.core.model.ToolArgsSchema
import com.phoneautopilot.core.model.ToolCall
import com.phoneautopilot.core.model.ToolResult
import com.phoneautopilot.core.nlu.KoreanNameMatcher
import com.phoneautopilot.core.prompt.PromptBuilder
import com.phoneautopilot.core.prompt.ToolCatalogSchemas
import com.phoneautopilot.feature.kakao.a11y.KakaoFlowOutcome
import com.phoneautopilot.feature.kakao.a11y.KakaoSendStateMachine
import com.phoneautopilot.feature.kakao.health.KakaoHealthCheck
import com.phoneautopilot.feature.kakao.notification.KakaoNotificationListener
import com.phoneautopilot.feature.kakao.notification.RemoteInputCache
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

private fun kakaoSchema(name: String): ToolArgsSchema =
    requireNotNull(ToolCatalogSchemas.schemaFor(name)) { "Missing schema: $name" }

/** K1 + K2: Reads and safely summarizes unread KakaoTalk notifications (tool-less LLM call + taint). */
class KakaoReadUnreadTool @Inject constructor(
    private val kakaoMessageDao: KakaoMessageDao,
    private val promptBuilder: PromptBuilder,
    private val llmEngine: LlmEngine,
    private val settingsRepository: SettingsRepository,
    private val clock: AppClock,
) : Tool {
    override val name: String = "kakao.read_unread"
    override val argsSchema: ToolArgsSchema = kakaoSchema(name)
    override val description: String = argsSchema.description
    override val baseRisk: RiskLevel = RiskLevel.R0_READ

    override suspend fun resolve(args: JsonObject, ctx: TurnContext): ResolveOutcome {
        ctx.tainted = true
        val room = args["room"]?.jsonPrimitive?.content?.trim().orEmpty()
        val summarize = args["summarize"]?.jsonPrimitive?.booleanOrNull ?: true
        return ResolveOutcome.Ready(
            ActionProposal(
                call = ToolCall("c1", name, args),
                resolvedArgs = ResolvedArgs(mapOf("room" to room, "summarize" to summarize.toString())),
                risk = baseRisk,
                humanSummary = if (room.isEmpty()) "미확인 카카오톡 메시지 읽기" else "'$room' 미확인 메시지 읽기",
            ),
        )
    }

    override suspend fun execute(proposal: ActionProposal, ctx: TurnContext): ToolResult {
        ctx.tainted = true
        if (!KakaoNotificationListener.isConnected && kakaoMessageDao.getUnread().isEmpty()) {
            return ToolResult.Success(
                data = buildJsonObject { put("count", 0) },
                userMessage = "읽을 수 있는 새 카카오톡 알림이 없어요. 알림 접근 권한과 카톡 메시지 미리보기가 켜져 있는지 확인해 주세요.",
            )
        }
        val room = proposal.resolvedArgs.values["room"].orEmpty()
        val messages = if (room.isNotBlank()) {
            kakaoMessageDao.getUnread().filter { it.roomName.contains(room, ignoreCase = true) }
        } else {
            kakaoMessageDao.getUnread()
        }
        if (messages.isEmpty()) {
            return ToolResult.Success(buildJsonObject { put("count", 0) }, "안 읽은 새 카카오톡 메시지가 없어요.")
        }
        val hiddenCount = messages.count { it.contentHidden }
        val lines = messages.map { "[${it.roomName}] ${it.sender}: ${it.text}" }
        val summarize = proposal.resolvedArgs.values["summarize"].toBoolean()
        val outputText = if (summarize) {
            val prompt = promptBuilder.buildUntrustedSummaryPrompt("카카오톡 알림", lines)
            val resp = llmEngine.generate(
                LlmRequest(
                    requestId = "${ctx.turnId}-summary-${clock.nowMillis()}",
                    systemPrompt = prompt.systemPrompt,
                    userPrompt = prompt.userPrompt,
                    maxOutputTokens = 512,
                    allowTools = false,
                ),
            )
            resp.text
        } else {
            lines.take(10).joinToString("\n")
        }
        val ids = messages.map { it.id }
        if (settingsRepository.current().deleteKakaoCacheImmediatelyOnRead) {
            kakaoMessageDao.deleteByIds(ids)
        } else {
            kakaoMessageDao.markRead(ids)
        }
        val hiddenHint = if (hiddenCount > 0) {
            "\n(참고: 미리보기가 꺼진 메시지 ${hiddenCount}건이 있어요. 카카오톡 알림 설정에서 내용 표시를 켜시면 내용을 읽을 수 있어요.)"
        } else {
            ""
        }
        return ToolResult.Success(buildJsonObject { put("count", messages.size) }, outputText + hiddenHint)
    }
}

/** K3 + K4/K5 fallback: Replies via RemoteInput first, falling back to Accessibility flow. */
class KakaoReplyTool @Inject constructor(
    private val remoteInputCache: RemoteInputCache,
    private val memoryRepository: MemoryRepository,
    private val stateMachine: KakaoSendStateMachine,
    private val nameMatcher: KoreanNameMatcher,
) : Tool {
    override val name: String = "kakao.reply"
    override val argsSchema: ToolArgsSchema = kakaoSchema(name)
    override val description: String = argsSchema.description
    override val baseRisk: RiskLevel = RiskLevel.R3_EXTERNAL_SEND

    override suspend fun resolve(args: JsonObject, ctx: TurnContext): ResolveOutcome {
        val rawRecipient = args["room_or_person"]?.jsonPrimitive?.content?.trim().orEmpty()
        val message = args["message"]?.jsonPrimitive?.content?.trim().orEmpty()
        if (rawRecipient.isEmpty() || message.isEmpty()) {
            return ResolveOutcome.Clarify("어느 분께 어떤 내용으로 답장할까요?")
        }
        val origin = determineOrigin(rawRecipient, ctx)
        val resolvedAlias = memoryRepository.resolveAlias(rawRecipient)?.value ?: rawRecipient
        val values = mapOf("recipient" to resolvedAlias, "message" to message)
        return ResolveOutcome.Ready(
            ActionProposal(
                call = ToolCall("c1", name, args),
                resolvedArgs = ResolvedArgs(
                    values = values,
                    displayFields = mapOf("받는 사람/방" to resolvedAlias, "보낼 내용" to message),
                    editableFields = listOf("recipient", "message"),
                    recipientOrigin = origin,
                ),
                risk = baseRisk,
                humanSummary = "카카오톡 '$resolvedAlias'에게 '$message' 답장",
                targetPackage = AutoPilotAccessibilityService.KAKAOTALK_PACKAGE,
            ),
        )
    }

    override suspend fun execute(proposal: ActionProposal, ctx: TurnContext): ToolResult {
        val recipient = proposal.resolvedArgs.values["recipient"].orEmpty()
        val message = proposal.resolvedArgs.values["message"].orEmpty()
        val handle = remoteInputCache.findBestHandle(recipient)
        if (handle != null && remoteInputCache.sendDirectReply(handle, message)) {
            return ToolResult.Success(
                buildJsonObject { put("method", "remote_input"); put("recipient", handle.roomName) },
                "'${handle.roomName}'에 바로 답장을 보냈어요.",
            )
        }
        return mapFlowOutcome(stateMachine.sendMessage(recipient, message, recipientType = "room"))
    }

    private suspend fun determineOrigin(recipient: String, ctx: TurnContext): DataOrigin {
        if (!ctx.tainted) return DataOrigin.USER_UTTERANCE
        if (ctx.userUtterance.contains(recipient, ignoreCase = true)) return DataOrigin.USER_UTTERANCE
        val alias = memoryRepository.resolveAlias(recipient)
        if (alias != null && nameMatcher.similarity(recipient, alias.key) >= 0.7) return DataOrigin.CONFIRMED_MEMORY
        return DataOrigin.UNTRUSTED_DATA
    }
}

/** K4 + K5 + K6: Sends a KakaoTalk message via deterministic Accessibility state machine. */
class KakaoSendMessageTool @Inject constructor(
    private val memoryRepository: MemoryRepository,
    private val kakaoMessageDao: KakaoMessageDao,
    private val stateMachine: KakaoSendStateMachine,
    private val nameMatcher: KoreanNameMatcher,
) : Tool {
    override val name: String = "kakao.send_message"
    override val argsSchema: ToolArgsSchema = kakaoSchema(name)
    override val description: String = argsSchema.description
    override val baseRisk: RiskLevel = RiskLevel.R3_EXTERNAL_SEND

    override suspend fun resolve(args: JsonObject, ctx: TurnContext): ResolveOutcome {
        val rawRecipient = args["recipient"]?.jsonPrimitive?.content?.trim().orEmpty()
        val message = args["message"]?.jsonPrimitive?.content?.trim().orEmpty()
        val type = args["recipient_type"]?.jsonPrimitive?.content?.trim() ?: "friend"
        if (rawRecipient.isEmpty() || message.isEmpty()) {
            return ResolveOutcome.Clarify("받는 사람과 보낼 메시지를 알려주세요.")
        }

        val origin = if (ctx.tainted && !ctx.userUtterance.contains(rawRecipient, ignoreCase = true)) {
            val alias = memoryRepository.resolveAlias(rawRecipient)
            if (alias != null) DataOrigin.CONFIRMED_MEMORY else DataOrigin.UNTRUSTED_DATA
        } else {
            DataOrigin.USER_UTTERANCE
        }

        val resolvedName = if (type == "self" || rawRecipient.contains("나와의")) {
            "나와의 채팅"
        } else {
            memoryRepository.resolveAlias(rawRecipient)?.value ?: matchRecentRoom(rawRecipient) ?: rawRecipient
        }

        val values = mapOf("recipient" to resolvedName, "message" to message, "recipientType" to type)
        return ResolveOutcome.Ready(
            ActionProposal(
                call = ToolCall("c1", name, args),
                resolvedArgs = ResolvedArgs(
                    values = values,
                    displayFields = mapOf("받는 사람/방" to resolvedName, "보낼 내용" to message),
                    editableFields = listOf("recipient", "message"),
                    recipientOrigin = origin,
                ),
                risk = baseRisk,
                humanSummary = "카카오톡 '$resolvedName'에게 '$message' 전송",
                targetPackage = AutoPilotAccessibilityService.KAKAOTALK_PACKAGE,
            ),
        )
    }

    override suspend fun execute(proposal: ActionProposal, ctx: TurnContext): ToolResult {
        val v = proposal.resolvedArgs.values
        val outcome = stateMachine.sendMessage(
            recipient = v["recipient"].orEmpty(),
            message = v["message"].orEmpty(),
            recipientType = v["recipientType"] ?: "friend",
        )
        return mapFlowOutcome(outcome)
    }

    private suspend fun matchRecentRoom(query: String): String? {
        val rooms = kakaoMessageDao.getRecentRooms()
        return nameMatcher.match(query, rooms, { it.roomName }, minScore = 0.72).firstOrNull()?.item?.roomName
    }
}

/** K7: Opens a specific KakaoTalk chat room. */
class KakaoOpenChatTool @Inject constructor(
    private val memoryRepository: MemoryRepository,
    private val stateMachine: KakaoSendStateMachine,
) : Tool {
    override val name: String = "kakao.open_chat"
    override val argsSchema: ToolArgsSchema = kakaoSchema(name)
    override val description: String = argsSchema.description
    override val baseRisk: RiskLevel = RiskLevel.R0_READ

    override suspend fun resolve(args: JsonObject, ctx: TurnContext): ResolveOutcome {
        val raw = args["room_or_person"]?.jsonPrimitive?.content?.trim().orEmpty()
        if (raw.isEmpty()) return ResolveOutcome.Clarify("어떤 채팅방을 열까요?")
        val resolved = memoryRepository.resolveAlias(raw)?.value ?: raw
        return ResolveOutcome.Ready(
            ActionProposal(
                call = ToolCall("c1", name, args),
                resolvedArgs = ResolvedArgs(mapOf("recipient" to resolved)),
                risk = baseRisk,
                humanSummary = "'$resolved' 채팅방 열기",
                targetPackage = AutoPilotAccessibilityService.KAKAOTALK_PACKAGE,
            ),
        )
    }

    override suspend fun execute(proposal: ActionProposal, ctx: TurnContext): ToolResult {
        return mapFlowOutcome(stateMachine.openChat(proposal.resolvedArgs.values["recipient"].orEmpty()))
    }
}

/** K8: Reads recent messages from a KakaoTalk chat room safely (marks tainted + summarizes). */
class KakaoReadChatTool @Inject constructor(
    private val memoryRepository: MemoryRepository,
    private val stateMachine: KakaoSendStateMachine,
    private val promptBuilder: PromptBuilder,
    private val llmEngine: LlmEngine,
    private val clock: AppClock,
) : Tool {
    override val name: String = "kakao.read_chat"
    override val argsSchema: ToolArgsSchema = kakaoSchema(name)
    override val description: String = argsSchema.description
    override val baseRisk: RiskLevel = RiskLevel.R0_READ

    override suspend fun resolve(args: JsonObject, ctx: TurnContext): ResolveOutcome {
        ctx.tainted = true
        val raw = args["room_or_person"]?.jsonPrimitive?.content?.trim().orEmpty()
        if (raw.isEmpty()) return ResolveOutcome.Clarify("어느 채팅방 대화를 읽을까요?")
        val lastN = args["last_n"]?.jsonPrimitive?.intOrNull ?: 20
        val resolved = memoryRepository.resolveAlias(raw)?.value ?: raw
        return ResolveOutcome.Ready(
            ActionProposal(
                call = ToolCall("c1", name, args),
                resolvedArgs = ResolvedArgs(mapOf("recipient" to resolved, "lastN" to lastN.toString())),
                risk = baseRisk,
                humanSummary = "'$resolved' 최근 대화 ${lastN}개 읽기",
                targetPackage = AutoPilotAccessibilityService.KAKAOTALK_PACKAGE,
            ),
        )
    }

    override suspend fun execute(proposal: ActionProposal, ctx: TurnContext): ToolResult {
        ctx.tainted = true
        val recipient = proposal.resolvedArgs.values["recipient"].orEmpty()
        val lastN = proposal.resolvedArgs.values["lastN"]?.toIntOrNull() ?: 20
        return when (val out = stateMachine.readChat(recipient, lastN)) {
            is KakaoFlowOutcome.ReadMessages -> {
                if (out.messages.isEmpty()) {
                    ToolResult.Success(buildJsonObject { put("count", 0) }, "'$recipient' 채팅방에서 새 대화를 읽지 못했어요.")
                } else {
                    val prompt = promptBuilder.buildUntrustedSummaryPrompt("카카오톡 채팅방 '$recipient'", out.messages)
                    val summary = llmEngine.generate(
                        LlmRequest(
                            requestId = "${ctx.turnId}-chat-${clock.nowMillis()}",
                            systemPrompt = prompt.systemPrompt,
                            userPrompt = prompt.userPrompt,
                            maxOutputTokens = 512,
                            allowTools = false,
                        ),
                    )
                    ToolResult.Success(buildJsonObject { put("count", out.messages.size) }, summary.text)
                }
            }
            else -> mapFlowOutcome(out)
        }
    }
}

/** K9: Shares text/link via Android ACTION_SEND into KakaoTalk. */
class KakaoShareTool @Inject constructor(
    @ApplicationContext private val context: Context,
    private val memoryRepository: MemoryRepository,
    private val stateMachine: KakaoSendStateMachine,
) : Tool {
    override val name: String = "kakao.share"
    override val argsSchema: ToolArgsSchema = kakaoSchema(name)
    override val description: String = argsSchema.description
    override val baseRisk: RiskLevel = RiskLevel.R3_EXTERNAL_SEND

    override suspend fun resolve(args: JsonObject, ctx: TurnContext): ResolveOutcome {
        val rawRecipient = args["recipient"]?.jsonPrimitive?.content?.trim().orEmpty()
        val content = args["content"]?.jsonPrimitive?.content?.trim().orEmpty()
        if (rawRecipient.isEmpty() || content.isEmpty()) {
            return ResolveOutcome.Clarify("누구에게 어떤 내용을 공유할까요?")
        }
        val resolved = memoryRepository.resolveAlias(rawRecipient)?.value ?: rawRecipient
        val origin = if (ctx.tainted && !ctx.userUtterance.contains(rawRecipient, ignoreCase = true)) {
            DataOrigin.UNTRUSTED_DATA
        } else {
            DataOrigin.USER_UTTERANCE
        }
        return ResolveOutcome.Ready(
            ActionProposal(
                call = ToolCall("c1", name, args),
                resolvedArgs = ResolvedArgs(
                    values = mapOf("recipient" to resolved, "content" to content),
                    displayFields = mapOf("공유 대상" to resolved, "공유 내용" to content),
                    editableFields = listOf("recipient", "content"),
                    recipientOrigin = origin,
                ),
                risk = baseRisk,
                humanSummary = "카카오톡 '$resolved'에게 공유",
                targetPackage = AutoPilotAccessibilityService.KAKAOTALK_PACKAGE,
            ),
        )
    }

    override suspend fun execute(proposal: ActionProposal, ctx: TurnContext): ToolResult {
        val recipient = proposal.resolvedArgs.values["recipient"].orEmpty()
        val content = proposal.resolvedArgs.values["content"].orEmpty()
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            `package` = AutoPilotAccessibilityService.KAKAOTALK_PACKAGE
            putExtra(Intent.EXTRA_TEXT, content)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val launched = runCatching { context.startActivity(shareIntent); true }.getOrDefault(false)
        if (!launched) {
            return mapFlowOutcome(stateMachine.sendMessage(recipient, content, recipientType = "friend"))
        }
        return ToolResult.NeedsUserAction(
            com.phoneautopilot.core.model.HandoffKind.KAKAO_MANUAL_SEND,
            "카카오톡 공유 화면을 열었어요. '$recipient'님을 선택해 전송해 주세요.",
        )
    }
}

private fun mapFlowOutcome(outcome: KakaoFlowOutcome): ToolResult = when (outcome) {
    is KakaoFlowOutcome.Sent -> ToolResult.Success(
        buildJsonObject { put("recipient", outcome.recipient) },
        "'${outcome.recipient}'님께 메시지를 보냈어요.",
    )
    is KakaoFlowOutcome.Opened -> ToolResult.Success(
        buildJsonObject { put("recipient", outcome.recipient) },
        "'${outcome.recipient}' 채팅방을 열었어요.",
    )
    is KakaoFlowOutcome.ReadMessages -> ToolResult.Success(
        buildJsonObject { put("count", outcome.messages.size) },
        outcome.messages.joinToString("\n"),
    )
    is KakaoFlowOutcome.Disambiguate -> ToolResult.Failure(
        ErrorCode.AMBIGUOUS_TARGET,
        "일치하는 대상이 여러 명이에요: ${outcome.options.joinToString(", ")}",
    )
    is KakaoFlowOutcome.Handoff -> ToolResult.NeedsUserAction(outcome.kind, outcome.message)
    is KakaoFlowOutcome.Failed -> ToolResult.Failure(outcome.code, outcome.message)
}

@Module
@InstallIn(SingletonComponent::class)
abstract class KakaoModule {
    @Binds @IntoSet abstract fun bindReadUnread(impl: KakaoReadUnreadTool): Tool

    @Binds @IntoSet abstract fun bindReply(impl: KakaoReplyTool): Tool

    @Binds @IntoSet abstract fun bindSendMessage(impl: KakaoSendMessageTool): Tool

    @Binds @IntoSet abstract fun bindOpenChat(impl: KakaoOpenChatTool): Tool

    @Binds @IntoSet abstract fun bindReadChat(impl: KakaoReadChatTool): Tool

    @Binds @IntoSet abstract fun bindShare(impl: KakaoShareTool): Tool

    @Binds @Singleton abstract fun bindHealthChecker(impl: KakaoHealthCheck): KakaoHealthChecker
}
