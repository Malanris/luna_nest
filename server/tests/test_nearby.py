"""Public nearby endpoints: test the actual API (without DB/Auth lifespan)."""
import gzip
import hashlib
import json
from pathlib import Path
import sqlite3

from fastapi.testclient import TestClient
import pytest

from api import create_app
from nearby import distance_m
from nearby_data import pack_id
from nearby_prepare import prepare_catalog


def make_pack(directory, file="city", source="geofabrik", license="ODbL-1.0", region=None,
              bounds=None, rows=None):
    if region is None:
        region = "Город и окрестности (Geofabrik)" if source == "geofabrik" else "Город и окрестности (Overture CC0)"
    header = dict(schema=1, region=region, source=source, license=license,
                  generated_at="2026-12-28T00:00:00Z", attribution=license + " notice",
                  bounds=bounds or [54.5, 82.5, 55.5, 83.5])
    rows = rows if rows is not None else [
        dict(lat=55.001, lon=83.001, names=["Пятёрочка"]),
        dict(lat=55.005, lon=83.005, names=["Магнит"]),
        dict(lat=55.02, lon=83.02, names=["Дальний магазин"]),
    ]
    directory.mkdir(exist_ok=True, parents=True)
    file = directory / (file + ".jsonl.gz")
    with gzip.open(file, "wt", encoding="utf-8") as f:
        for record in [header, *rows]:
            f.write(json.dumps(record, ensure_ascii=False) + "\n")
    return file, header


def client(monkeypatch, path):
    monkeypatch.setenv("NEST_NEARBY_DATA_DIR", str(path))
    # No lifespan = no real DB/Auth connection; these endpoints must be public.
    return TestClient(create_app())


def test_catalog_download_and_sources(tmp_path, monkeypatch):
    geof, header = make_pack(tmp_path / "input")
    make_pack(tmp_path / "input", "ov", "overture", "CC0-1.0")
    output = tmp_path / "output"
    prepare_catalog(tmp_path / "input", output)
    c = client(monkeypatch, output)
    response = c.get("/v1/nearby/catalog")
    assert response.status_code == 200 and response.headers["Cache-Control"] == "no-store"
    packs = response.json()["packs"]
    assert response.json()["schema"] == 1
    assert len(packs) == len(list(output.glob("*.sqlite"))) == 2
    assert {p["city"] for p in packs} == {"Город"}
    pack = next(p for p in packs if p["source"] == "geofabrik")
    assert pack["region"] == header["region"] and pack["id"] == pack_id(header)
    response = c.get("/v1/nearby/packs/" + pack["id"])
    payload = geof.read_bytes()
    assert response.status_code == 200 and response.headers["content-type"] == "application/gzip"
    assert response.content == payload
    assert hashlib.sha256(payload).hexdigest() == pack["sha256"]
    assert pack["size_bytes"] == len(payload)
    assert c.get("/v1/nearby/packs/" + "f" * 64).status_code == 404
    assert c.get("/v1/nearby/packs/%2e%2e%2fapi.py").status_code == 404


def test_search_covered_precise_and_deduped(tmp_path, monkeypatch):
    make_pack(tmp_path / "input")
    make_pack(tmp_path / "input", "ov", "overture", "CC0-1.0")
    output = tmp_path / "output"
    prepare_catalog(tmp_path / "input", output)
    c = client(monkeypatch, output)
    r = c.post("/v1/nearby/search", json=dict(lat=55.001, lon=83.001, radius_m=1000))
    assert r.status_code == 200
    data = r.json()
    assert data["schema"] == 1 and data["covered"] and not data["truncated"]
    assert [row["names"][0] for row in data["places"]] == ["Пятёрочка", "Магнит"]
    assert set(data["attributions"]) == {"ODbL-1.0 notice", "CC0-1.0 notice"}
    # A query outside the dataset is distinguishable from an empty covered cell.
    assert c.post("/v1/nearby/search", json=dict(lat=0, lon=0, radius_m=1000)).json() == {
        "schema": 1, "covered": False, "places": [], "attributions": [], "truncated": False
    }
    empty = c.post("/v1/nearby/search", json=dict(lat=55.3, lon=83.3, radius_m=1000)).json()
    assert empty["covered"] and not empty["places"]


@pytest.mark.parametrize("body", [
    {"lat": 91, "lon": 1, "radius_m": 3500},
    {"lat": 0, "lon": 181, "radius_m": 3500},
    {"lat": "0", "lon": 0, "radius_m": 3500},
    {"lat": True, "lon": 0, "radius_m": 3500},
    {"lat": 0, "lon": 0, "radius_m": 5001},
    {"lat": 0, "lon": 0, "radius_m": 0},
    {"lat": 0, "lon": 0, "radius_m": 3500, "card": "private"},
])
def test_bad_request_no_private_fields(tmp_path, monkeypatch, body):
    c = client(monkeypatch, tmp_path)
    r = c.post("/v1/nearby/search", json=body)
    assert r.status_code == 422 and r.json() == {"detail": "invalid_request"}


def test_missing_catalog_is_optional(tmp_path, monkeypatch):
    c = client(monkeypatch, tmp_path / "absent")
    assert c.get("/v1/nearby/catalog").json() == {"schema": 1, "packs": []}
    assert not c.post("/v1/nearby/search", json=dict(lat=0, lon=0, radius_m=3500)).json()["covered"]


def test_invalid_catalog_does_not_break_other_routes(tmp_path, monkeypatch):
    src, header = make_pack(tmp_path / "input")
    out = tmp_path / "out"
    prepare_catalog(tmp_path / "input", out)
    path = out / (pack_id(header) + ".jsonl.gz")
    raw = bytearray(path.read_bytes())
    raw[-1] ^= 1
    path.write_bytes(raw)
    c = client(monkeypatch, out)
    assert c.get("/v1/nearby/catalog").status_code == 503
    assert c.get("/_internal/otp.html").status_code == 200


def test_source_index_mismatch(tmp_path, monkeypatch):
    src, header = make_pack(tmp_path / "input")
    out = tmp_path / "out"
    prepare_catalog(tmp_path / "input", out)
    db = sqlite3.connect(out / (pack_id(header) + ".sqlite"))
    db.execute("UPDATE metadata SET count=1")
    db.commit()
    db.close()
    assert client(monkeypatch, out).get("/v1/nearby/catalog").status_code == 503


@pytest.mark.parametrize("bad", [
    dict(lat=56, lon=83, names=["Outside"]),
    dict(lat=55, lon=83, names=[""]),
    dict(lat=55, lon=83, names=["x" * 161]),
    dict(lat=55, lon=83, names=["😀" * 81]),
    dict(lat=True, lon=83, names=["Boolean"]),
    dict(lat=55, lon=83, names=["a\nInjected"]),
])
def test_invalid_source_leaves_existing_catalog(tmp_path, bad):
    make_pack(tmp_path / "good")
    out = tmp_path / "out"
    prepare_catalog(tmp_path / "good", out)
    before = (out / "catalog.json").read_bytes()
    make_pack(tmp_path / "bad", rows=[bad])
    with pytest.raises(ValueError):
        prepare_catalog(tmp_path / "bad", out)
    assert (out / "catalog.json").read_bytes() == before
    with pytest.raises(ValueError):
        prepare_catalog(tmp_path / "bad", tmp_path / "new")
    assert not (tmp_path / "new").exists()


def test_duplicate_pack_identity_rejected(tmp_path):
    make_pack(tmp_path / "input", "a")
    make_pack(tmp_path / "input", "b")
    with pytest.raises(ValueError, match="Duplicate"):
        prepare_catalog(tmp_path / "input", tmp_path / "new")
    assert not (tmp_path / "new").exists()


def test_dateline_search(tmp_path, monkeypatch):
    make_pack(tmp_path / "input", "east", region="East",
              bounds=[-1, 179, 1, 180], rows=[dict(lat=0, lon=179.99, names=["East"])])
    make_pack(tmp_path / "input", "west", region="West",
              bounds=[-1, -180, 1, -179], rows=[dict(lat=0, lon=-179.99, names=["West"])])
    out = tmp_path / "out"
    prepare_catalog(tmp_path / "input", out)
    result = client(monkeypatch, out).post("/v1/nearby/search",
                 json=dict(lat=0, lon=180, radius_m=1500)).json()
    assert result["covered"] and {row["names"][0] for row in result["places"]} == {"East", "West"}


def test_response_limited_to_nearest(tmp_path, monkeypatch):
    rows = [dict(lat=55 + i * 0.000001, lon=83, names=[f"Shop {i}"]) for i in range(6000)]
    make_pack(tmp_path / "input", rows=rows)
    out = tmp_path / "out"
    prepare_catalog(tmp_path / "input", out)
    r = client(monkeypatch, out).post("/v1/nearby/search", json=dict(lat=55, lon=83, radius_m=3500))
    result = r.json()
    assert len(result["places"]) == 5000 and result["truncated"]
    assert len(r.content) < 5_500_000
    assert result["places"][0]["names"] == ["Shop 0"]
    assert result["places"][-1]["names"] == ["Shop 4999"]
