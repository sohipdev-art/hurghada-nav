#!/usr/bin/env python3
"""
Fetches high-precision Hurghada road network (6-decimal coords, roundabout flags, oneway lanes),
Red Sea coastline, islands, districts/neighborhoods, and MAXIMALLY comprehensive multi-alias POIs
(nodes, ways, relations, brands, shops, healthcare, telecom, fuel, transport, hospitality, food)
from OpenStreetMap via Overpass API, deduplicated & merged (Arabic+English pairs), and enriched
with verified Hurghada public landmarks.
Writes compact gzipped offline asset: app/src/main/assets/hurghada_map.bin
"""
import gzip
import json
import math
import os
import re
import time
import urllib.parse
import urllib.request
from collections import defaultdict, deque

# Full Hurghada + Sahl Hasheesh + Makadi Bay + El Gouna corridor
MIN_LAT, MIN_LON, MAX_LAT, MAX_LON = 26.96, 33.66, 27.43, 33.94
BBOX = f"{MIN_LAT},{MIN_LON},{MAX_LAT},{MAX_LON}"
COORD_SCALE = 1000000  # 6 decimal places (~11 cm precision)

OVERPASS_MIRRORS = [
    "https://overpass.kumi.systems/api/interpreter",
    "https://overpass.private.coffee/api/interpreter",
    "https://maps.mail.ru/osm/tools/overpass/api/interpreter",
    "https://overpass-api.de/api/interpreter",
]

ROAD_CLASSES = {
    "motorway": 1, "motorway_link": 1,
    "trunk": 1, "trunk_link": 1,
    "primary": 1, "primary_link": 1,
    "secondary": 2, "secondary_link": 2,
    "tertiary": 3, "tertiary_link": 3,
    "unclassified": 4, "residential": 4,
    "living_street": 5, "service": 5, "track": 5,
}

# Verified major Hurghada landmarks checked via Nominatim/Photon ONLY if missing from OSM dump
KEY_HURGHADA_LANDMARKS = [
    ("مكتبة مصر العامة", "Misr Public Library", "مكتبة", "Misr Public Library Hurghada"),
    ("نادي الغردقة الرياضي", "Hurghada Sporting Club", "نادي", "Hurghada Sporting Club"),
    ("موقف الدهار", "El Dahar Bus Station", "موقف", "Dahar Bus Station Hurghada"),
    ("موقف جو باص الغردقة", "Go Bus Hurghada", "موقف", "Go Bus Hurghada"),
    ("موقف هاي جيت", "High Jet Hurghada", "موقف", "High Jet Hurghada"),
    ("مستشفى الغردقة العام", "Hurghada General Hospital", "مستشفى", "Hurghada General Hospital"),
    ("مستشفى البحر الأحمر", "Red Sea Hospital", "مستشفى", "Red Sea Hospital Hurghada"),
    ("مستشفى النيل التخصصي", "El Nile Hospital", "مستشفى", "Nile Hospital Hurghada"),
    ("مستشفى كليوباترا الغردقة", "Cleopatra Hospital Hurghada", "مستشفى", "Cleopatra Hospital Hurghada"),
    ("مستشفى المصري الغردقة", "Egyptian Hospital Hurghada", "مستشفى", "Egyptian Hospital Hurghada"),
    ("سينزو مول", "Senzo Mall", "مول", "Senzo Mall Hurghada"),
    ("سيتي سنتر الغردقة", "Hurghada City Center", "مول", "Hurghada City Center"),
    ("داون تاون الغردقة", "Downtown Hurghada", "مول", "Downtown Hurghada"),
    ("اسبلانادا مول", "Esplanada Mall", "مول", "Esplanada Mall Hurghada"),
    ("كارفور الغردقة", "Carrefour Hurghada", "سوبر ماركت", "Carrefour Hurghada"),
    ("سبينيس الغردقة", "Spinneys Hurghada", "سوبر ماركت", "Spinneys Hurghada"),
    ("خير زمان الغردقة", "Khair Zaman Hurghada", "سوبر ماركت", "Khair Zaman Hurghada"),
    ("أبو عشرة ماركت", "Abu Ashara Market", "سوبر ماركت", "Abu Ashara Market Hurghada"),
    ("مطار الغردقة الدولي", "Hurghada International Airport", "مطار", "Hurghada International Airport"),
    ("مسجد الميناء الكبير", "Al Mina Mosque", "مسجد", "Al Mina Mosque Hurghada"),
    ("مسجد الدهار الكبير", "Al Dahar Mosque", "مسجد", "Dahar Mosque Hurghada"),
    ("كنيسة الأنبا شنودة", "St Shenouda Coptic Church", "كنيسة", "Saint Shenouda Church Hurghada"),
    ("مارينا الغردقة", "Hurghada Marina", "مارينا", "Hurghada Marina"),
    ("سوق الدهار", "El Dahar Market", "سوق", "Dahar Market Hurghada"),
    ("حلقة السمك الغردقة", "Hurghada Fish Market", "سوق", "Fish Market Hurghada"),
    ("ميدان السقالة", "Sakala Square", "ميدان", "Sakala Square Hurghada"),
    ("ميدان الدهار", "El Dahar Square", "ميدان", "Dahar Square Hurghada"),
    ("ميدان عبد المنعم رياض", "Abdel Moneim Riad Square", "ميدان", "Abdel Moneim Riad Square Hurghada"),
    ("الممشى السياحي", "El Mamsha Promenade", "معلم", "El Mamsha Hurghada"),
    ("جراند أكواريوم الغردقة", "Hurghada Grand Aquarium", "معلم", "Hurghada Grand Aquarium"),
    ("متحف الغردقة", "Hurghada Museum", "معلم", "Hurghada Museum"),
    ("مجمع المحاكم بالغردقة", "Hurghada Court Complex", "محكمة", "Hurghada Court"),
    ("مديرية أمن البحر الأحمر", "Red Sea Security Directorate", "شرطة", "Red Sea Security Directorate Hurghada"),
    ("مكتب بريد الغردقة", "Hurghada Main Post Office", "بريد", "Hurghada Post Office"),
    ("ديوان عام محافظة البحر الأحمر", "Red Sea Governorate", "مبنى حكومي", "Red Sea Governorate Hurghada"),
    ("فودافون طريق النصر", "Vodafone El Nasr", "اتصالات", "Vodafone El Nasr Hurghada"),
    ("مدينة الجونة", "El Gouna", "منطقة", "El Gouna Hurghada"),
    ("سهل حشيش", "Sahl Hasheesh", "منطقة", "Sahl Hasheesh Hurghada"),
    ("مكادي باي", "Makadi Bay", "منطقة", "Makadi Bay Hurghada"),
    ("القرية السياحية مبارك 2", "Mubarak 2", "منطقة", "Mubarak 2 Hurghada"),
    ("مبارك 6", "Mubarak 6", "منطقة", "Mubarak 6 Hurghada"),
    ("مبارك 7", "Mubarak 7", "منطقة", "Mubarak 7 Hurghada"),
    ("مبارك 11", "Mubarak 11", "منطقة", "Mubarak 11 Hurghada"),
    ("الكوثر", "El Kawther", "منطقة", "El Kawther Hurghada"),
    ("الهضبة", "El Hadaba", "منطقة", "El Hadaba Hurghada"),
    ("الأحياء", "El Ahyaa", "منطقة", "El Ahyaa Hurghada"),
    ("إنتركونتيننتال الغردقة", "InterContinental Hurghada", "فندق", "InterContinental Hurghada"),
    ("الوفاء والأمل", "Al Wafa and Al Amal", "منطقة", "Wafa Hurghada"),
    ("بنزينة شيل أوت الغردقة", "ChillOut Gas Station Hurghada", "بنزينة", "ChillOut Hurghada"),
    ("بنزينة وطنية الغردقة", "Wataniya Gas Station Hurghada", "بنزينة", "Wataniya Hurghada"),
    ("صيدلية العزبي الغردقة", "El Ezaby Pharmacy Hurghada", "صيدلية", "El Ezaby Pharmacy Hurghada"),
]

# Extra direct verified coords for well-known Hurghada spots that Overpass/Nominatim sometimes omit
VERIFIED_STATIC_POIS = [
    (27.244909, 33.826248, "فودافون طريق النصر", "Vodafone El Nasr", "اتصالات", 1, "فودافون|vodafone|النصر|nasr|خطوط|كاش"),
]

def normalize_key(s: str) -> str:
    s = (s or "").lower().strip()
    trans = str.maketrans({
        "أ": "ا", "إ": "ا", "آ": "ا",
        "ة": "ه", "ى": "ي", "ئ": "ي", "ؤ": "و",
        "ء": "", "ـ": "",
    })
    s = s.translate(trans)
    s = re.sub(r"[\u064B-\u0652]", "", s)
    s = re.sub(r"[-_/,.()|]+", " ", s)
    s = re.sub(r"\s+", " ", s).strip()
    return s

def haversine_m(lat1, lon1, lat2, lon2):
    dy = (lat2 - lat1) * 111132.0
    dx = (lon2 - lon1) * 111320.0 * 0.8894
    return math.hypot(dx, dy)

def query_overpass(ql_query: str, label: str) -> dict:
    data = urllib.parse.urlencode({"data": ql_query}).encode("utf-8")
    last_err = None
    for attempt in range(4):
        for url in OVERPASS_MIRRORS:
            try:
                print(f"[{label}] Querying {url} (attempt {attempt + 1})...", flush=True)
                req = urllib.request.Request(
                    url,
                    data=data,
                    headers={
                        "User-Agent": "HurghadaNav-Builder/3.0 (personal offline map)",
                        "Accept": "application/json",
                    },
                )
                with urllib.request.urlopen(req, timeout=160) as resp:
                    raw = resp.read().decode("utf-8")
                    parsed = json.loads(raw)
                    elements = parsed.get("elements", [])
                    print(f"[{label}] Got {len(elements)} elements from {url}", flush=True)
                    if len(elements) > 0:
                        return parsed
            except Exception as e:
                print(f"[{label}] Mirror {url} failed: {e}", flush=True)
                last_err = e
        time.sleep(3)
    raise RuntimeError(f"Failed to fetch {label} from all Overpass mirrors: {last_err}")

def nominatim_lookup_hurghada(query: str):
    """Cloud-build verified lookup bounded strictly to Hurghada."""
    try:
        q = urllib.parse.urlencode({
            "q": query,
            "format": "json",
            "limit": "1",
            "bounded": "1",
            "viewbox": f"{MIN_LON},{MAX_LAT},{MAX_LON},{MIN_LAT}",
        })
        req = urllib.request.Request(
            f"https://nominatim.openstreetmap.org/search?{q}",
            headers={"User-Agent": "HurghadaNav-Builder/3.0 (personal offline map)"},
        )
        with urllib.request.urlopen(req, timeout=15) as resp:
            arr = json.loads(resp.read().decode("utf-8"))
            if arr:
                lat = float(arr[0]["lat"])
                lon = float(arr[0]["lon"])
                if MIN_LAT <= lat <= MAX_LAT and MIN_LON <= lon <= MAX_LON:
                    return lat, lon
    except Exception as e:
        print(f"[nominatim] skipped '{query}': {e}", flush=True)
    return None

def stitch_coastlines(coast_raw: dict):
    cnodes = {}
    ways = []
    for el in coast_raw.get("elements", []):
        if el.get("type") == "node":
            cnodes[el["id"]] = (el["lat"], el["lon"])
        elif el.get("type") == "way":
            nds = [n for n in el.get("nodes", []) if n in cnodes]
            if len(nds) >= 2:
                ways.append(nds)

    if not ways:
        return [], []

    start_map = defaultdict(list)
    for idx, nds in enumerate(ways):
        start_map[nds[0]].append(idx)

    used = [False] * len(ways)
    chains = []
    for idx, nds in enumerate(ways):
        if used[idx]:
            continue
        used[idx] = True
        chain = list(nds)
        while True:
            tail = chain[-1]
            nxt_idx = next((j for j in start_map.get(tail, []) if not used[j]), None)
            if nxt_idx is None:
                break
            used[nxt_idx] = True
            chain.extend(ways[nxt_idx][1:])
        chains.append(chain)

    merged = True
    while merged:
        merged = False
        for i in range(len(chains)):
            if chains[i] is None:
                continue
            for j in range(len(chains)):
                if i == j or chains[j] is None:
                    continue
                if chains[i][-1] == chains[j][0]:
                    chains[i].extend(chains[j][1:])
                    chains[j] = None
                    merged = True
                    break
        chains = [c for c in chains if c is not None]

    sea_lines = []
    islands = []
    for ch in chains:
        if len(ch) < 4:
            continue
        pts = []
        last_lat, last_lon = None, None
        for nid in ch:
            lat, lon = cnodes[nid]
            if last_lat is not None:
                if abs(lat - last_lat) < 0.00010 and abs(lon - last_lon) < 0.00010:
                    continue
            pts.append(int(round(lat * COORD_SCALE)))
            pts.append(int(round(lon * COORD_SCALE)))
            last_lat, last_lon = lat, lon
        if len(pts) < 6:
            continue
        if ch[0] == ch[-1]:
            islands.append(pts)
        else:
            if pts[0] < pts[-2]:
                rev = []
                for k in range(len(pts) - 2, -1, -2):
                    rev.append(pts[k])
                    rev.append(pts[k + 1])
                pts = rev
            sea_lines.append(pts)

    sea_lines.sort(key=len, reverse=True)
    return sea_lines[:6], islands[:20]

def collect_aliases(tags: dict, extra_arabic_hint: str = ""):
    name_ar = tags.get("name:ar", "").strip()
    name_en = tags.get("name:en", "").strip()
    name_def = tags.get("name", "").strip()
    brand_ar = tags.get("brand:ar", "").strip()
    brand = (brand_ar or tags.get("brand") or tags.get("operator:ar") or tags.get("operator") or "").strip()
    housename = tags.get("addr:housename", "").strip()

    primary = name_ar or name_def or name_en or brand or housename
    if not primary:
        return "", "", ""

    secondary = ""
    if name_en and name_en.lower() != primary.lower():
        secondary = name_en
    elif name_def and name_def.lower() != primary.lower():
        secondary = name_def
    elif brand and brand.lower() != primary.lower():
        secondary = brand

    alias_keys = (
        "name", "name:ar", "name:en", "name:ru", "name:de", "int_name", "alt_name",
        "alt_name:ar", "alt_name:en", "short_name", "short_name:ar", "old_name",
        "official_name", "brand", "brand:ar", "brand:en", "operator", "operator:ar",
        "addr:housename", "addr:street", "addr:place", "addr:neighbourhood", "addr:suburb",
    )
    seen = {primary.lower()}
    if secondary:
        seen.add(secondary.lower())
    extras = []
    for k in alias_keys:
        v = tags.get(k, "").strip()
        if not v:
            continue
        for part in v.replace(";", "|").split("|"):
            p = part.strip()
            if len(p) >= 2 and p.lower() not in seen:
                seen.add(p.lower())
                extras.append(p)
    if extra_arabic_hint and extra_arabic_hint.lower() not in seen:
        extras.append(extra_arabic_hint)
    return primary, secondary, "|".join(extras[:10])

def main():
    roads_query = f"""
    [out:json][timeout:160];
    (
      way["highway"~"^(motorway|motorway_link|trunk|trunk_link|primary|primary_link|secondary|secondary_link|tertiary|tertiary_link|unclassified|residential|living_street|service|track)$"]({BBOX});
    );
    (._;>;);
    out body;
    """

    # Comprehensive multi-pass POI queries capturing named places, brands, operators, unnamed essentials,
    # shops, clinics, pharmacies, fuel, telecom, ATMs, hotels, food, bus stops, and buildings!
    poi_nodes_query = f"""
    [out:json][timeout:120];
    (
      node["name"]({BBOX});
      node["name:ar"]({BBOX});
      node["name:en"]({BBOX});
      node["brand"]({BBOX});
      node["operator"]["amenity"]({BBOX});
      node["addr:housename"]({BBOX});
      node["amenity"~"^(hospital|clinic|pharmacy|doctors|dentist|fuel|bank|atm|post_office|police|bus_station|ferry_terminal|school|college|university|kindergarten|mosque|place_of_worship|marketplace|library|courthouse|townhall|fire_station|car_rental|taxi|veterinary|bureau_de_change|charging_station|community_centre|arts_centre|cinema|theatre|parking)$"]({BBOX});
      node["shop"~"^(supermarket|mall|department_store|convenience|bakery|butcher|mobile_phone|telecommunication|electronics|hardware|car_repair|motorcycle|motorcycle_repair|tyres|optician|beauty|hairdresser|laundry|greengrocer|seafood|spices|books|stationery|clothes|shoes|gift|jewelry|florist|confectionery|travel_agency|alcohol|kiosk)$"]({BBOX});
      node["tourism"~"^(hotel|resort|guest_house|hostel|apartment|attraction|museum|gallery|viewpoint|aquarium|theme_park|information)$"]({BBOX});
      node["highway"="bus_stop"]["name"]({BBOX});
    );
    out body;
    """

    poi_areas_query = f"""
    [out:json][timeout:130];
    (
      way["name"][!"highway"]({BBOX});
      way["name:ar"][!"highway"]({BBOX});
      way["name:en"][!"highway"]({BBOX});
      way["brand"][!"highway"]({BBOX});
      way["addr:housename"]({BBOX});
      way["amenity"~"^(hospital|clinic|pharmacy|fuel|bank|post_office|police|bus_station|school|college|university|place_of_worship|marketplace|library|courthouse|townhall|fire_station|parking)$"]({BBOX});
      way["shop"~"^(supermarket|mall|department_store)$"]({BBOX});
      way["tourism"~"^(hotel|resort|attraction|museum|aquarium|theme_park)$"]({BBOX});
      relation["name"][!"route"][!"boundary"]({BBOX});
      relation["name:ar"][!"route"][!"boundary"]({BBOX});
    );
    out center;
    """

    coast_query = f"""
    [out:json][timeout:70];
    (
      way["natural"="coastline"]({BBOX});
    );
    (._;>;);
    out body;
    """

    roads_raw = query_overpass(roads_query, "roads")

    poi_elements = []
    for q, lbl in [(poi_nodes_query, "poi-nodes"), (poi_areas_query, "poi-areas")]:
        try:
            poi_elements.extend(query_overpass(q, lbl).get("elements", []))
        except Exception as e:
            print(f"[{lbl}] Warning: {e}", flush=True)

    try:
        coast_raw = query_overpass(coast_query, "coastline")
        sea_lines, islands = stitch_coastlines(coast_raw)
        print(f"[coastline] Stitched {len(sea_lines)} coast chains, {len(islands)} islands", flush=True)
    except Exception as e:
        print(f"[coastline] Warning: {e}", flush=True)
        sea_lines, islands = [], []

    osm_nodes = {}
    osm_ways = []
    for el in roads_raw.get("elements", []):
        t = el.get("type")
        if t == "node":
            osm_nodes[el["id"]] = (el["lat"], el["lon"])
        elif t == "way":
            tags = el.get("tags", {})
            hw = tags.get("highway", "")
            if hw not in ROAD_CLASSES:
                continue
            if tags.get("access") in ("private", "no", "customers"):
                continue
            if tags.get("motor_vehicle") in ("no", "private") or tags.get("motorcycle") in ("no", "private") or tags.get("vehicle") in ("no", "private"):
                continue
            if tags.get("foot") == "designated" and tags.get("motor_vehicle") != "yes":
                continue
            if tags.get("narrow") == "yes":
                continue
            if hw == "service" and tags.get("service") in ("parking_aisle", "driveway", "alley", "emergency_access"):
                continue
            if hw == "track" and tags.get("surface") not in ("asphalt", "paved", "concrete") and tags.get("motor_vehicle") != "yes":
                continue
            raw_w = tags.get("width", "").split(";")[0].replace("~", "").replace("m", "").strip()
            try:
                if raw_w and float(raw_w) < 2.3:
                    continue
            except ValueError:
                pass
            nds = [n for n in el.get("nodes", []) if n in osm_nodes]
            if len(nds) < 2:
                continue
            osm_ways.append((el["id"], tags, nds))

    print(f"Filtered ways: {len(osm_ways)}, total raw nodes: {len(osm_nodes)}", flush=True)
    if len(osm_ways) < 200:
        raise RuntimeError(f"Too few Hurghada roads downloaded ({len(osm_ways)}). Aborting.")

    adj = defaultdict(set)
    for _, _, nds in osm_ways:
        for i in range(len(nds) - 1):
            u, v = nds[i], nds[i + 1]
            adj[u].add(v)
            adj[v].add(u)

    visited = set()
    largest_comp = set()
    for start_node in adj:
        if start_node in visited:
            continue
        comp = set()
        q = deque([start_node])
        visited.add(start_node)
        while q:
            cur = q.popleft()
            comp.add(cur)
            for nxt in adj[cur]:
                if nxt not in visited:
                    visited.add(nxt)
                    q.append(nxt)
        if len(comp) > len(largest_comp):
            largest_comp = comp

    print(f"Main connected road component: {len(largest_comp)} nodes", flush=True)

    node_id_to_idx = {}
    nodes_flat = []

    def get_node_idx(osm_id):
        idx = node_id_to_idx.get(osm_id)
        if idx is None:
            idx = len(node_id_to_idx)
            node_id_to_idx[osm_id] = idx
            lat, lon = osm_nodes[osm_id]
            nodes_flat.append(int(round(lat * COORD_SCALE)))
            nodes_flat.append(int(round(lon * COORD_SCALE)))
        return idx

    name_to_idx = {"": 0}
    names_list = [""]

    def get_name_idx(name_str):
        s = (name_str or "").strip()
        if not s:
            return 0
        idx = name_to_idx.get(s)
        if idx is None:
            idx = len(names_list)
            name_to_idx[s] = idx
            names_list.append(s)
        return idx

    ways_compact = []
    street_pois = {}

    for way_id, tags, nds in osm_ways:
        if nds[0] not in largest_comp:
            continue
        hw = tags["highway"]
        rclass = ROAD_CLASSES[hw]
        junction = tags.get("junction", "")
        is_roundabout = junction in ("roundabout", "circular")
        is_link = hw.endswith("_link")

        flags = 0
        if is_roundabout:
            flags |= 1
        if is_link:
            flags |= 2

        ow_tag = tags.get("oneway", "")
        if ow_tag in ("yes", "true", "1") or is_roundabout:
            oneway = 1
        elif ow_tag == "-1":
            oneway = -1
        else:
            oneway = 0

        display_name, secondary_name, alias_str = collect_aliases(tags)
        n_idx = get_name_idx(display_name)
        mapped_nodes = [get_node_idx(n) for n in nds]
        ways_compact.append([int(way_id), rclass, oneway, n_idx, flags] + mapped_nodes)

        if display_name and display_name.lower() not in street_pois:
            mid_nid = nds[len(nds) // 2]
            mlat, mlon = osm_nodes[mid_nid]
            cat = "ميدان" if is_roundabout else "شارع"
            prio = 1 if is_roundabout else 3
            street_pois[display_name.lower()] = [
                int(round(mlat * COORD_SCALE)),
                int(round(mlon * COORD_SCALE)),
                display_name,
                secondary_name,
                cat,
                prio,
                alias_str,
            ]

    cat_map = {
        "hotel": ("فندق", 1), "resort": ("منتجع", 1), "guest_house": ("فندق", 2), "hostel": ("فندق", 2), "apartment": ("فندق", 2),
        "hospital": ("مستشفى", 1), "clinic": ("عيادة", 2), "pharmacy": ("صيدلية", 1), "doctors": ("عيادة", 2), "dentist": ("عيادة", 2), "veterinary": ("بيطري", 3),
        "library": ("مكتبة", 1), "community_centre": ("مركز ثقافي", 1), "arts_centre": ("مركز ثقافي", 1),
        "sports_centre": ("نادي", 1), "stadium": ("نادي", 1), "fitness_centre": ("جيم", 2), "pitch": ("ملعب", 2), "swimming_pool": ("حمام سباحة", 3),
        "fuel": ("بنزينة", 1), "charging_station": ("شحن كهرباء", 2), "bank": ("بنك", 2), "atm": ("ATM", 2), "bureau_de_change": ("صرافة", 2), "post_office": ("بريد", 1),
        "restaurant": ("مطعم", 2), "cafe": ("كافيه", 2), "fast_food": ("مطعم", 2), "bakery": ("مخبز", 2), "ice_cream": ("آيس كريم", 3), "bar": ("بار", 3), "nightclub": ("سهر", 3),
        "mall": ("مول", 1), "supermarket": ("سوبر ماركت", 1), "department_store": ("مول", 1), "convenience": ("ماركت", 2), "kiosk": ("كشك", 3),
        "butcher": ("جزار", 3), "greengrocer": ("خضار", 3), "seafood": ("سمك", 2), "spices": ("عطارة", 3), "confectionery": ("حلواني", 2), "florist": ("ورد", 3),
        "mobile_phone": ("اتصالات", 2), "telecommunication": ("اتصالات", 2), "electronics": ("إلكترونيات", 2), "hardware": ("حدايد وبويات", 3),
        "car_repair": ("ميكانيكي", 2), "motorcycle": ("موتوسيكلات", 1), "motorcycle_repair": ("ميكانيكي موتوسيكل", 1), "tyres": ("كاوتش", 2), "car_rental": ("تأجير سيارات", 2),
        "laundry": ("دراي كلين", 3), "hairdresser": ("حلاق", 3), "beauty": ("كوافير", 3), "optician": ("نظارات", 3),
        "clothes": ("ملابس", 3), "shoes": ("أحذية", 3), "gift": ("هدايا", 3), "jewelry": ("مجوهرات", 3), "books": ("مكتبة", 2), "stationery": ("مكتبة", 2),
        "travel_agency": ("سياحة", 3), "dive_centre": ("غطس", 2), "diving_centre": ("غطس", 2),
        "mosque": ("مسجد", 1), "place_of_worship": ("مسجد", 1), "church": ("كنيسة", 1),
        "school": ("مدرسة", 2), "college": ("كلية", 2), "university": ("جامعة", 1), "kindergarten": ("حضانة", 2),
        "police": ("شرطة", 1), "fire_station": ("مطافي", 1), "townhall": ("مبنى حكومي", 1), "courthouse": ("محكمة", 1), "government": ("مبنى حكومي", 1),
        "bus_station": ("موقف", 1), "bus_stop": ("محطة باص", 2), "station": ("موقف", 1), "ferry_terminal": ("ميناء", 1), "aerodrome": ("مطار", 1), "taxi": ("تاكسي", 2), "parking": ("جراج", 2),
        "beach": ("شاطئ", 1), "marina": ("مارينا", 1), "attraction": ("معلم", 1), "museum": ("متحف", 1), "gallery": ("معرض", 2), "viewpoint": ("مطل", 2), "aquarium": ("معلم", 1), "theme_park": ("أكوا بارك", 1), "water_park": ("أكوا بارك", 1), "cinema": ("سينما", 1), "theatre": ("مسرح", 2), "park": ("حديقة", 2),
        "square": ("ميدان", 1), "marketplace": ("سوق", 1), "commercial": ("تجاري", 2), "residential": ("كمبوند", 2),
    }

    district_places = {"suburb", "neighbourhood", "quarter", "district", "town", "city", "locality", "village"}

    raw_pois = []
    districts_list = []
    seen_districts = set()
    seen_elem_ids = set()

    for el in poi_elements:
        eid = (el.get("type"), el.get("id"))
        if eid in seen_elem_ids:
            continue
        seen_elem_ids.add(eid)

        tags = el.get("tags", {})
        if "lat" in el and "lon" in el:
            lat, lon = el["lat"], el["lon"]
        elif "center" in el:
            lat, lon = el["center"]["lat"], el["center"]["lon"]
        else:
            continue

        if not (MIN_LAT <= lat <= MAX_LAT and MIN_LON <= lon <= MAX_LON):
            continue

        place_tag = tags.get("place", "")
        raw_cat = (
            tags.get("tourism")
            or tags.get("amenity")
            or tags.get("shop")
            or tags.get("leisure")
            or tags.get("aeroway")
            or tags.get("office")
            or tags.get("healthcare")
            or tags.get("craft")
            or tags.get("highway")
            or tags.get("building")
            or tags.get("landuse")
            or ""
        )
        if raw_cat == "place_of_worship" and tags.get("religion") == "christian":
            raw_cat = "church"

        if place_tag in district_places:
            cat, prio = "منطقة", 1
        else:
            cat, prio = cat_map.get(raw_cat, ("مكان", 3))

        arabic_hint = cat if cat not in ("مكان", "شارع") else ""
        primary, secondary, alias_str = collect_aliases(tags, extra_arabic_hint=arabic_hint)
        if not primary:
            # Unnamed essential POI (fuel/pharmacy/ATM/hospital/bus_stop/etc.) -> keep only if notable category!
            if raw_cat in ("fuel", "pharmacy", "hospital", "atm", "bank", "post_office", "police", "bus_station", "mosque", "church", "supermarket", "marketplace", "motorcycle_repair"):
                primary = cat
                alias_str = raw_cat
            else:
                continue
        if len(primary) < 2:
            continue

        if place_tag in district_places:
            dkey = normalize_key(primary)
            if dkey and dkey not in seen_districts:
                seen_districts.add(dkey)
                districts_list.append([int(round(lat * COORD_SCALE)), int(round(lon * COORD_SCALE)), primary])
        else:
            low_all = f"{primary} {secondary} {alias_str}".lower()
            if any(k in low_all for k in (
                "مكتبة", "مكتبه", "نادي", "موقف", "فندق", "مستشفى", "مستشفي", "مول", "ميدان", "مسجد",
                "مارينا", "مطار", "بنزينة", "بنزينه", "سوق", "شاطئ", "قرية", "قريه", "كمبوند", "كنيسة",
                "صيدلية", "صيدليه", "سوبر ماركت", "فودافون", "اورنج", "اتصالات", "بريد", "محكمة",
                "library", "club", "hotel", "resort", "mall", "hospital", "station", "marina",
                "airport", "mosque", "church", "square", "plaza", "carrefour", "senzo", "hilton",
                "sheraton", "vodafone", "orange", "etisalat", "spinneys", "pharmacy", "total", "mobil"
            )):
                prio = min(prio, 1)

        raw_pois.append([
            int(round(lat * COORD_SCALE)),
            int(round(lon * COORD_SCALE)),
            primary,
            secondary,
            cat,
            prio,
            alias_str,
        ])

    # Smart Arabic+English & proximity deduplication (merges e.g. "فندق كناري الغردقه" + "Canary hotel" within 110m!)
    def has_arabic(s: str) -> bool:
        return any("\u0600" <= ch <= "\u06FF" for ch in s)

    pois_grid = defaultdict(list)
    pois_list = []

    def poi_cell(lat, lon):
        return (int(math.floor(lat / 0.0012)), int(math.floor(lon / 0.0012)))

    def tokens_for(item):
        all_txt = f"{item[2]} {item[3]} {item[6]}".replace("|", " ")
        nk = normalize_key(all_txt)
        stop = {"al", "el", "the", "hotel", "resort", "hurghada", "غردقه", "الغردقه", "فندق", "منتجع", "شارع", "street", "road", "st", "mall", "مول", "مسجد", "mosque", "ماركت", "market", "مكان"}
        toks = {t for t in nk.split() if len(t) >= 3 and t not in stop}
        return nk, toks

    # Sort so Arabic-named & higher-priority entries come first
    raw_pois.sort(key=lambda p: (p[5], 0 if has_arabic(p[2]) else 1, -len(p[3]), -len(p[6])))

    merged_count = 0
    for p in raw_pois:
        lat, lon = p[0] / COORD_SCALE, p[1] / COORD_SCALE
        p_norm, p_toks = tokens_for(p)
        p_p2_norm = normalize_key(p[2])
        p_cat = p[4]

        cy, cx = poi_cell(lat, lon)
        dup_target = None
        for dy in (-1, 0, 1):
            for dx in (-1, 0, 1):
                for existing in pois_grid.get((cy + dy, cx + dx), ()):
                    elat, elon = existing[0] / COORD_SCALE, existing[1] / COORD_SCALE
                    d = haversine_m(lat, lon, elat, elon)
                    if d > 110:
                        continue
                    e_p2_norm = normalize_key(existing[2])
                    e_s_norm = normalize_key(existing[3])
                    e_all_norm, e_toks = tokens_for(existing)
                    exact_same = (d < 90 and (p_p2_norm == e_p2_norm or (e_s_norm and p_p2_norm == e_s_norm) or (p_p2_norm in e_all_norm and len(p_p2_norm) >= 5)))
                    same_cat_overlap = (d < 90 and existing[4] == p_cat and p_toks and e_toks and len(p_toks & e_toks) >= 1 and p_cat in ("فندق", "منتجع", "مول", "مستشفى", "مسجد", "كنيسة", "بنزينة", "موقف", "سوبر ماركت", "صيدلية", "بنك", "مارينا", "بريد"))
                    if exact_same or same_cat_overlap:
                        dup_target = existing
                        break
                if dup_target is not None:
                    break
            if dup_target is not None:
                break

        if dup_target is not None:
            merged_count += 1
            # Merge missing English subtitle & extra aliases
            if not dup_target[3] and p[2].lower() != dup_target[2].lower():
                dup_target[3] = p[2]
            existing_aliases = {x.lower() for x in ([dup_target[2], dup_target[3]] + dup_target[6].split("|")) if x}
            extras = [x for x in ([p[2], p[3]] + p[6].split("|")) if x and x.lower() not in existing_aliases]
            if extras:
                combined = [x for x in dup_target[6].split("|") if x] + extras
                dup_target[6] = "|".join(combined[:12])
            dup_target[5] = min(dup_target[5], p[5])
        else:
            pois_list.append(p)
            pois_grid[(cy, cx)].append(p)

    print(f"POIs after smart Arabic+English dedup: {len(pois_list)} (merged {merged_count} duplicates)", flush=True)

    # Static verified Hurghada essentials
    all_poi_names_norm = {normalize_key(f"{p[2]} {p[3]} {p[6]}") for p in pois_list}
    for slat, slon, ar_n, en_n, cat, prio, aliases in VERIFIED_STATIC_POIS:
        if any(haversine_m(slat, slon, p[0] / COORD_SCALE, p[1] / COORD_SCALE) < 55 and ("vodafone" in p[2].lower() or "فودافون" in p[2]) for p in pois_list):
            continue
        pois_list.append([int(round(slat * COORD_SCALE)), int(round(slon * COORD_SCALE)), ar_n, en_n, cat, prio, aliases])
        all_poi_names_norm.add(normalize_key(f"{ar_n} {en_n}"))

    # Verified Nominatim enrichment for famous Hurghada landmarks if missing
    added_nom = 0
    for ar_name, en_name, cat, nom_q in KEY_HURGHADA_LANDMARKS:
        ar_k = normalize_key(ar_name)
        en_k = normalize_key(en_name)
        if any((ar_k and ar_k in n) or (en_k and en_k in n) for n in all_poi_names_norm):
            continue
        res = nominatim_lookup_hurghada(nom_q)
        time.sleep(1.05)
        if res is not None:
            lat, lon = res
            print(f"[enrichment] Added: {ar_name} ({en_name}) @ {lat:.5f},{lon:.5f}", flush=True)
            pois_list.append([
                int(round(lat * COORD_SCALE)),
                int(round(lon * COORD_SCALE)),
                ar_name,
                en_name,
                cat,
                1,
                f"{en_name}|{cat}",
            ])
            all_poi_names_norm.add(normalize_key(f"{ar_name} {en_name}"))
            added_nom += 1

    # Add street & roundabout entries (skip exact dupes)
    seen_street_keys = {(normalize_key(p[2]), round(p[0] / COORD_SCALE, 3), round(p[1] / COORD_SCALE, 3)) for p in pois_list}
    for sp in street_pois.values():
        key = (normalize_key(sp[2]), round(sp[0] / COORD_SCALE, 3), round(sp[1] / COORD_SCALE, 3))
        if key not in seen_street_keys:
            seen_street_keys.add(key)
            pois_list.append(sp)

    payload = {
        "meta": {
            "city": "Hurghada",
            "coordScale": COORD_SCALE,
            "minLat": MIN_LAT,
            "maxLat": MAX_LAT,
            "minLon": MIN_LON,
            "maxLon": MAX_LON,
            "nodeCount": len(node_id_to_idx),
            "wayCount": len(ways_compact),
            "poiCount": len(pois_list),
            "districtCount": len(districts_list),
        },
        "nodes": nodes_flat,
        "ways": ways_compact,
        "names": names_list,
        "pois": pois_list,
        "districts": districts_list,
        "coast": sea_lines,
        "islands": islands,
    }

    root_dir = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    out_path = os.path.join(root_dir, "app", "src", "main", "assets", "hurghada_map.bin")
    os.makedirs(os.path.dirname(out_path), exist_ok=True)
    raw_bytes = json.dumps(payload, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    with gzip.open(out_path, "wb", compresslevel=9) as gz:
        gz.write(raw_bytes)

    gz_size = os.path.getsize(out_path)
    print(
        f"SUCCESS! Wrote {out_path}: {len(node_id_to_idx)} nodes, {len(ways_compact)} ways, "
        f"{len(pois_list)} POIs (+{added_nom} enriched, -{merged_count} merged dupes), "
        f"{len(districts_list)} districts | Raw={len(raw_bytes)/1024:.1f} KB -> BIN={gz_size/1024:.1f} KB",
        flush=True,
    )

if __name__ == "__main__":
    main()
