"""Public read-only catalogue of reviewed brand artwork; signed defaults and moderated overrides.

No card data, outbound network requests or caller-provided filesystem paths.
"""
from __future__ import annotations

import base64
import binascii
from dataclasses import dataclass
import hashlib
import json
import logging
import re
import struct
import unicodedata
from urllib.parse import unquote, urlsplit
import zlib

from fastapi import APIRouter, FastAPI, HTTPException, Request, Response

LOG = logging.getLogger(__name__)
SCHEMA = 1
MIME = "image/png"
MAX_LOGOS = 100
MAX_IMAGE_BYTES = 48 * 1024
MAX_IMAGE_DIMENSION = 256
MAX_TOTAL_IMAGE_BYTES = 1_000_000
MAX_CATALOG_BYTES = 256 * 1024
MAX_DATA_MODULE_BYTES = 1_500_000
MAX_BUNDLE_BYTES = 2 * 1024 * 1024
MAX_ALIASES = 16
ID = re.compile(r"[a-z0-9](?:[a-z0-9-]{0,62}[a-z0-9])?\Z")
SHA256 = re.compile(r"[a-f0-9]{64}\Z")
PNG_SIGNATURE = b"\x89PNG\r\n\x1a\n"
REQUIRED_FIELDS = frozenset(("id", "brand", "aliases", "sha256", "size_bytes",
                             "mime", "license", "attribution", "source_url"))
PUBLIC_FIELDS = REQUIRED_FIELDS | {"kind"}
GENERIC_SOURCE = "https://github.com/Malanris/luna_nest"
OPERATOR_LICENSE = "User-provided (not verified)"
OPERATOR_ATTRIBUTION = "Image provided by server owner; copyright license not verified; trademark identification only"
# Image assets retain their own licenses, independently from the application.
# A copyright license does not imply a trademark license or endorsement.
ALLOWED_LICENSES = frozenset((
    "PD-textlogo", "Public domain", "CC0-1.0",
    "CC-BY-2.0", "CC-BY-2.5", "CC-BY-3.0", "CC-BY-4.0",
    "CC-BY-SA-2.0", "CC-BY-SA-2.5", "CC-BY-SA-3.0", "CC-BY-SA-4.0",
))

@dataclass(frozen=True)
class Logo:
    meta: dict
    image: bytes


def checked_text(value, maximum):
    if (not isinstance(value, str) or not value.strip() or len(value) > maximum or
            value != value.strip() or any(unicodedata.category(c).startswith("C") for c in value)):
        raise ValueError("Invalid logo text")
    return value


def checked_source_url(value, kind):
    if kind == "operator_provided":
        if value != "":
            raise ValueError("Operator-provided image must not invent a source attribution")
        return value
    value = checked_text(value, 1024)
    if kind == "generic":
        if value != GENERIC_SOURCE:
            raise ValueError("Original generic icon must credit Luna Nest")
        return value
    if any(c.isspace() or c in '<>"\\' for c in value):
        raise ValueError("Invalid logo source URL")
    source = urlsplit(value)
    # A source is an attribution page, never a URL fetched or redirected to by the API.
    # Only verified Wikimedia Commons file pages are eligible in this version.
    if (source.scheme != "https" or source.netloc != "commons.wikimedia.org" or
            source.query or source.fragment or not source.path.startswith("/wiki/File:") or
            len(source.path) <= len("/wiki/File:")):
        raise ValueError("Logo source must identify a Wikimedia Commons file")
    decoded = unquote(source.path, errors="strict")
    if any(unicodedata.category(c).startswith("C") for c in decoded):
        raise ValueError("Invalid encoded source path")
    return value


def checked_metadata(meta):
    if not isinstance(meta, dict) or set(meta) not in (REQUIRED_FIELDS, PUBLIC_FIELDS):
        raise ValueError("Unexpected logo metadata fields")
    if not isinstance(meta["id"], str) or not ID.fullmatch(meta["id"]):
        raise ValueError("Invalid logo id")
    if not isinstance(meta["sha256"], str) or not SHA256.fullmatch(meta["sha256"]):
        raise ValueError("Invalid SHA-256")
    if type(meta["size_bytes"]) is not int or not 1 <= meta["size_bytes"] <= MAX_IMAGE_BYTES:
        raise ValueError("Invalid image length")
    if meta["mime"] != MIME:
        raise ValueError("Only normalized PNG assets are accepted")
    kind = meta.get("kind", "merchant_mark")
    if kind not in ("merchant_mark", "generic", "operator_provided"):
        raise ValueError("Invalid logo kind")
    attribution = checked_text(meta["attribution"], 1200)
    if kind == "operator_provided":
        if meta["license"] != OPERATOR_LICENSE or attribution != OPERATOR_ATTRIBUTION:
            raise ValueError("Operator-provided image must explicitly disclose unverified rights")
    elif not isinstance(meta["license"], str) or meta["license"] not in ALLOWED_LICENSES:
        raise ValueError("Unrecognized reusable image license")
    if kind == "generic" and (meta["license"] != "CC0-1.0" or "not an official logo" not in attribution.casefold()):
        raise ValueError("Generic icon must be original CC0 and labeled non-official")
    aliases = meta["aliases"]
    if not isinstance(aliases, (tuple, list)) or not 1 <= len(aliases) <= MAX_ALIASES:
        raise ValueError("Invalid logo aliases")
    return dict(id=meta["id"], brand=checked_text(meta["brand"], 100),
                aliases=[checked_text(a, 100) for a in aliases],
                sha256=meta["sha256"], size_bytes=meta["size_bytes"], mime=MIME,
                license=meta["license"], attribution=attribution, kind=kind,
                source_url=checked_source_url(meta["source_url"], kind))


def validate_png(data):
    """Validate a tiny normalized, metadata-free RGB(A) PNG without adding a decoder dependency.

    Signed catalogue assets are converted offline to non-interlaced 8-bit RGB/RGBA.
    Validate the exact chunk sequence, dimensions, CRCs and bounded DEFLATE data so
    malformed images, animated PNGs, ancillary payloads and decompression bombs
    cannot be served even if an operator accidentally packs one.
    """
    if not isinstance(data, bytes) or not 1 <= len(data) <= MAX_IMAGE_BYTES or not data.startswith(PNG_SIGNATURE):
        raise ValueError("Invalid PNG size/signature")
    pos = len(PNG_SIGNATURE)
    row_bytes = height = 0
    compressed = bytearray()
    has_header = has_idat = has_end = False
    while pos < len(data):
        if pos + 12 > len(data):
            raise ValueError("Truncated PNG chunk")
        length, kind = struct.unpack_from(">I4s", data, pos)
        end = pos + 12 + length
        if end > len(data):
            raise ValueError("PNG chunk bound exceeded")
        chunk = data[pos + 8:end - 4]
        expected_crc, = struct.unpack_from(">I", data, end - 4)
        if binascii.crc32(kind + chunk) & 0xFFFFFFFF != expected_crc:
            raise ValueError("Bad PNG CRC")
        if kind == b"IHDR" and not has_header and pos == len(PNG_SIGNATURE) and length == 13:
            width, height, depth, color, compression, filtering, interlace = struct.unpack(">IIBBBBB", chunk)
            if (not 1 <= width <= MAX_IMAGE_DIMENSION or not 1 <= height <= MAX_IMAGE_DIMENSION or
                    depth != 8 or color not in (2, 6) or compression or filtering or interlace):
                raise ValueError("PNG must be bounded, 8-bit RGB/RGBA and non-interlaced")
            row_bytes = 1 + width * (3 if color == 2 else 4)
            has_header = True
        elif kind == b"IDAT" and has_header and not has_end:
            compressed.extend(chunk)
            has_idat = True
        elif kind == b"IEND" and has_header and has_idat and length == 0 and end == len(data):
            has_end = True
        else:
            raise ValueError("Unexpected PNG chunk or chunk order")
        pos = end
    if not has_end or not compressed:
        raise ValueError("Incomplete PNG")
    expected = row_bytes * height
    try:
        inflater = zlib.decompressobj()
        rows = inflater.decompress(compressed, expected + 1)
    except zlib.error as exc:
        raise ValueError("Invalid PNG compressed data") from exc
    if (len(rows) != expected or not inflater.eof or inflater.unconsumed_tail or inflater.unused_data or
            any(rows[i] > 4 for i in range(0, expected, row_bytes))):
        raise ValueError("Invalid or oversized PNG scanlines")


def decoded_logo(row):
    if not isinstance(row, dict) or set(row) not in (REQUIRED_FIELDS | {"image_b64"}, PUBLIC_FIELDS | {"image_b64"}):
        raise ValueError("Unexpected embedded logo fields")
    meta = checked_metadata({name: row[name] for name in PUBLIC_FIELDS if name in row})
    encoded = row["image_b64"]
    if not isinstance(encoded, str) or len(encoded) != ((meta["size_bytes"] + 2) // 3) * 4:
        raise ValueError("Invalid embedded image size")
    try:
        image = base64.b64decode(encoded, validate=True)
    except (ValueError, binascii.Error) as exc:
        raise ValueError("Invalid embedded image encoding") from exc
    if len(image) != meta["size_bytes"] or hashlib.sha256(image).hexdigest() != meta["sha256"]:
        raise ValueError("Logo checksum mismatch")
    validate_png(image)
    return Logo(meta, image)


def alias_key(text):
    return " ".join(unicodedata.normalize("NFKC", text).casefold().split())


def prepare_logos(rows):
    if not isinstance(rows, (tuple, list)) or len(rows) > MAX_LOGOS:
        raise ValueError("Invalid logo catalogue size")
    logos = []
    ids = set()
    alias_owners = {}
    total = 0
    for row in rows:
        logo = decoded_logo(row)
        id_ = logo.meta["id"]
        if id_ in ids:
            raise ValueError("Duplicate logo id")
        ids.add(id_)
        for name in (logo.meta["brand"], *logo.meta["aliases"]):
            key = alias_key(name)
            if key in alias_owners and alias_owners[key] != id_:
                raise ValueError("Ambiguous merchant alias")
            alias_owners[key] = id_
        total += len(logo.image)
        if total > MAX_TOTAL_IMAGE_BYTES:
            raise ValueError("Total logo asset size exceeds limit")
        logos.append(logo)
    return tuple(sorted(logos, key=lambda x: x.meta["id"]))


def catalog_bytes(logos):
    data = json.dumps({"schema": SCHEMA, "logos": [logo.meta for logo in logos]},
                      ensure_ascii=False, separators=(",", ":"), allow_nan=False).encode("utf-8")
    if len(data) > MAX_CATALOG_BYTES:
        raise ValueError("Logo catalogue response exceeds limit")
    return data


def bundle_bytes(logos):
    data = json.dumps({"schema": SCHEMA, "logos": [
        dict(logo.meta, data_base64=base64.b64encode(logo.image).decode("ascii")) for logo in logos
    ]}, ensure_ascii=False, separators=(",", ":"), allow_nan=False).encode("utf-8")
    if len(data) > MAX_BUNDLE_BYTES:
        raise ValueError("Logo bundle response exceeds limit")
    return data


def load_embedded_rows():
    from brand_logo_catalog_data import ROWS
    return ROWS


def register_logo_routes(app: FastAPI):
    """Public reads use the durable catalogue when the API is initialized."""
    try:
        logos = prepare_logos(load_embedded_rows())
        catalogue = catalog_bytes(logos)
        bundle = bundle_bytes(logos)
    except (ImportError, SyntaxError, TypeError, ValueError, KeyError, AttributeError, OverflowError):
        # Fail closed without disabling family sync or place search. No input metadata in logs.
        LOG.warning("Merchant logo catalogue unavailable or invalid")
        logos = ()
        catalogue = catalog_bytes(logos)
        bundle = bundle_bytes(logos)
    by_id = {logo.meta["id"]: logo for logo in logos}
    router = APIRouter(prefix="/v1/logos")

    @router.get("/catalog")
    def catalog(request: Request):
        registry = getattr(request.app.state, "logo_registry", None)
        return Response(catalog_bytes(registry.catalog()) if registry else catalogue, media_type="application/json",
                        headers={"X-Content-Type-Options": "nosniff"})

    @router.get("/bundle")
    def bundle_download(request: Request):
        # One public download avoids disclosing which merchant names a user matches locally.
        registry = getattr(request.app.state, "logo_registry", None)
        return Response(bundle_bytes(registry.catalog()) if registry else bundle, media_type="application/json",
                        headers={"X-Content-Type-Options": "nosniff"})

    @router.get("/images/{id}")
    def image(id: str, request: Request):
        registry = getattr(request.app.state, "logo_registry", None)
        current = {l.meta["id"]: l for l in registry.catalog()} if registry else by_id
        logo = current.get(id) if ID.fullmatch(id) else None
        if logo is None:
            raise HTTPException(404, detail="logo_not_found")
        return Response(logo.image, media_type=MIME,
                        headers={"X-Content-Type-Options": "nosniff"})

    app.include_router(router)
