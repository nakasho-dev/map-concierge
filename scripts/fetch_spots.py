#!/usr/bin/env python3
"""
OpenStreetMap (Overpass API) からデモ用の地点データを取得し、
src/main/resources/data/spots.json に書き出すスクリプト。

LT本番でネットワークや外部APIの混雑に左右されないよう、
地点検索はこのスナップショットに対して行います。

使い方:
    python3 scripts/fetch_spots.py                # 既定: 上野・浅草・谷根千・秋葉原・押上
    python3 scripts/fetch_spots.py --bbox 35.65,139.69,35.67,139.71 --out /tmp/shibuya.json

データ: © OpenStreetMap contributors (ODbL 1.0)
"""
import argparse
import json
import math
import sys
import urllib.parse
import urllib.request

OVERPASS_URL = "https://overpass-api.de/api/interpreter"

# 南, 西, 北, 東
DEFAULT_BBOX = (35.695, 139.755, 35.735, 139.815)


def build_query(bbox):
    s, w, n, e = bbox
    b = f"{s},{w},{n},{e}"
    return f"""
[out:json][timeout:90];
(
  nwr["tourism"~"^(museum|gallery|zoo|aquarium|attraction|viewpoint|theme_park)$"]["name"]({b});
  nwr["leisure"~"^(park|garden)$"]["name"]({b});
  nwr["amenity"="place_of_worship"]["religion"~"^(buddhist|shinto)$"]["name"]({b});
  nwr["historic"]["name"]({b});
  nwr["amenity"~"^(cafe|restaurant|ice_cream)$"]["name"]({b});
  nwr["shop"~"^(mall|department_store|confectionery|pastry|bakery|tea)$"]["name"]({b});
  nwr["amenity"="marketplace"]["name"]({b});
  node["railway"="station"]["name"]({b});
  node["place"~"^(suburb|quarter|neighbourhood)$"]["name"]({b});
);
out center tags;
"""


def category_of(tags):
    t = tags.get
    if t("railway") == "station":
        return "station"
    if t("place"):
        return "place"
    tourism = t("tourism")
    if tourism in ("museum", "gallery", "zoo", "aquarium", "viewpoint"):
        return tourism
    if t("amenity") == "place_of_worship":
        return "temple" if t("religion") == "buddhist" else "shrine"
    if t("leisure") == "garden":
        return "garden"
    if t("leisure") == "park":
        return "park"
    amenity = t("amenity")
    if amenity == "cafe":
        return "cafe"
    if amenity == "restaurant":
        return "restaurant"
    if amenity == "ice_cream" or t("shop") in ("confectionery", "pastry", "bakery", "tea"):
        return "sweets"
    if t("shop") in ("mall", "department_store") or amenity == "marketplace":
        return "shopping"
    if tourism in ("attraction", "theme_park"):
        return "attraction"
    if t("historic"):
        return "historic"
    return None


INDOOR = {"museum", "gallery", "aquarium", "cafe", "restaurant", "sweets", "shopping"}


def to_spot(el):
    tags = el.get("tags", {})
    cat = category_of(tags)
    if not cat:
        return None
    if el["type"] == "node":
        lat, lon = el["lat"], el["lon"]
    else:
        c = el.get("center")
        if not c:
            return None
        lat, lon = c["lat"], c["lon"]
    name = tags.get("name:ja") or tags.get("name")
    spot = {
        "id": f"{el['type'][0]}{el['id']}",
        "name": name,
        "nameEn": tags.get("name:en"),
        "category": cat,
        "lat": round(lat, 6),
        "lon": round(lon, 6),
        "indoor": cat in INDOOR,
    }
    extras = []
    for key in ("cuisine", "historic", "heritage", "wheelchair", "opening_hours"):
        if key in tags:
            extras.append(f"{key}={tags[key]}")
    if extras:
        spot["info"] = "; ".join(extras)[:160]
    if tags.get("wikidata") or tags.get("wikipedia"):
        spot["notable"] = True
    return spot


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--bbox", help="south,west,north,east")
    ap.add_argument("--out", default="src/main/resources/data/spots.json")
    args = ap.parse_args()
    bbox = tuple(float(x) for x in args.bbox.split(",")) if args.bbox else DEFAULT_BBOX

    body = urllib.parse.urlencode({"data": build_query(bbox)}).encode()
    req = urllib.request.Request(
        OVERPASS_URL,
        data=body,
        headers={"User-Agent": "map-concierge-demo/0.1 (embabel LT demo)"},
    )
    with urllib.request.urlopen(req, timeout=120) as res:
        data = json.load(res)

    spots, seen = [], set()
    for el in data.get("elements", []):
        s = to_spot(el)
        if not s or not s["name"]:
            continue
        key = (s["name"], s["category"], round(s["lat"], 4), round(s["lon"], 4))
        if key in seen:
            continue
        seen.add(key)
        spots.append(s)

    spots.sort(key=lambda s: (s["category"], s["name"]))
    s, w, n, e = bbox
    out = {
        "attribution": "© OpenStreetMap contributors (ODbL 1.0)",
        "bbox": [w, s, e, n],
        "center": [round((w + e) / 2, 6), round((s + n) / 2, 6)],
        "spots": spots,
    }
    with open(args.out, "w", encoding="utf-8") as f:
        json.dump(out, f, ensure_ascii=False, separators=(",", ":"))

    counts = {}
    for sp in spots:
        counts[sp["category"]] = counts.get(sp["category"], 0) + 1
    print(f"wrote {len(spots)} spots to {args.out}", file=sys.stderr)
    for k in sorted(counts):
        print(f"  {k:12s} {counts[k]}", file=sys.stderr)


if __name__ == "__main__":
    main()
