"""Exercise read-only source packs, private admin API, public online overlay and DB."""
from pathlib import Path
import os
from types import SimpleNamespace

import psycopg
from fastapi.testclient import TestClient
import pytest

from api import create_app
from nearby_data import load_catalog
from nearby_prepare import prepare_catalog
from nearby_registry import (NearbyRegistry, accepted_names, ATTRIBUTION, browse,
                             network_key, point_id, source_point)
from test_nearby import make_pack

PREFIX = "/_internal/logos-admin/nearby"
MOD = {"Authorization":"Bearer " + "a"*64}


@pytest.fixture
def packs(tmp_path):
    make_pack(tmp_path/"input", rows=[
        dict(lat=55.001,lon=83.001,names=["Пятёрочка","5ka"]),
        dict(lat=55.005,lon=83.005,names=["Магнит Косметик"]),
        dict(lat=55.007,lon=83.007,names=["Магнит"]),
        dict(lat=55.01,lon=83.01,names=["36.6","Аптека 36.6"]),
    ])
    prepare_catalog(tmp_path/"input",tmp_path/"output")
    return load_catalog(tmp_path/"output")


def sample_rows(packs):
    p=packs[0]
    first=source_point(p,55.001,83.001,["Пятёрочка","5ka"])
    second=source_point(p,55.005,83.005,["Магнит Косметик"])
    return first,second


def test_android_names_and_admin_search_are_separate(packs):
    assert network_key("Бонусная карта Пятерочка") == network_key("5ka")
    assert network_key("Магнит") != network_key("Магнит Косметик")
    assert network_key("Читай-город") == network_key("Chitai-Gorod")
    assert network_key("магазин") is None
    assert "36.6" not in accepted_names(["36.6", "Аптека 36.6"])
    result=browse(packs,{},"Город","Pyaterochka",0,False)
    assert len(result["points"])==1
    assert "Пятерочка" in result["points"][0]["accepted_names"]
    # Substring search is intentionally allowed in the admin finder, not on a device.
    assert len(browse(packs,{},"Город","Магнит",0,False)["points"])==2


class FakeRegistry:
    def __init__(self,packs,overrides):
        self.packs=packs;self.modified=overrides;self.calls=[]
    def overrides(self):return self.modified
    def search_overlay(self,source_pack_ids,south,north,ranges):return self.modified
    def point(self,packs,record_id):
        return self.modified[record_id]
    def change(self,packs,data):
        self.calls.append(data)


def test_online_corrections_and_private_api(packs,monkeypatch):
    first,second=sample_rows(packs)
    deleted=dict(first,payload=None,revision=1)
    moved=dict(second,payload=dict(lat=55.002,lon=83.002,names=["Косметик"]),revision=1)
    manual=dict(id="m-"+"f"*32,city="Город",pack_id=None,source="operator",license="operator-provided",
                attribution=ATTRIBUTION,original=None,payload=dict(lat=55.003,lon=83.003,names=["Мой магазин"]),
                revision=1)
    overrides={row["id"]:row for row in (deleted,moved,manual)}
    fake=FakeRegistry(packs,overrides)
    monkeypatch.setenv("NEST_NEARBY_DATA_DIR",str(packs[0].raw.parent))
    app=create_app();app.state.logo_registry=SimpleNamespace(token="a"*64);app.state.nearby_registry=fake
    c=TestClient(app)
    assert c.get(PREFIX+"/list").status_code==401
    assert c.get(PREFIX+"/list",headers={"Authorization":"Bearer family"}).status_code==401
    assert c.get(PREFIX+"/list",headers=MOD).json()["cities"]==["Город"]
    assert c.get(PREFIX+"/point/"+deleted["id"],headers=MOD).status_code==200
    assert c.get(PREFIX+"/point/../../elsewhere",headers=MOD).status_code==404
    assert c.post(PREFIX+"/change",json={"action":"delete"}).status_code==401
    assert c.post(PREFIX+"/change",headers=MOD,content=b"x"*9000).status_code==413
    assert c.post(PREFIX+"/change",headers=MOD,json={"action":"example"}).status_code==200
    assert fake.calls==[{"action":"example"}]
    before=packs[0].raw.read_bytes()
    data=c.post("/v1/nearby/search",json=dict(lat=55.0,lon=83.0,radius_m=1500)).json()
    names={n for p in data["places"] for n in p["names"]}
    assert "Пятёрочка" not in names and "Магнит Косметик" not in names
    assert {"Косметик","Мой магазин","Магнит"}<=names
    assert ATTRIBUTION in data["attributions"]
    assert c.get("/v1/nearby/packs/"+packs[0].meta["id"]).content==before
    assert packs[0].raw.read_bytes()==before
    listed=c.get(PREFIX+"/list",headers=MOD,params=dict(city="Город",q="Пятёрочка")).json()
    assert listed["points"]==[]
    visible=c.get(PREFIX+"/list",headers=MOD,params=dict(city="Город",q="Пятёрочка",deleted="true")).json()
    assert visible["points"][0]["payload"] is None


def test_pagination_and_stable_ids(packs,tmp_path):
    p=packs[0]
    assert point_id(p.meta["id"],55.001,83.001,["5ka","Пятёрочка"]) == point_id(
        p.meta["id"],55.001,83.001,["Пятёрочка","5ka"])
    make_pack(tmp_path/"many",rows=[dict(lat=55,lon=83+i*.00001,names=["Synthetic store"]) for i in range(85)])
    prepare_catalog(tmp_path/"many",tmp_path/"many_out")
    many=load_catalog(tmp_path/"many_out")
    pages=[browse(many,{},"Город","synthetic",i,False) for i in range(3)]
    assert [len(r["points"]) for r in pages]==[40,40,5]
    assert [r["next"] for r in pages]==[True,True,False]
    assert len({p["id"] for r in pages for p in r["points"]})==85


@pytest.fixture
def registry():
    dsn=os.environ.get("NEST_TEST_DATABASE_URL")
    if not dsn:pytest.skip("Disposable PostgreSQL DSN required")
    if not psycopg.conninfo.conninfo_to_dict(dsn).get("dbname","").endswith("_test"):
        pytest.fail("Disposable _test database required")
    with psycopg.connect(dsn) as conn:
        root=Path(__file__).parents[1]
        conn.execute((root/"schema.sql").read_text())
        conn.execute((root/"records.sql").read_text())
        conn.execute("TRUNCATE nest_nearby_override")
    try:yield NearbyRegistry(dsn)
    finally:
        with psycopg.connect(dsn) as conn:conn.execute("TRUNCATE nest_nearby_override")


def test_postgres_durable_overlay_and_revision_conflict(registry,packs):
    first,second=sample_rows(packs)
    row=registry.point(packs,first["id"])
    assert row["revision"]==0
    update=dict(action="save",id=first["id"],revision=0,city="Город",lat=55.003,lon=83.004,
                names=["Pyaterochka","Исправленное имя"])
    registry.change(packs,update)
    reopened=NearbyRegistry(registry.dsn)
    assert reopened.point(packs,first["id"])["payload"]["lat"]==55.003
    result=reopened.search_overlay([packs[0].meta["id"]],55.0,55.005,[(83,83.005)])
    assert result[first["id"]]["payload"]["lat"]==55.003
    result=reopened.search_overlay([packs[0].meta["id"]],0,1,[(0,1)])
    assert result[first["id"]]["payload"] is None  # still suppress the original
    assert reopened.search_overlay([],0,1,[(0,1)])=={}
    with pytest.raises(Exception) as stale:
        reopened.change(packs,update)
    assert stale.value.status_code==409
    reopened.change(packs,dict(action="delete",id=first["id"],revision=1))
    assert reopened.point(packs,first["id"])["payload"] is None
    reopened.change(packs,dict(action="restore",id=first["id"],revision=2))
    assert reopened.point(packs,first["id"])["payload"]==first["payload"]
    manual={**update,"id":None,"revision":None}
    with pytest.raises(ValueError):reopened.change(packs,dict(manual,lat=0))
    with pytest.raises(ValueError):reopened.change(packs,dict(manual,names=["магазин"]))
    with pytest.raises(ValueError):reopened.change(packs,dict(manual,private="card"))
    reopened.change(packs,manual)
    current=next(iter(reopened.overrides().values()))
    assert current["pack_id"] is None and current["source"]=="operator"
    reopened.change(packs,dict(action="delete",id=current["id"],revision=1))
    assert reopened.overrides()=={}
    assert second["revision"]==0
