# 5 分 LT: 「LLM に座標を書かせない地図エージェント」— embabel × MapLibre × Microsoft Foundry

## 検討メモ: どんな「AI × 地図」を見せるか

| 案 | 内容 | 5 分 LT 向きか |
|---|---|---|
| A. 自然文で地図の見た目を変える | 「夜っぽく」「公園を強調」→ LLM が MapLibre のスタイル JSON を書き換える | 見た目は派手。ただし 1 回の LLM 呼び出しで終わり、embabel の「計画」「型」の良さが出ない |
| **B. 街歩きプランナー (採用)** | 自然文 → 構造化 → 出発地 → 天気 → ツールでスポット検索 → ルート → ガイド | LLM・コード・外部 API・ツールが混ざった 6 ステップを GOAP が組み立てる様子が見せられる。地図の動きも大きい |
| C. 防災・避難案内 | ハザード情報から避難ルートを案内 | 社会的な意義は大きいが、データの準備と説明に時間がかかり 5 分に収まらない |

B を採用した理由:

- **embabel の差別化ポイント (型駆動の GOAP 計画) が画面で見える**。右パネルに計画が出て、アクションが順に光る
- **地図 × LLM の典型的な失敗 (座標のハルシネーション) への答えになる**。LLM は「選ぶ」「書く」だけで、座標はコードが持つ
- **Foundry の連携が短く説明できる**。OpenAI v1 互換エンドポイント + 設定クラス 1 つ
- 画面上の変化が多く (出発地へ飛ぶ → 候補の点 → ルートが伸びる → ピンが落ちる → テーマ変更)、デモが「待ち時間」にならない

## 当日の構成 (5:00)

| 時間 | 内容 | 画面 |
|---|---|---|
| 0:00–0:25 | つかみ: 「地図アプリに LLM を入れたら、ピンが東京湾に立ちました」 | タイトル |
| 0:25–1:05 | embabel とは: Microsoft JDConf 2026 の基調講演で紹介。使うと嬉しい 4 つ | embabel の紹介 |
| 1:05–1:30 | 構成: embabel / Microsoft Foundry / MapLibre を 1 枚で | 構成図 |
| 1:30–3:20 | **デモ** (1 分 50 秒) | アプリ |
| 3:20–4:35 | コード 3 枚 (各 25 秒): GOAP と型 / Foundry 接続 / 型で LLM を縛り、座標はコードが持つ | コード |
| 4:35–5:00 | まとめ 3 行 | まとめ |

## 台本

### 0:00 つかみ (25 秒)

> 地図アプリに LLM を入れると、まず起きるのが「それっぽい緯度経度」です。ピンが海に立ちます。
> 今日は、LLM に座標を一切書かせずに、自然文から街歩きプランを地図に描くエージェントを、
> embabel と Microsoft Foundry と MapLibre で作った話をします。

### 0:25 embabel とは (40 秒)

> embabel は、Spring の生みの親 Rod Johnson さんがつくっている JVM のエージェントフレームワークです。
> 2026 年 4 月の Microsoft JDConf 2026 では、Rod さんが Microsoft の Bruno Borges さん、Ayan Gupta さんと
> 基調講演「Building the Agentic Future Together」に登壇して、embabel を紹介しました。
> 使うと嬉しいことは 4 つです。

| # | 嬉しいこと | このあと見せる場所 |
|---|---|---|
| 1 | **順番を決めるのは LLM ではない**。GOAP (LLM を使わない計画アルゴリズム) が型からゴールまでの手順を組み立てる。計画が予測でき、説明できる | デモの「GOAP プラン」、コード 1 枚目 |
| 2 | **LLM の出力がそのまま型になる**。Kotlin の data class / Java の record で受け取り、スキーマは型から作られる。合わなければ呼び直す | コード 3 枚目 |
| 3 | **LLM・コード・外部 API を同じ部品で**。どれも `@Action` の関数。ステップごとにモデルも選べる | 構成図、コード 1 枚目 |
| 4 | **Spring と JVM の資産に乗る**。Spring Boot の Bean・設定・テストがそのまま使える。Foundry も設定クラス 1 つ | コード 2 枚目 |

> このあとのデモとコードで、この 4 つを順に見せます。

出典:

- [Building the Agentic Future Together at JDConf 2026](https://techcommunity.microsoft.com/blog/appsonazureblog/building-the-agentic-future-together-at-jdconf-2026/4505367) (Microsoft Tech Community, 2026-03-27): 日程 (2026-04-08〜09、オンライン) と基調講演の登壇者
- [Spring creator unveils Embabel …](https://www.digitaltoday.co.kr/en/view/50857/spring-creator-unveils-embabel-java-ai-agent-framework-to-rival-python-tools) (DigitalToday, 2026-04-25): JDConf で embabel を紹介。GOAP による予測可能性と説明可能性
- [embabel-agent の README](https://github.com/embabel/embabel-agent): 非 LLM の計画、強い型付け、LLM の使い分け、Spring との統合、テスト容易性

### 1:05 構成 (25 秒)

> エージェントは Spring Boot + embabel で、コードは Kotlin です。LLM は Microsoft Foundry にデプロイした GPT-5 系モデル。
> LLM のステップ、普通のコードのステップ、外部 API のステップが、同じ `@Action` として 6 つ並んでいます。
> 地図は OSS の MapLibre で、タイルは OpenFreeMap です。

### 1:30 デモ (1 分 50 秒)

1. プリセット「☔ 雨の上野 × 子ども」を押す
   > 「雨の上野で、子どもと 3 時間。博物館とパンダ」。押した瞬間に、右に**計画**が出ました。
   > 6 ステップ。この順番、コードには書いていません。
2. 「依頼を理解する」(LLM) が終わると `TripRequest` がログに出る
   > 自然文が Kotlin の data class になりました。エリア、時間、カテゴリ、屋内優先。
3. 地図が上野駅に飛び、天気が出る
   > 出発地は地名辞書で、天気は Open-Meteo。ここは LLM じゃなくて普通のコードです。
4. 「スポットを検索して選ぶ」(LLM + ツール) で、地図に色付きの点が増える
   > LLM がツールを呼んで、実在するスポットを検索しています。点が候補。LLM はこの中から選ぶだけ。
5. ルートが伸びてピンが落ちる
   > 順番と徒歩ルートはコード。距離と時間も計算しています。
6. 左にプランカード、右下に統計
   > 所要時間、LLM 呼び出し回数、トークン、コスト。1 回あたりこのくらいです。
7. (時間があれば) 「🌙 浅草で夜デート」
   > 夜デートなら、地図のテーマもダークに切り替わります。

### 3:20 コード (75 秒)

**1 枚目: 順番は型が決める**

```kotlin
@Action fun understandRequest(input: UserInput, ai: Ai): TripRequest                 // LLM
@Action fun locateStart(request: TripRequest): StartPoint                            // コード
@Action fun checkWeather(start: StartPoint): Weather                                 // 外部 API
@Action fun pickSpots(r: TripRequest, s: StartPoint, w: Weather, ai: Ai): SpotSelection  // LLM + ツール
@Action fun planRoute(sel: SpotSelection, s: StartPoint, r: TripRequest): Route      // コード
@AchievesGoal
@Action fun writeGuide(r: TripRequest, s: StartPoint, route: Route, w: Weather, ai: Ai): MapPlan  // LLM
```

> 引数と戻り値の型だけ。`MapPlan` を作れと言うと、GOAP プランナーが逆算して順番を決めます。
> 天気を足したくなったら、アクションを 1 つ足すだけでした。

**2 枚目: Foundry をつなぐのはこれだけ**

```kotlin
@Bean
fun foundryModelFactory(p: FoundryProperties) =
    OpenAiCompatibleModelFactory(baseUrl = p.baseUrl, apiKey = p.apiKey)  // https://<res>.openai.azure.com/openai/v1

@Bean
fun foundryLlm(f: OpenAiCompatibleModelFactory, p: FoundryProperties): LlmService<*> =
    f.openAiCompatibleLlm(
        model = p.deployment, pricingModel = pricing, provider = "Microsoft Foundry", knowledgeCutoffDate = null,
        optionsConverter = Gpt5ChatOptionsConverter,  // GPT-5 系は temperature を送らない
        forwardsReasoningEffort = true,               // reasoning_effort を Foundry に送る
    )
```

> `embabel.models.default-llm` にデプロイ名を書けば、全アクションの既定 LLM が Foundry になります。

**3 枚目: 型で LLM を縛り、座標はコードが持つ**

```kotlin
data class TripRequest(
    val area: String,                // 非 null → LLM に渡す JSON スキーマで required
    val interests: List<Category>,   // enum → 選択肢として提示
    val companions: String? = null,  // ? → 省略してよい
    // ...
)

@LlmTool(description = "出発地点の周辺から、カテゴリを指定してスポットを検索する")
fun searchSpots(category: Category, radiusMeters: Int, indoorOnly: Boolean): List<SpotHit>

// LLM が返した id は、実在するデータで検証してから使う
raw.picks.filter { spots.byId(it.spotId) != null }
```

> Kotlin の非 null と enum が、そのまま LLM への出力の約束になります。型に合わない JSON が返ってきたら、embabel が自動でやり直します。
> そして LLM はツールが返した id から選ぶだけ。座標・順番・距離はコード。だからピンは海に立ちません。

### 4:35 まとめ (25 秒)

1. embabel は **型でアクションをつなぐ**。順番は GOAP が計画し、Kotlin の型は LLM との約束になる
2. **LLM は理解・選択・文章、地図の正しさはコード**。この分担が地図 × AI のコツ
3. Microsoft Foundry は **OpenAI v1 互換**。embabel からは設定クラス 1 つ

## スライド案 (8 枚、上の時間配分と対応)

1. タイトル + つかみ: LLM に座標を書かせない地図エージェント
2. embabel とは: JDConf 2026 の基調講演 + 使うと嬉しい 4 つ (各項目に「このあとどこで見せるか」を添える)
3. 構成図: ブラウザ (MapLibre) ⇄ SSE ⇄ Spring Boot + embabel (Kotlin) ⇄ Foundry / Open-Meteo / Valhalla (嬉しさ ③)
4. デモ
5. コード: 順番は型が決める (嬉しさ ①③)
6. コード: Foundry 接続 (嬉しさ ④)
7. コード: 型で LLM を縛り、座標はコードが持つ (嬉しさ ②)
8. まとめ 3 行 + リポジトリ

## リスクと対策

| リスク | 対策 |
|---|---|
| 会場 Wi-Fi が不安定 | テザリングを用意。最悪はモック LLM に切り替え、口頭でもそう伝える |
| GPT-5 系の応答が遅い | `FOUNDRY_REASONING_EFFORT=minimal` (gpt-5-mini)。開始前に 1 回実行して温める |
| Foundry のレート制限 | デプロイの TPM を確認。リハーサルの連打を避ける |
| 公開 Valhalla が落ちている | 自動で直線ルートに切り替わる。気になるなら `DEMO_VALHALLA=false` |
| 天気がストーリーと合わない | `DEMO_WEATHER=rain` で固定 |
| 地図タイルの読み込みが遅い | 開始前に同じ範囲を一度表示してブラウザキャッシュに載せる |
