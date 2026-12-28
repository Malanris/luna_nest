#!/usr/bin/env python3
"""Fix active logo preview through the existing private gateway only.

Run on the Luna Nest VM with sudo, after the r2 logo-admin addon is installed.
No API, database, admin credentials, or edge proxy configuration is modified.
"""
from __future__ import annotations

import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import time
from urllib.error import HTTPError
from urllib.request import build_opener, HTTPRedirectHandler, ProxyHandler, Request

WORK = Path("/etc/luna-nest-admin/worker.json")
WEB = Path("/etc/luna-nest-admin/web.json")
TOKEN = Path("/etc/luna-nest-admin/logo-ui.token")
LOCK = Path("/run/lock/luna-nest-update.lock")
DOCKER = "/usr/bin/docker"
SERVICE = "logo_gateway"
ENV = {"PATH": "/usr/sbin:/usr/bin:/sbin:/bin", "HOME": "/root", "LANG": "C.UTF-8"}

OLD = b"""{
    admin off
    auto_https off
    persist_config off
}
http://:8080 {
    @moderator path /healthz /_internal/logos-admin/*
    handle @moderator {
        reverse_proxy api:8000
    }
    handle {
        respond 404
    }
}
"""
NEW = OLD.replace(b"    handle {\n        respond 404", b"""    @active_logo {
        method GET HEAD
        path /v1/logos/images/*
    }
    handle @active_logo {
        reverse_proxy api:8000 {
            header_up -Authorization
        }
    }
    handle {
        respond 404""")

class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


def checked_json(path):
    if path.is_symlink() or not path.is_file() or path.stat().st_uid != 0 or path.stat().st_size > 65536:
        raise RuntimeError("Unexpected trusted configuration file")
    return json.loads(path.read_text())


def run(argv, *, capture=False, timeout=100):
    result = subprocess.run(argv, env=ENV, check=True, text=True, timeout=timeout,
                            stdout=subprocess.PIPE if capture else subprocess.DEVNULL,
                            stderr=subprocess.DEVNULL)
    return result.stdout.strip() if capture else None


def atomic(path, value):
    fd, tmp = tempfile.mkstemp(prefix=".logo-preview-", dir=path.parent)
    try:
        with os.fdopen(fd, "wb") as f:
            os.fchmod(f.fileno(), 0o644)
            f.write(value)
            f.flush()
            os.fsync(f.fileno())
        os.replace(tmp, path)
    finally:
        Path(tmp).unlink(missing_ok=True)


def valid_ports(ports):
    return [(port, mapping) for port, values in (ports or {}).items()
            for mapping in (values or [])] == [("8080/tcp", {"HostIp": "127.0.0.1", "HostPort": "18084"})]


def probe(opener, path, *, token=None, method="GET", expected=200, max_bytes=1048576):
    headers = {"Authorization": "Bearer " + token} if token else {}
    req = Request("http://127.0.0.1:18084" + path, headers=headers, method=method)
    try:
        with opener.open(req, timeout=4) as r:
            if r.status != expected:
                raise RuntimeError("Unexpected gateway response")
            data = r.read(max_bytes + 1)
            if len(data) > max_bytes:
                raise RuntimeError("Unexpected gateway response size")
            return data, r.headers.get_content_type()
    except HTTPError as e:
        if e.code == expected:
            return b"", ""
        raise RuntimeError(f"Unexpected gateway HTTP status {e.code}") from None


def validate_gateway(opener, token, fixed):
    data, _ = probe(opener, "/healthz")
    if json.loads(data) != {"ok": True}:
        raise RuntimeError("Gateway health check failed")
    data, _ = probe(opener, "/_internal/logos-admin/list", token=token)
    result = json.loads(data)
    if not isinstance(result.get("logos"), list) or not isinstance(result.get("pending"), list):
        raise RuntimeError("Moderator list response invalid")
    probe(opener, "/_internal/logos-admin/list", expected=401)
    probe(opener, "/v1/logos/catalog", expected=404)
    if fixed:
        for entry in result["logos"]:
            id_ = entry.get("id", "")
            expected_hash = entry.get("sha256", "")
            if not re.fullmatch(r"[a-z0-9](?:[a-z0-9-]{0,62}[a-z0-9])?", id_) or not re.fullmatch(r"[0-9a-f]{64}", expected_hash):
                raise RuntimeError("Unexpected catalogue entry")
            path = "/v1/logos/images/" + id_
            body, kind = probe(opener, path, max_bytes=48 * 1024)
            if kind != "image/png" or not body.startswith(b"\x89PNG\r\n\x1a\n") or hashlib.sha256(body).hexdigest() != expected_hash:
                raise RuntimeError("Active image failed integrity check")
            probe(opener, path, method="POST", expected=404)
        return len(result["logos"])
    return 0


def main():
    if os.geteuid() != 0:
        raise RuntimeError("Run with sudo on the Luna Nest VM")
    work, web = checked_json(WORK), checked_json(WEB)
    if work.get("lock") != str(LOCK) or web.get("logo_admin_token_file") != str(TOKEN):
        raise RuntimeError("Existing r2 logo-admin setup required")
    if TOKEN.is_symlink() or not TOKEN.is_file() or TOKEN.stat().st_uid != 0 or TOKEN.stat().st_size > 65:
        raise RuntimeError("Unexpected moderator-token file")
    token = TOKEN.read_text(encoding="ascii").strip()
    if not re.fullmatch(r"[a-f0-9]{64}", token):
        raise RuntimeError("Invalid moderator-token file")
    live = Path(work["live"]).resolve(strict=True)
    env = Path(work["env"])
    project = work["project"]
    names = work["compose_files"]
    if not isinstance(names, list) or "compose.logos.yml" not in names or not re.fullmatch(r"[a-z0-9][a-z0-9_-]*", project) or not env.is_file():
        raise RuntimeError("Unexpected Compose configuration")
    if any(not isinstance(n, str) or Path(n).name != n or (live/n).is_symlink() or not (live/n).is_file() for n in names):
        raise RuntimeError("Unexpected Compose file")
    caddyfile = live/"Caddyfile.logo-gateway"
    if caddyfile.is_symlink() or not caddyfile.is_file() or caddyfile.stat().st_uid != 0:
        raise RuntimeError("Unexpected gateway configuration")
    old = caddyfile.read_bytes()
    if old not in (OLD, NEW):
        raise RuntimeError("Gateway config differs from the expected r2/r3 version; no changes made")
    dc = [DOCKER, "compose", "--project-name", project, "--env-file", str(env)]
    for n in names:
        dc += ["-f", str(live/n)]

    def service(name):
        cid = run(dc + ["ps", "-q", name], capture=True)
        if not re.fullmatch(r"[a-f0-9]{12,64}", cid):
            raise RuntimeError("Missing running service")
        info = run([DOCKER, "inspect", "--format",
                    '{{.State.Running}} {{index .Config.Labels "com.docker.compose.project"}} {{index .Config.Labels "com.docker.compose.service"}}',
                    cid], capture=True)
        if info != f"true {project} {name}":
            raise RuntimeError("Service identity check failed")
        return cid

    def check_ports(cid):
        ports = json.loads(run([DOCKER, "inspect", "--format", "{{json .NetworkSettings.Ports}}", cid], capture=True))
        if not valid_ports(ports):
            raise RuntimeError("Gateway is not loopback-only")

    opener = build_opener(ProxyHandler({}), NoRedirect())
    with LOCK.open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        if caddyfile.is_symlink() or caddyfile.read_bytes() != old:
            raise RuntimeError("Gateway configuration changed; no changes made")
        before = {n: service(n) for n in ("api", "db", "auth", "proxy")}
        gateway = service(SERVICE)
        check_ports(gateway)
        if old == NEW:
            try:
                count = validate_gateway(opener, token, True)
                print(f"Logo previews already verified: {count} PNG images")
                return
            except RuntimeError:
                # The run may be resuming after an interrupted recreate.
                pass
        else:
            validate_gateway(opener, token, False)
        image = run([DOCKER, "inspect", "--format", "{{.Image}}", gateway], capture=True)
        if not re.fullmatch(r"sha256:[a-f0-9]{64}", image):
            raise RuntimeError("Unexpected gateway image identity")
        backup = Path(tempfile.mkdtemp(prefix="luna-logo-preview-backup.", dir="/root"))
        (backup/"Caddyfile.logo-gateway").write_bytes(old)
        os.chmod(backup/"Caddyfile.logo-gateway", 0o600)
        candidate = backup/"Caddyfile.candidate"
        candidate.write_bytes(NEW)
        os.chmod(candidate, 0o644)
        # Reuse the exact local Caddy image, no download/network, validate first.
        run([DOCKER, "run", "--rm", "--pull=never", "--network", "none", "--cap-drop", "ALL",
             "--cap-add", "NET_BIND_SERVICE", "--security-opt", "no-new-privileges",
             "-v", str(candidate)+":/etc/caddy/Caddyfile:ro", image, "caddy", "validate",
             "--config", "/etc/caddy/Caddyfile", "--adapter", "caddyfile"], timeout=45)
        changed = False
        try:
            changed = True
            atomic(caddyfile, NEW)
            run(dc + ["up", "-d", "--no-deps", "--force-recreate", "--pull", "never", SERVICE])
            for attempt in range(15):
                try:
                    check_ports(service(SERVICE))
                    count = validate_gateway(opener, token, True)
                    break
                except (OSError, RuntimeError, subprocess.CalledProcessError):
                    if attempt == 14:
                        raise RuntimeError("Gateway or image verification failed")
                    time.sleep(2)
            if any(service(n) != cid for n, cid in before.items()):
                raise RuntimeError("An unrelated service identity changed")
        except BaseException:
            if changed:
                atomic(caddyfile, old)
                try:
                    run(dc + ["up", "-d", "--no-deps", "--force-recreate", "--pull", "never", SERVICE])
                    check_ports(service(SERVICE))
                    validate_gateway(opener, token, old == NEW)
                except Exception:
                    print("Gateway rollback needs operator verification", file=sys.stderr)
            print(f"Prior configuration restored. Backup: {backup}", file=sys.stderr)
            raise
        print(f"Logo preview routes verified: {count} PNG images. Only private gateway restarted.")
        print(f"Root-only backup: {backup}")


if __name__ == "__main__":
    try:
        main()
    except RuntimeError as e:
        print(str(e), file=sys.stderr)
        sys.exit(1)
    except Exception as e:
        # Never dump credentials, environment, or remote response bodies.
        print(f"Repair failed: {type(e).__name__}", file=sys.stderr)
        sys.exit(1)
