package com.example.mapconcierge.foundry

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Microsoft Foundry への接続設定。
 *
 * @property baseUrl OpenAI v1 互換エンドポイント。例: https://my-resource.openai.azure.com/openai/v1
 * @property apiKey Foundry の API キー (または Entra ID のアクセストークン)
 * @property deployment Foundry 上のデプロイ名。リクエストの model フィールドに入る
 * @property api chat-completions (既定) か responses
 * @property reasoningEffort GPT-5 系の reasoning_effort (minimal / none / low ...)。空なら送らない
 * @property reasoningModel auto / true / false。true なら temperature 等を送らない (GPT-5 系の制約)
 * @property providerLabel 画面とログに出すプロバイダー名
 */
@ConfigurationProperties("foundry")
data class FoundryProperties(
    val baseUrl: String? = null,
    val apiKey: String? = null,
    val deployment: String = "gpt-5-mini",
    val api: String = "chat-completions",
    val reasoningEffort: String? = null,
    val reasoningModel: String = "auto",
    val providerLabel: String = "Microsoft Foundry",
    val inputUsdPer1m: Double = 0.25,
    val outputUsdPer1m: Double = 2.0,
) {
    val isReasoningModel: Boolean
        get() = when (reasoningModel.lowercase()) {
            "true" -> true
            "false" -> false
            else -> deployment.lowercase().let { it.startsWith("gpt-5") || it.startsWith("gpt-6") || it.matches(Regex("^o\\d.*")) }
        }

    val useResponsesApi: Boolean get() = api.equals("responses", ignoreCase = true)
}
