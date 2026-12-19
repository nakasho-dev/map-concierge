package com.example.mapconcierge.geo

import com.example.mapconcierge.domain.Weather
import com.fasterxml.jackson.annotation.JsonProperty
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import org.springframework.web.client.body
import tools.jackson.module.kotlin.readValue
import java.net.http.HttpClient
import java.time.Duration

/**
 * Open-Meteo (API キー不要) から現在の天気を取得する。
 * 失敗しても例外にせず「不明」を返すので、エージェントは止まらない。
 * LT で天気を固定したいときは demo.weather-override=rain|sunny を指定する。
 */
@Component
class WeatherClient(@Value("\${demo.weather-override:}") override: String?) {

    private val log = LoggerFactory.getLogger(javaClass)
    private val override = override.orEmpty().trim().lowercase()

    private val http = RestClient.builder()
        .requestFactory(
            JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build())
                .apply { setReadTimeout(Duration.ofSeconds(4)) },
        )
        .baseUrl("https://api.open-meteo.com")
        .build()

    private data class Forecast(val current: Current)

    private data class Current(
        @param:JsonProperty("temperature_2m") val temperature: Double,
        val precipitation: Double,
        @param:JsonProperty("weather_code") val weatherCode: Int,
    )

    fun current(lat: Double, lon: Double): Weather = when (override) {
        "rain" -> Weather("雨 (デモ用に固定)", 9.0, 2.5, rainy = true, source = "override")
        "sunny" -> Weather("晴れ (デモ用に固定)", 15.0, 0.0, rainy = false, source = "override")
        else -> runCatching { fetch(lat, lon) }.getOrElse {
            log.warn("天気の取得に失敗したので「不明」で続行します: {}", it.toString())
            Weather("不明 (取得できませんでした)", null, null, rainy = false, source = "fallback")
        }
    }

    private fun fetch(lat: Double, lon: Double): Weather {
        val body = http.get()
            .uri {
                it.path("/v1/forecast")
                    .queryParam("latitude", lat)
                    .queryParam("longitude", lon)
                    .queryParam("current", "temperature_2m,precipitation,weather_code")
                    .queryParam("timezone", "Asia/Tokyo")
                    .build()
            }
            .retrieve()
            .body<String>()!!
        val c = json.readValue<Forecast>(body).current
        val code = c.weatherCode
        val rainy = c.precipitation > 0.1 || code in 51..67 || code in 71..77 || code in 80..99
        return Weather(describe(code), c.temperature, c.precipitation, rainy, "open-meteo")
    }

    companion object {
        /** WMO weather code → 日本語 */
        fun describe(code: Int): String = when (code) {
            0 -> "快晴"
            1, 2 -> "晴れ"
            3 -> "くもり"
            45, 48 -> "霧"
            in 51..57 -> "霧雨"
            in 61..67 -> "雨"
            in 71..77 -> "雪"
            in 80..82 -> "にわか雨"
            85, 86 -> "にわか雪"
            in 95..99 -> "雷雨"
            else -> "不明"
        }
    }
}
