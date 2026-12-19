package com.example.mapconcierge.agent

import com.embabel.agent.api.annotation.LlmTool
import com.example.mapconcierge.domain.Category
import com.example.mapconcierge.domain.StartPoint
import com.example.mapconcierge.geo.SpotRepository

/**
 * LLM に渡すツール。検索結果は実在する OSM の地点だけで、
 * LLM はここで返った id の中から選ぶ (= 地図上の座標を LLM が作らない)。
 */
class SpotTools(private val repository: SpotRepository, private val start: StartPoint) {

    /** LLM に返す検索結果 (座標は返さず距離だけ) */
    data class SpotHit(
        val id: String,
        val name: String,
        val category: String,
        val distanceM: Int,
        val indoor: Boolean,
        val notable: Boolean,
        val info: String?,
    )

    @LlmTool(description = "出発地点の周辺から、カテゴリを指定してスポットを検索する。近い順 (有名な場所を優先) に最大10件。")
    fun searchSpots(
        @LlmTool.Param(description = "スポットのカテゴリ") category: Category,
        @LlmTool.Param(description = "検索半径 (メートル)。目安は 800〜2000") radiusMeters: Int,
        @LlmTool.Param(description = "屋内のスポットだけに絞るなら true") indoorOnly: Boolean,
    ): List<SpotHit> =
        repository.searchNear(start.lat, start.lon, category.name, radiusMeters, indoorOnly, 10).map(::toHit)

    @LlmTool(description = "スポット名のキーワードで検索する (例: 博物館, パンダ, 五重塔, 和菓子)。近い順に最大8件。")
    fun searchByKeyword(
        @LlmTool.Param(description = "名前に含まれるキーワード") keyword: String,
        @LlmTool.Param(description = "検索半径 (メートル)。目安は 800〜3000") radiusMeters: Int,
    ): List<SpotHit> =
        repository.searchKeyword(start.lat, start.lon, keyword, radiusMeters, 8).map(::toHit)

    private fun toHit(h: SpotRepository.Hit) = with(h.spot) {
        SpotHit(id, name, category, h.distanceM, indoor, notable, info)
    }
}
