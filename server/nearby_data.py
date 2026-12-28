"""Validated public, source-specific regional place pack metadata and indexes."""
from __future__ import annotations

from contextlib import closing
from dataclasses import dataclass
import hashlib
import json
import math
from pathlib import Path
import re
import sqlite3


SCHEMA = 1
MAX_PACKS = 128
MAX_COMPRESSED = 32 * 1024**2
MAX_EXPANDED = 128 * 1024**2
MAX_LINE = 8192
MAX_ROWS = 250_000
MAX_CATALOG = 512 * 1024
MAX_PLACES = 5_000
MAX_RESPONSE = 5_500_000
MAX_CANDIDATES_PER_PACK = 15_000
MAX_INTERSECTING_PACKS = 16
LICENSES = {
    "geofabrik": {"ODbL-1.0"},
    "overture": {"CDLA-Permissive-2.0", "CC0-1.0"},
}
HEX = re.compile(r"[a-f0-9]{64}")
RADIUS_EARTH_M = 6_371_000.0


def checked_text(value, max_length):
    if (not isinstance(value, str) or not value.strip()
            or len(value.encode("utf-16-le")) // 2 > max_length
            or any(ord(c) < 32 or 127 <= ord(c) <= 159 for c in value)):
        raise ValueError("Invalid text")
    return value


def checked_number(value, lower, upper):
    if type(value) not in (int, float) or not math.isfinite(value) or not lower <= value <= upper:
        raise ValueError("Invalid coordinate")
    return float(value)


def checked_header(header):
    if not isinstance(header, dict) or type(header.get("schema")) is not int or header["schema"] != SCHEMA:
        raise ValueError("Invalid pack schema")
    source = checked_text(header["source"], 16)
    region = checked_text(header["region"], 120)
    license_ = checked_text(header["license"], 80)
    if license_ not in LICENSES.get(source, ()):
        raise ValueError("Unsupported source/license")
    bounds = header["bounds"]
    if not isinstance(bounds, list) or len(bounds) != 4:
        raise ValueError("Invalid pack bounds")
    south, west, north, east = [checked_number(x, -90 if i % 2 == 0 else -180,
                                                90 if i % 2 == 0 else 180)
                                for i, x in enumerate(bounds)]
    if not south < north or not west < east:
        raise ValueError("Invalid pack bounds")
    return {
        "source": source, "region": region, "license": license_,
        "generated_at": checked_text(header["generated_at"], 80),
        "attribution": checked_text(header["attribution"], 1000),
        "bounds": [south, west, north, east],
        "source_release": checked_text(header["source_release"], 100) if "source_release" in header else "",
        "source_url": checked_text(header["source_url"], 1000) if "source_url" in header else "",
    }


def pack_id(meta):
    return hashlib.sha256("\0".join(meta[key] for key in ("source", "region", "license")).encode()).hexdigest()


def city_name(region):
    # The original region remains byte-for-byte unchanged for pack identity.
    city = re.sub(r"\s*\((?:Geofabrik|Overture[^()]*)\)\s*$", "", region)
    city = re.sub(r"\s+и окрестности$", "", city)
    return checked_text(city, 120)


def checked_place(row, bounds):
    if not isinstance(row, dict):
        raise ValueError("Invalid place")
    lat = checked_number(row["lat"], bounds[0], bounds[2])
    lon = checked_number(row["lon"], bounds[1], bounds[3])
    raw_names = row["names"]
    if not isinstance(raw_names, list) or not 1 <= len(raw_names) <= 6:
        raise ValueError("Invalid names")
    names = tuple(dict.fromkeys(checked_text(n, 160).strip() for n in raw_names))
    return lat, lon, names


def sha256_file(path):
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


@dataclass(frozen=True)
class Pack:
    meta: dict
    raw: Path
    index: Path

    def covers(self, lat, lon):
        south, west, north, east = self.meta["bounds"]
        return south <= lat <= north and west <= lon <= east


def regular_file(root, filename, max_bytes):
    path = root / filename
    # Paths never derive from the request directly; only known catalogue IDs.
    if path.is_symlink() or not path.is_file() or path.stat().st_size > max_bytes:
        raise ValueError("Invalid catalogue file")
    return path


def load_catalog(root):
    root = Path(root).resolve()
    if not (root / "catalog.json").exists():
        return ()
    catalog = json.loads(regular_file(root, "catalog.json", MAX_CATALOG).read_text(encoding="utf-8"))
    rows = catalog.get("packs")
    if catalog.get("schema") != SCHEMA or not isinstance(rows, list) or len(rows) > MAX_PACKS:
        raise ValueError("Invalid catalogue")
    packs = []
    seen = set()
    for entry in rows:
        meta = checked_header({"schema": 1, **{k: v for k, v in entry.items()
                               if k not in ("source_release", "source_url") or v}})
        id_ = pack_id(meta)
        if entry.get("id") != id_ or id_ in seen:
            raise ValueError("Invalid or duplicate catalogue ID")
        seen.add(id_)
        size = entry.get("size_bytes")
        count = entry.get("count")
        digest = entry.get("sha256")
        if (type(size) is not int or not 0 < size <= MAX_COMPRESSED
                or type(count) is not int or not 0 < count <= MAX_ROWS
                or not isinstance(digest, str) or not HEX.fullmatch(digest)):
            raise ValueError("Invalid catalogue metadata")
        raw = regular_file(root, id_ + ".jsonl.gz", MAX_COMPRESSED)
        index = regular_file(root, id_ + ".sqlite", MAX_EXPANDED * 2)
        if raw.stat().st_size != size:
            raise ValueError("Catalogue size mismatch")
        if sha256_file(raw) != digest:
            raise ValueError("Catalogue checksum mismatch")
        # Index is generated from the validated pack by nearby_prepare.py.
        # Verify its matching immutable metadata before opening for requests.
        with closing(sqlite3.connect(index.as_uri() + "?mode=ro&immutable=1", uri=True)) as db:
            if db.execute("SELECT id,sha256,count FROM metadata").fetchone() != (id_, digest, count):
                raise ValueError("Catalogue index mismatch")
        meta.update(id=id_, city=checked_text(entry["city"], 120),
                    size_bytes=size, sha256=digest, count=count)
        packs.append(Pack(meta, raw, index))
    return tuple(sorted(packs, key=lambda p: (p.meta["source"] != "geofabrik", p.meta["city"], p.meta["id"])))


