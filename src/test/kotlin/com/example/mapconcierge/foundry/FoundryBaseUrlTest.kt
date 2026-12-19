package com.example.mapconcierge.foundry

import com.example.mapconcierge.foundry.FoundryModelsConfig.Companion.normalizeBaseUrl
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class FoundryBaseUrlTest {

    @Test
    fun `ポータルからコピーした URL を openai v1 にそろえる`() {
        val v1 = "https://example.services.ai.azure.com/openai/v1"
        assertThat(normalizeBaseUrl(v1)).isEqualTo(v1)
        assertThat(normalizeBaseUrl("$v1/")).isEqualTo(v1)
        assertThat(normalizeBaseUrl("$v1/responses")).isEqualTo(v1)
        assertThat(normalizeBaseUrl("$v1/chat/completions")).isEqualTo(v1)
        assertThat(normalizeBaseUrl("https://example.openai.azure.com/openai/deployments/gpt-5-mini/chat/completions?api-version=2025-01-01-preview"))
            .isEqualTo("https://example.openai.azure.com/openai/v1")
        assertThat(normalizeBaseUrl("https://example.openai.azure.com/")).isEqualTo("https://example.openai.azure.com/openai/v1")
    }

    @Test
    fun `Azure 以外の URL はそのまま`() {
        assertThat(normalizeBaseUrl("http://localhost:4010/v1")).isEqualTo("http://localhost:4010/v1")
    }
}
