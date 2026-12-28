#!/usr/bin/env python3
"""Build a validated, licence-separated static catalogue from local .jsonl.gz packs.

Only Python's standard library is needed; no database or network credentials.
Output must not exist so a failed import cannot overwrite a working catalogue.
"""
from __future__ import annotations

import argparse
from contextlib import closing
import gzip
import json
import os
from pathlib import Path
import shutil
import sqlite3
import tempfile

from nearby_data import (SCHEMA, MAX_PACKS, MAX_COMPRESSED, MAX_EXPANDED, MAX_LINE,
                    MAX_ROWS, MAX_CATALOG, checked_header, checked_place,
                    city_name, pack_id, sha256_file, load_catalog)


def iter_lines(path):
    expanded = 0
    with gzip.open(path, "rb") as stream:
        while True:
            raw = stream.readline(MAX_LINE + 2)
            if not raw:
                return
            expanded += len(raw)
            if expanded > MAX_EXPANDED or len(raw.rstrip(b"\n")) > MAX_LINE:
                raise ValueError("Expanded pack or line too large")
            yield json.loads(raw.decode("utf-8"))


def prepare_pack(source, target):
    if source.is_symlink() or not source.is_file() or not 0 < source.stat().st_size <= MAX_COMPRESSED:
        raise ValueError("Invalid compressed pack")
    # Validate exactly the bytes to be served, not a mutable source file.
    pending = target / ".pending.jsonl.gz"
    shutil.copyfile(source, pending)
    size = pending.stat().st_size
    if not 0 < size <= MAX_COMPRESSED:
        raise ValueError("Invalid compressed pack")
    digest = sha256_file(pending)
    lines = iter_lines(pending)
    meta = checked_header(next(lines))
    id_ = pack_id(meta)
    index = target / (id_ + ".sqlite")
    raw = target / (id_ + ".jsonl.gz")
    if index.exists() or raw.exists():
        raise ValueError("Duplicate source/region/license; provide a single release of each")
    count = 0
    with closing(sqlite3.connect(index)) as db, db:
        db.execute("CREATE TABLE places(lat REAL NOT NULL, lon REAL NOT NULL, names TEXT NOT NULL)")
        for row in lines:
            if count >= MAX_ROWS:
                raise ValueError("Too many places")
            lat, lon, names = checked_place(row, meta["bounds"])
            db.execute("INSERT INTO places VALUES(?,?,?)",
                       (lat, lon, json.dumps(names, ensure_ascii=False, separators=(",", ":"))))
            count += 1
        if not count:
            raise ValueError("Empty pack")
        db.execute("CREATE INDEX places_lat_lon ON places(lat,lon)")
        db.execute("CREATE TABLE metadata(id TEXT,sha256 TEXT,count INTEGER)")
        db.execute("INSERT INTO metadata VALUES(?,?,?)", (id_, digest, count))
    os.replace(pending, raw)
    meta.update(id=id_, city=city_name(meta["region"]), sha256=digest, size_bytes=size,
                count=count)
    return meta


def prepare_catalog(source_dir, output_dir):
    source_dir = Path(source_dir).resolve()
    output_dir = Path(output_dir).absolute()
    if output_dir.exists() or output_dir.is_symlink():
        raise ValueError("Output directory already exists; choose a fresh directory")
    if not source_dir.is_dir():
        raise ValueError("Input must be a directory")
    files = sorted(source_dir.rglob("*.jsonl.gz"))
    if not 1 <= len(files) <= MAX_PACKS:
        raise ValueError(f"Expected 1 to {MAX_PACKS} packs")
    output_dir.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix=".nearby-", dir=output_dir.parent) as temp:
        staging = Path(temp) / "catalog"
        staging.mkdir(mode=0o755)
        metadata = [prepare_pack(p, staging) for p in files]
        manifest = (json.dumps({"schema": SCHEMA, "packs": metadata},
                               ensure_ascii=False, indent=2) + "\n").encode("utf-8")
        if len(manifest) > MAX_CATALOG:
            raise ValueError("Manifest too large")
        (staging / "catalog.json").write_bytes(manifest)
        # Nothing private is in the public POI directory, readable by container's unprivileged user.
        for file in staging.iterdir():
            file.chmod(0o644)
        verified = load_catalog(staging)
        if len(verified) != len(files):
            raise ValueError("Prepared catalogue validation failed")
        os.rename(staging, output_dir)
    return metadata


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--input", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    try:
        metadata = prepare_catalog(args.input, args.output)
    except (OSError, ValueError, KeyError, TypeError, StopIteration, sqlite3.Error) as exc:
        parser.exit(1, f"Catalogue not created: {exc}\n")
    print(f"Prepared {len(metadata)} packs, {len({m['city'] for m in metadata})} cities, "
          f"{sum(m['count'] for m in metadata):,} POIs.")


if __name__ == "__main__":
    main()
