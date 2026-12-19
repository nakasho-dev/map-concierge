// OpenAI 互換 (Chat Completions) のモック LLM サーバー。依存ライブラリなし。
//
// 用途:
//   - Foundry に接続せずに、embabel → OpenAI 互換 API → ツール呼び出し の流れを手元で確認する
//   - LT 当日のネットワーク障害に備えたバックアップ (「オフラインモード」と明示して使う)
//
// 起動: node mock-llm/server.mjs   (PORT=4010, MOCK_DELAY_MS=700, MOCK_LOG=requests.jsonl)
//
// 本物の LLM ではありません。プロンプト中の出力スキーマを見て、どのアクションかを判定し、
// 簡単なルールで JSON を返します。ツール呼び出しも OpenAI のプロトコル通りに返します。

import http from 'node:http';
import fs from 'node:fs';

const PORT = Number(process.env.PORT || 4010);
const DELAY = Number(process.env.MOCK_DELAY_MS || 700);
const LOG = process.env.MOCK_LOG;

const CATEGORY_WORDS = [
  [/博物館|ミュージアム|展示/, 'museum'],
  [/美術|アート|ギャラリー/, 'gallery'],
  [/動物|パンダ/, 'zoo'],
  [/水族館/, 'aquarium'],
  [/公園|散歩|散策/, 'park'],
  [/庭園/, 'garden'],
  [/お寺|寺|五重塔/, 'temple'],
  [/神社|お参り/, 'shrine'],
  [/歴史|史跡|レトロ/, 'historic'],
  [/カフェ|コーヒー|休憩/, 'cafe'],
  [/ランチ|ご飯|ごはん|食事|ディナー|グルメ/, 'restaurant'],
  [/甘味|スイーツ|和菓子|おやつ|ケーキ/, 'sweets'],
  [/買い物|ショッピング|お土産/, 'shopping'],
  [/夜景|展望|眺め|スカイツリー/, 'viewpoint'],
  [/遊園地|アトラクション|観光/, 'attraction'],
];
const KEYWORDS = ['パンダ', '五重塔', '和菓子', '国立', '浮世絵', 'スカイツリー', '花やしき', 'アメ横', '雷門'];
const STAY = { museum: 60, gallery: 45, zoo: 75, aquarium: 60, attraction: 40, viewpoint: 40, park: 30, garden: 30,
  temple: 20, shrine: 20, historic: 15, cafe: 30, restaurant: 50, sweets: 20, shopping: 40 };
const NOTE = {
  museum: '展示は見どころを絞って回るのがコツ。館内でゆっくり過ごせます。',
  gallery: '小さな企画展をのぞいて、感性をリフレッシュ。',
  zoo: '人気の動物は午前中が狙い目。ゆっくり歩いて回りましょう。',
  aquarium: '天気に左右されない、ひんやり静かな時間を。',
  attraction: 'このエリアを象徴する場所。写真スポットもお忘れなく。',
  viewpoint: '街を見下ろして、ここまで歩いたルートを振り返ろう。',
  park: '木々の間をのんびり散策。季節の景色を楽しんで。',
  garden: '手入れの行き届いた庭で、ひと息つきましょう。',
  temple: '静かな境内で、街の歴史に思いをはせて。',
  shrine: '小さなお参りで、旅の安全を願って。',
  historic: '足を止めて、案内板の由来を読んでみるのもおすすめ。',
  cafe: '歩き疲れたらここで休憩。温かい飲み物でひと息。',
  restaurant: '地元で愛される一軒で、エネルギー補給。',
  sweets: '甘いもので小休止。お土産にもぴったり。',
  shopping: '気になるお店をのぞいて、お土産探し。',
};

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const textOf = (m) => (typeof m.content === 'string' ? m.content
  : Array.isArray(m.content) ? m.content.map((p) => p.text || '').join('\n') : '');

function detectTask(all) {
  if (/"closing"/.test(all) && /"notes"/.test(all)) return 'guide';
  if (/"picks"/.test(all)) return 'select';
  if (/"durationMinutes"/.test(all)) return 'trip';
  return 'text';
}

function section(text, header) {
  const i = text.indexOf(`# ${header}`);
  if (i < 0) return '';
  const rest = text.slice(i + header.length + 2);
  const end = rest.search(/\n#\s/);
  return (end < 0 ? rest : rest.slice(0, end)).trim();
}

function line(text, label) {
  const m = text.match(new RegExp(`-\\s*${label}:\\s*(.*)`));
  return m ? m[1].trim() : '';
}

// ---- 1. 依頼文 → TripRequest
function tripRequest(prompt) {
  const req = section(prompt, '依頼') || prompt;
  const areas = section(prompt, 'このサービスで扱える出発エリア (駅名)').split(/,\s*/).filter(Boolean)
    .sort((a, b) => b.length - a.length);
  const landmark = ['東京スカイツリー', 'スカイツリー', '浅草寺', '雷門', '上野公園', 'アメ横'].find((w) => req.includes(w));
  const area = areas.find((a) => req.includes(a)) || landmark || '上野';
  let duration = 180;
  const h = req.match(/(\d+(?:\.\d+)?)\s*時間/);
  const mm = req.match(/(\d+)\s*分/);
  if (h) duration = Math.round(Number(h[1]) * 60);
  else if (mm) duration = Number(mm[1]);
  else if (/半日/.test(req)) duration = 240;
  const interests = [];
  for (const [re, cat] of CATEGORY_WORDS) if (re.test(req) && !interests.includes(cat)) interests.push(cat);
  if (interests.length < 2) for (const c of ['museum', 'park', 'cafe']) if (!interests.includes(c) && interests.length < 3) interests.push(c);
  const keywords = KEYWORDS.filter((k) => req.includes(k));
  const companions = /子ども|子供|こども|家族|キッズ/.test(req) ? '子ども連れ'
    : /デート|カップル|二人|ふたり/.test(req) ? 'カップル' : /一人|ひとり/.test(req) ? '一人' : '指定なし';
  const preferIndoor = /雨|子ども|子供|こども|寒|暑/.test(req);
  const mood = /夜|夜景|ナイト|デート/.test(req) ? 'night' : /のんびり|静か|ゆっくり|落ち着/.test(req) ? 'calm' : 'day';
  return {
    area, durationMinutes: duration, interests: interests.slice(0, 4), keywords, companions, preferIndoor, mood,
    summary: `${area}周辺で${Math.round(duration / 6) / 10}時間、${interests.slice(0, 3).join('・')}を楽しむ街歩き`,
  };
}

// ---- 2a. 候補選定: まずツールを呼ぶ
function toolCalls(prompt, tools) {
  const names = (tools || []).map((t) => t.function?.name).filter(Boolean);
  const findTool = (n) => names.find((x) => x === n || x.endsWith(n)) || n;
  const interests = line(prompt, '興味のあるカテゴリ').split(/,\s*/).filter(Boolean);
  const keywords = line(prompt, 'キーワード').split(/,\s*/).filter((k) => k && k !== 'なし');
  const indoor = line(prompt, '屋内を優先') === 'はい';
  const calls = [];
  for (const c of interests.slice(0, 4)) {
    const outdoorOk = ['park', 'garden', 'temple', 'shrine', 'zoo', 'viewpoint', 'historic', 'attraction'].includes(c);
    calls.push({ name: findTool('searchSpots'), args: { category: c, radiusMeters: 1500, indoorOnly: indoor && !outdoorOk } });
  }
  for (const k of keywords.slice(0, 2)) calls.push({ name: findTool('searchByKeyword'), args: { keyword: k, radiusMeters: 2500 } });
  return calls.map((c, i) => ({
    id: `call_${Date.now()}_${i}`, type: 'function',
    function: { name: c.name, arguments: JSON.stringify(c.args) },
  }));
}

// ---- 2b. ツール結果から選ぶ
function selection(messages) {
  const picks = [];
  const seen = new Set();
  for (const m of messages.filter((x) => x.role === 'tool')) {
    let hits = [];
    try { hits = JSON.parse(textOf(m)); } catch { continue; }
    if (!Array.isArray(hits)) hits = hits?.result || [];
    const best = hits.find((h) => h.notable && !seen.has(h.id)) || hits.find((h) => !seen.has(h.id));
    if (!best) continue;
    seen.add(best.id);
    picks.push({
      spotId: best.id,
      reason: `${best.notable ? '定番の' : '近くの'}${best.name}（徒歩約${Math.round(best.distanceM / 80)}分）`,
      stayMinutes: STAY[best.category] || 30,
    });
    if (picks.length >= 4) break;
  }
  return { picks, strategy: '興味のカテゴリごとに、出発地点に近い有名どころを1件ずつ選んだ' };
}

// ---- 3. ガイド文
function guide(prompt) {
  const stops = [...prompt.matchAll(/spotId=(\S+) \/ \d+\. (.+?) \((\w+)\)/g)]
    .map((m) => ({ spotId: m[1], name: m[2], category: m[3] }));
  const start = section(prompt, '出発地点');
  const weather = section(prompt, '天気');
  const wish = (prompt.match(/希望: (\w+)/) || [])[1] || 'day';
  const rainy = /雨/.test(weather);
  return {
    title: `${start.replace(/駅$/, '')}${rainy ? ' 雨の日' : ''}さんぽ`,
    intro: `${start}から歩いて${stops.length}か所。${rainy ? '雨でも楽しめるよう屋内を中心に' : '街の空気を感じながら'}めぐるプランです。`,
    theme: ['day', 'night', 'calm'].includes(wish) ? wish : 'day',
    notes: stops.map((s) => ({ spotId: s.spotId, note: NOTE[s.category] || 'ゆっくり楽しみましょう。' })),
    closing: '気になる場所があれば、地図のピンから寄り道してみてください。',
  };
}

function completion(model, message, finish) {
  return {
    id: `chatcmpl-mock-${Date.now()}`,
    object: 'chat.completion',
    created: Math.floor(Date.now() / 1000),
    model,
    choices: [{ index: 0, message: { role: 'assistant', refusal: null, ...message }, finish_reason: finish, logprobs: null }],
    usage: { prompt_tokens: 800, completion_tokens: 160, total_tokens: 960 },
  };
}

async function handle(body) {
  const messages = body.messages || [];
  const all = messages.map(textOf).join('\n');
  const task = detectTask(all);
  const hasToolResults = messages.some((m) => m.role === 'tool');
  const model = body.model || 'mock-gpt';

  if (task === 'select' && body.tools?.length && !hasToolResults) {
    const calls = toolCalls(all, body.tools);
    if (calls.length) return completion(model, { content: null, tool_calls: calls }, 'tool_calls');
  }
  const out = task === 'trip' ? tripRequest(all)
    : task === 'select' ? selection(messages)
      : task === 'guide' ? guide(all)
        : { answer: 'mock' };
  return completion(model, { content: JSON.stringify(out) }, 'stop');
}

const server = http.createServer(async (req, res) => {
  if (req.method === 'GET' && req.url.endsWith('/models')) {
    res.writeHead(200, { 'content-type': 'application/json' });
    return res.end(JSON.stringify({ object: 'list', data: [{ id: 'mock-gpt', object: 'model' }] }));
  }
  if (req.method !== 'POST' || !req.url.includes('/chat/completions')) {
    res.writeHead(404, { 'content-type': 'application/json' });
    return res.end(JSON.stringify({ error: { message: `mock: ${req.method} ${req.url} は未対応です` } }));
  }
  let raw = '';
  for await (const chunk of req) raw += chunk;
  try {
    const body = JSON.parse(raw);
    if (LOG) fs.appendFileSync(LOG, JSON.stringify({ at: new Date().toISOString(), body }) + '\n');
    await sleep(DELAY);
    const out = await handle(body);
    if (LOG) fs.appendFileSync(LOG, JSON.stringify({ at: new Date().toISOString(), response: out }) + '\n');
    if (body.stream) {
      // 念のためストリーミングにも最小限対応 (1 チャンクで返す)
      res.writeHead(200, { 'content-type': 'text/event-stream' });
      const c = out.choices[0];
      const delta = { role: 'assistant', content: c.message.content, tool_calls: c.message.tool_calls?.map((t, i) => ({ index: i, ...t })) };
      res.write(`data: ${JSON.stringify({ ...out, object: 'chat.completion.chunk', choices: [{ index: 0, delta, finish_reason: c.finish_reason }] })}\n\n`);
      return res.end('data: [DONE]\n\n');
    }
    res.writeHead(200, { 'content-type': 'application/json' });
    res.end(JSON.stringify(out));
  } catch (e) {
    res.writeHead(500, { 'content-type': 'application/json' });
    res.end(JSON.stringify({ error: { message: String(e) } }));
  }
});

server.listen(PORT, () => console.log(`mock LLM (OpenAI 互換) listening on http://localhost:${PORT}/v1`));
