package com.phoneautopilot.feature.alarm

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.provider.AlarmClock
import com.phoneautopilot.core.agent.Tool
import com.phoneautopilot.core.agent.TurnContext
import com.phoneautopilot.core.common.AppClock
import com.phoneautopilot.core.model.ActionProposal
import com.phoneautopilot.core.model.ErrorCode
import com.phoneautopilot.core.model.ResolveOutcome
import com.phoneautopilot.core.model.ResolvedArgs
import com.phoneautopilot.core.model.RiskLevel
import com.phoneautopilot.core.model.TimeResolution
import com.phoneautopilot.core.model.ToolArgsSchema
import com.phoneautopilot.core.model.ToolCall
import com.phoneautopilot.core.model.ToolResult
import com.phoneautopilot.core.nlu.KoreanNameMatcher
import com.phoneautopilot.core.nlu.KoreanTimeParser
import com.phoneautopilot.core.prompt.ToolCatalogSchemas
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.ZoneId
import javax.inject.Inject

private fun schema(name: String): ToolArgsSchema =
    requireNotNull(ToolCatalogSchemas.schemaFor(name)) { "Missing schema: $name" }

class SetAlarmTool @Inject constructor(
    @ApplicationContext private val context: Context,
    private val timeParser: KoreanTimeParser,
    private val clock: AppClock,
) : Tool {
    override val name: String = "alarm.set"
    override val argsSchema: ToolArgsSchema = schema(name)
    override val description: String = argsSchema.description
    override val baseRisk: RiskLevel = RiskLevel.R1_LOCAL_CREATE

    override suspend fun resolve(args: JsonObject, ctx: TurnContext): ResolveOutcome {
        val timeExpr = args["time_expr"]?.jsonPrimitive?.content?.trim().orEmpty()
        if (timeExpr.isEmpty()) return ResolveOutcome.Clarify("몇 시에 알람을 맞출까요?")
        val parsed = timeParser.parse(timeExpr, clock.asJavaClock())
        if (parsed !is TimeResolution.Instant) {
            return ResolveOutcome.Failure(ErrorCode.TIME_UNRESOLVED, ErrorCode.TIME_UNRESOLVED.userMessageKo)
        }
        val zdt = Instant.ofEpochMilli(parsed.epochMillis).atZone(ZoneId.of("Asia/Seoul"))
        val label = args["label"]?.jsonPrimitive?.content?.trim().orEmpty()
        val values = mapOf(
            "hour" to zdt.hour.toString(),
            "minute" to zdt.minute.toString(),
            "label" to label,
        )
        val hhmm = "%02d:%02d".format(zdt.hour, zdt.minute)
        return ResolveOutcome.Ready(
            ActionProposal(
                call = ToolCall("c1", name, args),
                resolvedArgs = ResolvedArgs(values, mapOf("알람 시각" to hhmm)),
                risk = baseRisk,
                humanSummary = "$hhmm 알람 설정",
            ),
        )
    }

    override suspend fun execute(proposal: ActionProposal, ctx: TurnContext): ToolResult {
        val hour = proposal.resolvedArgs.values["hour"]?.toIntOrNull() ?: 7
        val minute = proposal.resolvedArgs.values["minute"]?.toIntOrNull() ?: 0
        val label = proposal.resolvedArgs.values["label"].orEmpty()
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hour)
            putExtra(AlarmClock.EXTRA_MINUTES, minute)
            if (label.isNotEmpty()) putExtra(AlarmClock.EXTRA_MESSAGE, label)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val started = runCatching { context.startActivity(intent); true }.getOrDefault(false)
        val hhmm = "%02d:%02d".format(hour, minute)
        return if (started) {
            ToolResult.Success(buildJsonObject { put("hour", hour); put("minute", minute) }, "$hhmm 알람을 맞췄어요.")
        } else {
            ToolResult.Failure(ErrorCode.TARGET_NOT_FOUND, "알람 앱을 열지 못했어요.")
        }
    }
}

class SetTimerTool @Inject constructor(
    @ApplicationContext private val context: Context,
    private val timeParser: KoreanTimeParser,
    private val clock: AppClock,
) : Tool {
    override val name: String = "timer.set"
    override val argsSchema: ToolArgsSchema = schema(name)
    override val description: String = argsSchema.description
    override val baseRisk: RiskLevel = RiskLevel.R1_LOCAL_CREATE

    override suspend fun resolve(args: JsonObject, ctx: TurnContext): ResolveOutcome {
        val durExpr = args["duration_expr"]?.jsonPrimitive?.content?.trim().orEmpty()
        if (durExpr.isEmpty()) return ResolveOutcome.Clarify("몇 분 타이머를 맞출까요?")
        val parsed = timeParser.parse(durExpr, clock.asJavaClock())
        if (parsed !is TimeResolution.Duration || parsed.durationSeconds <= 0L) {
            return ResolveOutcome.Failure(ErrorCode.TIME_UNRESOLVED, ErrorCode.TIME_UNRESOLVED.userMessageKo)
        }
        val label = args["label"]?.jsonPrimitive?.content?.trim().orEmpty()
        val values = mapOf("seconds" to parsed.durationSeconds.toString(), "label" to label, "durExpr" to durExpr)
        return ResolveOutcome.Ready(
            ActionProposal(
                call = ToolCall("c1", name, args),
                resolvedArgs = ResolvedArgs(values, mapOf("타이머" to durExpr)),
                risk = baseRisk,
                humanSummary = "$durExpr 타이머 설정",
            ),
        )
    }

    override suspend fun execute(proposal: ActionProposal, ctx: TurnContext): ToolResult {
        val seconds = proposal.resolvedArgs.values["seconds"]?.toIntOrNull() ?: 60
        val label = proposal.resolvedArgs.values["label"].orEmpty()
        val durExpr = proposal.resolvedArgs.values["durExpr"].orEmpty()
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            if (label.isNotEmpty()) putExtra(AlarmClock.EXTRA_MESSAGE, label)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val started = runCatching { context.startActivity(intent); true }.getOrDefault(false)
        return if (started) {
            ToolResult.Success(buildJsonObject { put("seconds", seconds) }, "$durExpr 타이머를 시작했어요.")
        } else {
            ToolResult.Failure(ErrorCode.TARGET_NOT_FOUND, "시계 앱을 열지 못했어요.")
        }
    }
}

class OpenAppTool @Inject constructor(
    @ApplicationContext private val context: Context,
    private val nameMatcher: KoreanNameMatcher,
) : Tool {
    override val name: String = "app.open"
    override val argsSchema: ToolArgsSchema = schema(name)
    override val description: String = argsSchema.description
    override val baseRisk: RiskLevel = RiskLevel.R0_READ

    @SuppressLint("QueryPermissionsNeeded")
    override suspend fun resolve(args: JsonObject, ctx: TurnContext): ResolveOutcome {
        val appQuery = args["app_name"]?.jsonPrimitive?.content?.trim().orEmpty()
        if (appQuery.isEmpty()) return ResolveOutcome.Clarify("어떤 앱을 열어드릴까요?")

        val pm = context.packageManager
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(launcherIntent, 0).map { info ->
            info.loadLabel(pm).toString() to info.activityInfo.packageName
        }
        val best = nameMatcher.match(appQuery, apps, { it.first }, minScore = 0.5).firstOrNull()?.item
            ?: return ResolveOutcome.Failure(ErrorCode.TARGET_NOT_FOUND, "'$appQuery' 앱을 찾지 못했어요.")

        return ResolveOutcome.Ready(
            ActionProposal(
                call = ToolCall("c1", name, args),
                resolvedArgs = ResolvedArgs(mapOf("packageName" to best.second, "appLabel" to best.first)),
                risk = baseRisk,
                humanSummary = "${best.first} 실행",
                targetPackage = best.second,
            ),
        )
    }

    override suspend fun execute(proposal: ActionProposal, ctx: TurnContext): ToolResult {
        val pkg = proposal.resolvedArgs.values["packageName"].orEmpty()
        val label = proposal.resolvedArgs.values["appLabel"].orEmpty()
        val launchIntent = context.packageManager.getLaunchIntentForPackage(pkg)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } ?: return ToolResult.Failure(ErrorCode.TARGET_NOT_FOUND, "'$label' 앱을 실행할 수 없어요.")
        context.startActivity(launchIntent)
        return ToolResult.Success(buildJsonObject { put("packageName", pkg) }, "$label 앱을 열었어요.")
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class AlarmModule {
    @Binds @IntoSet abstract fun bindSetAlarm(impl: SetAlarmTool): Tool

    @Binds @IntoSet abstract fun bindSetTimer(impl: SetTimerTool): Tool

    @Binds @IntoSet abstract fun bindOpenApp(impl: OpenAppTool): Tool
}
