package com.example.mapconcierge.agent

import com.embabel.agent.api.annotation.AchievesGoal
import com.embabel.agent.api.annotation.Action
import com.embabel.agent.api.annotation.Agent
import com.embabel.agent.api.common.Ai
import com.embabel.agent.api.common.createObject
import com.embabel.agent.domain.io.UserInput
import com.embabel.agent.openai.withOpenAiReasoningEffort
import com.embabel.common.ai.model.LlmOptions
import com.example.mapconcierge.domain.Category
import com.example.mapconcierge.domain.GuideText
import com.example.mapconcierge.domain.MapPlan
import com.example.mapconcierge.domain.Route
import com.example.mapconcierge.domain.SpotSelection
import com.example.mapconcierge.domain.StartPoint
import com.example.mapconcierge.domain.TripRequest
import com.example.mapconcierge.domain.Weather
import com.example.mapconcierge.foundry.FoundryProperties
import com.example.mapconcierge.geo.Geo
import com.example.mapconcierge.geo.Spot
import com.example.mapconcierge.geo.SpotRepository
import com.example.mapconcierge.geo.WalkingRouter
import com.example.mapconcierge.geo.WeatherClient
import kotlin.math.roundToInt

/**
 * 自然文の依頼から、地図に描ける街歩きプランを組み立てるエージェント。
 *
 * アクションの実行順はどこにも書いていない。各メソッドの「引数の型 → 戻り値の型」から、
 * embabel の GOAP プランナーが UserInput → ... → MapPlan への道筋を計画する。
 *
 * ```
 *  UserInput ─[LLM]→ TripRequest ─[code]→ StartPoint ─[API]→ Weather
 *                         │                   │               │
 *                         └──────[LLM + tools]┴───────────────┘→ SpotSelection
 *                                                  ─[code]→ Route ─[LLM]→ MapPlan (goal)
 * ```
 */
@Agent(description = "自然文の依頼から、実在するスポットを使った街歩きプランを地図用に組み立てる")
class MapConciergeAgent(
    private val spots: SpotRepository,
    private val weatherClient: WeatherClient,
    private val router: WalkingRouter,
    private val foundry: FoundryProperties,
) {

    // ---------------------------------------------------------------- LLM: 自然文 → 型

    @Action(description = "依頼文を構造化する")
    fun understandRequest(input: UserInput, ai: Ai): TripRequest = ai.withLlm(llm()).createObject(
        """
        |あなたは東京の街歩きコンシェルジュです。次の依頼を構造化してください。
        |
        |# 依頼
        |${input.content}
        |
        |# このサービスで扱える出発エリア (駅名)
        |${spots.knownAreas().joinToString(", ")}
        |
        |# ルール
        |- area は上の駅名から選ぶ。ランドマーク名 (例: 東京スカイツリー, 浅草寺) が明示されていればそれでもよい
        |- 対象外の地域が指定されたら、雰囲気の近いエリアを選ぶ
        |- interests は 2〜4 個
        |- 雨・子ども連れ・寒い/暑い などは preferIndoor に、夜・夜景・デートなどは mood に反映する
        """.trimMargin(),
    )

    // ---------------------------------------------------------------- code: 地名辞書

    @Action(description = "出発地点を地名辞書から特定する")
    fun locateStart(request: TripRequest): StartPoint =
        spots.locate(request.area).let { StartPoint(it.name, it.lat, it.lon, it.matchedBy) }

    // ---------------------------------------------------------------- 外部 API: 天気

    @Action(description = "出発地点の現在の天気を取得する")
    fun checkWeather(start: StartPoint): Weather = weatherClient.current(start.lat, start.lon)

    // ---------------------------------------------------------------- LLM + ツール: 候補検索と選定

    @Action(description = "ツールで実在スポットを検索し、立ち寄り先を選ぶ")
    fun pickSpots(request: TripRequest, start: StartPoint, weather: Weather, ai: Ai): SpotSelection {
        val indoor = request.preferIndoor || weather.rainy
        val raw = ai.withLlm(llm())
            .withToolObject(SpotTools(spots, start))
            .createObject<SpotSelection>(
                """
                |あなたは街歩きプランナーです。ツールで実在するスポットを検索し、立ち寄り先を 3〜5 件選んでください。
                |
                |# 依頼
                |${request.summary}
                |- 出発地点: ${start.name}
                |- 使える時間: ${request.durationMinutes} 分 (徒歩移動を含む。徒歩は 1km あたり約 15 分)
                |- 興味のあるカテゴリ: ${request.interests.joinToString(", ")}
                |- キーワード: ${request.keywords.ifEmpty { listOf("なし") }.joinToString(", ")}
                |- 同行者・条件: ${request.companions ?: "指定なし"}
                |- 現在の天気: ${weather.forPrompt()}
                |- 屋内を優先: ${if (indoor) "はい" else "いいえ"}
                |
                |# ルール
                |- 必ず searchSpots / searchByKeyword で検索し、返ってきた id だけを spotId に使う。id を推測で作らない
                |- 興味のカテゴリごとに検索する。キーワードがあれば searchByKeyword も使う
                |- 移動が短くなるよう、出発地点から概ね 1.5km 以内を優先する。notable=true は有名な場所
                |- 食事やカフェは 1 件までにする
                |- 滞在時間の合計 + 移動時間が使える時間に収まるように stayMinutes を決める
                """.trimMargin(),
            )
        return validated(raw, request, start, indoor)
    }

    /** LLM の出力をコードで検証する。存在しない id は捨て、足りなければ近場の有名スポットで補う */
    private fun validated(raw: SpotSelection, request: TripRequest, start: StartPoint, indoor: Boolean): SpotSelection {
        val picks = raw.picks
            .filter { spots.byId(it.spotId) != null }
            .distinctBy { it.spotId }
            .map { it.copy(stayMinutes = if (it.stayMinutes > 0) it.stayMinutes.coerceAtMost(120) else 30) }
            .toMutableList()
        if (picks.size < 2) {
            for (category in request.interests.ifEmpty { listOf(Category.museum, Category.park, Category.cafe) }) {
                spots.searchNear(start.lat, start.lon, category.name, 1500, indoor, 1)
                    .filter { hit -> picks.none { it.spotId == hit.spot.id } }
                    .forEach { picks += SpotSelection.Pick(it.spot.id, "近くの定番スポット", 30) }
                if (picks.size >= 3) break
            }
        }
        return SpotSelection(picks.take(5), raw.strategy)
    }

    // ---------------------------------------------------------------- code: 順番と徒歩ルート

    @Action(description = "立ち寄り順と徒歩ルートを計算する")
    fun planRoute(selection: SpotSelection, start: StartPoint, request: TripRequest): Route {
        // 最近傍法で順番を決める
        val ordered = mutableListOf<Pair<SpotSelection.Pick, Spot>>()
        val remaining = selection.picks.map { it to spots.byId(it.spotId)!! }.toMutableList()
        var (lat, lon) = start.lat to start.lon
        while (remaining.isNotEmpty()) {
            val next = remaining.minBy { (_, s) -> Geo.distanceMeters(lat, lon, s.lat, s.lon) }
            remaining -= next
            ordered += next
            lat = next.second.lat
            lon = next.second.lon
        }
        // 時間に収まらなければ後ろから削る (最低 2 か所は残す)
        val dropped = mutableListOf<String>()
        while (ordered.size > 2 && estimateMinutes(start, ordered) > request.durationMinutes * 1.1) {
            dropped += ordered.removeAt(ordered.lastIndex).second.name
        }

        val points = listOf(listOf(start.lon, start.lat)) + ordered.map { (_, s) -> listOf(s.lon, s.lat) }
        val r = router.route(points)

        val stops = ordered.mapIndexed { i, (pick, s) ->
            Route.Stop(
                order = i + 1, spotId = s.id, name = s.name, category = s.category, lat = s.lat, lon = s.lon,
                indoor = s.indoor, reason = pick.reason, stayMinutes = pick.stayMinutes,
                walkMinutesFromPrev = r.legs[i].minutes,
            )
        }
        val walk = r.legs.take(ordered.size).sumOf { it.minutes }
        val km = r.legs.take(ordered.size).sumOf { it.meters } / 1000
        return Route(
            stops = stops,
            path = r.path,
            distanceKm = (km * 10).roundToInt() / 10.0,
            walkMinutes = walk,
            totalMinutes = walk + stops.sumOf { it.stayMinutes },
            routing = r.routing,
            dropped = dropped,
        )
    }

    private fun estimateMinutes(start: StartPoint, ordered: List<Pair<SpotSelection.Pick, Spot>>): Int {
        var (lat, lon) = start.lat to start.lon
        return ordered.sumOf { (pick, s) ->
            val walk = Geo.walkMinutes(Geo.distanceMeters(lat, lon, s.lat, s.lon) * Geo.DETOUR_FACTOR)
            lat = s.lat
            lon = s.lon
            walk + pick.stayMinutes
        }
    }

    // ---------------------------------------------------------------- LLM: 文章だけ書かせて、地図用データに合成

    @AchievesGoal(description = "MapLibre で描画できる街歩きプランを作る")
    @Action(description = "ガイド文を書き、地図用のプランにまとめる")
    fun writeGuide(request: TripRequest, start: StartPoint, route: Route, weather: Weather, ai: Ai): MapPlan {
        val stopsText = route.stops.joinToString("\n") {
            "- spotId=${it.spotId} / ${it.order}. ${it.name} (${it.category}) / 滞在 ${it.stayMinutes} 分" +
                " / 前から徒歩 ${it.walkMinutesFromPrev} 分 / 選んだ理由: ${it.reason}"
        }
        val droppedText = if (route.dropped.isEmpty()) "" else "# 時間の都合で外した候補\n" + route.dropped.joinToString(", ")
        val guide = ai.withLlm(llm()).createObject<GuideText>(
            """
            |あなたは街歩きガイドです。次のルートに、短く楽しい案内文を付けてください。
            |座標や順番は変えず、文章だけを書きます。
            |
            |# 依頼
            |${request.summary} (同行者: ${request.companions ?: "指定なし"})
            |# 出発地点
            |${start.name}
            |# 天気
            |${weather.forPrompt()}
            |# ルート (徒歩 ${route.distanceKm}km / 合計 約 ${route.totalMinutes} 分)
            |$stopsText
            |$droppedText
            |# 地図テーマ
            |依頼の雰囲気に合わせて day / night / calm から選ぶ (希望: ${request.mood})
            """.trimMargin(),
        )

        val notes = guide.notes.associate { it.spotId to it.note }
        return MapPlan(
            title = guide.title,
            intro = guide.intro,
            theme = guide.theme,
            start = start,
            weather = weather,
            stops = route.stops.map {
                MapPlan.GuidedStop(
                    order = it.order, spotId = it.spotId, name = it.name, category = it.category,
                    lat = it.lat, lon = it.lon, stayMinutes = it.stayMinutes,
                    walkMinutesFromPrev = it.walkMinutesFromPrev, reason = it.reason,
                    note = notes[it.spotId] ?: it.reason,
                )
            },
            path = route.path,
            distanceKm = route.distanceKm,
            walkMinutes = route.walkMinutes,
            totalMinutes = route.totalMinutes,
            routing = route.routing,
            closing = guide.closing,
        )
    }

    // ----------------------------------------------------------------

    /** 既定 LLM (= Foundry のデプロイ)。GPT-5 系なら reasoning_effort で速さを調整 */
    private fun llm(): LlmOptions {
        val options = LlmOptions.withDefaultLlm()
        val effort = foundry.reasoningEffort
        return if (foundry.isReasoningModel && !effort.isNullOrBlank()) options.withOpenAiReasoningEffort(effort) else options
    }
}
