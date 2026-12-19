package com.example.mapconcierge

import com.example.mapconcierge.agent.MapConciergeAgent
import com.example.mapconcierge.domain.Category
import com.example.mapconcierge.domain.Mood
import com.example.mapconcierge.domain.SpotSelection
import com.example.mapconcierge.domain.TripRequest
import com.example.mapconcierge.foundry.FoundryProperties
import com.example.mapconcierge.geo.SpotRepository
import com.example.mapconcierge.geo.WalkingRouter
import com.example.mapconcierge.geo.WeatherClient
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import tools.jackson.databind.DatabindException
import tools.jackson.module.kotlin.jacksonObjectMapper
import tools.jackson.module.kotlin.readValue

/**
 * LLM を使わないアクション (地名辞書・ルート計算) と、LLM 出力の型変換は普通のユニットテストで確かめられる。
 */
class CodeActionsTest {

    companion object {
        private val spots = SpotRepository()
        private val agent = MapConciergeAgent(
            spots = spots,
            weatherClient = WeatherClient("rain"),
            router = WalkingRouter(valhallaEnabled = false, valhallaUrl = "http://localhost"),
            foundry = FoundryProperties(baseUrl = "http://localhost", apiKey = "k", reasoningEffort = "low"),
        )

        private fun trip(area: String, minutes: Int = 180) =
            TripRequest(area = area, durationMinutes = minutes, interests = listOf(Category.museum), summary = "test")

        private fun idOf(name: String): String {
            val ueno = agent.locateStart(trip("上野"))
            return spots.searchKeyword(ueno.lat, ueno.lon, name, 5000, 10)
                .first { it.spot.name == name && it.spot.category != "historic" }
                .spot.id
        }
    }

    @Test
    fun `駅名とランドマークから出発地点を引ける`() {
        assertThat(agent.locateStart(trip("上野駅")).matchedBy).isEqualTo("station")
        assertThat(agent.locateStart(trip("東京スカイツリー")).name).contains("スカイツリー")
        assertThat(agent.locateStart(trip("渋谷")).matchedBy).isEqualTo("fallback")
    }

    @Test
    fun `上野の近くで有名な博物館が見つかる`() {
        val ueno = agent.locateStart(trip("上野"))
        val names = spots.searchNear(ueno.lat, ueno.lon, "museum", 1500, true, 10).map { it.spot.name }
        assertThat(names).contains("東京国立博物館", "国立科学博物館")
    }

    @Test
    fun `最近傍順に並べ、時間に収まらない立ち寄り先は後ろから外す`() {
        val ueno = agent.locateStart(trip("上野"))
        val selection = SpotSelection(
            picks = listOf(
                SpotSelection.Pick(idOf("浅草寺"), "", 40),
                SpotSelection.Pick(idOf("東京国立博物館"), "", 60),
                SpotSelection.Pick(idOf("国立科学博物館"), "", 60),
            ),
        )

        val route = agent.planRoute(selection, ueno, trip("上野", 600))
        assertThat(route.stops.map { it.name })
            .containsExactly("国立科学博物館", "東京国立博物館", "浅草寺")
        assertThat(route.path).hasSize(4)

        val shortTrip = agent.planRoute(selection, ueno, trip("上野", 90))
        assertThat(shortTrip.stops).hasSize(2)
        assertThat(shortTrip.dropped).containsExactly("浅草寺")
    }

    @Test
    fun `LLM の JSON は Kotlin の型で受け、合わない値は例外になる (embabel が再試行する)`() {
        val mapper = jacksonObjectMapper()
        val trip = mapper.readValue<TripRequest>(
            """{"area":"上野","interests":["Museum","cafe"],"mood":"NIGHT","summary":"夜の上野"}""",
        )
        assertThat(trip.interests).containsExactly(Category.museum, Category.cafe)
        assertThat(trip.mood).isEqualTo(Mood.night)
        assertThat(trip.durationMinutes).isEqualTo(180)
        assertThat(trip.keywords).isEmpty()
        assertThat(trip.companions).isNull()

        assertThatThrownBy { mapper.readValue<TripRequest>("""{"area":"上野","interests":["温泉"],"summary":"x"}""") }
            .isInstanceOf(DatabindException::class.java)
        assertThatThrownBy { mapper.readValue<TripRequest>("""{"area":"上野","interests":["museum"]}""") }
            .isInstanceOf(DatabindException::class.java)
    }
}
