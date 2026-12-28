"""Public logo API and packager tests; no DB/Auth lifespan or external network."""
import base64
import hashlib
import importlib.util
import json
from pathlib import Path
import struct
import zlib

from fastapi.testclient import TestClient
import pytest

from api import create_app
import brand_logo_catalog as logos
from brand_logo_prepare import generate


def chunk(kind, raw):
    return struct.pack(">I", len(raw)) + kind + raw + struct.pack(">I", zlib.crc32(kind + raw))


def png(width=2, height=2, color=6, depth=8, pixels=None, extra=b""):
    if pixels is None:
        pixels = (b"\x00" + bytes([90, 50, 180, 255]) * width) * height
    return (logos.PNG_SIGNATURE + chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, depth, color, 0, 0, 0)) +
            extra + chunk(b"IDAT", zlib.compress(pixels)) + chunk(b"IEND", b""))


def row(id_="merchant-one", brand="Магазин", image=None, **changes):
    image = png() if image is None else image
    return dict(id=id_, brand=brand, aliases=["Магазин", "Store One"], mime="image/png",
                sha256=hashlib.sha256(image).hexdigest(), size_bytes=len(image),
                license="PD-textlogo", attribution="Reviewed test metadata",
                source_url="https://commons.wikimedia.org/wiki/File:Reviewed_logo.svg",
                image_b64=base64.b64encode(image).decode("ascii")) | changes


def client(monkeypatch, rows):
    monkeypatch.setattr(logos, "load_embedded_rows", lambda: rows)
    # No lifespan: real DB and GoTrue are not needed by public logo routes.
    return TestClient(create_app())


def test_public_catalog_image_and_bundle(monkeypatch):
    metadata = row()
    c = client(monkeypatch, (metadata,))
    response = c.get("/v1/logos/catalog")
    assert response.status_code == 200 and response.headers["Cache-Control"] == "no-store"
    assert response.headers["X-Content-Type-Options"] == "nosniff"
    catalog = response.json()
    assert catalog["schema"] == 1 and len(catalog["logos"]) == 1
    entry = catalog["logos"][0]
    assert set(entry) == logos.PUBLIC_FIELDS and entry["kind"] == "merchant_mark"
    assert entry["aliases"] == ["Магазин", "Store One"] and "image_b64" not in entry
    response = c.get("/v1/logos/images/merchant-one")
    assert response.status_code == 200 and response.headers["Content-Type"] == "image/png"
    assert response.headers["X-Content-Type-Options"] == "nosniff"
    assert response.content == png()
    assert hashlib.sha256(response.content).hexdigest() == entry["sha256"]
    assert entry["size_bytes"] == len(response.content)
    bundle = c.get("/v1/logos/bundle").json()
    assert bundle["schema"] == 1 and len(bundle["logos"]) == 1
    bundled = bundle["logos"][0]
    payload = base64.b64decode(bundled.pop("data_base64"), validate=True)
    assert bundled == entry and payload == response.content


def test_unknown_ids_traversal_and_read_only(monkeypatch):
    c = client(monkeypatch, (row(),))
    for target in ("unknown", "..%2fapi.py", ".%2e%2f..%2fetc%2fpasswd", "api.py", "BAD"):
        assert c.get("/v1/logos/images/" + target).status_code == 404
    assert c.post("/v1/logos/catalog", json={"card": "private name"}).status_code == 405
    assert c.put("/v1/logos/images/merchant-one", content=png()).status_code == 405


def test_no_catalogue_or_bad_data_does_not_break_geo(monkeypatch, tmp_path):
    monkeypatch.setenv("NEST_NEARBY_DATA_DIR", str(tmp_path / "empty"))
    for data in ((), (row(), row()), (row(sha256="0" * 64),)):
        c = client(monkeypatch, data)
        assert c.get("/v1/logos/catalog").json() == {"schema": 1, "logos": []}
        assert c.get("/v1/logos/bundle").json() == {"schema": 1, "logos": []}
        assert c.get("/v1/logos/images/merchant-one").status_code == 404
        assert c.get("/v1/nearby/catalog").json() == {"schema": 1, "packs": []}
    def missing():
        raise ModuleNotFoundError("missing reviewed data module")
    monkeypatch.setattr(logos, "load_embedded_rows", missing)
    assert TestClient(create_app()).get("/v1/logos/catalog").json() == {"schema": 1, "logos": []}


@pytest.mark.parametrize("changes", [
    {"id": "../api"},
    {"size_bytes": 100000},
    {"size_bytes": True},
    {"sha256": "0"*64},
    {"mime": "image/svg+xml"},
    {"license": "All rights reserved"},
    {"license": []},
    {"brand": "\x00something"},
    {"aliases": []},
    {"aliases": ["a"]*17},
    {"aliases": ["x\u202e"]},
    {"source_url": "https://commons.wikimedia.org.evil.test/wiki/File:Logo.svg"},
    {"source_url": "http://commons.wikimedia.org/wiki/File:Logo.svg"},
    {"source_url": "https://evil.test@commons.wikimedia.org/wiki/File:Logo.svg"},
    {"source_url": "https://commons.wikimedia.org/wiki/File:Logo.svg?name=private"},
    {"source_url": "https://commons.wikimedia.org/wiki/File:%00Logo.svg"},
    {"source_url": "https://github.com/Malanris/luna_nest"},
    {"image_b64": "not base64"},
    {"unknown_field": "x"},
])
def test_bad_metadata_is_rejected(changes):
    with pytest.raises(ValueError):
        logos.prepare_logos((row(**changes),))


@pytest.mark.parametrize("image", [
    b"not a PNG",
    png()[:-1],
    png() + b"trailing",
    png(width=257, height=1),
    png(width=1, height=257),
    png(color=3),
    png(depth=16),
    png(extra=chunk(b"tEXt", b"hidden metadata")),
    png(extra=chunk(b"acTL", b"animation")),
    png(pixels=b"\x00" * 300_000),  # Small compressed payload but huge decoded size.
    png(pixels=b"\x05" + b"\x00"*17),  # invalid row filter
])
def test_bad_png_is_rejected_even_with_matching_hash(image):
    with pytest.raises(ValueError):
        logos.prepare_logos((row(image=image),))


def test_bad_png_crc():
    image = bytearray(png())
    image[-1] ^= 1
    with pytest.raises(ValueError):
        logos.prepare_logos((row(image=bytes(image)),))


def test_conflicting_aliases_and_deterministic_order():
    with pytest.raises(ValueError, match="Ambiguous"):
        logos.prepare_logos((row(), row("other", "Другой", aliases=["  STORE ONE  ".strip()])))
    prepared = logos.prepare_logos((row("z-store", "Z", aliases=["last"]),
                                   row("a-store", "A", aliases=["first"])))
    assert [x.meta["id"] for x in prepared] == ["a-store", "z-store"]


def test_generic_icon_explicitly_nonofficial():
    generic = row(kind="generic", license="CC0-1.0", attribution="Luna Nest original generic icon — not an official logo",
                  source_url=logos.GENERIC_SOURCE)
    assert logos.prepare_logos((generic,))[0].meta["kind"] == "generic"
    for change in ({"license": "PD-textlogo"}, {"attribution": "Official logo"},
                   {"source_url": "https://commons.wikimedia.org/wiki/File:Logo.svg"}):
        with pytest.raises(ValueError):
            logos.prepare_logos((generic | change,))


def test_operator_provided_image_keeps_unverified_metadata(monkeypatch, tmp_path):
    operator = row(kind="operator_provided", license=logos.OPERATOR_LICENSE,
                   attribution=logos.OPERATOR_ATTRIBUTION, source_url="")
    prepared = logos.prepare_logos((operator,))[0]
    assert prepared.meta["kind"] == "operator_provided"
    assert prepared.meta["source_url"] == ""
    c = client(monkeypatch, (operator,))
    assert c.get("/v1/logos/catalog").json()["logos"] == [prepared.meta]
    bundled = c.get("/v1/logos/bundle").json()["logos"][0]
    assert base64.b64decode(bundled.pop("data_base64"), validate=True) == png()
    assert bundled == prepared.meta
    assert c.get("/v1/logos/images/merchant-one").content == png()
    root = tmp_path / "input"
    make_input(root, (operator,))
    assert generate(root, tmp_path / "out.py") == 1
    for change in ({"license": "PD-textlogo"}, {"attribution": "Official logo"},
                   {"source_url": "https://commons.wikimedia.org/wiki/File:Logo.svg"},
                   {"source_url": None}, {"kind": "merchant_mark"}, {"kind": "generic"}):
        with pytest.raises(ValueError):
            logos.prepare_logos((operator | change,))
    assert logos.prepare_logos((row(),))[0].meta["kind"] == "merchant_mark"


def make_input(root, rows=None):
    root.mkdir()
    (root/"images").mkdir()
    metadata = []
    for item in rows if rows is not None else (row(),):
        asset = dict(item)
        payload = base64.b64decode(asset.pop("image_b64"), validate=True)
        filename = asset["id"] + ".png"
        (root/"images"/filename).write_bytes(payload)
        metadata.append(dict(asset, filename=filename))
    (root/"manifest.json").write_text(json.dumps({"schema":1,"logos":metadata}), encoding="utf-8")
    return metadata


def test_packager_round_trip_and_determinism(tmp_path):
    root = tmp_path/"input"
    make_input(root)
    out = tmp_path/"brand_logo_catalog_data.py"
    assert generate(root, out) == 1
    raw = out.read_bytes()
    assert generate(root, out) == 1 and out.read_bytes() == raw
    assert len(raw) <= logos.MAX_DATA_MODULE_BYTES
    spec = importlib.util.spec_from_file_location("generated_logo_catalog_test", out)
    data = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(data)
    assert logos.prepare_logos(data.ROWS)[0].image == png()


def test_packager_invalid_filename_or_checksum_does_not_replace(tmp_path):
    root = tmp_path/"input"
    original = make_input(root)
    out = tmp_path/"out.py"
    out.write_text("PREVIOUS = True\n")
    for metadata in (original[0] | {"filename": "../private.png"},
                     original[0] | {"sha256": "0"*64}):
        (root/"manifest.json").write_text(json.dumps({"schema":1,"logos":[metadata]}), encoding="utf-8")
        with pytest.raises(ValueError):
            generate(root, out)
        assert out.read_text() == "PREVIOUS = True\n"


def test_packager_rejects_symlink_and_duplicate_json_keys(tmp_path):
    root = tmp_path/"input"
    make_input(root)
    path = root/"images"/"merchant-one.png"
    alt = tmp_path/"other.png"; alt.write_bytes(png())
    path.unlink(); path.symlink_to(alt)
    with pytest.raises(ValueError):
        generate(root, tmp_path/"out.py")
    (root/"manifest.json").write_text('{"schema":1,"schema":1,"logos":[]}', encoding="utf-8")
    with pytest.raises(ValueError, match="Duplicate"):
        generate(root, tmp_path/"out.py")
