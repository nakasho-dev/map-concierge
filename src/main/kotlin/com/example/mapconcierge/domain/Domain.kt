package com.example.mapconcierge.domain

import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonPropertyDescription

// エージェントのアクション間を流れる型。
// embabel は Kotlin の非 null 型を LLM 向け JSON スキーマの required に反映するので、
// 「LLM に必ず埋めてほしい項目」は非 null、「なくてもよい項目」は ? を付けて宣言する。
// 型に合わない JSON が返ると Jackson の DatabindException になり、embabel が LLM 呼び出しをやり直す。

/** スポットのカテゴリ。LLM 向けスキーマでは enum として選択肢が提示される */
@Suppress("EnumEntryName")
enum class Category {
    museum, gallery, zoo, aquarium, attraction, viewpoint,
    park, garden, temple, shrine, historic,
    cafe, restaurant, sweets, shopping;

    companion object {
        /** "Museum" のような大文字小文字の揺れは受け入れる */
        @JvmStatic
        @JsonCreator
        fun of(value: String): Category = entries.first { it.name.equals(value.trim(), ignoreCase = true) }
    }
}

/** 地図の雰囲気 (= MapLibre のスタイル) */
@Suppress("EnumEntryName")
enum class Mood {
    day, night, calm;

    companion object {
        @JvmStatic
        @JsonCreator
        fun of(value: String): Mood = entries.first { it.name.equals(value.trim(), ignoreCase = true) }
    }
}

/** ユーザーの自然文を構造化した依頼 (LLM が作る) */
data class TripRequest(
    @get:JsonPropertyDescription("出発地点。既知エリア一覧にある駅名、または有名なランドマーク名")
    val area: String,
    @get:JsonPropertyDescription("使える時間 (分)。指定がなければ 180")
    val durationMinutes: Int = 180,
    @get:JsonPropertyDescription("行きたい場所のカテゴリを 2〜4 個")
    val interests: List<Category>,
    @get:JsonPropertyDescription("名前で探したいキーワード (例: パンダ, 五重塔, 和菓子)。なければ空配列")
    val keywords: List<String> = emptyList(),
    @get:JsonPropertyDescription("同行者や条件 (例: 子ども連れ, 一人, カップル)")
    val companions: String? = null,
    @get:JsonPropertyDescription("屋内を優先するなら true (雨・暑さ・寒さ・子ども連れなど)")
    val preferIndoor: Boolean = false,
    @get:JsonPropertyDescription("地図の雰囲気。day = 昼の観光, night = 夜・夜景, calm = 落ち着いた散策")
    val mood: Mood = Mood.day,
    @get:JsonPropertyDescription("依頼内容を日本語一文で要約")
    val summary: String,
)

/** 出発地点 (コードが地名辞書から引く。LLM に座標は作らせない) */
data class StartPoint(val name: String, val lat: Double, val lon: Double, val matchedBy: String)

/** 出発地点の現在の天気 (Open-Meteo から取得) */
data class Weather(
    val summary: String,
    val temperatureC: Double?,
    val precipitationMm: Double?,
    val rainy: Boolean,
    val source: String,
) {
    fun forPrompt(): String =
        summary + (temperatureC?.let { " / 気温 %.0f℃".format(it) } ?: "") +
            (if (rainy) " (雨天のため屋内中心が望ましい)" else "")
}

/** ツールで検索した候補から LLM が選んだ立ち寄り先 */
data class SpotSelection(
    @get:JsonPropertyDescription("立ち寄り先 (3〜5 件)。spotId は必ずツールが返した id を使う")
    val picks: List<Pick>,
    @get:JsonPropertyDescription("選び方の方針を一文で")
    val strategy: String? = null,
) {
    data class Pick(
        @get:JsonPropertyDescription("ツールが返したスポットの id (例: n123456, w98765)")
        val spotId: String,
        @get:JsonPropertyDescription("選んだ理由 (40 字以内)")
        val reason: String,
        @get:JsonPropertyDescription("滞在時間 (分)")
        val stayMinutes: Int,
    )
}

/** 立ち寄り順と徒歩ルート (コードが計算する) */
data class Route(
    val stops: List<Stop>,
    /** [lon, lat] の列 */
    val path: List<List<Double>>,
    val distanceKm: Double,
    val walkMinutes: Int,
    val totalMinutes: Int,
    val routing: String,
    val dropped: List<String>,
) {
    data class Stop(
        val order: Int,
        val spotId: String,
        val name: String,
        val category: String,
        val lat: Double,
        val lon: Double,
        val indoor: Boolean,
        val reason: String,
        val stayMinutes: Int,
        val walkMinutesFromPrev: Int,
    )
}

/** LLM が書くガイド文。座標や順番は持たせない */
data class GuideText(
    @get:JsonPropertyDescription("プランのタイトル (20 字以内)")
    val title: String,
    @get:JsonPropertyDescription("導入文 (80 字以内)")
    val intro: String,
    @get:JsonPropertyDescription("地図の配色テーマ")
    val theme: Mood,
    @get:JsonPropertyDescription("立ち寄り先ごとのひとこと案内。spotId は入力の spotId をそのまま使う")
    val notes: List<StopNote>,
    @get:JsonPropertyDescription("締めのひとこと (40 字以内)")
    val closing: String? = null,
) {
    data class StopNote(
        val spotId: String,
        @get:JsonPropertyDescription("案内文 (60 字以内)")
        val note: String,
    )
}

/** ゴール: フロントエンド (MapLibre) がそのまま描画できるプラン */
data class MapPlan(
    val title: String,
    val intro: String,
    val theme: Mood,
    val start: StartPoint,
    val weather: Weather,
    val stops: List<GuidedStop>,
    val path: List<List<Double>>,
    val distanceKm: Double,
    val walkMinutes: Int,
    val totalMinutes: Int,
    val routing: String,
    val closing: String?,
) {
    data class GuidedStop(
        val order: Int,
        val spotId: String,
        val name: String,
        val category: String,
        val lat: Double,
        val lon: Double,
        val stayMinutes: Int,
        val walkMinutesFromPrev: Int,
        val reason: String,
        val note: String,
    )
}
