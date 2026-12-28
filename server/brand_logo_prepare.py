#!/usr/bin/env python3
"""Build a signed-update-compatible, immutable Python data module from reviewed assets.

The input comes from a human-reviewed Wikimedia Commons manifest and normalized
PNGs; this tool does not fetch files or infer copyright license status.
"""
from __future__ import annotations

import argparse
import base64
import json
import os
from pathlib import Path
import re
import tempfile

from brand_logo_catalog import (MAX_CATALOG_BYTES, MAX_DATA_MODULE_BYTES, MAX_IMAGE_BYTES,
                                MAX_LOGOS, PUBLIC_FIELDS, REQUIRED_FIELDS, bundle_bytes, catalog_bytes,
                                checked_metadata, prepare_logos)

FILENAME = re.compile(r"[A-Za-z0-9][A-Za-z0-9_.-]{0,100}\.png\Z")


def bounded_file(path, maximum):
    path = Path(path)
    if path.is_symlink() or not path.is_file() or not 1 <= path.stat().st_size <= maximum:
        raise ValueError("Input must be a regular, bounded file")
    with path.open("rb") as stream:
        raw = stream.read(maximum + 1)
    if not 1 <= len(raw) <= maximum:
        raise ValueError("Input changed or exceeds limit")
    return raw


def unique_json(raw):
    def pairs(items):
        result = {}
        for key, value in items:
            if key in result:
                raise ValueError("Duplicate manifest key")
            result[key] = value
        return result
    return json.loads(raw.decode("utf-8"), object_pairs_hook=pairs)


def generate(input_dir, output):
    input_dir = Path(input_dir)
    output = Path(output)
    manifest = unique_json(bounded_file(input_dir / "manifest.json", MAX_CATALOG_BYTES))
    if (not isinstance(manifest, dict) or set(manifest) != {"schema", "logos"} or
            type(manifest["schema"]) is not int or manifest["schema"] != 1 or
            not isinstance(manifest["logos"], list) or len(manifest["logos"]) > MAX_LOGOS):
        raise ValueError("Unexpected logo manifest structure")
    image_dir = input_dir / "images"
    if image_dir.is_symlink() or not image_dir.is_dir():
        raise ValueError("Expected reviewed images directory")
    rows = []
    for row in manifest["logos"]:
        if not isinstance(row, dict) or set(row) not in (REQUIRED_FIELDS | {"filename"}, PUBLIC_FIELDS | {"filename"}):
            raise ValueError("Unexpected logo manifest fields")
        filename = row["filename"]
        if not isinstance(filename, str) or not FILENAME.fullmatch(filename):
            raise ValueError("Unsafe logo image filename")
        meta = checked_metadata({key: row[key] for key in PUBLIC_FIELDS if key in row})
        data = bounded_file(image_dir / filename, MAX_IMAGE_BYTES)
        rows.append(dict(meta, image_b64=base64.b64encode(data).decode("ascii")))
    # Same exact validation as production; rejects conflicting aliases and mismatched hashes.
    logos = prepare_logos(rows)
    catalog_bytes(logos)
    bundle_bytes(logos)
    lines = ['"""Generated reviewed logo assets. See brand_logo_prepare.py and README.md."""', "ROWS = ("]
    for row in sorted(rows, key=lambda row: row["id"]):
        # Deterministic Python literals, not executable interpolated statements.
        # ascii() also preserves supplementary Unicode scalars as \U escapes.
        ordered = {key: row[key] for key in sorted(row)}
        lines.append("    " + ascii(ordered) + ",")
    document = ("\n".join([*lines, ")", ""])).encode("ascii")
    if len(document) > MAX_DATA_MODULE_BYTES:
        raise ValueError("Generated Python module exceeds signed updater budget")
    # Only replace after validation; failures leave an existing release intact.
    output.parent.mkdir(parents=True, exist_ok=True)
    temp_name = None
    try:
        with tempfile.NamedTemporaryFile(dir=output.parent, delete=False) as temp:
            temp_name = temp.name
            temp.write(document)
            temp.flush()
            os.fsync(temp.fileno())
        os.chmod(temp_name, 0o644)
        os.replace(temp_name, output)
        temp_name = None
    finally:
        if temp_name is not None:
            os.unlink(temp_name)
    return len(logos)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--input", type=Path, required=True, help="directory with manifest.json and images/")
    parser.add_argument("--output", type=Path, default=Path(__file__).with_name("brand_logo_catalog_data.py"))
    args = parser.parse_args()
    print(f"Prepared {generate(args.input, args.output)} reviewed logo assets")
