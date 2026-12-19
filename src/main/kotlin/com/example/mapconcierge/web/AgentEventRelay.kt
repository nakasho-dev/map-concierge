package com.example.mapconcierge.web

import com.embabel.agent.api.event.ActionExecutionResultEvent
import com.embabel.agent.api.event.ActionExecutionStartEvent
import com.embabel.agent.api.event.AgentProcessEvent
import com.embabel.agent.api.event.AgentProcessPlanFormulatedEvent
import com.embabel.agent.api.event.AgenticEventListener
import com.embabel.agent.api.event.GoalAchievedEvent
import com.embabel.agent.api.event.LlmRequestEvent
import com.embabel.agent.api.event.LlmResponseEvent
import com.embabel.agent.api.event.ObjectAddedEvent
import com.embabel.agent.api.event.ObjectBoundEvent
import com.embabel.agent.api.event.ToolCallResponseEvent
import com.example.mapconcierge.geo.SpotRepository
import org.slf4j.LoggerFactory
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter
import tools.jackson.databind.ObjectMapper

/**
 * embabel のプロセスイベントを SSE でブラウザに中継する。
 * プランの立案、アクションの開始/終了、LLM 呼び出し、ツール呼び出し、黒板に載った型付きオブジェクト
 * を順に送るので、画面上でエージェントの「考え」を追える。
 */
class AgentEventRelay(
    private val emitter: SseEmitter,
    private val mapper: ObjectMapper,
    private val spots: SpotRepository,
) : AgenticEventListener {

    private val log = LoggerFactory.getLogger(javaClass)
    private val startedAt = System.currentTimeMillis()

    @Volatile
    private var closed = false

    override fun onProcessEvent(event: AgentProcessEvent) {
        val message = runCatching { toMessage(event) }
            .onFailure { log.debug("イベントの変換に失敗: {}", it.toString()) }
            .getOrNull()
        message?.let { send(it) }
    }

    private fun toMessage(event: AgentProcessEvent): Map<String, Any?>? = when (event) {
        is AgentProcessPlanFormulatedEvent -> msg(
            "plan",
            "goal" to event.plan.goal.name.shortName(),
            "actions" to event.plan.actions.map { it.name.shortName() },
        )
        is ActionExecutionStartEvent -> msg(
            "action-start",
            "action" to event.action.name.shortName(),
            "description" to event.action.description,
        )
        is ActionExecutionResultEvent -> msg(
            "action-end",
            "action" to event.action.name.shortName(),
            "status" to event.actionStatus.status.name,
            "ms" to event.runningTime.toMillis(),
        )
        is LlmRequestEvent<*> -> msg(
            "llm-start",
            "provider" to event.llmMetadata.provider,
            "model" to event.llmMetadata.name,
            "output" to event.outputClass.simpleName,
        )
        is LlmResponseEvent<*> -> msg(
            "llm-end",
            "provider" to event.request.llmMetadata.provider,
            "model" to event.request.llmMetadata.name,
            "output" to event.outputClass.simpleName,
            "ms" to event.runningTime.toMillis(),
        )
        // ツールの実行結果 (Kotlin の Result<String>) から、LLM に見せた候補の id を取り出して地図に出す
        is ToolCallResponseEvent -> msg(
            "tool-call",
            "tool" to event.request.tool,
            "input" to event.request.toolInput,
            "ms" to event.runningTime.toMillis(),
            "candidates" to event.result.getOrNull()?.let(::candidates).orEmpty(),
        )
        is ObjectBoundEvent -> objectMessage(event.value)
        is ObjectAddedEvent -> objectMessage(event.value)
        is GoalAchievedEvent -> msg("goal", "goal" to event.goal.name.shortName())
        else -> null
    }

    /** ツールが返した JSON に含まれる spot id を、手元のデータで座標に引き直す */
    private fun candidates(toolResult: String): List<Map<String, Any>> =
        ID_PATTERN.findAll(toolResult)
            .mapNotNull { spots.byId(it.groupValues[1]) }
            .distinctBy { it.id }
            .map { mapOf("id" to it.id, "name" to it.name, "category" to it.category, "lat" to it.lat, "lon" to it.lon) }
            .toList()

    /** 黒板に載った、このアプリのドメイン型だけを送る */
    private fun objectMessage(value: Any?): Map<String, Any?>? =
        value?.takeIf { it.javaClass.packageName.startsWith("com.example.mapconcierge") }
            ?.let { msg("object", "kind" to it.javaClass.simpleName, "value" to it) }

    fun send(payload: Map<String, Any?>) {
        if (closed) return
        try {
            val data = payload + ("t" to System.currentTimeMillis() - startedAt)
            emitter.send(SseEmitter.event().name("agent").data(mapper.writeValueAsString(data)))
        } catch (e: Exception) {
            closed = true
            log.debug("SSE の送信に失敗 (クライアント切断?): {}", e.toString())
        }
    }

    companion object {
        private val ID_PATTERN = Regex("\"id\"\\s*:\\s*\"([^\"]+)\"")

        fun msg(type: String, vararg fields: Pair<String, Any?>): Map<String, Any?> =
            linkedMapOf<String, Any?>("type" to type).apply { putAll(fields) }

        /** com.example...MapConciergeAgent.pickSpots → pickSpots */
        fun String?.shortName(): String = this.orEmpty().substringAfterLast('.')
    }
}
