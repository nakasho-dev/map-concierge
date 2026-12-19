// Map Concierge フロントエンド
// embabel エージェントの実行イベント (SSE) を受け取り、MapLibre の地図と右パネルに反映する。
import * as maplibregl from 'https://unpkg.com/maplibre-gl@6.22.0/dist/maplibre-gl.mjs';

const STYLES = {
  day: 'https://tiles.openfreemap.org/styles/liberty',
  night: 'https://tiles.openfreemap.org/styles/dark',
  calm: 'https://tiles.openfreemap.org/styles/positron',
};

// アクション名 → 表示ラベルと種類 (embabel の @Action メソッド名)
const STEP_INFO = {
  understandRequest: { label: '依頼を理解する', kind: 'llm', kindLabel: 'LLM' },
  locateStart: { label: '出発地を特定する', kind: 'code', kindLabel: 'コード' },
  checkWeather: { label: '天気を確認する', kind: 'api', kindLabel: '外部 API' },
  pickSpots: { label: 'スポットを検索して選ぶ', kind: 'tool', kindLabel: 'LLM + ツール' },
  planRoute: { label: '順番と徒歩ルート', kind: 'code', kindLabel: 'コード' },
  writeGuide: { label: 'ガイドを書く', kind: 'llm', kindLabel: 'LLM' },
};

const CATEGORY = {
  museum: ['博物館・美術館', '#7c3aed'], gallery: ['ギャラリー', '#7c3aed'],
  zoo: ['動物園', '#059669'], aquarium: ['水族館', '#0891b2'],
  attraction: ['観光名所', '#2563eb'], viewpoint: ['展望', '#2563eb'],
  park: ['公園', '#16a34a'], garden: ['庭園', '#16a34a'],
  temple: ['寺院', '#b91c1c'], shrine: ['神社', '#dc2626'], historic: ['史跡', '#92400e'],
  cafe: ['カフェ', '#ea580c'], restaurant: ['食事', '#ea580c'], sweets: ['甘味', '#db2777'],
  shopping: ['買い物', '#c026d3'],
};
const catLabel = (c) => (CATEGORY[c] || [c])[0];
const catColor = (c) => (CATEGORY[c] || [, '#475569'])[1];

const $ = (id) => document.getElementById(id);
const esc = (s) => String(s ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));

// ------------------------------------------------------------------ map
const meta = await fetch('/api/meta').then((r) => r.json()).catch(() => ({}));
$('model').textContent = `🧠 ${meta.provider ?? 'LLM'} · ${meta.deployment ?? ''}`;

let theme = 'day';
const map = new maplibregl.Map({
  container: 'map',
  style: STYLES.day,
  center: meta.center ?? [139.785, 35.715],
  zoom: 13.4,
  pitch: 45,
  bearing: -12,
  attributionControl: { compact: true, customAttribution: 'Spots © OpenStreetMap contributors · Weather: Open-Meteo.com · Routing: Valhalla (FOSSGIS)' },
});
map.addControl(new maplibregl.NavigationControl({ visualizePitch: true }), 'bottom-right');

const PADDING = { top: 60, bottom: 60, left: 420, right: 420 };
const state = { candidates: [], route: null, routeShown: 0, start: null };
const markers = [];
let startMarker = null;
let orbit = null;

function japaneseLabels() {
  for (const layer of map.getStyle().layers) {
    if (layer.type === 'symbol' && map.getLayoutProperty(layer.id, 'text-field')) {
      map.setLayoutProperty(layer.id, 'text-field', ['coalesce', ['get', 'name:ja'], ['get', 'name:nonlatin'], ['get', 'name']]);
    }
  }
}

function installOverlays() {
  if (!map.getSource('candidates')) {
    map.addSource('candidates', { type: 'geojson', data: candidatesGeoJson() });
    map.addLayer({
      id: 'candidates', type: 'circle', source: 'candidates',
      paint: {
        'circle-radius': ['interpolate', ['linear'], ['zoom'], 12, 4, 16, 8],
        'circle-color': ['get', 'color'],
        'circle-opacity': 0.55,
        'circle-stroke-color': '#ffffff',
        'circle-stroke-width': 1.5,
      },
    });
  }
  if (!map.getSource('route')) {
    map.addSource('route', { type: 'geojson', data: routeGeoJson() });
    map.addLayer({
      id: 'route-casing', type: 'line', source: 'route',
      layout: { 'line-cap': 'round', 'line-join': 'round' },
      paint: { 'line-color': '#ffffff', 'line-width': 9, 'line-opacity': 0.9 },
    });
    map.addLayer({
      id: 'route', type: 'line', source: 'route',
      layout: { 'line-cap': 'round', 'line-join': 'round' },
      paint: { 'line-color': theme === 'night' ? '#facc15' : '#4338ca', 'line-width': 5 },
    });
  }
}

map.on('style.load', () => {
  japaneseLabels();
  installOverlays();
});
map.on('click', 'candidates', (e) => {
  const p = e.features[0].properties;
  new maplibregl.Popup({ offset: 8 }).setLngLat(e.lngLat).setHTML(`<b>${esc(p.name)}</b><br>${esc(catLabel(p.category))} (候補)`).addTo(map);
});
for (const ev of ['mousedown', 'wheel', 'touchstart']) map.on(ev, () => stopOrbit());

function candidatesGeoJson() {
  return {
    type: 'FeatureCollection',
    features: state.candidates.map((c) => ({
      type: 'Feature',
      geometry: { type: 'Point', coordinates: [c.lon, c.lat] },
      properties: { id: c.id, name: c.name, category: c.category, color: catColor(c.category) },
    })),
  };
}

function routeGeoJson() {
  const coords = state.route ? state.route.slice(0, Math.max(2, state.routeShown)) : [];
  return { type: 'FeatureCollection', features: coords.length >= 2 ? [{ type: 'Feature', geometry: { type: 'LineString', coordinates: coords }, properties: {} }] : [] };
}

function refresh(source) {
  const src = map.getSource(source);
  if (src) src.setData(source === 'route' ? routeGeoJson() : candidatesGeoJson());
}

function animateRoute(path) {
  state.route = path;
  state.routeShown = 2;
  const started = performance.now();
  const duration = 1600;
  const step = (now) => {
    const k = Math.min(1, (now - started) / duration);
    state.routeShown = Math.max(2, Math.round(path.length * k));
    refresh('route');
    if (k < 1) requestAnimationFrame(step);
  };
  requestAnimationFrame(step);
}

function setTheme(next) {
  if (!STYLES[next] || next === theme) return;
  theme = next;
  map.setStyle(STYLES[next]);
}

function startOrbit() {
  stopOrbit();
  const tick = () => {
    map.easeTo({ bearing: map.getBearing() + 40, duration: 24000, easing: (t) => t });
    orbit = setTimeout(tick, 24000);
  };
  orbit = setTimeout(tick, 1500);
}
function stopOrbit() {
  if (orbit) { clearTimeout(orbit); orbit = null; map.stop(); }
}

function clearMap() {
  stopOrbit();
  state.candidates = [];
  state.route = null;
  markers.splice(0).forEach((m) => m.remove());
  startMarker?.remove();
  startMarker = null;
  refresh('candidates');
  refresh('route');
}

function showStart(sp) {
  state.start = sp;
  startMarker?.remove();
  const el = document.createElement('div');
  el.className = 'start-marker';
  el.innerHTML = `<div class="start-label">出発: ${esc(sp.name)}</div>`;
  startMarker = new maplibregl.Marker({ element: el }).setLngLat([sp.lon, sp.lat]).addTo(map);
  map.flyTo({ center: [sp.lon, sp.lat], zoom: 15, pitch: 55, bearing: -20, duration: 1800, padding: PADDING });
}

function showStops(stops) {
  markers.splice(0).forEach((m) => m.remove());
  stops.forEach((s, i) => {
    const el = document.createElement('div');
    el.className = 'stop-marker';
    el.style.background = catColor(s.category);
    el.style.animationDelay = `${0.25 + i * 0.18}s`;
    el.innerHTML = `<span>${s.order}</span>`;
    const popup = new maplibregl.Popup({ offset: 24 }).setHTML(popupHtml(s));
    const marker = new maplibregl.Marker({ element: el, anchor: 'bottom-left' })
      .setLngLat([s.lon, s.lat]).setPopup(popup).addTo(map);
    marker._stop = s;
    markers.push(marker);
  });
}

function popupHtml(s) {
  return `<b>${s.order}. ${esc(s.name)}</b><br><small>${esc(catLabel(s.category))} · 滞在 ${s.stayMinutes} 分</small>`
    + (s.note ? `<br>${esc(s.note)}` : s.reason ? `<br>${esc(s.reason)}` : '');
}

function fitTo(points) {
  if (!points.length) return;
  const b = new maplibregl.LngLatBounds(points[0], points[0]);
  points.forEach((p) => b.extend(p));
  map.fitBounds(b, { padding: PADDING, pitch: 55, bearing: map.getBearing(), duration: 1800, maxZoom: 16.2 });
}

// ------------------------------------------------------------------ right panel
let clockTimer = null;
let t0 = 0;
const stepTimes = {};

function renderSteps(actions) {
  const ol = $('steps');
  const existing = new Map([...ol.children].map((li) => [li.dataset.action, li]));
  // GOAP は各アクションの後に再計画する。完了済みのステップは残し、残りを最新の計画で並べ直す
  const done = [...ol.children].filter((li) => li.classList.contains('done') || li.classList.contains('running'));
  ol.innerHTML = '';
  done.forEach((li) => ol.appendChild(li));
  actions.forEach((a, i) => {
    if (done.some((li) => li.dataset.action === a)) return;
    const li = existing.get(a) ?? stepItem(a);
    li.classList.toggle('goal-step', i === actions.length - 1);
    ol.appendChild(li);
  });
}

function stepItem(action) {
  const info = STEP_INFO[action] ?? { label: action, kind: 'code', kindLabel: '' };
  const li = document.createElement('li');
  li.dataset.action = action;
  li.className = 'pending';
  li.innerHTML = `<span class="dot"></span>
    <span class="label"><b>${esc(info.label)}</b><span class="kind ${info.kind}">${esc(info.kindLabel)}</span>
    <code style="font-size:11px;color:#9ca3af;margin-left:6px">${esc(action)}()</code></span>
    <span class="ms"></span>`;
  return li;
}

function stepState(action, cls, ms) {
  const li = [...$('steps').children].find((x) => x.dataset.action === action);
  if (!li) return;
  li.classList.remove('pending', 'running', 'done', 'failed');
  li.classList.add(cls);
  if (ms != null) li.querySelector('.ms').textContent = ms >= 1000 ? `${(ms / 1000).toFixed(1)}s` : `${ms}ms`;
}

function log(tag, cls, html, t) {
  const li = document.createElement('li');
  li.innerHTML = `<span class="tag ${cls}">${esc(tag)}</span>${html}<span class="t">${t != null ? (t / 1000).toFixed(1) + 's' : ''}</span>`;
  $('log').appendChild(li);
  $('log').scrollTop = $('log').scrollHeight;
}

function describeObject(kind, v) {
  switch (kind) {
    case 'TripRequest':
      return `<b>TripRequest</b> ${esc(v.area)} / ${v.durationMinutes}分 / ${v.interests.map(catLabel).map(esc).join('・')}`
        + `${v.keywords?.length ? ' / 「' + v.keywords.map(esc).join('」「') + '」' : ''} / ${v.preferIndoor ? '屋内優先' : '屋外OK'} / ${esc(v.mood)}`;
    case 'StartPoint': return `<b>StartPoint</b> ${esc(v.name)} <small>(${esc(v.matchedBy)})</small>`;
    case 'Weather': return `<b>Weather</b> ${esc(v.summary)}${v.temperatureC != null ? ` ${Math.round(v.temperatureC)}℃` : ''}`;
    case 'SpotSelection': return `<b>SpotSelection</b> ${v.picks.length}件 — ${esc(v.strategy ?? '')}`;
    case 'Route': return `<b>Route</b> ${v.stops.length}か所 / ${v.distanceKm}km / 約${v.totalMinutes}分 <small>(${esc(v.routing)})</small>`;
    case 'MapPlan': return `<b>MapPlan</b> 「${esc(v.title)}」 theme=${esc(v.theme)}`;
    default: return `<b>${esc(kind)}</b>`;
  }
}

function toolText(tool, input) {
  try {
    const a = JSON.parse(input);
    if (tool === 'searchSpots') return `${catLabel(a.category)} / 半径${a.radiusMeters}m${a.indoorOnly ? ' / 屋内のみ' : ''}`;
    if (tool === 'searchByKeyword') return `「${a.keyword}」 / 半径${a.radiusMeters}m`;
  } catch { /* noop */ }
  return input;
}

// ------------------------------------------------------------------ plan card
function showPlan(plan) {
  $('plan').classList.remove('hidden');
  $('plan-title').textContent = plan.title ?? '';
  $('plan-intro').textContent = plan.intro ?? '';
  $('plan-closing').textContent = plan.closing ?? '';
  $('fact-weather').textContent = plan.weather ? `☁ ${plan.weather.summary}` : '';
  $('fact-distance').textContent = `🚶 ${plan.distanceKm} km`;
  $('fact-time').textContent = `⏱ 約 ${plan.totalMinutes} 分`;
  $('stops').innerHTML = plan.stops.map((s, i) => `
      <li data-i="${i}">
        <span class="num" style="background:${catColor(s.category)}">${s.order}</span>
        <div><div class="walk">${i === 0 ? '出発地から' : '前の場所から'} 徒歩 ${s.walkMinutesFromPrev} 分</div>
        <div class="name">${esc(s.name)}</div>
        <div class="meta">${esc(catLabel(s.category))} · 滞在 ${s.stayMinutes} 分</div>
        <div class="note">${esc(s.note || s.reason || '')}</div></div>
      </li>`).join('');
  $('stops').querySelectorAll('li').forEach((li) => li.addEventListener('click', () => {
    const s = plan.stops[Number(li.dataset.i)];
    stopOrbit();
    map.flyTo({ center: [s.lon, s.lat], zoom: 17, pitch: 60, duration: 1400, padding: PADDING });
    markers[Number(li.dataset.i)]?.togglePopup();
  }));
  // ガイド文が付いたのでポップアップを更新
  markers.forEach((m, i) => plan.stops[i] && m.setPopup(new maplibregl.Popup({ offset: 24 }).setHTML(popupHtml(plan.stops[i]))));
}

function showStats(r) {
  const cost = r.costUsd != null ? (r.costUsd < 0.01 ? `$${r.costUsd.toFixed(4)}` : `$${r.costUsd.toFixed(3)}`) : '-';
  const tokens = (r.promptTokens ?? 0) + (r.completionTokens ?? 0);
  $('stats').innerHTML = `
    <div><b>${(r.elapsedMs / 1000).toFixed(1)}s</b><span>所要時間</span></div>
    <div><b>${r.llmCalls}</b><span>LLM 呼び出し</span></div>
    <div><b>${tokens.toLocaleString()}</b><span>トークン</span></div>
    <div><b>${cost}</b><span>コスト</span></div>`;
  $('stats').classList.remove('hidden');
}

// ------------------------------------------------------------------ run
let es = null;

function reset() {
  es?.close();
  clearMap();
  $('steps').innerHTML = '';
  $('log').innerHTML = '';
  $('stats').classList.add('hidden');
  $('plan').classList.add('hidden');
  clearInterval(clockTimer);
}

function run(q) {
  reset();
  $('go').disabled = true;
  t0 = performance.now();
  clockTimer = setInterval(() => { $('clock').textContent = `${((performance.now() - t0) / 1000).toFixed(1)}s`; }, 100);

  es = new EventSource(`/api/plan/stream?q=${encodeURIComponent(q)}`);
  es.addEventListener('agent', (ev) => {
    const m = JSON.parse(ev.data);
    switch (m.type) {
      case 'accepted':
        log('start', 'plan', `依頼を受け付けました <small>(${esc(m.provider)} / ${esc(m.model)})</small>`, m.t);
        break;
      case 'plan':
        if (!$('steps').children.length) log('plan', 'plan', `GOAP が ${m.actions.length} ステップの計画を立案`, m.t);
        renderSteps(m.actions);
        break;
      case 'action-start':
        stepTimes[m.action] = m.t;
        stepState(m.action, 'running');
        break;
      case 'action-end':
        stepState(m.action, m.status === 'SUCCEEDED' ? 'done' : 'failed', m.ms);
        break;
      case 'llm-start':
        log('LLM', 'llm', `${esc(m.provider)} <code>${esc(m.model)}</code> → <b>${esc(m.output)}</b> を生成中…`, m.t);
        break;
      case 'llm-end':
        log('LLM', 'llm', `<b>${esc(m.output)}</b> 完了 (${(m.ms / 1000).toFixed(1)}s)`, m.t);
        break;
      case 'tool-call': {
        const n = m.candidates?.length ?? 0;
        log('tool', 'tool', `<code>${esc(m.tool)}</code> ${esc(toolText(m.tool, m.input))} → 候補 ${n} 件`, m.t);
        if (n) {
          const seen = new Set(state.candidates.map((c) => c.id));
          state.candidates.push(...m.candidates.filter((c) => !seen.has(c.id)));
          refresh('candidates');
        }
        break;
      }
      case 'object':
        log('object', 'obj', `<span class="obj">${describeObject(m.kind, m.value)}</span>`, m.t);
        if (m.kind === 'StartPoint') showStart(m.value);
        if (m.kind === 'Route') {
          showStops(m.value.stops);
          animateRoute(m.value.path);
          fitTo([[state.start.lon, state.start.lat], ...m.value.stops.map((s) => [s.lon, s.lat])]);
        }
        break;
      case 'goal':
        log('goal', 'plan', 'ゴール <b>MapPlan</b> を達成 🎯', m.t);
        break;
      case 'result': {
        es.close();
        finish();
        const plan = m.plan;
        showPlan(plan);
        showStats(m);
        setTheme(plan.theme);
        if (map.getLayer('route')) map.setPaintProperty('route', 'line-color', theme === 'night' ? '#facc15' : '#4338ca');
        startOrbit();
        break;
      }
      case 'error':
        es.close();
        finish();
        log('error', 'err', `<span class="err">${esc(m.message)}</span>`, m.t);
        break;
      default:
        break;
    }
  });
  es.onerror = () => {
    if (es.readyState !== EventSource.CLOSED) {
      es.close();
      finish();
      log('error', 'err', '<span class="err">サーバーとの接続が切れました</span>');
    }
  };
}

function finish() {
  $('go').disabled = false;
  clearInterval(clockTimer);
}

$('ask').addEventListener('submit', (e) => {
  e.preventDefault();
  const q = $('q').value.trim();
  if (q) run(q);
});
$('q').addEventListener('keydown', (e) => {
  if (e.key === 'Enter' && (e.metaKey || e.ctrlKey)) $('ask').requestSubmit();
});
document.querySelectorAll('.chip').forEach((c) => c.addEventListener('click', () => {
  $('q').value = c.dataset.q;
  $('ask').requestSubmit();
}));
