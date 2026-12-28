"""Read-only source packs plus durable, public POI corrections.

Source identity is based on the original coordinates and names, not SQLite rowid:
a replacement pack can reorder rows without losing corrections. Different source
records remain separate (including duplicate branches from different providers).
"""
from __future__ import annotations

from contextlib import closing
import hashlib
import hmac
import json
import re
import sqlite3
import unicodedata
from uuid import uuid4

from fastapi import HTTPException, Query, Request
from psycopg import connect
from psycopg.rows import dict_row
from psycopg.types.json import Jsonb
from starlette.concurrency import run_in_threadpool

from nearby_data import checked_place, checked_text

MAX_OVERRIDES = 5000
PAGE_SIZE = 40
MAX_BODY = 8192
ADMIN_PREFIX = "/_internal/logos-admin/nearby"
TOKEN = re.compile(r"[a-f0-9]{64}")
POINT_ID = re.compile(r"(?:p-[a-f0-9]{64}-[a-f0-9]{64}|m-[a-f0-9]{32})")
ATTRIBUTION = "Luna Nest: данные, уточнённые оператором сервера"

# Mirror Android NearbyMatching.kt's explicit chain aliases; keep matching
# exact after normalization, never use fuzzy/substring matching for proximity.
ALIASES = (
    ("Пятёрочка", "Pyaterochka", "Пятерочка", "5ka", "5ка"),
    ("Магнит", "Magnit"), ("Магнит Косметик", "Magnit Cosmetic", "Magnit Kosmetik"),
    ("Перекрёсток", "Perekrestok", "Perekryostok"),
    ("Лента", "Lenta", "Гипер Лента", "Супер Лента", "Мини Лента"),
    ("ВкусВилл", "Вкус Вилл", "VkusVill"), ("Дикси", "Dixy"),
    ("Красное и Белое", "Красное & Белое", "Красное белое", "КБ", "К и Б"),
    ("Fix Price", "Фикс Прайс", "Фикспрайс"), ("DNS", "ДНС"),
    ("М.Видео", "М Видео", "M.Video", "M Video"), ("Л'Этуаль", "Летуаль", "L'Etoile", "Letual"),
    ("Рив Гош", "Rive Gauche"), ("Спортмастер", "Sportmaster"),
    ("Бристоль", "Bristol"), ("О Кей", "О’КЕЙ", "O'KEY", "Окей"),
    ("Ашан", "Auchan"), ("МЕТРО", "Metro Cash Carry", "Metro Cash & Carry"),
    ("Ригла", "Rigla"), ("Аптека 36.6", "36.6"), ("Читай город", "Читай-город", "Chitai-Gorod"),
    ("Детский мир", "Detsky Mir"), ("Лукойл", "Lukoil"),
    ("Газпромнефть", "Газпром нефть", "Gazpromneft"),
)
GENERIC = {"магазин", "shop", "store", "карта", "card", "бонусы", "аптека", "pharmacy", "супермаркет",
           "supermarket", "гипермаркет", "кафе", "cafe", "restaurant", "ресторан", "азс"}


def normalize(value):
    text = unicodedata.normalize("NFKC", value).lower().replace("ё", "е")
    return " ".join("".join(c if unicodedata.category(c)[0] in "LN" else " " for c in text).split())


ALIAS_KEYS = {normalize(name): normalize(group[0]) for group in ALIASES for name in group}
ALIAS_DISPLAY = {normalize(group[0]): group for group in ALIASES}


def network_key(value):
    name = normalize(value)
    for prefix in ("бонусная карта ", "карта ", "loyalty card "):
        if name.startswith(prefix):
            name = name[len(prefix):]
    for suffix in (" бонусная карта", " карта", " loyalty card", " card"):
        if name.endswith(suffix):
            name = name[:-len(suffix)]
    name = name.strip()
    if len(name) < 2 or name in GENERIC or not any(c.isalpha() for c in name):
        return None
    return ALIAS_KEYS.get(name, name)


def accepted_names(names):
    """Actual source spellings plus known equivalent Android chain names."""
    result = []
    for n in names:
        key = network_key(n)
        if key is not None:
            for value in (n, *ALIAS_DISPLAY.get(key, ())):
                if network_key(value) == key and value not in result:
                    result.append(value)
    return result


def point_id(pack_id, lat, lon, names):
    # Preserve exact coordinate values and ignore only source alias ordering.
    raw = json.dumps([float(lat), float(lon), sorted(set(names))],
                     ensure_ascii=False, separators=(",", ":"))
    return "p-" + pack_id + "-" + hashlib.sha256(raw.encode()).hexdigest()


def point_payload(lat, lon, names):
    return {"lat": float(lat), "lon": float(lon), "names": list(names)}


def source_point(pack, lat, lon, names):
    return dict(id=point_id(pack.meta["id"], lat, lon, names), city=pack.meta["city"],
                pack_id=pack.meta["id"], source=pack.meta["source"], license=pack.meta["license"],
                attribution=pack.meta["attribution"], original=point_payload(lat, lon, names),
                payload=point_payload(lat, lon, names), revision=0)


def sql_points(pack):
    with closing(sqlite3.connect(pack.index.as_uri() + "?mode=ro&immutable=1", uri=True)) as db:
        for x, y, names in db.execute("SELECT lat,lon,names FROM places ORDER BY rowid"):
            yield x, y, tuple(json.loads(names))


def find_source(packs, record_id):
    if not POINT_ID.fullmatch(record_id) or not record_id.startswith("p-"):
        return None
    wanted_pack = record_id[2:66]
    for pack in packs:
        if pack.meta["id"] != wanted_pack:
            continue
        for x, y, names in sql_points(pack):
            if point_id(wanted_pack, x, y, names) == record_id:
                return source_point(pack, x, y, names)
    return None


def searchable(row, query):
    names = (row["payload"] or row["original"] or {}).get("names", [])
    if not query:
        return True
    q = normalize(query)
    if not q:
        return False
    key = network_key(query)
    return any(q in normalize(n) or (key is not None and key == network_key(n))
               for n in accepted_names(names) + list(names))


def presentation(row, present):
    names = (row["payload"] or row["original"] or {}).get("names", [])
    return dict(row, source_present=present, accepted_names=accepted_names(names))


def browse(packs, overrides, city, query, page, include_deleted):
    cities = sorted({p.meta["city"] for p in packs} | {r["city"] for r in overrides.values()})
    if not city:
        return dict(cities=cities, city="", points=[], page=0, next=False)
    if city not in cities:
        raise HTTPException(404, detail="unknown_region")
    # A stable traversal with bounded output. The user selects one city, not a
    # continent-wide scan; no location or account information is queried.
    start = page * PAGE_SIZE
    points, matched = [], 0
    unseen = {k: v for k, v in overrides.items() if v["city"] == city}
    seen = set()

    def accept(row, present):
        nonlocal matched
        if row["payload"] is None and not include_deleted:
            return False
        if not searchable(row, query):
            return False
        if matched >= start:
            points.append(presentation(row, present))
        matched += 1
        return len(points) > PAGE_SIZE

    # Corrections whose source vanished after a pack replacement are still
    # visible at the end of the list, rather than silently discarded.
    correction_sources = {r["pack_id"] for r in unseen.values()}
    for pack in packs:
        if pack.meta["city"] != city:
            continue
        for x, y, names in sql_points(pack):
            # Skip computing a digest for unrelated names unless there are
            # corrections for this pack (which could change their names).
            if (pack.meta["id"] not in correction_sources and query
                    and not searchable({"payload": {"names": names}, "original": None}, query)):
                continue
            row = source_point(pack, x, y, names)
            corrected = unseen.pop(row["id"], None)
            if corrected is not None:
                seen.add(row["id"])
            elif row["id"] in seen:
                continue
            if accept(corrected or row, True):
                return dict(cities=cities, city=city, points=points[:PAGE_SIZE], page=page, next=True)
    for row in sorted(unseen.values(), key=lambda r: r["id"]):
        if accept(row, False):
            return dict(cities=cities, city=city, points=points[:PAGE_SIZE], page=page, next=True)
    return dict(cities=cities, city=city, points=points, page=page, next=False)


class NearbyRegistry:
    def __init__(self, dsn):
        self.dsn = dsn

    def db(self):
        return connect(self.dsn, row_factory=dict_row, connect_timeout=3,
                       options="-c statement_timeout=8000")

    def overrides(self, conn=None):
        if conn is None:
            with self.db() as own:
                return self.overrides(own)
        rows = conn.execute("SELECT * FROM nest_nearby_override ORDER BY id LIMIT %s",
                            (MAX_OVERRIDES + 1,)).fetchall()
        if len(rows) > MAX_OVERRIDES:
            raise ValueError("POI correction limit exceeded")
        return {r["id"]: r for r in rows}

    def search_overlay(self, source_pack_ids, south, north, ranges):
        # Public search must not transfer the whole editor table or the original
        # payload. Return only suppression IDs from intersecting source packs
        # plus current corrected/manual points inside the rounded search window.
        qualifier = " OR ".join("((payload->>'lon')::double precision BETWEEN %s AND %s)" for _ in ranges)
        query = f"""WITH candidates AS (
            SELECT id,pack_id,attribution,payload,
                   (payload IS NOT NULL AND (payload->>'lat')::double precision BETWEEN %s AND %s
                    AND ({qualifier})) AS nearby
            FROM nest_nearby_override
        )
        SELECT id,pack_id,attribution,CASE WHEN nearby THEN payload ELSE NULL END AS payload
        FROM candidates WHERE nearby OR pack_id = ANY(%s) LIMIT %s"""
        params = [south, north, *(v for bounds in ranges for v in bounds), list(source_pack_ids), MAX_OVERRIDES + 1]
        with self.db() as conn:
            rows = conn.execute(query,params).fetchall()
        if len(rows)>MAX_OVERRIDES:
            raise ValueError("POI correction limit exceeded")
        return {r["id"]:r for r in rows}

    def point(self, packs, record_id):
        row = self.overrides().get(record_id)
        original = find_source(packs, record_id)
        result = row or original
        if not result:
            raise HTTPException(404, detail="point_not_found")
        return presentation(result, original is not None)

    def change(self, packs, data):
        action = data.get("action")
        record_id = data.get("id")
        revision = data.get("revision")
        if action not in {"save", "delete", "restore"} or "revision" not in data:
            raise ValueError("Invalid operation")
        required = {"action", "id", "revision"}
        if action == "save":
            required |= {"city", "lat", "lon", "names"}
        if set(data) != required:
            raise ValueError("Unexpected operation fields")
        if record_id is None:
            if action != "save" or revision is not None:
                raise ValueError("Invalid create")
        elif (not isinstance(record_id, str) or not POINT_ID.fullmatch(record_id)
              or type(revision) is not int or not 0 <= revision < 2**63-1):
            raise ValueError("Invalid revision")

        with self.db() as conn:
            conn.execute("SELECT pg_advisory_xact_lock(1740291)")
            all_rows = self.overrides(conn)
            current = None
            if record_id is not None:
                current = all_rows.get(record_id) or find_source(packs, record_id)
                if current is None:
                    raise HTTPException(404, detail="point_not_found")
                if current["revision"] != revision:
                    raise HTTPException(409, detail="point_changed")
            if action == "restore":
                if not current["pack_id"] or record_id not in all_rows:
                    raise ValueError("No original correction")
                # Explicitly remove the override (even if the source is now gone).
                conn.execute("DELETE FROM nest_nearby_override WHERE id=%s", (record_id,))
                return
            if action == "delete" and not current["pack_id"]:
                conn.execute("DELETE FROM nest_nearby_override WHERE id=%s", (record_id,))
                return
            if record_id not in all_rows and len(all_rows) >= MAX_OVERRIDES:
                raise HTTPException(409, detail="point_limit")

            if action == "save":
                city = checked_text(data["city"], 120)
                if current is not None and city != current["city"]:
                    raise ValueError("Cannot transfer a point to another city")
                possible = [p for p in packs if p.meta["city"] == city]
                if not possible:
                    raise ValueError("Unknown city")
                payload = None
                for pack in possible:
                    try:
                        lat, lon, names = checked_place(data, pack.meta["bounds"])
                        payload = point_payload(lat, lon, names)
                        break
                    except (ValueError, TypeError, KeyError):
                        pass
                if payload is None or not accepted_names(payload["names"]):
                    raise ValueError("Invalid store coordinates or names")
            else:
                city = current["city"]
                payload = None
                if current["payload"] is None:
                    raise HTTPException(409, detail="point_changed")

            row = current or dict(id="m-" + uuid4().hex, city=city, pack_id=None,
                                  source="operator", license="operator-provided",
                                  attribution=ATTRIBUTION, original=None, revision=0)
            conn.execute("""INSERT INTO nest_nearby_override
                (id,city,pack_id,source,license,attribution,original,payload,revision)
                VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s)
                ON CONFLICT(id) DO UPDATE SET payload=excluded.payload,revision=excluded.revision""",
                (row["id"], row["city"], row["pack_id"], row["source"], row["license"], row["attribution"],
                 Jsonb(row["original"]) if row["original"] is not None else None,
                 Jsonb(payload) if payload is not None else None, row["revision"]+1))


def register_nearby_admin_routes(app, packs, unavailable=False):
    def moderator(request):
        current = getattr(request.app.state, "nearby_registry", None)
        logo = getattr(request.app.state, "logo_registry", None)
        token = getattr(logo, "token", None)
        auth = request.headers.get("authorization", "")
        if not current or not token:
            raise HTTPException(404, detail="moderation_unavailable")
        if not auth.startswith("Bearer ") or not TOKEN.fullmatch(auth[7:]) or not hmac.compare_digest(auth[7:], token):
            raise HTTPException(401, detail="moderator_required")
        if unavailable:
            raise HTTPException(503, detail="nearby_catalog_unavailable")
        return current

    @app.get(ADMIN_PREFIX + "/list")
    def admin_list(request: Request, city: str = Query("", max_length=120), q: str = Query("", max_length=160),
                   page: int = Query(0, ge=0, le=1_000_000), deleted: bool = False):
        registry = moderator(request)
        return browse(packs, registry.overrides(), city, q, page, deleted)

    @app.get(ADMIN_PREFIX + "/point/{id}")
    def admin_point(request: Request, id: str):
        registry = moderator(request)
        if not POINT_ID.fullmatch(id):
            raise HTTPException(404, detail="point_not_found")
        return registry.point(packs, id)

    @app.post(ADMIN_PREFIX + "/change")
    async def admin_change(request: Request):
        registry = moderator(request)
        raw = bytearray()
        async for block in request.stream():
            raw.extend(block)
            if len(raw) > MAX_BODY:
                raise HTTPException(413, detail="request_too_large")
        try:
            data = json.loads(raw)
            if not isinstance(data, dict):
                raise ValueError("Invalid body")
            await run_in_threadpool(registry.change, packs, data)
        except (ValueError, TypeError, KeyError, OverflowError):
            raise HTTPException(400, detail="invalid_point") from None
        return {"ok": True}
