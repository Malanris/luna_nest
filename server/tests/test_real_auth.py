"""Opt-in real Postgres + official GoTrue + loopback SMTP smoke test, no live email."""
import base64
import email
from email import policy
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import os
from pathlib import Path
from queue import Queue
import re
import secrets
import socket
import subprocess
import threading
import time
from uuid import uuid4

import httpx
import psycopg
import pytest
from fastapi.testclient import TestClient

from api import Settings, create_app


def unused_port():
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]


def test_real_otp_sessions_and_two_accounts_share_a_task(tmp_path):
    dsn = os.environ.get("NEST_TEST_DATABASE_URL")
    gotrue = os.environ.get("NEST_TEST_GOTRUE_BINARY")
    if not dsn or not gotrue:
        pytest.skip("Set NEST_TEST_DATABASE_URL and NEST_TEST_GOTRUE_BINARY for real auth")
    params = psycopg.conninfo.conninfo_to_dict(dsn)
    if not params.get("dbname", "").endswith("_test"):
        pytest.fail("A disposable database ending in _test is required")
    auth_dsn = os.environ.get("NEST_TEST_AUTH_DATABASE_URL", dsn)
    if not psycopg.conninfo.conninfo_to_dict(auth_dsn).get("dbname", "").endswith("_test"):
        pytest.fail("A disposable Auth database ending in _test is required")
    from aiosmtpd.controller import Controller

    mail = Queue()

    class Capture:
        async def handle_DATA(self, server, session, envelope):
            mail.put((envelope.rcpt_tos, envelope.content))
            return "250 Captured locally"

    class Template(BaseHTTPRequestHandler):
        def do_GET(self):
            self.send_response(200)
            self.send_header("Content-Type", "text/html")
            self.end_headers()
            self.wfile.write(Path(__file__).parents[1].joinpath("otp.html").read_bytes())

        def log_message(self, fmt, *args):
            pass

    auth_port = unused_port()
    auth_url = f"http://127.0.0.1:{auth_port}"
    smtp_port = unused_port()
    controller = Controller(Capture(), hostname="127.0.0.1", port=smtp_port)
    template = ThreadingHTTPServer(("127.0.0.1", 0), Template)
    template_thread = threading.Thread(target=template.serve_forever, daemon=True)
    template_thread.start()
    controller.start()
    with psycopg.connect(auth_dsn) as conn:
        # GoTrue migrations grant auth read access to the built-in postgres role.
        if not conn.execute("SELECT FROM pg_roles WHERE rolname='postgres'").fetchall():
            conn.execute("CREATE ROLE postgres NOLOGIN")
        conn.execute("CREATE SCHEMA IF NOT EXISTS auth")
    with psycopg.connect(dsn) as conn:
        conn.execute(Path(__file__).parents[1].joinpath("schema.sql").read_text())
    smtp_env = {
        "GOTRUE_SMTP_ADMIN_EMAIL": "no-reply@example.net",
        "GOTRUE_SMTP_HOST": "127.0.0.1", "GOTRUE_SMTP_PORT": str(smtp_port),
        "GOTRUE_SMTP_SENDER_NAME": "Luna Test",
    }
    gotrue_env = {
        **os.environ,
        **smtp_env,
        "API_EXTERNAL_URL": auth_url + "/auth/v1",
        "GOTRUE_API_HOST": "127.0.0.1",
        "GOTRUE_API_PORT": str(auth_port),
        "GOTRUE_DB_DRIVER": "postgres",
        "GOTRUE_DB_DATABASE_URL": auth_dsn + ("&" if "?" in auth_dsn else "?") + "search_path=auth",
        "GOTRUE_DB_NAMESPACE": "auth",
        "GOTRUE_DB_MIGRATIONS_PATH": str(Path(gotrue).parent / "migrations"),
        "GOTRUE_SITE_URL": "http://127.0.0.1",
        "GOTRUE_EXTERNAL_EMAIL_ENABLED": "true",
        "GOTRUE_EXTERNAL_PHONE_ENABLED": "false",
        "GOTRUE_MAILER_AUTOCONFIRM": "false",
        "GOTRUE_MAILER_OTP_LENGTH": "6",
        "GOTRUE_MAILER_TEMPLATES_MAGIC_LINK": f"http://127.0.0.1:{template.server_port}/otp.html",
        "GOTRUE_MAILER_TEMPLATES_CONFIRMATION": f"http://127.0.0.1:{template.server_port}/otp.html",
        "GOTRUE_JWT_SECRET": secrets.token_hex(32),
        "GOTRUE_JWT_AUD": "authenticated",
        "GOTRUE_JWT_ISSUER": auth_url + "/auth/v1",
    }
    with (tmp_path / "auth.log").open("w") as log:
        proc = subprocess.Popen([gotrue], env=gotrue_env, stdout=log, stderr=log)
        try:
            with httpx.Client(timeout=1, trust_env=False) as http:
                deadline = time.monotonic() + 15
                while time.monotonic() < deadline and proc.poll() is None:
                    try:
                        if http.get(auth_url + "/health").is_success:
                            break
                    except httpx.RequestError:
                        pass
                    time.sleep(0.1)
                else:
                    pytest.fail("Official GoTrue did not start; see disposable auth.log")

            with TestClient(create_app(Settings(dsn, auth_url))) as client:
                def signin(address, alias):
                    request = client.post("/auth/v1/otp", json={"email": address, "create_user": True, "data": {"display_name": alias}})
                    assert request.status_code == 200, request.text
                    rcpts, content = mail.get(timeout=5)
                    assert address in rcpts
                    msg = email.message_from_bytes(content, policy=policy.default)
                    body = msg.get_body(preferencelist=("html",)).get_content()
                    found = re.search(r"<strong>(\d{6})</strong>", body)
                    assert found, "OTP template did not include a code"
                    response = client.post("/auth/v1/verify", json={"email": address, "token": found[1], "type": "email"})
                    assert response.status_code == 200, response.text
                    session = response.json()
                    return session["user"]["id"], session["access_token"], session["refresh_token"]

                address1 = f"owner-{uuid4().hex[:8]}@example.net"
                address2 = f"member-{uuid4().hex[:8]}@example.net"
                admin, jwt_admin, refresh = signin(address1, "Owner")
                member, jwt_member, _ = signin(address2, "Executor")
                admin_headers = {"Authorization": f"Bearer {jwt_admin}"}
                member_headers = {"Authorization": f"Bearer {jwt_member}"}
                family_id = str(uuid4())
                me = client.get("/v1/me", headers=admin_headers).json()
                assert me["id"] == admin and me["email"] == address1 and me["can_edit_name"]
                r = client.post("/v1/families", headers=admin_headers, json={"id": family_id, "name": "Synthetic OTP test"})
                assert r.status_code == 200, r.text
                token = client.post(f"/v1/families/{family_id}/invites", headers=admin_headers,
                                    json={"email": address2}).json()["token"]
                assert client.post("/v1/join", headers=member_headers, json={"token": token}).json()["id"] == family_id
                task_id = str(uuid4())
                changes = f"/v1/families/{family_id}/changes"
                for version, (auth, status) in enumerate(((admin_headers, "open"), (member_headers, "review"),
                                                         (admin_headers, "done"))):
                    payload = {
                        "op_id": str(uuid4()), "task_id": task_id, "owner_id": admin, "assignee_id": member,
                        "status": status, "deleted": False, "base_version": version,
                        "ciphertext": base64.urlsafe_b64encode(secrets.token_bytes(32)).decode().rstrip("="),
                    }
                    r = client.post(changes, headers=auth, json=payload)
                    assert r.status_code == 200, r.text
                r = client.get(changes, headers=member_headers)
                assert [change["status"] for change in r.json()["changes"]] == ["open", "review", "done"]
                refreshed = client.post("/auth/v1/token?grant_type=refresh_token", json={"refresh_token": refresh})
                assert refreshed.status_code == 200, refreshed.text
                assert client.post("/auth/v1/logout?scope=local",
                                   headers={"Authorization": f"Bearer {refreshed.json()['access_token']}"}).status_code == 204
        finally:
            proc.terminate()
            try:
                proc.wait(timeout=5)
            except subprocess.TimeoutExpired:
                proc.kill()
                proc.wait()
            controller.stop()
            template.shutdown()
            template.server_close()
            template_thread.join()
