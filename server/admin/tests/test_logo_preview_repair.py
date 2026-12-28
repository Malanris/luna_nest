"""Regression for the active logo path missed by the original r2 gateway."""
from hashlib import sha256
from email.message import Message
from io import BytesIO
import json
import unittest
from urllib.error import HTTPError

from enable_logo_admin import GATEWAY_CADDYFILE
from repair_logo_gateway import NEW, OLD, valid_ports, validate_gateway

PNG = b"\x89PNG\r\n\x1a\n" + b"synthetic PNG content"
ID = "example-store"

class Response(BytesIO):
    def __init__(self, data, mime):
        super().__init__(data)
        self.status = 200
        self.headers = Message()
        self.headers["Content-Type"] = mime

class FakeGateway:
    def __init__(self, bad_image=False, unrestricted=False):
        self.bad_image = bad_image
        self.unrestricted = unrestricted
        self.requests = []

    def open(self, req, timeout):
        path = req.selector
        method = req.get_method()
        auth = req.get_header("Authorization")
        self.requests.append((path, method, bool(auth)))
        if path == "/healthz":
            return Response(b'{"ok":true}', "application/json")
        if path == "/_internal/logos-admin/list":
            if not auth:
                raise HTTPError(req.full_url, 401, "Unauthorized", {}, None)
            return Response(json.dumps({"logos":[{"id":ID,"sha256":sha256(PNG).hexdigest()}],"pending":[]}).encode(), "application/json")
        if path == "/v1/logos/images/"+ID and (method == "GET" or self.unrestricted):
            return Response(PNG+b"bad" if self.bad_image else PNG, "image/png")
        raise HTTPError(req.full_url, 404, "Not found", {}, None)

class RepairTests(unittest.TestCase):
    def test_installer_and_one_time_repair_use_identical_narrow_allowlist(self):
        self.assertEqual(NEW, GATEWAY_CADDYFILE)
        self.assertNotIn(b"/v1/logos/images/", OLD)
        self.assertIn(b"method GET HEAD", NEW)
        self.assertIn(b"path /v1/logos/images/*", NEW)
        self.assertIn(b"header_up -Authorization", NEW)
        self.assertIn(b"respond 404", NEW)
        self.assertNotIn(b"/v1/logos/*", NEW)

    def test_validation_checks_active_png_and_keeps_moderator_and_other_paths_restricted(self):
        gateway = FakeGateway()
        self.assertEqual(1, validate_gateway(gateway,"test-token",True))
        self.assertIn(("/_internal/logos-admin/list","GET",False), gateway.requests)
        self.assertIn(("/v1/logos/images/"+ID,"GET",False), gateway.requests)
        self.assertIn(("/v1/logos/images/"+ID,"POST",False), gateway.requests)
        self.assertIn(("/v1/logos/catalog","GET",False),gateway.requests)

    def test_corrupted_image_and_enabled_write_route_fail(self):
        with self.assertRaisesRegex(RuntimeError,"integrity"):
            validate_gateway(FakeGateway(bad_image=True),"test-token",True)
        with self.assertRaisesRegex(RuntimeError,"Unexpected"):
            validate_gateway(FakeGateway(unrestricted=True),"test-token",True)

    def test_loopback_binding_only(self):
        good = {"8080/tcp":[{"HostIp":"127.0.0.1","HostPort":"18084"}]}
        self.assertTrue(valid_ports(good))
        self.assertFalse(valid_ports({"8080/tcp":[{"HostIp":"0.0.0.0","HostPort":"18084"}]}))
        self.assertFalse(valid_ports(good|{"90/tcp":[{"HostIp":"127.0.0.1","HostPort":"90"}]}))
