"""Moderated catalog: pure bounds/routes plus disposable-Postgres integration."""
import base64
from concurrent.futures import ThreadPoolExecutor
import hashlib
import os
from pathlib import Path
from types import SimpleNamespace
from uuid import uuid4

from fastapi import FastAPI, Header, HTTPException
from fastapi.testclient import TestClient
import psycopg
import pytest

from api import Settings, create_app
import brand_logo_catalog as logos
from logo_registry import LogoRegistry, asset, merge, register_moderation_routes, revision
from test_brand_logo_catalog import png, row

TOKEN = "a"*64
MOD = {"Authorization":f"Bearer {TOKEN}"}
USER = {"Authorization":"Bearer verified"}
PENDING = str(uuid4())

def metadata(id_="merchant-x",brand="Synthetic Store",aliases=None):
    return dict(id=id_, brand=brand, aliases=aliases or [brand],
                license="PD-textlogo",attribution="Synthetic test only",source_url="https://commons.wikimedia.org/wiki/File:Reviewed_logo.svg")

def payload(id_="merchant-x", **kw):
    return {**metadata(id_,**kw), "image_base64":base64.b64encode(png()).decode()}


def test_catalog_overlay_tombstones_and_alias_conflicts():
    default=row()
    added=asset(metadata(),png())
    changed=merge((default,),{"merchant-x":added})
    assert {l.meta["id"] for l in changed}=={"merchant-one","merchant-x"}
    assert len(merge((default,),{"merchant-one":None}))==0
    assert merge((default,),{"merchant-one":default})[0].image==png()
    with pytest.raises(ValueError): merge((default,),{"merchant-x":asset(metadata(aliases=["Store One"]),png())})
    with pytest.raises(ValueError): merge((default,),{"different-id":added})
    with pytest.raises(ValueError): asset(metadata(brand="0790000000000004"),png())
    with pytest.raises(ValueError): asset(metadata()|dict(number="private"),png())
    with pytest.raises(ValueError): asset(metadata(),png(width=257,height=1))


class FakeRegistry:
    def __init__(self): self.token=TOKEN; self.proposals=[];self.changes=[]
    def list_admin(self): return {"logos":[],"pending":[],"licenses":sorted(logos.ALLOWED_LICENSES)}
    def propose(self, actor_id, row): self.proposals.append(row);return PENDING
    def change(self, id_, row, expected):self.changes.append((id_,row,expected))
    def moderate(self, sid, expected, metadata=None):self.changes.append((str(sid),metadata,expected))
    def pending(self,sid):return logos.decoded_logo(row()) if str(sid)==PENDING else None
    def catalog(self):return logos.prepare_logos((row(),))


def test_routes_scope_bounded_and_manual_review():
    app=FastAPI()
    async def identity(authorization:str|None=Header(default=None)):
        if authorization!="Bearer verified":raise HTTPException(401)
        return SimpleNamespace(id=uuid4())
    reg=FakeRegistry();app.state.logo_registry=reg
    register_moderation_routes(app,identity)
    logos.register_logo_routes(app)
    c=TestClient(app)
    assert c.get("/v1/logos/suggestions/capabilities").json()["enabled"]
    assert c.post("/v1/logos/suggestions",json=payload()).status_code==401
    assert c.post("/v1/logos/suggestions",headers=MOD,json=payload()).status_code==401
    assert c.get("/_internal/logos-admin/list",headers=USER).status_code==401
    assert c.get("/_internal/logos-admin/list",headers=[(b"authorization", b"Bearer " + b"\xe9" * 64)]).status_code==401
    assert c.post("/v1/logos/suggestions",headers=USER,json={**payload(),"family_id":"private"}).status_code==400
    assert c.post("/v1/logos/suggestions",headers=USER,json={**payload(),"kind":"operator_provided"}).status_code==400
    assert c.post("/v1/logos/suggestions",headers=USER,json={**payload(),"image_base64":"a"*100_000}).status_code==413
    assert c.post("/v1/logos/suggestions",headers=USER,json=payload()).json()=={"status":"pending","suggestion_id":PENDING}
    assert len(reg.proposals)==1 and reg.changes==[]
    assert len(c.get("/v1/logos/catalog").json()["logos"])==1
    assert c.get("/_internal/logos-admin/list",headers=MOD).status_code==200
    assert c.get("/_internal/logos-admin/preview/"+PENDING,headers=MOD).content==png()
    assert c.get("/_internal/logos-admin/preview/"+PENDING,headers=USER).status_code==401
    assert c.post("/_internal/logos-admin/upsert",headers=MOD,json=payload()|{"expected":None}).status_code==400
    assert c.post("/_internal/logos-admin/upsert",headers=MOD,json=payload()|{"expected":None,"reviewed":True}).status_code==200
    assert c.post("/_internal/logos-admin/moderate/"+PENDING,headers=MOD,json=metadata()|{"reviewed":True,"action":"approve","expected":None}).status_code==200
    assert c.post("/_internal/logos-admin/moderate/"+PENDING,headers=MOD,json={"action":"reject"}).status_code==200
    assert len(reg.changes)==3
    reg.token=None
    assert not c.get("/v1/logos/suggestions/capabilities").json()["enabled"]
    assert c.get("/_internal/logos-admin/list",headers=MOD).status_code==404
    assert c.post("/v1/logos/suggestions",headers=USER,json=payload()).status_code==404


@pytest.fixture
def registry(tmp_path):
    dsn=os.environ.get("NEST_TEST_DATABASE_URL")
    if not dsn:pytest.skip("Set disposable PostgreSQL _test DSN for catalog integration")
    if not psycopg.conninfo.conninfo_to_dict(dsn).get("dbname","").endswith("_test"):
        pytest.fail("Disposable _test database required")
    with psycopg.connect(dsn) as conn:
        root=Path(__file__).parents[1]
        conn.execute((root/"schema.sql").read_text())
        conn.execute((root/"records.sql").read_text())
        conn.execute("TRUNCATE nest_logo_override,nest_logo_pending,nest_logo_proposal_rate")
    result=LogoRegistry(dsn,TOKEN);result.defaults=(row(),)
    yield result
    with psycopg.connect(dsn) as conn:conn.execute("TRUNCATE nest_logo_override,nest_logo_pending,nest_logo_proposal_rate")


def test_postgres_moderation_transaction_and_persistence(registry):
    actor=uuid4(); draft=asset(metadata(),png()); sid=registry.propose(actor,draft)
    assert len(registry.catalog())==1
    assert registry.pending(sid).image==png()
    with pytest.raises(HTTPException) as exc: registry.moderate(sid,None,metadata(aliases=["Store One"]))
    assert exc.value.status_code==409 and registry.pending(sid) is not None
    registry.moderate(sid,None,metadata())
    assert registry.pending(sid) is None
    assert len(registry.catalog())==2
    second=LogoRegistry(registry.dsn,TOKEN);second.defaults=registry.defaults
    found=next(l for l in second.catalog() if l.meta["id"]=="merchant-x")
    with pytest.raises(HTTPException) as exc:second.change("merchant-x",None,None)
    assert exc.value.status_code==409
    second.change("merchant-x",None,revision(found))
    baked=second.catalog()[0];second.change("merchant-one",None,revision(baked))
    assert not registry.catalog()
    assert registry.defaults[0]==row() # baked file remains intact
    rejected=registry.propose(actor,draft);registry.moderate(rejected,None)
    assert registry.pending(rejected) is None and not registry.catalog()


def test_postgres_parallel_rate_limit_even_after_rejection(registry):
    actor=uuid4();data=asset(metadata(),png())
    def one(_):
        try:return registry.propose(actor,data)
        except HTTPException as e:return e.status_code
    with ThreadPoolExecutor(max_workers=8) as pool:out=list(pool.map(one,range(8)))
    ids=[x for x in out if isinstance(x,str)]
    assert len(ids)==5 and out.count(429)==3
    for sid in ids:registry.moderate(sid,None)
    assert one(None)==429
    with psycopg.connect(registry.dsn) as conn:
        assert conn.execute("SELECT count(*) FROM nest_logo_pending").fetchone()[0]==0
        assert conn.execute("SELECT count(DISTINCT actor_hash) FROM nest_logo_proposal_rate").fetchone()[0]==1
        conn.execute("UPDATE nest_logo_proposal_rate SET created_at=now()-INTERVAL '25 hours'")
    assert isinstance(one(None),str)


def test_real_api_auth_and_publication(registry,tmp_path):
    import httpx
    token_file=tmp_path/"secret";token_file.write_text(TOKEN+"\n")
    verified={"id":str(uuid4()),"email":"synthetic@example.net","email_confirmed_at":"2026-01-01T00:00:00Z"}
    unverified=dict(verified,email_confirmed_at=None)
    def auth(req):
        who=req.headers.get("Authorization")
        if who=="Bearer verified":return httpx.Response(200,json=verified)
        if who=="Bearer unverified":return httpx.Response(200,json=unverified)
        return httpx.Response(401)
    settings=Settings(registry.dsn,"http://test-auth.example",logo_moderator_token_file=str(token_file))
    with TestClient(create_app(settings,httpx.MockTransport(auth))) as c:
        initial=c.get("/v1/logos/catalog").json()["logos"]
        assert c.get("/v1/logos/suggestions/capabilities").json()["enabled"]
        assert c.post("/v1/logos/suggestions",headers={"Authorization":"Bearer unverified"},json=payload()).status_code==401
        r=c.post("/v1/logos/suggestions",headers=USER,json=payload());assert r.status_code==202,r.text
        sid=r.json()["suggestion_id"]
        assert c.get("/v1/logos/catalog").json()["logos"]==initial
        listing=c.get("/_internal/logos-admin/list",headers=MOD).json()
        assert listing["pending"][0]["suggestion_id"]==sid
        assert not {"email","user_id","family_id","number","qr","barcode"}&set(listing["pending"][0])
        assert c.get("/_internal/logos-admin/preview/"+sid,headers=MOD).content==png()
        assert c.post("/_internal/logos-admin/moderate/"+sid,headers=MOD,json=metadata()|{"action":"approve","reviewed":True,"expected":None}).status_code==200
        r=c.get("/v1/logos/images/merchant-x");assert r.content==png()
        published=next(x for x in c.get("/v1/logos/bundle").json()["logos"] if x["id"]=="merchant-x")
        assert base64.b64decode(published.pop("data_base64"))==png() and published["sha256"]==hashlib.sha256(png()).hexdigest()
    # Durable after API recreation, even without moderator enabled.
    with TestClient(create_app(Settings(registry.dsn,"http://test-auth.example"),httpx.MockTransport(auth))) as c:
        assert c.get("/v1/logos/images/merchant-x").content==png()
        assert not c.get("/v1/logos/suggestions/capabilities").json()["enabled"]
