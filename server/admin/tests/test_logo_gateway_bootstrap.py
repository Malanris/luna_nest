"""Installer architecture regressions; Docker/systemd are not required."""
import pathlib
import unittest
import subprocess
from urllib.error import HTTPError
from enable_logo_admin import (compose_override,gateway_port_ok,diagnostic,
                               GATEWAY_CADDYFILE,GATEWAY_SERVICE,GATEWAY_NETWORK)


class LogoGatewayBootstrapTests(unittest.TestCase):
    def test_only_gateway_publishes_loopback_api_stays_isolated(self):
        cfg=compose_override(pathlib.Path('/run/test-token'),pathlib.Path('/run/test-caddyfile'),'caddy:2.11.3-alpine')
        api=cfg['services']['api'];gateway=cfg['services'][GATEWAY_SERVICE]
        self.assertNotIn('ports',api)
        self.assertNotIn('networks',api)
        self.assertNotIn('network_mode',api)
        self.assertEqual(gateway['ports'],['127.0.0.1:18084:8080'])
        self.assertEqual(gateway['networks'],['ingress',GATEWAY_NETWORK])
        self.assertFalse(cfg['networks'][GATEWAY_NETWORK]['internal'])
        self.assertTrue(gateway['read_only'])
        self.assertIn('no-new-privileges:true',gateway['security_opt'])
        self.assertNotIn('environment',gateway)
        self.assertEqual(len(gateway['volumes']),1)
        self.assertNotIn('token',str(gateway))
        self.assertTrue(api['volumes'][0]['read_only'])
        self.assertIn(b'/_internal/logos-admin/*',GATEWAY_CADDYFILE)
        self.assertIn(b'respond 404',GATEWAY_CADDYFILE)

    def test_binding_verified_not_just_host_config(self):
        good={'8080/tcp':[{'HostIp':'127.0.0.1','HostPort':'18084'}],'443/tcp':None}
        self.assertTrue(gateway_port_ok(good))
        self.assertFalse(gateway_port_ok({'8080/tcp':None}))
        self.assertFalse(gateway_port_ok({'8080/tcp':[{'HostIp':'0.0.0.0','HostPort':'18084'}]}))
        self.assertFalse(gateway_port_ok(good|{'443/tcp':[{'HostIp':'127.0.0.1','HostPort':'18443'}]}))

    def test_diagnostics_do_not_leak_secrets(self):
        self.assertEqual(diagnostic(subprocess.CalledProcessError(17,['some-test-secret'])), 'command exit 17')
        self.assertEqual(diagnostic(HTTPError('http://secret.invalid',401,'secret',{},None)), 'HTTP 401')
        self.assertEqual(diagnostic(ValueError('test secret')), 'ValueError')
