"""Regression: restrictive bootstrap umask must not hide web config from service group."""
import json
import os
import stat
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
import adminctl

class AdminPermissionsTest(unittest.TestCase):
    def test_reset_preserves_group_read_under_umask_077(self):
        with tempfile.TemporaryDirectory() as d:
            config=Path(d)/"web.json"
            config.write_text("{}")
            previous=os.umask(0o077)
            try:
                with patch("adminctl.os.geteuid",return_value=0), \
                     patch("adminctl.grp.getgrnam",return_value=type("G",(),{"gr_gid":123})()), \
                     patch("adminctl.os.fchown"), \
                     patch("adminctl.getpass.getpass",return_value="test-password-123456"), \
                     patch("builtins.print"):
                    adminctl.reset(config)
                self.assertEqual(stat.S_IMODE(config.stat().st_mode),0o640)
                self.assertIn("credentials",json.loads(config.read_text()))
            finally:
                os.umask(previous)
