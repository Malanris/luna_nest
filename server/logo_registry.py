"""Bounded, durable public brand artwork moderation. Not family data or release updates."""
from __future__ import annotations

import base64
import binascii
import hashlib
import hmac
import json
from pathlib import Path
import re
from uuid import UUID, uuid4

import psycopg
from psycopg.rows import dict_row
from psycopg.types.json import Jsonb
from fastapi import Depends, HTTPException, Request, Response
from starlette.concurrency import run_in_threadpool

import brand_logo_catalog as logos

MAX_INPUT = 75 * 1024
MAX_PENDING = 100
MAX_OVERRIDE_ROWS = 200
PER_ACCOUNT_PER_DAY = 5
GLOBAL_PER_DAY = 50
LOCK = 174003  # independent of migration/family locks
AUTH_TOKEN = re.compile(r"[a-f0-9]{64}\Z")
FIELDS = {"id", "brand", "aliases", "license", "attribution", "source_url"}


def error(code, detail):
    return HTTPException(code, detail=detail)


def read_moderator_token(path: str | None) -> str | None:
    if not path:
        return None
    p = Path(path)
    if not p.is_file() or p.stat().st_size > 65:
        raise ValueError("Invalid logo moderator secret file")
    value = p.read_text(encoding="ascii").strip()
    if not AUTH_TOKEN.fullmatch(value):
        raise ValueError("Invalid logo moderator secret")
    return value


def encoded_row(logo):
    return dict(logo.meta, image_b64=base64.b64encode(logo.image).decode("ascii"))


def asset(brand_data, image, *, allow_generic=False):
    if not isinstance(brand_data, dict) or set(brand_data) not in (FIELDS, FIELDS | {"kind"}):
        raise ValueError("Unexpected asset fields")
    kind = brand_data.get("kind", "merchant_mark")
    if kind not in (("merchant_mark", "generic") if allow_generic else ("merchant_mark",)):
        raise ValueError("Unsupported artwork type")
    if not isinstance(image, bytes) or len(image) > logos.MAX_IMAGE_BYTES:
        raise ValueError("Image size exceeds bound")
    row = {**brand_data, "kind": kind, "mime": logos.MIME,
           "sha256": hashlib.sha256(image).hexdigest(), "size_bytes": len(image),
           "image_b64": base64.b64encode(image).decode("ascii")}
    # The existing validator checks exact chunk sequence, RGB(A), decompression and provenance.
    checked = logos.decoded_logo(row)
    # Do not accept payment/loyalty card numbers or obvious email-like identifiers in the merchant
    # name/aliases. Artwork itself must be manually inspected; no automated privacy oracle.
    for value in (checked.meta["brand"], *checked.meta["aliases"]):
        if "@" in value or re.search(r"(?:\d[ -]?){8,}", value):
            raise ValueError("Please submit store branding only")
    return encoded_row(checked)


def decode_image(value):
    if not isinstance(value, str) or not 1 <= len(value) <= (logos.MAX_IMAGE_BYTES + 2) // 3 * 4:
        raise ValueError("Invalid image size")
    try:
        return base64.b64decode(value, validate=True)
    except (ValueError, binascii.Error) as exc:
        raise ValueError("Invalid image") from exc


def merge(defaults, overrides):
    rows = {r["id"]: r for r in defaults}
    for id_, row in overrides.items():
        if not logos.ID.fullmatch(id_):
            raise ValueError("Invalid override id")
        if row is None:
            rows.pop(id_, None)
        elif row.get("id") == id_:
            rows[id_] = row
        else:
            raise ValueError("Mismatched override id")
    prepared = logos.prepare_logos(tuple(rows.values()))
    # Also enforce the response-size bounds before publication, not just at read time.
    logos.catalog_bytes(prepared)
    logos.bundle_bytes(prepared)
    return prepared


def revision(logo):
    return hashlib.sha256(json.dumps(logo.meta, sort_keys=True, ensure_ascii=False,
                                     separators=(",", ":")).encode()).hexdigest()


class LogoRegistry:
    def __init__(self, dsn, token=None):
        self.dsn = dsn
        self.token = token
        try:
            # Keep baked defaults (including an owner's private signed-package override) unchanged.
            self.defaults = tuple(encoded_row(logo) for logo in logos.prepare_logos(logos.load_embedded_rows()))
        except (ImportError, SyntaxError, TypeError, ValueError, KeyError, AttributeError, OverflowError):
            self.defaults = ()

    def db(self):
        return psycopg.connect(self.dsn, row_factory=dict_row, connect_timeout=3,
                               options="-c statement_timeout=6000")

    def lock(self, conn):
        conn.execute("SELECT pg_advisory_xact_lock(%s)", (LOCK,))

    @staticmethod
    def overrides(conn):
        return {r["id"]: r["payload"] for r in conn.execute("SELECT id,payload FROM nest_logo_override")}

    def catalog(self):
        with self.db() as conn:
            try:
                return merge(self.defaults, self.overrides(conn))
            except ValueError:
                # Preserve client cache instead of serving a partial catalog after data corruption.
                raise error(503, "logo_catalog_unavailable") from None

    def list_admin(self):
        with self.db() as conn:
            self.lock(conn)
            self.expire(conn)
            active = merge(self.defaults, self.overrides(conn))
            pending = conn.execute("SELECT id,payload FROM nest_logo_pending ORDER BY created_at,id").fetchall()
            return {"logos": [dict(l.meta, revision=revision(l)) for l in active],
                    "pending": [dict(logos.decoded_logo(p["payload"]).meta, suggestion_id=str(p["id"])) for p in pending],
                    "licenses": sorted(logos.ALLOWED_LICENSES)}

    @staticmethod
    def expire(conn):
        conn.execute("DELETE FROM nest_logo_pending WHERE created_at<now()-INTERVAL '30 days'")
        conn.execute("DELETE FROM nest_logo_proposal_rate WHERE created_at<now()-INTERVAL '24 hours'")

    def propose(self, actor_id, row):
        # Avoid storing user IDs or any family identifiers with the submitted asset. A pseudonymous
        # HMAC rate-limit key is used for the rolling 24-hour window and pruned on the next queue operation.
        actor_hash = hmac.new(self.token.encode(), str(actor_id).encode(), hashlib.sha256).hexdigest()
        with self.db() as conn:
            self.lock(conn)
            self.expire(conn)
            if conn.execute("SELECT count(*) AS n FROM nest_logo_proposal_rate WHERE actor_hash=%s", (actor_hash,)).fetchone()["n"] >= PER_ACCOUNT_PER_DAY:
                raise error(429, "rate_limited")
            if conn.execute("SELECT count(*) AS n FROM nest_logo_proposal_rate").fetchone()["n"] >= GLOBAL_PER_DAY:
                raise error(429, "rate_limited")
            if conn.execute("SELECT count(*) AS n FROM nest_logo_pending").fetchone()["n"] >= MAX_PENDING:
                raise error(429, "moderation_queue_full")
            sid = uuid4()
            # Transaction is serialized with moderation and both counters, so simultaneous requests
            # cannot exceed caps. Rejections/approvals do not reset rate limits.
            conn.execute("INSERT INTO nest_logo_proposal_rate(actor_hash) VALUES(%s)", (actor_hash,))
            conn.execute("INSERT INTO nest_logo_pending(id,payload) VALUES(%s,%s)", (sid, Jsonb(row)))
            return str(sid)

    def pending(self, sid):
        with self.db() as conn:
            row = conn.execute("SELECT payload FROM nest_logo_pending WHERE id=%s AND created_at>=now()-INTERVAL '30 days'", (sid,)).fetchone()
            return logos.decoded_logo(row["payload"]) if row else None

    def _checked_change(self, conn, id_, row, expected):
        if not isinstance(id_, str) or not logos.ID.fullmatch(id_):
            raise error(400, "invalid_asset")
        valid = self.overrides(conn)
        active = {l.meta["id"]: l for l in merge(self.defaults, valid)}
        actual = revision(active[id_]) if id_ in active else None
        if expected != actual:
            raise error(409, "catalog_changed")
        if row is None and actual is None:
            raise error(404, "logo_not_found")
        # Tombstone a baked asset; deleting a purely dynamic asset simply removes the row. This
        # ensures deletions remain durable even when the next signed image contains the defaults.
        baked_ids = {d["id"] for d in self.defaults}
        if row is None and id_ not in baked_ids:
            valid.pop(id_, None)
        else:
            valid[id_] = row
        if len(valid) > MAX_OVERRIDE_ROWS:
            raise error(409, "catalog_limit")
        try:
            merge(self.defaults, valid)
        except ValueError:
            raise error(409, "catalog_conflict_or_limit") from None
        if id_ not in valid:
            conn.execute("DELETE FROM nest_logo_override WHERE id=%s", (id_,))
        else:
            conn.execute("""INSERT INTO nest_logo_override(id,payload) VALUES(%s,%s)
                         ON CONFLICT(id) DO UPDATE SET payload=excluded.payload""", (id_, None if row is None else Jsonb(row)))

    def change(self, id_, row, expected):
        with self.db() as conn:
            self.lock(conn)
            self._checked_change(conn, id_, row, expected)

    def moderate(self, sid, expected, metadata=None):
        with self.db() as conn:
            self.lock(conn)
            self.expire(conn)
            row = conn.execute("SELECT payload FROM nest_logo_pending WHERE id=%s", (sid,)).fetchone()
            if row is None:
                raise error(404, "suggestion_not_found")
            if metadata is not None:
                checked = asset(metadata, logos.decoded_logo(row["payload"]).image)
                self._checked_change(conn, checked["id"], checked, expected)
            # Approval and deleting queue row are one transaction. Alias conflict and stale changes
            # leave the pending proposal untouched; rejection never alters the active catalogue.
            conn.execute("DELETE FROM nest_logo_pending WHERE id=%s", (sid,))


async def bounded_json(request):
    if request.headers.get("content-type", "").split(";", 1)[0].strip().lower() != "application/json":
        raise error(415, "expected_json")
    raw = bytearray()
    async for block in request.stream():
        raw.extend(block)
        if len(raw) > MAX_INPUT:
            raise error(413, "too_large")
    def pairs(items):
        result = {}
        for k, v in items:
            if k in result:
                raise ValueError("Duplicate JSON key")
            result[k] = v
        return result
    try:
        data = json.loads(raw.decode("utf-8"), object_pairs_hook=pairs)
        if not isinstance(data, dict):
            raise ValueError("Expected object")
        return data
    except (ValueError, RecursionError, UnicodeDecodeError):
        raise error(400, "invalid_asset") from None


def create_asset(data, generic=False):
    try:
        return asset({k: v for k, v in data.items() if k != "image_base64"}, decode_image(data.get("image_base64")), allow_generic=generic)
    except (ValueError, TypeError, KeyError, AttributeError, OverflowError):
        raise error(400, "invalid_asset") from None


def expected_revision(value):
    if value is not None and (not isinstance(value, str) or not logos.SHA256.fullmatch(value)):
        raise error(400, "invalid_asset")
    return value


def register_moderation_routes(app, identity):
    """Public suggestions require a real verified account; internal routes require separate token.

    The shipped Caddy allowlist excludes /_internal/logos-admin. Local port access plus the bearer
    secret are both required on the supported deployment. A family admin is NOT a catalog admin.
    """
    def registry(request):
        return getattr(request.app.state, "logo_registry", None)

    def moderator(request):
        found = registry(request)
        token = found.token if found else None
        auth = request.headers.get("authorization", "")
        if not token:
            raise error(404, "moderation_unavailable")
        if not auth.startswith("Bearer ") or not AUTH_TOKEN.fullmatch(auth[7:]) or not hmac.compare_digest(auth[7:], token):
            raise error(401, "moderator_required")
        return found

    @app.get("/v1/logos/suggestions/capabilities")
    def capabilities(request: Request):
        current = registry(request)
        return {"enabled": bool(current and current.token), "max_image_bytes": logos.MAX_IMAGE_BYTES,
                "max_image_dimension": logos.MAX_IMAGE_DIMENSION, "licenses": sorted(logos.ALLOWED_LICENSES)}

    @app.post("/v1/logos/suggestions", status_code=202)
    async def suggest(request: Request, actor=Depends(identity)):
        current = registry(request)
        if not current or not current.token:
            raise error(404, "moderation_unavailable")
        data = await bounded_json(request)
        # Only explicit artwork fields; no account, card, QR, barcode, URL fetching or family content.
        if "kind" in data:
            raise error(400, "invalid_asset")
        data.setdefault("id", "suggested-"+uuid4().hex)
        row = create_asset(data)
        sid = await run_in_threadpool(current.propose, actor.id, row)
        return {"status": "pending", "suggestion_id": sid}

    @app.get("/_internal/logos-admin/list")
    def admin_list(request: Request):
        return moderator(request).list_admin()

    @app.get("/_internal/logos-admin/preview/{sid}")
    def preview(request: Request, sid: UUID):
        logo = moderator(request).pending(sid)
        if logo is None:
            raise error(404, "suggestion_not_found")
        return Response(logo.image, media_type=logos.MIME, headers={"X-Content-Type-Options": "nosniff"})

    @app.post("/_internal/logos-admin/upsert")
    async def upsert(request: Request):
        current = moderator(request)
        data = await bounded_json(request)
        if data.pop("reviewed", None) is not True or "expected" not in data:
            raise error(400, "review_required")
        expect = expected_revision(data.pop("expected"))
        row = create_asset(data, generic=True)
        await run_in_threadpool(current.change, row["id"], row, expect)
        return {"ok": True}

    @app.post("/_internal/logos-admin/delete")
    async def delete(request: Request):
        current = moderator(request)
        data = await bounded_json(request)
        if set(data) != {"id", "expected"}:
            raise error(400, "invalid_asset")
        expect = expected_revision(data["expected"])
        if expect is None:
            raise error(400, "invalid_asset")
        await run_in_threadpool(current.change, data["id"], None, expect)
        return {"ok": True}

    @app.post("/_internal/logos-admin/moderate/{sid}")
    async def moderate(request: Request, sid: UUID):
        current = moderator(request)
        data = await bounded_json(request)
        action = data.pop("action", None)
        if action == "reject" and not data:
            await run_in_threadpool(current.moderate, sid, None)
        elif action == "approve" and data.pop("reviewed", None) is True and "expected" in data:
            expect = expected_revision(data.pop("expected"))
            if set(data) != FIELDS:
                raise error(400, "invalid_asset")
            try:
                await run_in_threadpool(current.moderate, sid, expect, data)
            except (ValueError, TypeError, KeyError, AttributeError, OverflowError):
                raise error(400, "invalid_asset") from None
        else:
            raise error(400, "review_required")
        return {"ok": True}
