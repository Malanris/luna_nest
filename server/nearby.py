"""Public, read-only regional place catalogue. No account or location history."""
from __future__ import annotations

from contextlib import closing
import json
import logging
import math
import os
from pathlib import Path
import sqlite3
import psycopg
from threading import BoundedSemaphore
from typing import Annotated

from fastapi import APIRouter, FastAPI, HTTPException, Request
from fastapi.responses import FileResponse
from pydantic import BaseModel, ConfigDict, Field

from nearby_registry import ATTRIBUTION, point_id, register_nearby_admin_routes
from nearby_data import (SCHEMA, MAX_CATALOG, MAX_PLACES, MAX_RESPONSE, MAX_CANDIDATES_PER_PACK,
                         MAX_INTERSECTING_PACKS, HEX, RADIUS_EARTH_M, load_catalog)

LOG = logging.getLogger(__name__)


class SearchInput(BaseModel):
    model_config = ConfigDict(extra="forbid")
    lat: Annotated[float, Field(strict=True, ge=-90, le=90, allow_inf_nan=False)]
    lon: Annotated[float, Field(strict=True, ge=-180, le=180, allow_inf_nan=False)]
    radius_m: Annotated[int, Field(strict=True, ge=1, le=5000)]


def distance_m(a, b, x, y):
    phi, other = math.radians(a), math.radians(x)
    h = math.sin((other - phi) / 2)**2 + math.cos(phi) * math.cos(other) * math.sin(math.radians(y - b) / 2)**2
    return 2 * RADIUS_EARTH_M * math.asin(math.sqrt(max(0.0, min(1.0, h))))


def bounding_window(lat, lon, radius):
    angle = radius / RADIUS_EARTH_M
    delta = math.degrees(angle)
    south, north = max(-90, lat - delta), min(90, lat + delta)
    if south == -90 or north == 90:
        return south, north, [(-180, 180)]
    ratio = math.sin(angle) / math.cos(math.radians(lat))
    lon_delta = math.degrees(math.asin(min(1.0, ratio)))
    west, east = lon - lon_delta, lon + lon_delta
    if west < -180:
        return south, north, [(west + 360, 180), (-180, east)]
    if east > 180:
        return south, north, [(west, 180), (-180, east - 360)]
    return south, north, [(west, east)]


def intersects(pack, south, north, ranges):
    ps, pw, pn, pe = pack.meta["bounds"]
    return ps <= north and south <= pn and any(pw <= e and w <= pe for w, e in ranges)


def search_catalog(packs, incoming, registry=None):
    # Do not log, persist, attach account IDs to or cache location.
    # The official client rounds already; round independently here as well.
    lat, lon = round(incoming.lat, 2), round(incoming.lon, 2)
    if lon == 180:
        lon = -180.0
    south, north, ranges = bounding_window(lat, lon, incoming.radius_m)
    covered = any(p.covers(lat, lon) or (lon == -180 and p.covers(lat, 180)) for p in packs)
    relevant = [p for p in packs if intersects(p, south, north, ranges)]
    truncated = len(relevant) > MAX_INTERSECTING_PACKS
    attributions = set()
    found = {}
    overrides = registry.search_overlay([p.meta["id"] for p in relevant[:MAX_INTERSECTING_PACKS]],
                                        south, north, ranges) if registry is not None else {}
    corrected_packs = {r["pack_id"] for r in overrides.values() if r["pack_id"] is not None}
    for p in relevant[:MAX_INTERSECTING_PACKS]:
        qualifier = " OR ".join("(lon BETWEEN ? AND ?)" for _ in ranges)
        params = [south, north, *(v for bounds in ranges for v in bounds)]
        # SQL indexed bounding window, bounded candidate rows; select nearest
        # approximate candidates before an exact spherical-distance filter.
        cos2 = math.cos(math.radians(lat))**2
        dl = "min(abs(lon-?),360-abs(lon-?))"
        query = f"""SELECT lat,lon,names FROM places
            WHERE lat BETWEEN ? AND ? AND ({qualifier})
            ORDER BY (lat-?)*(lat-?) + ?*{dl}*{dl}, rowid LIMIT ?"""
        params += [lat, lat, cos2, lon, lon, lon, lon, MAX_CANDIDATES_PER_PACK + 1]
        with closing(sqlite3.connect(p.index.as_uri() + "?mode=ro&immutable=1", uri=True)) as db:
            rows = db.execute(query, params).fetchall()
        attributions.add(p.meta["attribution"])
        if len(rows) > MAX_CANDIDATES_PER_PACK:
            truncated = True
        for x, y, raw in rows[:MAX_CANDIDATES_PER_PACK]:
            d = distance_m(lat, lon, x, y)
            if d <= incoming.radius_m:
                names = tuple(json.loads(raw))
                pack_id = p.meta["id"]
                if pack_id in corrected_packs and point_id(pack_id, x, y, names) in overrides:
                    continue
                key = (x, y, names)
                found[key] = d
    for row in overrides.values():
        payload = row["payload"]
        if payload is None:
            continue
        x, y = payload["lat"], payload["lon"]
        if not south <= x <= north or not any(w <= y <= e for w, e in ranges):
            continue
        d = distance_m(lat, lon, x, y)
        if d <= incoming.radius_m:
            found[(x, y, tuple(payload["names"]))] = d
            attributions.add(row["attribution"])
            attributions.add(ATTRIBUTION)
    places = []
    size = 0
    for (x, y, names), _distance in sorted(found.items(), key=lambda item: (item[1], item[0])):
        row = dict(lat=x, lon=y, names=names)
        row_size = len(json.dumps(row, ensure_ascii=False, separators=(",", ":")).encode("utf-8")) + 1
        if len(places) >= MAX_PLACES or size + row_size > MAX_RESPONSE - MAX_CATALOG:
            truncated = True
            break
        places.append(row)
        size += row_size
    return dict(schema=SCHEMA, covered=covered, places=places, attributions=sorted(attributions), truncated=truncated)


def register_nearby_routes(app: FastAPI, directory=None):
    """No effect on auth, DB, or startup if optional catalogue is unavailable."""
    if directory is None:
        directory = os.environ.get("NEST_NEARBY_DATA_DIR", str(Path(__file__).with_name("nearby-data")))
    bad_catalog = False
    try:
        packs = load_catalog(directory)
    except (OSError, sqlite3.Error, TypeError, ValueError, KeyError, AttributeError, OverflowError):
        LOG.error("Regional place catalogue failed validation; nearby endpoints unavailable")
        packs = ()
        bad_catalog = True
    by_id = {p.meta["id"]: p for p in packs}
    router = APIRouter(prefix="/v1/nearby")
    capacity = BoundedSemaphore(4)

    def verify():
        if bad_catalog:
            raise HTTPException(503, detail="nearby_catalog_unavailable")

    @router.get("/catalog")
    def catalog():
        verify()
        return dict(schema=SCHEMA, packs=[p.meta for p in packs])

    @router.get("/packs/{id}")
    def download(id: str):
        verify()
        pack = by_id.get(id) if HEX.fullmatch(id) else None
        if pack is None:
            raise HTTPException(404, detail="nearby_pack_not_found")
        return FileResponse(pack.raw, media_type="application/gzip",
                            filename=id + ".jsonl.gz", headers={"X-Content-Type-Options": "nosniff"})

    @router.post("/search")
    def search(incoming: SearchInput, request: Request):
        verify()
        if not capacity.acquire(blocking=False):
            raise HTTPException(429, detail="nearby_search_busy", headers={"Retry-After": "5"})
        try:
            registry = getattr(request.app.state, "nearby_registry", None)
            return search_catalog(packs, incoming, registry)
        except (OSError, sqlite3.Error, ValueError, psycopg.Error):
            raise HTTPException(503, detail="nearby_catalog_unavailable") from None
        finally:
            capacity.release()

    app.include_router(router)
    register_nearby_admin_routes(app, packs, bad_catalog)
