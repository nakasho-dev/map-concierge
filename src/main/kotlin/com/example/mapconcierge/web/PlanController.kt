package com.example.mapconcierge.web

import com.embabel.agent.api.invocation.AgentInvocation
import com.embabel.agent.api.invocation.build
import com.embabel.agent.core.AgentPlatform
import com.embabel.agent.core.AgentProcess
import com.embabel.agent.core.AgentProcessStatusCode
import com.embabel.agent.core.ProcessOptions
import com.embabel.agent.domain.io.UserInput
import com.example.mapconcierge.domain.MapPlan
import com.example.mapconcierge.foundry.FoundryProperties
import com.example.mapconcierge.geo.SpotRepository
import com.example.mapconcierge.web.AgentEventRelay.Companion.msg
import com.example.mapconcierge.web.AgentEventRelay.Companion.shortName
import org.slf4j.LoggerFactory
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter
import tools.jackson.databind.ObjectMapper

@RestController
class PlanController(
    private val agentPlatform: AgentPlatform,
    private val spots: SpotRepository,
    private val foundry: FoundryProperties,
    private val mapper: ObjectMapper,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @GetMapping("/api/meta")
    fun meta(): Map<String, Any?> = mapOf(
        "provider" to foundry.providerLabel,
        "deployment" to foundry.deployment,
        "spotCount" to spots.size,
        "center" to spots.center,
        "bbox" to spots.bbox,
        "attribution" to spots.attribution,
        "agents" to agentPlatform.agents().map { it.name },
    )

    /**
     * 依頼文を受け取り、エージェントの実行過程と結果を SSE で返す。
     * EventSource から呼べるよう GET にしている。
     */
    @GetMapping("/api/plan/stream", produces = ["text/event-stream"])
    fun stream(@RequestParam q: String): SseEmitter {
        val emitter = SseEmitter(180_000L)
        val relay = AgentEventRelay(emitter, mapper, spots)
        relay.send(msg("accepted", "query" to q, "provider" to foundry.providerLabel, "model" to foundry.deployment))
        val started = System.currentTimeMillis()

        // ゴールの型 (MapPlan) を指定するだけで、それを作れるエージェントが選ばれる
        AgentInvocation.builder(agentPlatform)
            .options(ProcessOptions.DEFAULT.withListener(relay))
            .build<MapPlan>()
            .runAsync(UserInput(q))
            .whenComplete { process, ex ->
                try {
                    relay.send(
                        when {
                            ex != null -> {
                                log.warn("エージェントの実行に失敗", ex)
                                msg("error", "message" to ex.rootMessage())
                            }
                            process.status == AgentProcessStatusCode.COMPLETED ->
                                result(process, System.currentTimeMillis() - started)
                            else -> msg("error", "message" to "status=${process.status} ${process.failureInfo}")
                        },
                    )
                } finally {
                    emitter.complete()
                }
            }
        return emitter
    }

    private fun result(process: AgentProcess, elapsedMs: Long): Map<String, Any?> {
        val usage = process.usage()
        return msg(
            "result",
            "plan" to process.last(MapPlan::class.java),
            "elapsedMs" to elapsedMs,
            "llmCalls" to process.llmInvocationCount(),
            "promptTokens" to usage.promptTokens,
            "completionTokens" to usage.completionTokens,
            "costUsd" to process.cost(),
            "models" to process.modelsUsed().map { "${it.provider} / ${it.name}" },
            "history" to process.history.map { it.actionName.shortName() },
        )
    }

    private fun Throwable.rootMessage(): String {
        var c: Throwable = this
        while (c.cause != null && c.cause !== c) c = c.cause!!
        return "${c.javaClass.simpleName}: ${c.message}"
    }
}
