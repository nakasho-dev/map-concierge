package com.example.mapconcierge.geo

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.MediaType
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import org.springframework.web.client.body
import tools.jackson.module.kotlin.readValue
import java.net.http.HttpClient
import java.time.Duration
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 徒歩ルートの線形を作る。
 * - routing.valhalla.enabled=true なら、FOSSGIS が公開している Valhalla (OSM ベース) で道なりの徒歩ルートを取得
 * - 失敗・無効時は直線でつなぎ、距離は迂回係数をかけて見積もる
 */
@Component
class WalkingRouter(
    @Value("\${routing.valhalla.enabled:true}") private val valhallaEnabled: Boolean,
    @Value("\${routing.valhalla.url:https://valhalla1.openstreetmap.de}") valhallaUrl: String,
) {
    /** legs[i] は points[i] → points[i+1] の徒歩距離と時間 */
    data class Leg(val meters: Double, val minutes: Int)

    /** path は [lon, lat] の列 */
    data class Result(val path: List<List<Double>>, val legs: List<Leg>, val routing: String)

    private val log = LoggerFactory.getLogger(javaClass)

    private val http = RestClient.builder()
        .requestFactory(
            JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build())
                .apply { setReadTimeout(Duration.ofSeconds(6)) },
        )
        .baseUrl(valhallaUrl)
        .defaultHeader("User-Agent", "map-concierge-demo/0.1")
        .build()

    private data class ValhallaResponse(val trip: Trip)
    private data class Trip(val legs: List<ValhallaLeg>)
    private data class ValhallaLeg(val shape: String, val summary: Summary)
    private data class Summary(val length: Double, val time: Double)

    /** points は [lon, lat] の配列 */
    fun route(points: List<List<Double>>): Result {
        if (valhallaEnabled && points.size >= 2) {
            runCatching { return valhalla(points) }
                .onFailure { log.warn("Valhalla での経路取得に失敗したので直線で代用します: {}", it.toString()) }
        }
        return straight(points)
    }

    private fun valhalla(points: List<List<Double>>): Result {
        val request = mapOf(
            "locations" to points.map { (lon, lat) -> mapOf("lat" to lat, "lon" to lon) },
            "costing" to "pedestrian",
            "directions_type" to "none",
        )
        val body = http.post()
            .uri("/route")
            .contentType(MediaType.APPLICATION_JSON)
            .body(json.writeValueAsString(request))
            .retrieve()
            .body<String>()!!
        val legs = json.readValue<ValhallaResponse>(body).trip.legs
        return Result(
            path = legs.flatMap { decodePolyline6(it.shape) },
            legs = legs.map { Leg(it.summary.length * 1000, max(1, (it.summary.time / 60).roundToInt())) },
            routing = "valhalla",
        )
    }

    private fun straight(points: List<List<Double>>): Result {
        val legs = points.zipWithNext { (aLon, aLat), (bLon, bLat) ->
            val m = Geo.distanceMeters(aLat, aLon, bLat, bLon) * Geo.DETOUR_FACTOR
            Leg(m, Geo.walkMinutes(m))
        }
        return Result(points, legs, "straight-line")
    }

    companion object {
        /** Valhalla の encoded polyline (精度 1e6) を [lon, lat] 列に戻す */
        fun decodePolyline6(encoded: String): List<List<Double>> {
            val out = mutableListOf<List<Double>>()
            var index = 0
            var lat = 0L
            var lon = 0L
            fun next(): Long {
                var result = 0L
                var shift = 0
                var b: Int
                do {
                    b = encoded[index++].code - 63
                    result = result or ((b and 0x1f).toLong() shl shift)
                    shift += 5
                } while (b >= 0x20)
                return if (result and 1L != 0L) (result shr 1).inv() else result shr 1
            }
            while (index < encoded.length) {
                lat += next()
                lon += next()
                out += listOf(lon / 1e6, lat / 1e6)
            }
            return out
        }
    }
}
