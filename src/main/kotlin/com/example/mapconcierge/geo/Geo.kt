package com.example.mapconcierge.geo

import tools.jackson.databind.DeserializationFeature
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.jacksonMapperBuilder
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** 距離計算などのユーティリティ */
object Geo {
    private const val EARTH_RADIUS_M = 6_371_000.0

    /** 徒歩の分速 (m/分)。4.8km/h */
    const val WALK_M_PER_MIN = 80.0

    /** 直線距離から道のり距離を見積もる係数 */
    const val DETOUR_FACTOR = 1.3

    fun distanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2).let { it * it } +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).let { it * it }
        return 2 * EARTH_RADIUS_M * asin(sqrt(a))
    }

    fun walkMinutes(meters: Double): Int = max(1, (meters / WALK_M_PER_MIN).roundToInt())
}

/** 外部 API のレスポンスや同梱データを Kotlin の data class に読み込むための JSON マッパー */
internal val json: JsonMapper = jacksonMapperBuilder()
    .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
    .build()
