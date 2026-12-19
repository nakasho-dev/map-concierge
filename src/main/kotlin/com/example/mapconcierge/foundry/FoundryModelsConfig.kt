package com.example.mapconcierge.foundry

import com.embabel.agent.openai.Gpt5ChatOptionsConverter
import com.embabel.agent.openai.OpenAiCompatibleModelFactory
import com.embabel.agent.openai.StandardOpenAiOptionsConverter
import com.embabel.agent.spi.LlmService
import com.embabel.common.ai.model.PricingModel
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * Microsoft Foundry のモデルを embabel の LLM として登録する。
 *
 * Foundry は OpenAI v1 互換の API (`/openai/v1`) を公開しているので、
 * embabel の [OpenAiCompatibleModelFactory] にエンドポイントとキーを渡すだけで使える。
 * 登録した [LlmService] は `embabel.models.default-llm` にデプロイ名を書くと既定 LLM になる。
 */
@Configuration(proxyBeanMethods = false)
class FoundryModelsConfig {

    private val log = LoggerFactory.getLogger(javaClass)

    @Bean
    fun foundryModelFactory(props: FoundryProperties): OpenAiCompatibleModelFactory {
        check(!props.baseUrl.isNullOrBlank() && !props.apiKey.isNullOrBlank()) {
            """
            Microsoft Foundry の接続情報がありません。
            環境変数 FOUNDRY_BASE_URL (例: https://<resource>.openai.azure.com/openai/v1) と
            FOUNDRY_API_KEY を設定してください。オフラインで試す場合は --spring.profiles.active=mock で起動します。
            """.trimIndent()
        }
        val baseUrl = normalizeBaseUrl(props.baseUrl!!)
        if (baseUrl != props.baseUrl) log.warn("FOUNDRY_BASE_URL の末尾を OpenAI v1 互換の形 (…/openai/v1) にそろえました")
        log.info("Microsoft Foundry endpoint: {} / deployment: {} / api: {}", baseUrl, props.deployment, props.api)
        return OpenAiCompatibleModelFactory(baseUrl = baseUrl, apiKey = props.apiKey)
    }

    companion object {
        /**
         * ポータルからコピーした URL を、SDK に渡す `…/openai/v1` の形にそろえる。
         * `…/openai/v1/responses` や `…/openai/deployments/x/chat/completions?api-version=…` のように
         * API のパスまで含めてコピーしても動くようにする。Azure 以外 (モックなど) の URL はそのまま使う。
         */
        fun normalizeBaseUrl(url: String): String {
            val u = url.trim().substringBefore('?').trimEnd('/')
            val i = u.indexOf("/openai/")
            return when {
                i >= 0 -> u.substring(0, i) + "/openai/v1"
                u.endsWith("/openai") -> "$u/v1"
                Regex("^https://[^/]+\\.azure\\.com$").matches(u) -> "$u/openai/v1"
                else -> u
            }
        }
    }

    @Bean
    fun foundryLlm(factory: OpenAiCompatibleModelFactory, props: FoundryProperties): LlmService<*> {
        val pricing = PricingModel.usdPer1MTokens(props.inputUsdPer1m, props.outputUsdPer1m)
        // GPT-5 系 (推論モデル) は temperature / top_p を受け付けず max_completion_tokens を使う
        val converter = if (props.isReasoningModel) Gpt5ChatOptionsConverter else StandardOpenAiOptionsConverter

        return if (props.useResponsesApi) {
            // GPT-5.6 以降など、Chat Completions で関数ツールを受け付けないモデル向け
            factory.openAiResponsesLlm(
                model = props.deployment,
                pricingModel = pricing,
                provider = props.providerLabel,
                optionsConverter = converter,
            )
        } else {
            factory.openAiCompatibleLlm(
                model = props.deployment,
                pricingModel = pricing,
                provider = props.providerLabel,
                knowledgeCutoffDate = null,
                optionsConverter = converter,
                forwardsReasoningEffort = props.isReasoningModel, // reasoning_effort を Foundry に送る
            )
        }
    }
}
