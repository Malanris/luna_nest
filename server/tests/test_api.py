"""Integration tests with real Postgres and a pinned test-only GoTrue interface fixture."""
import base64
from concurrent.futures import ThreadPoolExecutor
from contextlib import contextmanager
import os
from pathlib import Path
from uuid import uuid4

from fastapi.testclient import TestClient
import httpx
import psycopg
import pytest

from api import Settings, create_app

USERS = {
    key: {"id": str(uuid4()), "email": f"{key}@example.net", "user_metadata": {"display_name": f"Alias {key}"},
          "is_anonymous": False, "email_confirmed_at": "2026-01-01T00:00:00Z"}
    for key in ("owner", "worker", "stranger", "unverified", "guest1", "guest2", "guest3")
}
USERS["unverified"]["email_confirmed_at"] = None

def auth(request):
    if request.url.path == "/user":
        token = request.headers.get("Authorization", "").removeprefix("Bearer ")
        return httpx.Response(200, json=USERS[token]) if token in USERS else httpx.Response(401)
    if request.url.path == "/otp":
        assert request.method == "POST"
        assert b"@example.net" in request.content
        return httpx.Response(200, json={"accepted": True})
    if request.url.path == "/verify":
        return httpx.Response(200, json={"access_token": "owner", "refresh_token": "refresh"})
    if request.url.path == "/token":
        assert request.url.params["grant_type"] == "refresh_token"
        return httpx.Response(200, json={"access_token": "worker", "refresh_token": "new-refresh"})
    if request.url.path == "/logout":
        assert request.url.params["scope"] == "local"
        return httpx.Response(204)
    return httpx.Response(404)

@pytest.fixture
def settings():
    dsn = os.environ.get("NEST_TEST_DATABASE_URL")
    if not dsn:
        pytest.skip("Set NEST_TEST_DATABASE_URL to run real PostgreSQL integration tests")
    parsed = psycopg.conninfo.conninfo_to_dict(dsn)
    if not parsed.get("dbname", "").endswith("_test"):
        pytest.fail("A disposable database ending in _test is required")
    with psycopg.connect(dsn) as conn:
        conn.execute(Path(__file__).parents[1].joinpath("schema.sql").read_text())
        conn.execute("DROP TABLE IF EXISTS nest_record_change")
        conn.execute("TRUNCATE nest_change,nest_invite,nest_member,nest_family,nest_account_profile RESTART IDENTITY")
    return Settings(dsn, "http://host-unreachable-in-tests.example", "")

@pytest.fixture
def client(settings):
    with TestClient(create_app(settings, httpx.MockTransport(auth))) as client:
        yield client

def headers(who):
    return {"Authorization": f"Bearer {who}"}

@contextmanager
def account(client, who):
    yield lambda method, url, **kwargs: client.request(method, url, headers=headers(who), **kwargs)

def family(client):
    f = str(uuid4())
    data = {"id": f, "name": "Synthetic family"}
    created = client.post("/v1/families", headers=headers("owner"), json=data)
    assert created.status_code == 200, created.text
    assert created.json() == {**data, "role": "admin"}
    return f

def invite(client, f, who="worker"):
    response = client.post(f"/v1/families/{f}/invites", headers=headers("owner"), json={"email": USERS[who]["email"]})
    assert response.status_code == 200, response.text
    return response.json()["token"]

def join(client, f, who="worker"):
    token = invite(client, f, who)
    joined = client.post("/v1/join", headers=headers(who), json={"token": token})
    assert joined.status_code == 200, joined.text
    assert joined.json()["id"] == f
    return token

def opaque(fill: str) -> str:
    return base64.urlsafe_b64encode(fill.encode() * 32).decode().rstrip("=")

def operation(task_id=None, **extra):
    return {
        "op_id": str(uuid4()),
        "task_id": task_id or str(uuid4()),
        "owner_id": USERS["owner"]["id"], "assignee_id": USERS["worker"]["id"],
        "status": "open", "deleted": False, "ciphertext": opaque("one"),
        "base_version": 0, **extra,
    }

def test_account_and_auth_proxy(client):
    assert client.get("/healthz").json() == {"ok": True}
    assert client.get("/v1/families").status_code == 401
    assert client.get("/v1/families", headers=headers("unknown")).status_code == 401
    assert client.get("/v1/families", headers=headers("unverified")).status_code == 401
    assert client.get("/v1/me", headers=headers("owner")).json() == {
        **{k: USERS["owner"][k] for k in ("id", "email")}, "display_name": "Alias owner", "can_edit_name": True
    }
    assert client.post("/auth/v1/otp", json={"email": "owner@example.net"}).json() == {"accepted": True}
    assert client.post("/auth/v1/verify", json={"email": "owner@example.net", "token": "test", "type": "email"}).status_code == 200
    assert client.post("/auth/v1/token?grant_type=password").status_code == 400
    assert client.post("/auth/v1/token?grant_type=refresh_token").json()["refresh_token"] == "new-refresh"
    assert client.post("/auth/v1/logout?scope=local", headers=headers("owner")).status_code == 204
    assert client.post("/auth/v1/logout?scope=global", headers=headers("owner")).status_code == 400
    assert client.post("/auth/v1/otp", content=b"a" * 17_000).status_code == 413
    assert client.get("/v1/billing", headers=headers("owner")).json() == {"mode": "self_hosted", "billing_enabled": False}

def test_public_api_does_not_return_unverified_invite_or_pii(client, settings):
    f = family(client)
    with account(client, "worker") as w, account(client, "stranger") as outsider:
        assert w("GET", f"/v1/families/{f}/members").status_code == 404
        token = invite(client, f)
        new_token = invite(client, f)
        assert w("POST", "/v1/join", json={"token": token}).status_code == 404
        assert outsider("POST", "/v1/join", json={"token": new_token}).status_code == 404
        assert w("POST", "/v1/join", json={"token": new_token}).json()["role"] == "editor"
        assert w("POST", "/v1/join", json={"token": new_token}).status_code == 200
        assert outsider("POST", "/v1/join", json={"token": new_token}).status_code == 404
        roster = w("GET", f"/v1/families/{f}/members").json()["members"]
        assert {m["display_name"] for m in roster} == {"Alias worker", "Alias owner"}
        assert all("email" not in m and "account_email" not in m for m in roster)
        assert w("POST", f"/v1/families/{f}/invites", json={"email": "stranger@example.net"}).status_code == 403
        assert w("GET", "/v1/families").json()["families"][0]["id"] == f
        assert outsider("GET", "/v1/families").json()["families"] == []
        expired_token = invite(client, f, "stranger")
        with psycopg.connect(settings.database_url) as conn:
            conn.execute("UPDATE nest_invite SET expires_at=now()-INTERVAL '1 hour' WHERE accepted_by IS NULL")
        assert outsider("POST", "/v1/join", json={"token": expired_token}).status_code == 404

def test_idempotent_task_flow_status_and_paginated_catchup(client):
    f = family(client)
    join(client, f)
    path = f"/v1/families/{f}/changes"
    create = operation()
    with account(client, "owner") as owner, account(client, "worker") as w, account(client, "stranger") as other:
        assert other("GET", path).status_code == 404
        response = owner("POST", path, json=create)
        assert response.status_code == 200, response.text
        initial = response.json()
        assert initial["version"] == 1
        assert owner("POST", path, json=create).json() == initial
        assert owner("POST", path, json={**create, "ciphertext": opaque("different")}).status_code == 409
        assert w("POST", path, json=create).status_code == 409
        assert owner("POST", path, json=operation(create["task_id"], base_version=1, status="done")).status_code == 409
        submit = operation(create["task_id"], base_version=1, status="review")
        assert owner("POST", path, json=submit).status_code == 409
        assert w("POST", path, json=submit).json()["version"] == 2
        approve = operation(create["task_id"], base_version=2, status="done")
        assert w("POST", path, json=approve).status_code == 403
        assert owner("POST", path, json=approve).json()["version"] == 3
        assert owner("POST", path, json=operation(create["task_id"], base_version=2, status="open")).status_code == 409
        cursor, states = 0, []
        while True:
            page = w("GET", f"{path}?after={cursor}&limit=1").json()
            states.extend(c["status"] for c in page["changes"])
            assert page["cursor"] >= cursor
            cursor = page["cursor"]
            if not page["has_more"]:
                break
        assert states == ["open", "review", "done"]
        assert w("GET", f"{path}?after={cursor}").json() == {"changes": [], "has_more": False, "cursor": cursor}
        delete = operation(create["task_id"], base_version=3, status="done", deleted=True)
        assert owner("POST", path, json=delete).json()["deleted"]
        assert owner("POST", path, json=operation(create["task_id"], base_version=4)).status_code == 409

def test_parallel_stale_writes_are_serialized(client):
    f = family(client)
    join(client, f)
    path = f"/v1/families/{f}/changes"
    create = operation()
    response = client.post(path, headers=headers("owner"), json=create)
    assert response.status_code == 200, response.text
    with ThreadPoolExecutor(max_workers=2) as pool:
        def update(i):
            return client.post(path, headers=headers("owner"),
                               json=operation(create["task_id"], base_version=1, ciphertext=opaque(f"value{i}")))
        results = list(pool.map(update, range(2)))
    assert sorted(r.status_code for r in results) == [200, 409]
    rows = client.get(path, headers=headers("owner")).json()["changes"]
    assert [r["version"] for r in rows] == [1, 2]

def test_other_family_not_valid_assignee(client):
    f = family(client)
    result = client.post(f"/v1/families/{f}/changes", headers=headers("owner"), json=operation())
    assert result.status_code == 400
    forged = operation(owner_id=USERS["stranger"]["id"], assignee_id=None)
    assert client.post(f"/v1/families/{f}/changes", headers=headers("owner"), json=forged).status_code == 403

def test_shared_records_roles_conflicts_and_family_isolation(client, settings):
    first, second = family(client), family(client)
    join(client, first)
    path = f'/v1/families/{first}/records'
    other = f'/v1/families/{second}/records'
    rid = str(uuid4())
    op = dict(op_id=str(uuid4()), record_id=rid, kind='card', deleted=False, ciphertext=opaque('one'), base_version=0)
    with account(client, 'owner') as owner, account(client, 'worker') as worker, account(client, 'stranger') as stranger:
        assert stranger('GET', path).status_code == 404
        assert stranger('POST', path, json=op).status_code == 404
        assert owner('POST', path, json=dict(op, actor_id=USERS['stranger']['id'])).status_code == 422
        initial = owner('POST', path, json=op)
        assert initial.status_code == 200, initial.text
        row = initial.json()
        assert row['actor_id'] == USERS['owner']['id'] and row['version'] == 1
        assert owner('POST', path, json=op).json() == row
        assert worker('POST', path, json=op).status_code == 409
        assert worker('GET', other).status_code == 404
        assert owner('GET', other).json()['changes'] == []
        assert owner('POST', other, json=op).status_code == 200
        update = dict(op, op_id=str(uuid4()), base_version=1, ciphertext=opaque('two'))
        assert worker('POST', path, json=dict(update, kind='event')).status_code == 409
        assert worker('POST', path, json=update).json()['actor_id'] == USERS['worker']['id']
        assert owner('POST', path, json=dict(update, op_id=str(uuid4()))).status_code == 409
        page = worker('GET', f'{path}?limit=1').json()
        assert page['changes'] == [row] and page['has_more']
        page2 = worker('GET', f"{path}?cursor={page['cursor']}").json()
        assert [x['version'] for x in page2['changes']] == [2] and not page2['has_more']
        with psycopg.connect(settings.database_url) as conn:
            conn.execute("UPDATE nest_member SET role='viewer' WHERE family_id=%s AND user_id=%s", (first, USERS['worker']['id']))
        deletion = dict(update, op_id=str(uuid4()), deleted=True, base_version=2)
        assert worker('GET', path).status_code == 200
        assert worker('POST', path, json=deletion).status_code == 403
        assert owner('POST', path, json=deletion).json()['deleted']
        assert owner('POST', path, json=dict(update, op_id=str(uuid4()), base_version=3)).status_code == 409
        assert owner('GET', f'/v1/families/{first}/changes').json()['changes'] == []


@pytest.mark.parametrize("kind", ["shopping_list", "shopping_item", "event"])
def test_family_record_kinds_arrive_on_second_member_account(client, kind):
    f = family(client)
    join(client, f)
    path = f"/v1/families/{f}/records"
    payload = dict(op_id=str(uuid4()), record_id=str(uuid4()), kind=kind, deleted=False,
                   ciphertext=opaque('test'), base_version=0)
    saved = client.post(path, headers=headers('owner'), json=payload)
    assert saved.status_code == 200, saved.text
    result = client.get(path, headers=headers('worker')).json()['changes']
    assert result == [saved.json()]
    assert result[0]['ciphertext'] == payload['ciphertext']


def test_qr_invitation_is_unbound_short_lived_and_single_use(client, settings):
    f = family(client)
    path = f"/v1/families/{f}/invites"

    def mint():
        result = client.post(path, headers=headers("owner"), json={"mode": "qr"})
        assert result.status_code == 200, result.text
        return result.json()["token"]

    def redeem(who, token):
        return client.post("/v1/join", headers=headers(who), json={"token": token})

    assert client.post(path, headers=headers("owner"), json={}).status_code == 422
    assert client.post(path, headers=headers("owner"),
                       json={"mode": "qr", "email": "worker@example.net"}).status_code == 422
    legacy = invite(client, f)
    replaced = mint()
    token = mint()
    with psycopg.connect(settings.database_url) as conn:
        rows = conn.execute(
            """SELECT recipient_email, extract(epoch FROM expires_at-created_at)
               FROM nest_invite ORDER BY recipient_email NULLS FIRST"""
        ).fetchall()
        assert rows == [(None, 300), ("worker@example.net", 86400)]
    assert redeem("worker", replaced).status_code == 404
    assert redeem("unknown", token).status_code == 401
    assert redeem("unverified", token).status_code == 401
    assert redeem("owner", token).status_code == 409
    assert redeem("stranger", legacy).status_code == 404

    with ThreadPoolExecutor(max_workers=2) as pool:
        outcomes = dict(zip(("worker", "stranger"),
                            pool.map(lambda who: redeem(who, token), ("worker", "stranger"))))
    assert sorted(result.status_code for result in outcomes.values()) == [200, 404]
    winner = next(who for who, result in outcomes.items() if result.status_code == 200)
    assert outcomes[winner].json() == {"id": f, "name": "Synthetic family", "role": "editor"}
    assert redeem(winner, token).status_code == 200
    assert client.post(path, headers=headers(winner), json={"mode": "qr"}).status_code == 403

    expired = mint()
    with psycopg.connect(settings.database_url) as conn:
        conn.execute("UPDATE nest_invite SET expires_at=now()-INTERVAL '1 second' WHERE recipient_email IS NULL AND accepted_by IS NULL")
    loser = "worker" if winner == "stranger" else "stranger"
    assert redeem(loser, expired).status_code == 404


def test_qr_migration_keeps_legacy_invites_and_is_idempotent(settings):
    # Recreate an e6-compatible database state before starting the API.
    with psycopg.connect(settings.database_url) as conn:
        conn.execute("ALTER TABLE nest_invite ALTER COLUMN recipient_email SET NOT NULL")
        family_id = uuid4()
        conn.execute("INSERT INTO nest_family(id,name) VALUES(%s,'Legacy family')", (family_id,))
        conn.execute(
            """INSERT INTO nest_invite(token_digest,family_id,recipient_email,expires_at)
               VALUES(%s,%s,%s,now()+INTERVAL '1 hour')""", (b"legacy-digest", family_id, "legacy@example.net")
        )
    for _ in range(2):
        with TestClient(create_app(settings, httpx.MockTransport(auth))) as client:
            assert client.get("/healthz").json() == {"ok": True}
    with psycopg.connect(settings.database_url) as conn:
        assert conn.execute("SELECT recipient_email FROM nest_invite WHERE family_id=%s", (family_id,)).fetchall() == [
            ("legacy@example.net",)
        ]
        assert conn.execute(
            """SELECT is_nullable FROM information_schema.columns WHERE
               table_schema=current_schema() AND table_name='nest_invite' AND column_name='recipient_email'"""
        ).fetchone() == ("YES",)


def test_pantry_queues_independent_movements_and_keeps_legacy_cursor(client, settings):
    f = family(client)
    join(client, f)
    path = f"/v1/families/{f}/records"
    pantry_path = path + "?record_group=pantry&limit=1"

    def record(kind, tag):
        return dict(op_id=str(uuid4()), record_id=str(uuid4()), kind=kind, deleted=False,
                    ciphertext=opaque(tag), base_version=0)

    def send(who, payload):
        return client.post(path, headers=headers(who), json=payload)

    core = send("owner", record("event", "before")).json()
    pantry_item = record("pantry_item", "encrypted pantry descriptor")
    created = send("owner", pantry_item)
    assert created.status_code == 200, created.text
    # Two queued offline movements arrive independently. Same parent linkage would
    # be in the encrypted payload; it is deliberately not available to the server.
    movements = [record("pantry_movement", "encrypted subtract two"),
                 record("pantry_movement", "encrypted add three")]
    with ThreadPoolExecutor(max_workers=2) as pool:
        a, b = list(pool.map(lambda p: send(*p), zip(("owner", "worker"), movements)))
    assert all(r.status_code == 200 for r in (a, b)), [a.text, b.text]
    assert send("worker", movements[1]).json() == b.json()
    assert send("owner", movements[1]).status_code == 409
    for changed in (
        dict(movements[0], op_id=str(uuid4()), base_version=1),
        dict(movements[0], op_id=str(uuid4()), base_version=1, deleted=True),
        dict(record("pantry_movement", "premature delete"), deleted=True),
    ):
        rejected = send("owner", changed)
        assert rejected.status_code == 409
        assert rejected.json()["detail"] == "pantry_movement_immutable"
    assert send("owner", dict(record("pantry_movement", "extra"), parent_id=pantry_item["record_id"])).status_code == 422
    assert client.get(pantry_path, headers=headers("stranger")).status_code == 404
    assert send("stranger", record("pantry_movement", "outside")).status_code == 404

    final_core = send("owner", record("event", "after")).json()
    legacy = client.get(path, headers=headers("worker")).json()
    assert legacy == {"changes": [core, final_core], "cursor": final_core["sequence"], "has_more": False}
    cursor, rows = 0, []
    for more in (True, True, False):
        response = client.get(pantry_path + f"&cursor={cursor}", headers=headers("worker"))
        assert response.status_code == 200
        page = response.json()
        assert page["record_group"] == "pantry" and page["has_more"] is more
        assert page["cursor"] > cursor
        rows.extend(page["changes"])
        cursor = page["cursor"]
    assert rows == sorted([created.json(), a.json(), b.json()], key=lambda row: row["sequence"])
    assert all("parent_id" not in row for row in rows)
    # A member without write permission can still pull but cannot submit even a new event.
    with psycopg.connect(settings.database_url) as conn:
        conn.execute("UPDATE nest_member SET role='viewer' WHERE family_id=%s AND user_id=%s", (f, USERS["worker"]["id"]))
    assert send("worker", record("pantry_movement", "read only")).status_code == 403
    assert client.get(pantry_path, headers=headers("worker")).status_code == 200


def test_pantry_migration_preserves_legacy_rows_on_restart(settings):
    # Recreate the e7 constraint + a legacy row before starting the API.
    f = uuid4()
    with psycopg.connect(settings.database_url) as conn:
        conn.execute("""CREATE TABLE nest_record_change (
            seq BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
            family_id UUID NOT NULL REFERENCES nest_family(id),
            op_id UUID NOT NULL, record_id UUID NOT NULL,
            kind TEXT NOT NULL CHECK (kind IN ('card','shopping_list','shopping_item','event')),
            deleted BOOLEAN NOT NULL, ciphertext TEXT NOT NULL, actor_id UUID NOT NULL,
            version BIGINT NOT NULL CHECK (version > 0),
            UNIQUE (family_id, op_id), UNIQUE (family_id, record_id, version)
        )""")
        conn.execute("INSERT INTO nest_family(id,name) VALUES(%s,'Legacy family')", (f,))
        conn.execute("""INSERT INTO nest_record_change(family_id,op_id,record_id,kind,deleted,ciphertext,actor_id,version)
            VALUES(%s,%s,%s,'card',false,%s,%s,1)""", (f, uuid4(), uuid4(), opaque("legacy"), USERS["owner"]["id"]))
    for _ in range(2):
        with TestClient(create_app(settings, httpx.MockTransport(auth))) as client:
            assert client.get("/healthz").json() == {"ok": True}
    with psycopg.connect(settings.database_url) as conn:
        assert conn.execute("SELECT seq,kind,ciphertext FROM nest_record_change").fetchall() == [(1, "card", opaque("legacy"))]
        with pytest.raises(psycopg.errors.CheckViolation):
            conn.execute("""INSERT INTO nest_record_change(family_id,op_id,record_id,kind,deleted,ciphertext,actor_id,version)
                VALUES(%s,%s,%s,'pantry_movement',true,%s,%s,1)""", (f, uuid4(), uuid4(), opaque("invalid"), USERS["owner"]["id"]))


def test_creator_removes_member_without_deleting_shared_data(client):
    f = family(client)
    accepted = join(client, f)
    path = f"/v1/families/{f}"
    worker_id, creator_id = USERS["worker"]["id"], USERS["owner"]["id"]
    outsider_id = USERS["stranger"]["id"]
    pending = invite(client, f, "stranger")
    rec = dict(op_id=str(uuid4()), record_id=str(uuid4()), kind="card", deleted=False,
               ciphertext=opaque("shared"), base_version=0)
    assert client.post(f"{path}/records", headers=headers("worker"), json=rec).status_code == 200
    task = operation()
    assert client.post(f"{path}/changes", headers=headers("owner"), json=task).status_code == 200
    assert client.post(f"{path}/changes", headers=headers("worker"),
                       json=operation(task["task_id"], base_version=1, status="review")).status_code == 200
    assert client.get(f"{path}/members", headers=headers("owner")).json()["capacity"] == {
        "used": 2, "limit": 5, "remaining": 3, "can_manage": True, "can_rename_members": True, "can_change_limit": True
    }
    assert not client.get(f"{path}/members", headers=headers("worker")).json()["capacity"]["can_manage"]
    assert client.delete(f"{path}/members/{creator_id}", headers=headers("worker")).status_code == 403
    assert client.delete(f"{path}/members/{worker_id}", headers=headers("worker")).status_code == 403
    assert client.delete(f"{path}/members/{worker_id}", headers=headers("stranger")).status_code == 404
    assert client.delete(f"{path}/members/{creator_id}", headers=headers("owner")).status_code == 403
    other = family(client)
    join(client, other)
    removed = client.delete(f"{path}/members/{worker_id}", headers=headers("owner"))
    assert removed.status_code == 200
    snapshot = removed.json()
    assert [member["id"] for member in snapshot["members"]] == [creator_id]
    assert snapshot["capacity"]["used"] == 1
    assert client.delete(f"{path}/members/{worker_id}", headers=headers("owner")).json() == snapshot
    assert client.delete(f"{path}/members/{outsider_id}", headers=headers("owner")).json() == snapshot
    assert [x["id"] for x in client.get("/v1/families", headers=headers("worker")).json()["families"]] == [other]
    for suffix in ("members", "changes", "records", "records?record_group=pantry"):
        assert client.get(f"{path}/{suffix}", headers=headers("worker")).status_code == 404
    assert client.post(f"{path}/records", headers=headers("worker"), json=rec).status_code == 404
    assert client.post(f"{path}/changes", headers=headers("worker"), json=operation()).status_code == 404
    assert client.post("/v1/join", headers=headers("worker"), json={"token": accepted}).status_code == 404
    assert client.post("/v1/join", headers=headers("stranger"), json={"token": pending}).status_code == 404
    assert len(client.get(f"{path}/records", headers=headers("owner")).json()["changes"]) == 1
    assert client.post(f"{path}/changes", headers=headers("owner"),
                       json=operation(task["task_id"], base_version=2, status="done")).status_code == 200
    assert client.post(f"{path}/changes", headers=headers("owner"), json=operation()).status_code == 400
    # Fresh invitation can deliberately restore the former member; unrelated families remain intact.
    join(client, f)
    assert len(client.get(f"{path}/members", headers=headers("owner")).json()["members"]) == 2


def test_capacity_is_authoritative_when_two_invites_race(settings):
    with TestClient(create_app(settings, httpx.MockTransport(auth))) as client:
        f = family(client)
        path = f"/v1/families/{f}"
        assert client.get(f"{path}/members", headers=headers("owner")).json()["capacity"] == {
            "used": 1, "limit": 5, "remaining": 4, "can_manage": True, "can_rename_members": True, "can_change_limit": True
        }
        assert client.put(f"{path}/member-limit", headers=headers("owner"), json={"limit": 2}).status_code == 200
        assert client.get(f"{path}/members", headers=headers("owner")).json()["capacity"] == {
            "used": 1, "limit": 2, "remaining": 1, "can_manage": True, "can_rename_members": True, "can_change_limit": True
        }
        pairs = [(who, invite(client, f, who)) for who in ("worker", "stranger")]
        with ThreadPoolExecutor(max_workers=2) as pool:
            result = list(pool.map(lambda p: client.post("/v1/join", headers=headers(p[0]), json={"token": p[1]}), pairs))
        assert sorted(r.status_code for r in result) == [200, 409]
        assert next(r for r in result if r.status_code == 409).json()["detail"] == "family_full"
        winner = pairs[next(i for i, r in enumerate(result) if r.status_code == 200)][0]
        loser, _ = pairs[next(i for i, r in enumerate(result) if r.status_code == 409)]
        full = client.get(f"{path}/members", headers=headers("owner")).json()["capacity"]
        assert full == {"used": 2, "limit": 2, "remaining": 0, "can_manage": True, "can_rename_members": True, "can_change_limit": True}
        assert client.put(f"{path}/member-limit", headers=headers(winner), json={"limit": 15}).status_code == 403
        assert client.put(f"{path}/member-limit", headers=headers("owner"), json={"limit": 1}).json()["detail"] == "family_limit_below_occupancy"
        assert client.put(f"{path}/member-limit", headers=headers("owner"), json={"limit": "10"}).status_code == 422
        assert client.post(f"{path}/invites", headers=headers("owner"), json={"mode": "qr"}).json()["detail"] == "family_full"
        assert client.post("/v1/join", headers=headers(winner), json={"token": dict(pairs)[winner]}).status_code == 200
        freed = client.delete(f"{path}/members/{USERS[winner]['id']}", headers=headers("owner"))
        assert freed.json()["capacity"]["remaining"] == 1
        join(client, f, loser)
        assert client.get(f"{path}/members", headers=headers("owner")).json()["capacity"]["remaining"] == 0


def test_hosted_limit_is_fixed_even_if_existing_family_has_other_config(settings):
    hosted = Settings(settings.database_url, settings.auth_url, deployment_mode="hosted")
    with TestClient(create_app(hosted, httpx.MockTransport(auth))) as client:
        f = family(client)
        path = f"/v1/families/{f}"
        with psycopg.connect(settings.database_url) as conn:
            conn.execute("UPDATE nest_family SET member_limit=99 WHERE id=%s", (f,))
        assert client.get(f"{path}/members", headers=headers("owner")).json()["capacity"] == {
            "used": 1, "limit": 5, "remaining": 4, "can_manage": True, "can_rename_members": True, "can_change_limit": False
        }
        assert client.put(f"{path}/member-limit", headers=headers("owner"), json={"limit": 6}).json()["detail"] == "family_limit_fixed"
        # Create five different pending invitations while seats are available.
        pending = {who: invite(client, f, who) for who in ("worker", "stranger", "guest1", "guest2", "guest3")}
        for who in ("worker", "stranger", "guest1", "guest2"):
            assert client.post("/v1/join", headers=headers(who), json={"token": pending[who]}).status_code == 200
        assert client.post("/v1/join", headers=headers("guest3"), json={"token": pending["guest3"]}).json()["detail"] == "family_full"
        assert client.get(f"{path}/members", headers=headers("owner")).json()["capacity"]["remaining"] == 0
        assert client.get("/v1/billing", headers=headers("owner")).json() == {"mode": "hosted", "billing_enabled": False}


def test_migration_preserves_existing_members(settings):
    family_id = str(uuid4())
    creator = USERS["owner"]["id"]
    others = [str(uuid4()) for _ in range(5)]
    with psycopg.connect(settings.database_url) as conn:
        conn.execute("ALTER TABLE nest_family DROP COLUMN IF EXISTS member_limit")
        conn.execute("INSERT INTO nest_family(id,name) VALUES(%s,'Legacy family')", (family_id,))
        for user_id in [creator] + others:
            conn.execute("INSERT INTO nest_member(family_id,user_id,role,display_name) VALUES(%s,%s,%s,'Test')",
                         (family_id, user_id, "admin" if user_id == creator else "editor"))
    with TestClient(create_app(settings, httpx.MockTransport(auth))) as client:
        path = f"/v1/families/{family_id}"
        cap = client.get(f"{path}/members", headers=headers("owner")).json()["capacity"]
        assert cap == {"used": 6, "limit": 5, "remaining": 0, "can_manage": True, "can_rename_members": True, "can_change_limit": True}
        updated = client.put(f"{path}/member-limit", headers=headers("owner"), json={"limit": 8})
        assert updated.json()["capacity"]["remaining"] == 2
        assert len(updated.json()["members"]) == 6


def test_profile_and_family_alias_scope_and_verified_email_privacy(client, settings):
    first, second = family(client), family(client)
    join(client, first)
    join(client, second)
    member = USERS["worker"]["id"]
    owner = USERS["owner"]["id"]
    path = f"/v1/families/{first}"
    other_path = f"/v1/families/{second}"

    def lookup(response, user_id):
        assert response.status_code == 200, response.text
        return next(m for m in response.json()["members"] if m["id"] == user_id)

    own = client.put("/v1/me/profile", headers=headers("worker"), json={"display_name": "  Ли́са  "})
    assert own.json()["display_name"] == "Ли́са"
    assert own.json()["email"] == USERS["worker"]["email"]
    assert client.put("/v1/me/profile", headers=headers("worker"), json={"display_name": "X", "email": "fake@example.net"}).status_code == 422
    assert client.put("/v1/me/profile", headers=headers("worker"), json={"display_name": "bad\nname"}).status_code == 422
    for family_path in (path, other_path):
        row = lookup(client.get(family_path + "/members", headers=headers("owner")), member)
        assert row["display_name"] == "Ли́са" and row["account_email"] == USERS["worker"]["email"]
        ordinary = client.get(family_path + "/members", headers=headers("worker")).json()
        assert not ordinary["capacity"]["can_rename_members"]
        assert all("account_email" not in m for m in ordinary["members"])
    endpoint = f"{path}/members/{member}/name"
    assert client.put(endpoint, headers=headers("worker"), json={"display_name": "forged"}).status_code == 403
    assert client.put(endpoint, headers=headers("stranger"), json={"display_name": "forged"}).status_code == 404
    assert client.put(f"{path}/members/{owner}/name", headers=headers("worker"), json={"display_name": "forged"}).status_code == 403
    updated = lookup(client.put(endpoint, headers=headers("owner"), json={"display_name": "Семейное имя"}), member)
    assert updated["display_name"] == "Семейное имя" and updated["id"] == member and updated["role"] == "editor"
    assert updated["account_email"] == USERS["worker"]["email"]
    assert client.put("/v1/me/profile", headers=headers("worker"), json={"display_name": "Новое имя"}).status_code == 200
    assert lookup(client.get(path + "/members", headers=headers("worker")), member)["display_name"] == "Семейное имя"
    assert lookup(client.get(other_path + "/members", headers=headers("owner")), member)["display_name"] == "Новое имя"
    assert client.put(f"{path}/members/{uuid4()}/name", headers=headers("owner"), json={"display_name": "Unknown"}).status_code == 404
    assert client.put(endpoint, headers=headers("owner"), json={"display_name": " "}).status_code == 422
    assert client.delete(f"{path}/members/{member}", headers=headers("owner")).status_code == 200
    assert client.put(endpoint, headers=headers("owner"), json={"display_name": "Removed"}).status_code == 404
    assert client.get(path + "/members", headers=headers("worker")).status_code == 404

def test_existing_member_email_backfills_only_after_verified_session(settings):
    f = str(uuid4())
    creator_id = USERS["owner"]["id"]
    member_id = USERS["worker"]["id"]
    path = f"/v1/families/{f}"
    # Reproduce an actual pre-0.2.4 schema and existing family before the startup migration.
    with psycopg.connect(settings.database_url) as conn:
        conn.execute("DROP TABLE nest_account_profile")
        conn.execute("ALTER TABLE nest_member DROP COLUMN name_override")
        conn.execute("INSERT INTO nest_family(id,name) VALUES(%s,'Legacy family')", (f,))
        conn.execute("INSERT INTO nest_member(family_id,user_id,role,display_name) VALUES(%s,%s,'admin','Member 12345678')",
                     (f,creator_id))
        conn.execute("INSERT INTO nest_member(family_id,user_id,role,display_name) VALUES(%s,%s,'editor','Member abcdef00')",
                     (f,member_id))
    with TestClient(create_app(settings, httpx.MockTransport(auth))) as client:
        def worker_row():
            return next(m for m in client.get(path + "/members", headers=headers("owner")).json()["members"] if m["id"] == member_id)
        assert worker_row()["account_email"] is None
        assert worker_row()["display_name"] == "Member abcdef00"
        assert client.get(path + "/changes", headers=headers("worker")).status_code == 200
        assert worker_row()["account_email"] == USERS["worker"]["email"]
        assert worker_row()["display_name"] == "Alias worker"
        updated = client.put(f"{path}/members/{member_id}/name", headers=headers("owner"), json={"display_name": "Сестра"})
        assert updated.status_code == 200
        assert worker_row()["display_name"] == "Сестра"
