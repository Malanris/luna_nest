#!/usr/bin/env python3
"""Build a Luna Nest source-separated offline POI pack from local public data."""
from __future__ import annotations

import argparse
import datetime as dt
import gzip
import json
import math
import os
import re
import sys
import tempfile
import unicodedata
from pathlib import Path
from urllib.parse import urlparse

MAX_ROWS = 250_000
MAX_COMPRESSED = 32 * 1024**2
MAX_EXPANDED = 128 * 1024**2
MAX_LINE = 8192
MAX_NAMES = 6
MAX_NAME_LENGTH = 160
ODBL = "ODbL-1.0"
CDLA = "CDLA-Permissive-2.0"
CC0 = "CC0-1.0"
GEOSOURCE = "https://download.geofabrik.de/"
OVERSOURCE = "https://docs.overturemaps.org/attribution/"
# Sources in Overture Places per its official source-level licensing catalogue.
CDLA_SOURCES = {"meta", "microsoft", "pinmeto", "krick", "renderseo", "dac",
                "brightquery", "birdeye", "uberall", "opentravelalliance", "opentravel"}
CC0_SOURCES = {"alltheplaces"}
AMENITIES = {"pharmacy", "fuel", "restaurant", "fast_food", "cafe", "bank", "cinema"}
# Use both current taxonomy hierarchy and the older categories fields.
RETAIL_CATEGORIES = {
    "retail", "shopping", "shopping_and_retail", "shopping_center", "shop", "store",
    "grocery_store", "supermarket", "convenience_store", "shopping_mall",
    "department_store", "pharmacy", "drugstore", "drug_store", "fuel", "gas_station",
    "petrol_station", "food_and_drink", "restaurant", "fast_food", "fast_food_restaurant",
    "cafe", "coffee_shop", "bank", "bank_or_credit_union", "cinema", "movie_theater", "movie_theatre",
}


class PackError(ValueError):
    pass


def parse_bounds(value: str) -> tuple[float, float, float, float]:
    try:
        # CLI follows conventional lon/lat and Overture --bbox order.
        west, south, east, north = map(float, value.split(","))
    except ValueError as exc:
        raise argparse.ArgumentTypeError("bbox must be west,south,east,north") from exc
    if not all(map(math.isfinite, (west, south, east, north))) or not (
        -180 <= west < east <= 180 and -90 <= south < north <= 90
    ):
        raise argparse.ArgumentTypeError("invalid bounding box; split antimeridian areas")
    return south, west, north, east


def in_bounds(lat: float, lon: float, bounds) -> bool:
    south, west, north, east = bounds
    return math.isfinite(lat) and math.isfinite(lon) and south <= lat <= north and west <= lon <= east


def trim_text(text, limit):
    if not isinstance(text, str):
        return ""
    # No newlines/control chars in display names and metadata.
    clean = " ".join("".join(c if not unicodedata.category(c).startswith("C") else " "
                              for c in text).split())
    # Android measures String.length in UTF-16 code units.
    return clean.encode("utf-16-le")[:limit * 2].decode("utf-16-le", errors="ignore").strip()


def clean_names(values):
    result = []
    for value in values:
        value = trim_text(value, MAX_NAME_LENGTH)
        if value and value not in result:
            result.append(value)
        if len(result) >= MAX_NAMES:
            break
    return result


def normalized_key(value: str) -> str:
    return re.sub("[^a-z0-9]", "", value.lower())


def source_license(source):
    """Match explicit source license, or known provider under documented default."""
    if not isinstance(source, dict):
        return None
    dataset = source.get("dataset") or source.get("provider")
    if not isinstance(dataset, str):
        return None
    provider = normalized_key(dataset.split("/")[0])
    # Never label source-specific Apache/Foursquare data as another licence.
    if "foursquare" in provider or provider in {"fsq", "fsqosplaces"}:
        return None
    raw = source.get("license")
    if raw is not None:
        if not isinstance(raw, str):
            return None
        license_key = normalized_key(raw)
        allowed = {"cdlapermissive20": CDLA, "cdlapermissive2": CDLA,
                   "cdla20": CDLA, "cc010": CC0, "cc0": CC0}
        license = allowed.get(license_key)
        if provider in CDLA_SOURCES and license != CDLA:
            return None
        if provider in CC0_SOURCES and license != CC0:
            return None
        # Unknown source may carry unknown source-specific notice obligations;
        # use the documented named providers only.
        if provider not in CDLA_SOURCES | CC0_SOURCES:
            return None
        return license
    if provider in CDLA_SOURCES:
        return CDLA
    if provider in CC0_SOURCES:
        return CC0
    return None


def overture_license(row):
    """A record is included only when every contributing source is known and homogeneous."""
    sources = row.get("sources")
    if not isinstance(sources, list) or not sources:
        return None
    # Overture contributes a CDLA confidence calculation to every recent row.
    # This field is not exported and its provenance does not change the license
    # of coordinates/names; ignore only this exact, property-scoped annotation.
    relevant = [s for s in sources if not (
        isinstance(s, dict) and str(s.get("dataset", "")).lower() == "overture"
        and s.get("property") == "/properties/confidence"
        and s.get("license") == CDLA
    )]
    if not relevant:
        return None
    licenses = {source_license(s) for s in relevant}
    if len(licenses) == 1 and None not in licenses:
        return next(iter(licenses))
    return None


def overture_category(row):
    taxonomy = row.get("taxonomy") or {}
    categories = row.get("categories") or {}
    kinds = [row.get("basic_category"), taxonomy.get("primary"), categories.get("primary")]
    kinds.extend(taxonomy.get("hierarchy") or [])
    kinds.extend(taxonomy.get("alternates") or [])
    kinds.extend(categories.get("alternate") or [])
    return any(isinstance(c, str) and (
        c in RETAIL_CATEGORIES or c.endswith(("_store", "_shop", "_retailer", "_restaurant",
                                               "_supermarket", "_cafe", "_bank", "_pharmacy"))
    ) for c in kinds)


def name_values(obj):
    if not isinstance(obj, dict):
        return []
    common = obj.get("common") or {}
    # Arrow map columns often produce lists of (language, name) pairs.
    if isinstance(common, list):
        common = dict((item[0], item[1]) for item in common
                      if isinstance(item, (list, tuple)) and len(item) == 2)
    if not isinstance(common, dict):
        common = {}
    return [obj.get("primary"), common.get("ru"), common.get("en"),
            *[common[k] for k in sorted(common) if k not in {"ru", "en"}]]


def overture_rows(path, bounds, license):
    try:
        import pyarrow.parquet as pq
        from shapely import from_wkb
        from shapely.errors import GEOSException
    except ImportError as exc:
        raise PackError("Install requirements-overture.txt") from exc
    f = pq.ParquetFile(path)
    schema = f.schema_arrow.names
    required = {"geometry", "sources", "names"}
    if not required <= set(schema):
        raise PackError(f"Missing Overture columns: {', '.join(sorted(required-set(schema)))}")
    if not {"taxonomy", "basic_category", "categories"} & set(schema):
        raise PackError("Overture data file lacks category metadata")
    columns = [c for c in ("geometry", "sources", "names", "brand", "operating_status",
                          "basic_category", "taxonomy", "categories") if c in schema]
    counters = {"all": 0, "category": 0, "license": 0}
    for batch in f.iter_batches(batch_size=2048, columns=columns):
        for row in batch.to_pylist():
            counters["all"] += 1
            if row.get("operating_status") in ("permanently_closed", "temporarily_closed"):
                continue
            if not overture_category(row):
                continue
            counters["category"] += 1
            if overture_license(row) != license:
                continue
            counters["license"] += 1
            try:
                point = from_wkb(row["geometry"])
                if point.geom_type != "Point" or point.is_empty:
                    continue
                lat, lon = point.y, point.x
            except (TypeError, ValueError, AttributeError, GEOSException):
                continue
            if in_bounds(lat, lon, bounds):
                # Prefer actual merchant/brand, not address or personal data.
                names = clean_names(name_values((row.get("brand") or {}).get("names"))
                                    + name_values(row.get("names")))
                if names:
                    yield lat, lon, names
    print(f"Overture input {counters['all']:,}; relevant category "
          f"{counters['category']:,}; accepted source license {counters['license']:,}",
          file=sys.stderr)


def osm_names(tags):
    valid_shop = tags.get("shop") not in (None, "", "no", "vacant", "closed", "disused")
    if not valid_shop and tags.get("amenity") not in AMENITIES:
        return []
    if tags.get("disused") == "yes" or tags.get("abandoned") == "yes" or tags.get("end_date"):
        return []
    return clean_names([tags.get(k) for k in ("brand", "brand:ru", "brand:en",
                                              "name", "name:ru", "name:en")])


def geofabrik_points(path, bounds, output, index_dir):
    """Stream PBF nodes/ways and named multipolygon relations using a disk location index."""
    try:
        import osmium
        from shapely import from_wkb
        from shapely.errors import GEOSException
    except ImportError as exc:
        raise PackError("Install requirements-geofabrik.txt") from exc
    if not str(path).lower().endswith(".pbf"):
        raise PackError("Geofabrik input must be an .osm.pbf file")

    class Handler(osmium.SimpleHandler):
        def __init__(self):
            super().__init__()
            self.wkb = osmium.geom.WKBFactory()
        def node(self, node):
            names = osm_names(node.tags)
            if names and node.location.valid():
                output(node.location.lat, node.location.lon, names)
        def way(self, way):
            names = osm_names(way.tags)
            if not names or way.is_closed():
                return
            locs = [n.location for n in way.nodes if n.location.valid()]
            if locs:
                lat = sum(p.lat for p in locs) / len(locs)
                lon = sum(p.lon for p in locs) / len(locs)
                output(lat, lon, names)
        def area(self, area):
            names = osm_names(area.tags)
            if not names:
                return
            try:
                area_geometry = from_wkb(bytes.fromhex(self.wkb.create_multipolygon(area)))
                p = area_geometry.representative_point()
                if not p.is_empty:
                    output(p.y, p.x, names)
            except (RuntimeError, ValueError, TypeError, GEOSException):
                # Broken incomplete multipolygons can occur at extract boundaries.
                return

    # Sparse disk-backed node index prevents huge region extracts eating all RAM.
    with tempfile.TemporaryDirectory(prefix=".nest-osm-index-", dir=index_dir) as work:
        Handler().apply_file(path, locations=True,
                             idx=f"sparse_file_array,{Path(work) / 'node.idx'}")


def encode_line(record):
    line = (json.dumps(record, ensure_ascii=False, separators=(",", ":"), allow_nan=False)
            + "\n").encode("utf-8")
    if len(line) > MAX_LINE:
        raise PackError("line exceeds 8192 bytes")
    return line


def source_url(value, source):
    url = urlparse(value)
    if url.scheme != "https" or not url.netloc or url.username or url.password or url.port             or url.query or url.fragment:
        raise PackError("source URL must be a plain official HTTPS URL")
    allowed = ({"download.geofabrik.de"} if source == "geofabrik" else
               {"docs.overturemaps.org", "stac.overturemaps.org",
                "overturemaps-us-west-2.s3.amazonaws.com",
                "overturemaps-us-west-2.s3.us-west-2.amazonaws.com",
                "overturemapswestus2.blob.core.windows.net"})
    if url.hostname not in allowed:
        raise PackError("source URL is not an official dataset source")
    if len(value.encode("utf-8")) > 500:
        raise PackError("source URL too long")
    return value


def build(args):
    bounds = args.bbox
    region = trim_text(args.region, 120)
    release = trim_text(args.release, 80)
    if not region or not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._-]{0,79}", release):
        raise PackError("nonempty region and a valid dataset release/date identifier are required")
    if not args.input.is_file():
        raise PackError(f"input file not found: {args.input}")
    if args.input.resolve() == args.output.resolve():
        raise PackError("output must not overwrite input")
    if args.source == "geofabrik":
        license = ODBL
        attribution = ("© OpenStreetMap contributors; extract by Geofabrik GmbH. "
                       "https://www.openstreetmap.org/copyright ; ODbL 1.0: https://opendatacommons.org/licenses/odbl/1-0/")
        default_url = GEOSOURCE
    else:
        license = args.license
        attribution = ("Overture Maps Foundation; " +
                       ("CDLA Permissive 2.0 named data providers" if license == CDLA
                        else "AllThePlaces (CC0 1.0)") + ". " + OVERSOURCE
                       + (" ; https://cdla.dev/permissive-2-0/" if license == CDLA
                          else " ; https://creativecommons.org/publicdomain/zero/1.0/"))
        default_url = ("https://overturemaps-us-west-2.s3.amazonaws.com/release/"
                       + release + "/theme=places/type=place/")
    header = {
        "schema": 1, "source": args.source, "region": region,
        "generated_at": dt.datetime.now(dt.timezone.utc).isoformat(timespec="seconds").replace("+00:00", "Z"),
        "license": license, "attribution": attribution,
        "bounds": list(bounds),
        "source_url": source_url(args.source_url or default_url, args.source),
        "source_release": release,
    }

    # Stage in output dir, publish only after validating the entire pack.
    args.output.parent.mkdir(parents=True, exist_ok=True)
    fd, tempname = tempfile.mkstemp(prefix=".nest-pack-", dir=args.output.parent)
    os.close(fd)
    count = 0
    expanded = 0
    seen = set()
    try:
        with gzip.open(tempname, "wb", compresslevel=6) as out:
            line = encode_line(header)
            out.write(line)
            expanded += len(line)
            def emit(lat, lon, names):
                nonlocal count, expanded
                if not in_bounds(lat, lon, bounds):
                    return
                # Do not let rounding move a point outside the advertised extent.
                south, west, north, east = bounds
                lat, lon = max(south, min(north, round(lat, 6))), max(west, min(east, round(lon, 6)))
                key = (lat, lon, tuple(sorted(names)))
                if key in seen:
                    return
                if count >= MAX_ROWS:
                    raise PackError("more than 250,000 records: choose a smaller region")
                line = encode_line({"lat": lat, "lon": lon, "names": names})
                if expanded + len(line) > MAX_EXPANDED:
                    raise PackError("expanded pack exceeds 128 MiB: choose a smaller region")
                seen.add(key)
                out.write(line)
                count += 1
                expanded += len(line)
            if args.source == "geofabrik":
                geofabrik_points(args.input, bounds, emit, args.output.parent)
            else:
                for lat, lon, names in overture_rows(args.input, bounds, license):
                    emit(lat, lon, names)
        if not count:
            raise PackError("no named relevant places accepted; check area, source, and license")
        size = os.path.getsize(tempname)
        if size > MAX_COMPRESSED:
            raise PackError("compressed pack exceeds 32 MiB: choose a smaller region")
        os.replace(tempname, args.output)
        print(f"{args.output}: {count:,} places, {size:,} bytes gzip, {expanded:,} bytes JSONL")
    finally:
        if os.path.exists(tempname):
            os.unlink(tempname)


def main(argv=None):
    cli = argparse.ArgumentParser(description=__doc__)
    subs = cli.add_subparsers(dest="source", required=True)
    for source in ("geofabrik", "overture"):
        sub = subs.add_parser(source)
        sub.add_argument("--input", type=Path, required=True, help="Local PBF/GeoParquet extract")
        sub.add_argument("--output", type=Path, required=True, help="Destination .jsonl.gz file")
        sub.add_argument("--bbox", type=parse_bounds, required=True, metavar="WEST,SOUTH,EAST,NORTH")
        sub.add_argument("--region", required=True, help="Display name for this region")
        sub.add_argument("--release", required=True, help="Actual upstream dataset release or date")
        sub.add_argument("--source-url", help="Official location of the upstream dataset")
        if source == "overture":
            sub.add_argument("--license", choices=(CDLA, CC0), default=CDLA,
                             help="Only keep rows from the selected, documented license")
    args = cli.parse_args(argv)
    try:
        build(args)
    except (OSError, ValueError, RuntimeError) as exc:
        cli.exit(1, f"build_pack: {exc}\n")


if __name__ == "__main__":
    main()
