package com.example.mapconcierge.geo

import org.springframework.core.io.ClassPathResource
import org.springframework.stereotype.Component
import tools.jackson.module.kotlin.readValue
import kotlin.math.roundToInt

/** OpenStreetMap から取得した地点 */
data class Spot(
    val id: String,
    val name: String,
    val nameEn: String? = null,
    val category: String,
    val lat: Double,
    val lon: Double,
    val indoor: Boolean = false,
    val info: String? = null,
    val notable: Boolean = false,
) {
    /** 地名辞書用 (スポット検索の対象外) */
    val isGazetteerOnly: Boolean get() = category == "station" || category == "place"
}

/** data/spots.json の形 */
private data class SpotData(
    val attribution: String = "© OpenStreetMap contributors",
    val bbox: List<Double>,
    val center: List<Double>,
    val spots: List<Spot>,
)

/**
 * 同梱した OpenStreetMap のスナップショット (data/spots.json) に対する検索。
 * LT 本番で外部 API の混雑に左右されないよう、地点検索はローカルで行う。
 */
@Component
class SpotRepository {

    data class Located(val name: String, val lat: Double, val lon: Double, val matchedBy: String)

    data class Hit(val spot: Spot, val distanceM: Int)

    private val data: SpotData = ClassPathResource("data/spots.json").inputStream.use { json.readValue(it) }
    private val byId: Map<String, Spot> = data.spots.associateBy { it.id }

    val size: Int get() = data.spots.size
    val center: List<Double> get() = data.center
    val bbox: List<Double> get() = data.bbox
    val attribution: String get() = data.attribution

    fun byId(id: String): Spot? = byId[id]

    /** LLM に渡す「このデモで扱えるエリア名」(駅名) */
    fun knownAreas(): List<String> = data.spots
        .filter { it.category == "station" }
        .map { it.name.replace(Regex("〈.*〉"), "") }
        .distinct()
        .sorted()

    /** 地名・駅名・ランドマーク名から出発地点を引く。見つからなければ上野駅 */
    fun locate(area: String?): Located {
        val q = normalize(area)
        if (q.isNotEmpty()) {
            for (cat in listOf("station", "place")) {
                data.spots.firstOrNull { it.category == cat && normalize(it.name) == q }?.let {
                    return Located(it.name + if (cat == "station") "駅" else "", it.lat, it.lon, cat)
                }
            }
            data.spots.firstOrNull { !it.isGazetteerOnly && it.notable && q in normalize(it.name) }?.let {
                return Located(it.name, it.lat, it.lon, "landmark")
            }
            data.spots.firstOrNull { it.isGazetteerOnly && q in normalize(it.name) }?.let {
                return Located(it.name, it.lat, it.lon, it.category)
            }
        }
        return Located("上野駅", 35.71379, 139.77712, "fallback")
    }

    /** カテゴリで周辺検索。近い順、ただし有名な場所 (Wikidata あり) は少し優先 */
    fun searchNear(lat: Double, lon: Double, category: String, radiusM: Int, indoorOnly: Boolean, limit: Int): List<Hit> =
        rank(lat, lon, radiusM, limit) { it.category == category && (!indoorOnly || it.indoor) }

    /** 名前のキーワードで検索 */
    fun searchKeyword(lat: Double, lon: Double, keyword: String, radiusM: Int, limit: Int): List<Hit> {
        val q = normalize(keyword)
        if (q.isEmpty()) return emptyList()
        return rank(lat, lon, radiusM, limit) { s ->
            q in normalize(s.name) || q in normalize(s.nameEn) || q in normalize(s.info)
        }
    }

    private fun rank(lat: Double, lon: Double, radiusM: Int, limit: Int, filter: (Spot) -> Boolean): List<Hit> {
        val radius = radiusM.coerceIn(200, 5000)
        val seenNames = mutableSetOf<String>()
        return data.spots.asSequence()
            .filter { !it.isGazetteerOnly && filter(it) }
            .map { Hit(it, Geo.distanceMeters(lat, lon, it.lat, it.lon).roundToInt()) }
            .filter { it.distanceM <= radius }
            .sortedBy { it.distanceM * if (it.spot.notable) 0.5 else 1.0 }
            .filter { seenNames.add(it.spot.name) }
            .take(limit)
            .toList()
    }

    private fun normalize(s: String?): String =
        s.orEmpty().trim().removeSuffix("駅").replace(Regex("[\\s　]"), "").lowercase()
}
