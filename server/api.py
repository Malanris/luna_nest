"""Luna Nest family task relay. Payload encryption and keys stay on devices."""
from contextlib import asynccontextmanager
from dataclasses import dataclass
import hashlib
import os
from pathlib import Path
import secrets
from typing import Annotated, Literal
from uuid import UUID

from fastapi import Depends, FastAPI, Header, HTTPException, Query, Request, Response
from fastapi.exceptions import RequestValidationError
import httpx
import psycopg
from psycopg.rows import dict_row
from pydantic import BaseModel, ConfigDict, EmailStr, Field, StringConstraints
from nearby import register_nearby_routes
from nearby_registry import NearbyRegistry
from brand_logo_catalog import register_logo_routes
from logo_registry import LogoRegistry, read_moderator_token, register_moderation_routes

MAX_SQL_INT = 2**63 - 1
DEFAULT_FAMILY_LIMIT = 5
STATUS = Literal["open", "review", "done"]
AuthHeader = Annotated[str | None, Header(alias="Authorization")]
Name = Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=100)]
Data = Annotated[str, StringConstraints(min_length=38, max_length=87_419, pattern=r"^[a-zA-Z0-9_-]+$")]
Token = Annotated[str, StringConstraints(min_length=43, max_length=43, pattern=r"^[a-zA-Z0-9_-]+$")]
CHANGE_FIELDS = "seq,op_id,task_id,owner_id,assignee_id,status,deleted,ciphertext,version"
RECORD_FIELDS = "seq AS sequence,op_id,record_id,kind,deleted,ciphertext,actor_id,version"
RECORD_PAYLOAD = ("record_id", "kind", "deleted", "ciphertext")
CORE_RECORD_KINDS = ("card", "shopping_list", "shopping_item", "event")
PANTRY_RECORD_KINDS = ("pantry_item", "pantry_movement")
OUTBOX_FIELDS = ("task_id", "owner_id", "assignee_id", "status", "deleted", "ciphertext")
AUTH_RESPONSE_CODE = frozenset((400, 401, 403, 404, 409, 422, 429))

@dataclass(frozen=True)
class Settings:
    database_url: str
    auth_url: str
    auth_api_key: str = ""
    deployment_mode: Literal["self_hosted", "hosted"] = "self_hosted"
    logo_moderator_token_file: str | None = None

    @classmethod
    def from_env(cls):
        database_url = os.environ.get("DATABASE_URL")
        if not database_url:
            db_password = os.environ["NEST_DB_PASSWORD"]
            # Use psycopg's DSN encoder so secrets never get interpreted as URI syntax.
            database_url = psycopg.conninfo.make_conninfo(
                host="db", dbname="nest", user="nest_api", password=db_password
            )
        mode = os.environ.get("NEST_DEPLOYMENT_MODE", "self_hosted")
        if mode not in ("self_hosted", "hosted"):
            raise ValueError("NEST_DEPLOYMENT_MODE must be self_hosted or hosted")
        return cls(database_url, os.environ.get("AUTH_INTERNAL_URL", "http://auth:9999"),
                   os.environ.get("AUTH_API_KEY", ""), mode, os.environ.get("NEST_LOGO_ADMIN_TOKEN_FILE"))

@dataclass(frozen=True)
class User:
    id: UUID
    email: str
    display_name: str
    profile_name: str | None = None

class APIModel(BaseModel):
    model_config = ConfigDict(extra="forbid")

class FamilyInput(APIModel):
    id: UUID
    name: Name

class FamilyLimitInput(APIModel):
    limit: Annotated[int, Field(strict=True, ge=1, le=2**31 - 1)]

class MemberNameInput(APIModel):
    display_name: Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=80)]

class InviteInput(APIModel):
    email: EmailStr

class QrInviteInput(APIModel):
    mode: Literal["qr"]

class JoinInput(APIModel):
    token: Token

class Operation(APIModel):
    op_id: UUID
    task_id: UUID
    owner_id: UUID
    assignee_id: UUID | None
    status: STATUS
    deleted: bool
    ciphertext: Data
    base_version: Annotated[int, Field(ge=0, lt=MAX_SQL_INT)]

class RecordOperation(APIModel):
    op_id: UUID
    record_id: UUID
    kind: Literal["card", "shopping_list", "shopping_item", "event", "pantry_item", "pantry_movement"]
    deleted: bool
    ciphertext: Data
    base_version: Annotated[int, Field(ge=0, lt=MAX_SQL_INT)]


def err(status: int, code: str):
    return HTTPException(status, detail=code)

def normalize_email(email: str):
    return email.strip().lower()

def token_digest(token: str):
    return hashlib.sha256(token.encode("ascii")).digest()

def bearer(header: str | None):
    if not header:
        raise err(401, "sign_in_required")
    scheme, sep, value = header.partition(" ")
    if not sep or scheme.lower() != "bearer" or not value or len(value) > 8192 or any(c.isspace() for c in value):
        raise err(401, "invalid_session")
    return f"Bearer {value}"

def authorize_change(actor: UUID, role: str, op: Operation, previous: dict | None):
    # This gate acts on authenticated metadata. Text and other document contents are opaque.
    if role == "viewer":
        raise err(403, "read_only_member")
    if op.assignee_id == op.owner_id:
        raise err(400, "use_null_for_unassigned")
    if previous is None:
        if op.owner_id != actor:
            raise err(403, "not_task_owner")
        if op.deleted or op.status != "open":
            raise err(409, "task_must_start_open")
        return
    if op.owner_id != previous["owner_id"]:
        raise err(403, "cannot_replace_owner")
    if previous["deleted"]:
        raise err(409, "task_deleted")

    old, new = previous["status"], op.status
    same_assignee = op.assignee_id == previous["assignee_id"]
    if actor == op.owner_id:
        if op.deleted or old != "open" or new != "open":
            if not same_assignee:
                raise err(409, "reopen_before_reassigning")
        if op.deleted:
            if old != new:
                raise err(409, "delete_cannot_change_status")
            return
        if (old, new) in {("open", "open"), ("review", "open"), ("review", "done"),
                          ("done", "open"), ("done", "done")}:
            return
        if old == "open" and new == "done" and previous["assignee_id"] is None:
            return
        raise err(409, "invalid_task_transition")

    if actor == previous["assignee_id"] and same_assignee and not op.deleted and old == "open" and new == "review":
        return
    raise err(403, "task_action_not_allowed")

def create_app(settings: Settings | None = None, auth_transport: httpx.AsyncBaseTransport | None = None):
    """Dependency injection is for tests only, never a runtime authentication bypass."""
    @asynccontextmanager
    async def lifespan(app: FastAPI):
        config = settings or Settings.from_env()
        app.state.config = config
        with psycopg.connect(config.database_url, connect_timeout=5,
                             options="-c statement_timeout=15000") as conn:
            conn.execute("SELECT pg_advisory_xact_lock(174002)")
            conn.execute(Path(__file__).with_name("records.sql").read_text(encoding="utf-8"))
        app.state.nearby_registry = NearbyRegistry(config.database_url)
        app.state.logo_registry = LogoRegistry(config.database_url, read_moderator_token(config.logo_moderator_token_file))
        async with httpx.AsyncClient(
            timeout=httpx.Timeout(8.0, connect=3.0),
            follow_redirects=False,
            transport=auth_transport,
            trust_env=False,
        ) as client:
            app.state.auth = client
            yield

    app = FastAPI(title="Luna Nest relay", version="1", lifespan=lifespan,
                  docs_url=None, redoc_url=None, openapi_url=None)
    register_nearby_routes(app)
    register_logo_routes(app)

    def db(request: Request):
        return psycopg.connect(request.app.state.config.database_url,
                               row_factory=dict_row, connect_timeout=5,
                               options="-c statement_timeout=8000")

    async def auth_request(request: Request, method: str, endpoint: str,
                           *, authorization: str | None = None, content: bytes | None = None,
                           params: dict | None = None):
        config: Settings = request.app.state.config
        headers = {"Accept": "application/json"}
        if authorization:
            headers["Authorization"] = authorization
        if content is not None:
            headers["Content-Type"] = "application/json"
        if request.client:
            headers["X-Real-IP"] = request.client.host
        if config.auth_api_key:
            headers["apikey"] = config.auth_api_key
        try:
            return await request.app.state.auth.request(
                method, f"{config.auth_url.rstrip('/')}/{endpoint}",
                headers=headers, content=content, params=params,
            )
        except httpx.RequestError:
            raise err(503, "auth_service_unavailable") from None

    async def identity(request: Request, authorization: AuthHeader = None) -> User:
        response = await auth_request(request, "GET", "user", authorization=bearer(authorization))
        if response.status_code in (400, 401, 403, 404):
            raise err(401, "invalid_session")
        if response.status_code != 200:
            raise err(503, "auth_service_unavailable")
        try:
            data = response.json()
            if data.get("is_anonymous") or not data.get("email_confirmed_at"):
                raise ValueError("not a verified email")
            user_id = UUID(data["id"])
            email = normalize_email(data["email"])
            if "@" not in email or len(email) > 254:
                raise ValueError("invalid verified email")
            metadata = data.get("user_metadata") or {}
            display_name = metadata.get("display_name", metadata.get("name", ""))
            if not isinstance(display_name, str):
                raise ValueError("invalid display name")
            # Alias is not an authorization or identity field.
            display_name = "".join(c for c in display_name if c.isprintable()).strip()[:80]
            return User(user_id, email, display_name or f"Member {str(user_id)[:8]}", display_name or None)
        except (ValueError, KeyError, TypeError, AttributeError):
            raise err(401, "verified_email_required") from None

    Actor = Annotated[User, Depends(identity)]
    register_moderation_routes(app, identity)

    def account_profile(conn, actor: User):
        # Store only email obtained from the verified Auth identity, never an invite or user body.
        # Avoid writing and locking the profile on every ordinary synchronization poll.
        row = conn.execute("SELECT email,display_name FROM nest_account_profile WHERE user_id=%s", (actor.id,)).fetchone()
        if row is None or row["email"] != actor.email:
            row = conn.execute(
                """INSERT INTO nest_account_profile(user_id,email,display_name) VALUES(%s,%s,%s)
                   ON CONFLICT(user_id) DO UPDATE SET email=excluded.email
                   RETURNING email,display_name""",
                (actor.id, actor.email, actor.profile_name),
            ).fetchone()
        return row

    def account_response(conn, actor: User):
        profile = account_profile(conn, actor)
        return {"id": actor.id, "email": actor.email, "display_name": profile["display_name"], "can_edit_name": True}

    def checked_name(incoming: MemberNameInput):
        if not incoming.display_name.isprintable():
            raise err(422, "invalid_display_name")
        return incoming.display_name

    def family_access(conn, family_id: UUID, actor: User, lock=False):
        # Serialize family writes after membership authentication. A later cursor in the
        # family must never become visible before the commit of an earlier cursor.
        # Lock first, then query membership in a new statement. A concurrent removal
        # must not leave the old member visible in the snapshot of a waiting writer.
        conn.execute("SELECT id FROM nest_family WHERE id=%s " +
                     ("FOR UPDATE" if lock else "FOR SHARE"), (family_id,))
        found = conn.execute(
            """SELECT f.id,f.name,m.role FROM nest_family f JOIN nest_member m ON f.id=m.family_id
               WHERE f.id=%s AND m.user_id=%s""",
            (family_id, actor.id),
        ).fetchone()
        if found is None:
            # No existence oracle about families the caller can't see.
            raise err(404, "family_not_found")
        account_profile(conn, actor)
        return found

    def member_insert(conn, family_id: UUID, actor: User, role: str):
        conn.execute(
            """INSERT INTO nest_member(family_id,user_id,role,display_name) VALUES(%s,%s,%s,%s)
               ON CONFLICT(family_id,user_id) DO NOTHING""",
            (family_id, actor.id, role, actor.display_name),
        )

    @app.middleware("http")
    async def cap_same_origin_api(request: Request, call_next):
        # Caddy also enforces a streaming body limit. All our writes are small, single JSONs.
        length = request.headers.get("content-length")
        if length is not None and (not length.isascii() or not length.isdecimal() or len(length) > 8
                                   or int(length) > 300_000):
            return Response(status_code=413)
        response = await call_next(request)
        response.headers["Cache-Control"] = "no-store"
        return response

    @app.exception_handler(psycopg.Error)
    async def database_unavailable(request: Request, exc: psycopg.Error):
        # Do not log SQL parameters or remote database credentials.
        return Response('{"detail":"database_unavailable"}', status_code=503, media_type="application/json")

    @app.exception_handler(RequestValidationError)
    async def invalid_body(request: Request, exc: RequestValidationError):
        return Response('{"detail":"invalid_request"}', status_code=422, media_type="application/json")

    @app.get("/_internal/otp.html")
    def otp_template():
        return Response(Path(__file__).with_name("otp.html").read_bytes(), media_type="text/html")

    @app.get("/healthz")
    def health(request: Request):
        with db(request) as conn:
            conn.execute("SELECT 1 FROM nest_family LIMIT 1")
        return {"ok": True}

    @app.post("/auth/v1/{endpoint}")
    async def relay_auth(request: Request, endpoint: Literal["otp", "verify", "token", "logout"],
                         authorization: AuthHeader = None):
        auth = bearer(authorization) if authorization or endpoint == "logout" else None
        query = dict(request.query_params)
        if endpoint == "token":
            if query != {"grant_type": "refresh_token"}:
                raise err(400, "only_refresh_grant_supported")
        elif endpoint == "logout":
            if query not in ({}, {"scope": "local"}):
                raise err(400, "only_local_logout_supported")
            query = {"scope": "local"}
        elif query:
            raise err(400, "unexpected_auth_parameters")
        body = bytearray()
        async for part in request.stream():
            body.extend(part)
            if len(body) > 16_384:
                raise err(413, "auth_payload_too_large")
        upstream = await auth_request(request, "POST", endpoint, authorization=auth,
                                      content=bytes(body) if body else None, params=query)
        if upstream.status_code >= 500 or upstream.is_redirect:
            raise err(503, "auth_service_unavailable")
        if upstream.status_code in AUTH_RESPONSE_CODE:
            # The response may contain PII or secrets on malformed input. Send a local error.
            error_name = {
                400: "invalid_auth_request", 401: "invalid_session", 403: "auth_denied",
                404: "auth_not_found", 409: "auth_conflict", 422: "invalid_credentials",
                429: "too_many_requests",
            }[upstream.status_code]
            raise err(upstream.status_code, error_name)
        if not upstream.is_success:
            raise err(503, "auth_service_unavailable")
        if upstream.status_code == 204:
            return Response(status_code=204)
        return Response(upstream.content, status_code=upstream.status_code, media_type="application/json")

    @app.get("/auth/v1/user")
    @app.get("/v1/me")
    def me(request: Request, actor: Actor):
        with db(request) as conn:
            return account_response(conn, actor)

    @app.put("/v1/me/profile")
    def set_profile_name(request: Request, incoming: MemberNameInput, actor: Actor):
        name = checked_name(incoming)
        with db(request) as conn:
            account_profile(conn, actor)
            conn.execute("UPDATE nest_account_profile SET display_name=%s WHERE user_id=%s", (name, actor.id))
            return account_response(conn, actor)

    @app.get("/v1/billing")
    def billing(request: Request, actor: Actor):
        return {"mode": request.app.state.config.deployment_mode, "billing_enabled": False}

    @app.post("/v1/families")
    def create_family(request: Request, incoming: FamilyInput, actor: Actor):
        with db(request) as conn:
            created = conn.execute("INSERT INTO nest_family(id,name) VALUES(%s,%s) ON CONFLICT DO NOTHING RETURNING id",
                                   (incoming.id, incoming.name)).fetchone()
            if created:
                member_insert(conn, incoming.id, actor, "admin")
            else:
                found = family_access(conn, incoming.id, actor)
                if found["role"] != "admin" or found["name"] != incoming.name:
                    raise err(409, "family_already_exists")
            return family_access(conn, incoming.id, actor)

    @app.get("/v1/families")
    def list_families(request: Request, actor: Actor):
        with db(request) as conn:
            account_profile(conn, actor)
            rows = conn.execute(
                """SELECT f.id,f.name,m.role FROM nest_family f JOIN nest_member m ON f.id=m.family_id
                   WHERE m.user_id=%s ORDER BY f.created_at,f.id""", (actor.id,)).fetchall()
        return {"families": rows}

    def effective_limit(conn, family_id: UUID, config: Settings):
        if config.deployment_mode == "hosted":
            return DEFAULT_FAMILY_LIMIT
        return conn.execute("SELECT member_limit FROM nest_family WHERE id=%s", (family_id,)).fetchone()["member_limit"]

    def membership_snapshot(conn, family_id: UUID, role: str, config: Settings):
        limit = effective_limit(conn, family_id, config)
        rows = conn.execute(
            """SELECT m.user_id AS id,m.role,
                      COALESCE(m.name_override,p.display_name,m.display_name) AS display_name,
                      p.email AS account_email
               FROM nest_member m LEFT JOIN nest_account_profile p ON p.user_id=m.user_id
               WHERE m.family_id=%s ORDER BY (m.role='admin') DESC,display_name,m.user_id""",
            (family_id,)).fetchall()
        # A normal member must never receive other members' verified account addresses.
        if role != "admin":
            for row in rows:
                row.pop("account_email")
        return {"members": rows, "capacity": {
            "used": len(rows), "limit": limit,
            "remaining": max(0, limit - len(rows)),
            "can_manage": role == "admin",
            "can_rename_members": role == "admin",
            "can_change_limit": role == "admin" and config.deployment_mode == "self_hosted",
        }}

    def require_room(conn, family_id: UUID, config: Settings):
        limit = effective_limit(conn, family_id, config)
        if conn.execute(
            "SELECT count(*) FROM nest_member WHERE family_id=%s", (family_id,)
        ).fetchone()["count"] >= limit:
            raise err(409, "family_full")

    @app.get("/v1/families/{family_id}/members")
    def list_members(request: Request, family_id: UUID, actor: Actor):
        with db(request) as conn:
            access = family_access(conn, family_id, actor)
            return membership_snapshot(conn, family_id, access["role"], request.app.state.config)

    @app.put("/v1/families/{family_id}/member-limit")
    def update_member_limit(request: Request, family_id: UUID, incoming: FamilyLimitInput, actor: Actor):
        with db(request) as conn:
            config = request.app.state.config
            access = family_access(conn, family_id, actor, lock=True)
            if access["role"] != "admin":
                raise err(403, "family_admin_required")
            if config.deployment_mode != "self_hosted":
                raise err(403, "family_limit_fixed")
            used = conn.execute("SELECT count(*) FROM nest_member WHERE family_id=%s", (family_id,)).fetchone()["count"]
            if incoming.limit < used:
                raise err(409, "family_limit_below_occupancy")
            conn.execute("UPDATE nest_family SET member_limit=%s WHERE id=%s", (incoming.limit, family_id))
            return membership_snapshot(conn, family_id, access["role"], config)

    @app.put("/v1/families/{family_id}/members/{member_id}/name")
    def rename_member(request: Request, family_id: UUID, member_id: UUID, incoming: MemberNameInput, actor: Actor):
        name = checked_name(incoming)
        with db(request) as conn:
            access = family_access(conn, family_id, actor, lock=True)
            if access["role"] != "admin":
                raise err(403, "family_admin_required")
            changed = conn.execute(
                "UPDATE nest_member SET name_override=%s WHERE family_id=%s AND user_id=%s RETURNING user_id",
                (name, family_id, member_id),
            ).fetchone()
            if changed is None:
                raise err(404, "member_not_found")
            return membership_snapshot(conn, family_id, access["role"], request.app.state.config)

    @app.delete("/v1/families/{family_id}/members/{member_id}")
    def remove_member(request: Request, family_id: UUID, member_id: UUID, actor: Actor):
        with db(request) as conn:
            access = family_access(conn, family_id, actor, lock=True)
            if access["role"] != "admin":
                raise err(403, "family_admin_required")
            if member_id == actor.id:
                raise err(403, "cannot_remove_creator")
            removed = conn.execute(
                "DELETE FROM nest_member WHERE family_id=%s AND user_id=%s AND role<>'admin' RETURNING user_id",
                (family_id, member_id),
            ).fetchone()
            if removed:
                # Any outstanding invitation might already have been copied to that person.
                conn.execute("DELETE FROM nest_invite WHERE family_id=%s AND accepted_by IS NULL", (family_id,))
            return membership_snapshot(conn, family_id, access["role"], request.app.state.config)

    @app.post("/v1/families/{family_id}/invites")
    def create_invite(request: Request, family_id: UUID, incoming: InviteInput | QrInviteInput, actor: Actor):
        email = normalize_email(incoming.email) if isinstance(incoming, InviteInput) else None
        if email is not None and len(email) > 254:
            raise err(400, "invalid_email")
        token = secrets.token_urlsafe(32)
        with db(request) as conn:
            access = family_access(conn, family_id, actor, lock=True)
            if access["role"] != "admin":
                raise err(403, "family_admin_required")
            require_room(conn, family_id, request.app.state.config)
            conn.execute(
                """DELETE FROM nest_invite WHERE family_id=%s AND
                   (expires_at <= now() - INTERVAL '2 days' OR
                    (recipient_email IS NOT DISTINCT FROM %s AND accepted_by IS NULL))""", (family_id, email))
            conn.execute(
                """INSERT INTO nest_invite(token_digest,family_id,recipient_email,expires_at)
                   VALUES(%s,%s,%s,now()+%s*INTERVAL '1 second')""",
                (token_digest(token), family_id, email, 300 if email is None else 86400))
        return {"token": token}

    @app.post("/v1/join")
    def join_family(request: Request, incoming: JoinInput, actor: Actor):
        digest = token_digest(incoming.token)
        with db(request) as conn:
            result = conn.execute("SELECT family_id FROM nest_invite WHERE token_digest=%s", (digest,)).fetchone()
            if not result:
                raise err(404, "invite_invalid")
            family_id = result["family_id"]
            conn.execute("SELECT id FROM nest_family WHERE id=%s FOR UPDATE", (family_id,))
            found = conn.execute(
                """SELECT recipient_email,accepted_by,(expires_at>now()) AS active
                   FROM nest_invite WHERE token_digest=%s FOR UPDATE""", (digest,)).fetchone()
            if not found or (found["recipient_email"] is not None and found["recipient_email"] != actor.email):
                raise err(404, "invite_invalid")
            if found["accepted_by"] == actor.id:
                return family_access(conn, family_id, actor)
            if found["accepted_by"] is not None or not found["active"]:
                raise err(404, "invite_invalid")
            existing = conn.execute(
                "SELECT 1 FROM nest_member WHERE family_id=%s AND user_id=%s", (family_id, actor.id)
            ).fetchone()
            if existing and found["recipient_email"] is None:
                raise err(409, "already_family_member")
            if not existing:
                require_room(conn, family_id, request.app.state.config)
                member_insert(conn, family_id, actor, "editor")
            conn.execute("UPDATE nest_invite SET accepted_by=%s WHERE token_digest=%s", (actor.id, digest))
            return family_access(conn, family_id, actor)

    @app.get("/v1/families/{family_id}/changes")
    def get_changes(
        request: Request, family_id: UUID, actor: Actor,
        after: Annotated[int, Query(ge=0, le=MAX_SQL_INT)] = 0,
        limit: Annotated[int, Query(ge=1, le=100)] = 25,
    ):
        with db(request) as conn:
            family_access(conn, family_id, actor)
            rows = conn.execute(
                f"""SELECT {CHANGE_FIELDS} FROM nest_change WHERE family_id=%s AND seq>%s
                    ORDER BY seq LIMIT %s""", (family_id, after, limit + 1)).fetchall()
        page = rows[:limit]
        return {"changes": page, "cursor": page[-1]["seq"] if page else after, "has_more": len(rows) > limit}

    @app.post("/v1/families/{family_id}/changes")
    def apply_change(request: Request, family_id: UUID, incoming: Operation, actor: Actor):
        with db(request) as conn:
            access = family_access(conn, family_id, actor, lock=True)
            repeated = conn.execute(f"SELECT {CHANGE_FIELDS},actor_id FROM nest_change WHERE family_id=%s AND op_id=%s",
                                    (family_id, incoming.op_id)).fetchone()
            if repeated:
                original = repeated.pop("actor_id")
                if original != actor.id:
                    raise err(409, "operation_id_reused")
                if (incoming.base_version + 1 != repeated["version"] or
                        any(repeated[k] != getattr(incoming, k) for k in OUTBOX_FIELDS)):
                    raise err(409, "operation_id_reused")
                return repeated

            prior = conn.execute(
                f"""SELECT {CHANGE_FIELDS} FROM nest_change
                    WHERE family_id=%s AND task_id=%s ORDER BY version DESC LIMIT 1""",
                (family_id, incoming.task_id),
            ).fetchone()
            version = prior["version"] if prior else 0
            if version != incoming.base_version:
                raise err(409, "stale_task_version")
            authorize_change(actor.id, access["role"], incoming, prior)
            # A historical assignment may refer to a departed member. Validate new
            # assignments only, so the task owner can finish/reopen/delete it or
            # reassign it without changing authenticated historical metadata.
            if incoming.assignee_id is not None and (prior is None or incoming.assignee_id != prior["assignee_id"]):
                candidate = conn.execute(
                    "SELECT role FROM nest_member WHERE family_id=%s AND user_id=%s",
                    (family_id, incoming.assignee_id),
                ).fetchone()
                if not candidate or candidate["role"] == "viewer":
                    raise err(400, "invalid_assignee")

            values = [getattr(incoming, k) for k in OUTBOX_FIELDS]
            return conn.execute(
                f"""INSERT INTO nest_change(family_id,op_id,task_id,owner_id,assignee_id,status,deleted,
                                             ciphertext,actor_id,version)
                    VALUES(%s,%s,%s,%s,%s,%s,%s,%s,%s,%s) RETURNING {CHANGE_FIELDS}""",
                [family_id, incoming.op_id, *values, actor.id, version + 1],
            ).fetchone()

    @app.get("/v1/families/{family_id}/records")
    def get_records(request: Request, family_id: UUID, actor: Actor,
                    cursor: Annotated[int, Query(ge=0, le=MAX_SQL_INT)] = 0,
                    limit: Annotated[int, Query(ge=1, le=100)] = 25,
                    record_group: Literal["core", "pantry"] = "core"):
        pantry = record_group == "pantry"
        kinds = PANTRY_RECORD_KINDS if pantry else CORE_RECORD_KINDS
        with db(request) as conn:
            family_access(conn, family_id, actor)
            rows = conn.execute(
                f"""SELECT {RECORD_FIELDS} FROM nest_record_change
                    WHERE family_id=%s AND seq>%s AND kind=ANY(%s) ORDER BY seq LIMIT %s""",
                (family_id, cursor, list(kinds), limit + 1),
            ).fetchall()
        page = rows[:limit]
        result = {"changes": page, "cursor": page[-1]["sequence"] if page else cursor, "has_more": len(rows) > limit}
        if pantry:
            # Older servers silently ignore this query argument; clients must verify the marker.
            result["record_group"] = "pantry"
        return result

    @app.post("/v1/families/{family_id}/records")
    def apply_record(request: Request, family_id: UUID, incoming: RecordOperation, actor: Actor):
        with db(request) as conn:
            # One writer per family keeps changes visible in sequence order.
            access = family_access(conn, family_id, actor, lock=True)
            if access["role"] == "viewer":
                raise err(403, "read_only_member")
            repeat = conn.execute(
                f"SELECT {RECORD_FIELDS} FROM nest_record_change WHERE family_id=%s AND op_id=%s",
                (family_id, incoming.op_id),
            ).fetchone()
            if repeat:
                if (repeat["actor_id"] != actor.id or repeat["version"] != incoming.base_version + 1
                        or any(repeat[k] != getattr(incoming, k) for k in RECORD_PAYLOAD)):
                    raise err(409, "operation_id_reused")
                return repeat
            old = conn.execute(
                "SELECT version,kind,deleted FROM nest_record_change WHERE family_id=%s AND record_id=%s ORDER BY version DESC LIMIT 1",
                (family_id, incoming.record_id),
            ).fetchone()
            if incoming.kind == "pantry_movement" and (old or incoming.deleted or incoming.base_version != 0):
                # Correct or undo a movement via a new movement, never by rewriting the old one.
                raise err(409, "pantry_movement_immutable")
            if (old["version"] if old else 0) != incoming.base_version:
                raise err(409, "stale_record_version")
            if old and (old["deleted"] or old["kind"] != incoming.kind):
                raise err(409, "record_deleted" if old["deleted"] else "record_kind_immutable")
            if not old and incoming.deleted:
                raise err(409, "record_not_found")
            return conn.execute(
                f"""INSERT INTO nest_record_change(family_id,op_id,record_id,kind,deleted,ciphertext,actor_id,version)
                    VALUES(%s,%s,%s,%s,%s,%s,%s,%s) RETURNING {RECORD_FIELDS}""",
                (family_id, incoming.op_id, incoming.record_id, incoming.kind, incoming.deleted,
                 incoming.ciphertext, actor.id, incoming.base_version + 1),
            ).fetchone()

    return app

app = create_app()
