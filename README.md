# Map Concierge — embabel × MapLibre × Microsoft Foundry

5 分 LT 用のデモです (Kotlin)。自然文で依頼すると、embabel のエージェントが Microsoft Foundry の LLM を使って
**実在するスポットと徒歩ルート**を組み立て、MapLibre の地図にリアルタイムで描きます。

> 「雨の上野で、子どもと3時間。博物館とパンダが見たい」
> → 依頼を構造化 → 出発地を特定 → 天気を確認 → ツールでスポット検索・選定 → 順番と徒歩ルート → ガイド文 → 地図

## このデモで伝えること

| | ポイント |
|---|---|
| **embabel** | `@Action` の「引数の型 → 戻り値の型」だけを書けば、GOAP プランナーが実行順を計画する。順番はコードに書かない |
| **Kotlin の型 = LLM との契約** | 非 null の項目は LLM に渡す JSON スキーマで required、`?` 付きは省略可、enum は選択肢になる。型に合わない JSON が返ると embabel が LLM 呼び出しをやり直す |
| **LLM とコードの分担** | LLM は「理解する・選ぶ・文章を書く」だけ。座標・順番・距離・時間はコードが持つので、ピンが海に落ちない |
| **Microsoft Foundry** | OpenAI v1 互換エンドポイント (`/openai/v1`) に、embabel の `OpenAiCompatibleModelFactory` でつなぐ。設定クラス 1 つ |
| **MapLibre** | エージェントの実行イベントを SSE で受け、候補の点 → ルート → 配色テーマ切り替えを順に描く |

## 構成

```
ブラウザ (MapLibre GL JS 6)                 Spring Boot 4 + embabel 1.5 (Kotlin)
┌──────────────────────────┐  EventSource   ┌──────────────────────────────────────────────┐
│ 入力 / プランカード        │ ─────────────▶ │ PlanController  (SSE)                         │
│ 地図: 候補点・ルート・ピン  │ ◀───────────── │   └ AgentEventRelay: embabel のイベントを中継 │
│ GOAP ステップ / イベントログ │  plan, action, │ MapConciergeAgent (@Agent)                    │
└──────────────────────────┘  tool, object,  │   understandRequest  [LLM]  UserInput→TripRequest
                              result         │   locateStart        [code] TripRequest→StartPoint
                                             │   checkWeather       [API]  StartPoint→Weather
                                             │   pickSpots     [LLM+tools] …→SpotSelection
                                             │   planRoute          [code] …→Route
                                             │   writeGuide (goal)  [LLM]  …→MapPlan
                                             └───────┬──────────────┬───────────┬──────────┘
                                                     │              │           │
                                   Microsoft Foundry ┘   Open-Meteo ┘  Valhalla ┘ (徒歩ルート)
                                   /openai/v1 (GPT-5 系)  (天気)         FOSSGIS 公開サーバー
```

スポット検索は、OpenStreetMap から取得して同梱したスナップショット (`src/main/resources/data/spots.json`、
上野・浅草・谷根千・秋葉原・押上の約 5,000 件) に対して行います。LT 本番で外部の検索 API に左右されないためです。

## 必要なもの

- JDK 21 以上 (Maven と Kotlin のインストールは不要。同梱の `./mvnw` がビルド時に取得します)
- Microsoft Foundry の GPT-5 系モデルのデプロイ (推奨: `gpt-5-mini`)
- (任意) Node.js 18 以上 … オフラインのモック LLM を使うときだけ

## Microsoft Foundry の準備

1. [Microsoft Foundry ポータル](https://ai.azure.com) でリソース (プロジェクト) を用意し、モデルをデプロイします。
   推奨は `gpt-5-mini`。デプロイ名を控えます。
2. エンドポイントを OpenAI v1 互換の形にします (末尾は `/openai/v1`)。
   - `https://<リソース名>.openai.azure.com/openai/v1`
   - または `https://<リソース名>.services.ai.azure.com/openai/v1`
3. API キーを控えます。
4. 環境変数を設定します。

```bash
export FOUNDRY_BASE_URL="https://<リソース名>.openai.azure.com/openai/v1"
export FOUNDRY_API_KEY="<Foundry の API キー>"
export FOUNDRY_DEPLOYMENT="gpt-5-mini"
export FOUNDRY_REASONING_EFFORT="minimal"
```

環境変数の代わりに、`foundry.local.yml.example` を `foundry.local.yml` にコピーして値を書いてもかまいません
(起動時に自動で読み込みます。キーが入るので `.gitignore` 済み。共有しないでください)。

`FOUNDRY_REASONING_EFFORT` は速さに直結します。gpt-5-mini なら `minimal`、GPT-5.1 以降なら `none` が最速です。

キーを使わない場合は、Entra ID のアクセストークンをキーの代わりに渡せます
(リソースに「Cognitive Services OpenAI User」ロールが必要。トークンは 1 時間ほどで失効します)。

```bash
export FOUNDRY_API_KEY="$(az account get-access-token --resource https://cognitiveservices.azure.com --query accessToken -o tsv)"
```

## 起動

```bash
./mvnw spring-boot:run
```

ブラウザで http://localhost:8080 を開き、左上のプリセットを押すか、依頼文を入力して「プランを作る」を押します。
左のバッジに `Microsoft Foundry · <デプロイ名>` が表示されていれば Foundry に接続しています。

## オフラインで試す (モック LLM)

Foundry に接続せずに画面と流れを確認するためのモードです。`mock-llm/server.mjs` は OpenAI 互換 API を真似た
ルールベースのサーバーで、**本物の LLM ではありません**。画面のバッジは `Mock LLM (offline)` になります。

```bash
node mock-llm/server.mjs
```

```bash
./mvnw spring-boot:run -Dspring-boot.run.profiles=mock
```

LT 当日に回線が落ちたときのバックアップにも使えます。その場合はモックであることを口頭でも伝えてください。

## 設定

| 環境変数 | 既定値 | 内容 |
|---|---|---|
| `FOUNDRY_BASE_URL` | (必須) | `https://<resource>.openai.azure.com/openai/v1` |
| `FOUNDRY_API_KEY` | (必須) | API キー、または Entra ID のアクセストークン |
| `FOUNDRY_DEPLOYMENT` | `gpt-5-mini` | デプロイ名 (リクエストの `model` に入る) |
| `FOUNDRY_REASONING_EFFORT` | `low` | GPT-5 系の `reasoning_effort`。空にすると送らない |
| `FOUNDRY_REASONING_MODEL` | `auto` | `true` で temperature などを送らない。`auto` はデプロイ名で判定 |
| `FOUNDRY_API` | `chat-completions` | `responses` で Responses API を使う (GPT-5.6 以降など向け) |
| `DEMO_WEATHER` | (空) | `rain` / `sunny` で天気を固定。空なら Open-Meteo の実際の天気 |
| `DEMO_VALHALLA` | `true` | `false` で徒歩ルートを直線にする (外部通信なし) |
| `PORT` | `8080` | サーバーのポート |

## LT 当日のチェックリスト

- [ ] 開始前に 1 回プリセットを実行して、JVM と Foundry への接続を温めておく
- [ ] プロジェクターの解像度 (1280×720 で表示を確認済み) とブラウザのズームを 100% にする
- [ ] 雨のストーリーで話すなら `DEMO_WEATHER=rain` で天気を固定する
- [ ] 回線が不安なら、テザリングを用意。最悪はモックに切り替える (`-Dspring-boot.run.profiles=mock`)
- [ ] Foundry のデプロイのレート制限 (TPM) に余裕があるか確認する

## トラブルシュート

| 症状 | 確認すること |
|---|---|
| 404 | `FOUNDRY_BASE_URL` の末尾が `/openai/v1` になっているか |
| 401 | キーが正しいか。トークン認証ならロールと有効期限 |
| `model ... does not exist` | `FOUNDRY_DEPLOYMENT` がデプロイ名と一致しているか |
| `Unsupported parameter: 'temperature'` | `FOUNDRY_REASONING_MODEL=true` を指定 |
| `reasoning_effort` が不正 | モデルが対応する値か (`minimal` は gpt-5 / gpt-5-mini、`none` は GPT-5.1 以降) |
| ツールを使う段階でエラー | `FOUNDRY_API=responses` を試す |
| 遅い | `FOUNDRY_REASONING_EFFORT` を下げる。軽いモデルにする |

## プロジェクト構成

```
src/main/kotlin/com/example/mapconcierge/
  foundry/FoundryModelsConfig.kt     Foundry を embabel の LLM として登録 (ここが連携のすべて)
  agent/MapConciergeAgent.kt         @Agent と 6 つの @Action
  agent/SpotTools.kt                 LLM に渡すツール (@LlmTool)
  domain/Domain.kt                   アクション間を流れる型 (TripRequest, Route, MapPlan …)
  geo/                               スポット検索・天気・徒歩ルート
  web/                               SSE でイベントを中継する REST コントローラー
src/test/kotlin/                     LLM を使わないアクションと、LLM 出力の型変換のテスト
src/main/resources/static/           MapLibre のフロントエンド (ビルド不要)
mock-llm/server.mjs                  オフライン用の OpenAI 互換モック
scripts/fetch_spots.py               スポットデータの再取得 (別エリアにも差し替え可)
docs/LT.md                           5 分 LT の構成と台本
```

別のエリアで動かす場合は、`python3 scripts/fetch_spots.py --bbox 南,西,北,東` でデータを作り直します。

## ライセンス

ソースコードは [MIT ライセンス](LICENSE) です。

ただし、同梱のスポットデータ `src/main/resources/data/spots.json` は OpenStreetMap から作ったデータなので、
MIT ではなく [ODbL 1.0](https://opendatacommons.org/licenses/odbl/1-0/) に従います
(© OpenStreetMap contributors。再配布するときは出典の表示が必要です)。
地図タイルや天気などの外部サービスは、それぞれの利用条件に従ってください (下の「データとクレジット」)。

## データとクレジット

- スポット・地名: © OpenStreetMap contributors (ODbL 1.0)。Overpass API で取得
- 地図タイル: [OpenFreeMap](https://openfreemap.org) (© OpenMapTiles, © OpenStreetMap contributors)
- 天気: [Open-Meteo.com](https://open-meteo.com) (CC BY 4.0)
- 徒歩ルート: [Valhalla](https://github.com/valhalla/valhalla) の FOSSGIS 公開サーバー。公開サーバーなので、大量のリクエストは送らないでください
- 地図描画: [MapLibre GL JS](https://maplibre.org) / エージェント: [embabel](https://github.com/embabel/embabel-agent)
