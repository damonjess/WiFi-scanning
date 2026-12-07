import json
import os
import stat
import sys
import tempfile
import threading
import unittest
import urllib.error
import urllib.request
from http.server import ThreadingHTTPServer
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))

import kali_sensor


class ValidationTest(unittest.TestCase):
    def test_bssid_normalizes_and_accepts_dashes(self):
        self.assertEqual(
            "AA:BB:CC:DD:EE:FF",
            kali_sensor.normalize_bssid("aa-bb-cc-dd-ee-ff"),
        )

    def test_bssid_rejects_multicast_and_garbage(self):
        for value in ("not-a-bssid", "01:00:5E:00:00:01", "00:00:00:00:00:00"):
            with self.assertRaises(kali_sensor.ApiError):
                kali_sensor.normalize_bssid(value)

    def test_channel_ranges(self):
        self.assertEqual(6, kali_sensor.validate_channel("6"))
        self.assertEqual(36, kali_sensor.validate_channel(36))
        for value in (0, 15, 31, 197, True):
            with self.assertRaises(kali_sensor.ApiError):
                kali_sensor.validate_channel(value)

    def test_duration_bounds(self):
        self.assertEqual(10, kali_sensor.validate_duration(10))
        self.assertEqual(300, kali_sensor.validate_duration("300"))
        for value in (9, 3601, False):
            with self.assertRaises(kali_sensor.ApiError):
                kali_sensor.validate_duration(value)

    def test_interface_rejects_path_characters(self):
        self.assertEqual("wlan1mon", kali_sensor.validate_interface(" wlan1mon "))
        for value in ("../wlan1", "wlan/1", "", "a" * 33):
            with self.assertRaises(kali_sensor.ApiError):
                kali_sensor.validate_interface(value)

    def test_label_is_cleaned_and_truncated(self):
        self.assertEqual("home", kali_sensor.validate_label("  ho\x00me  "))
        self.assertIsNone(kali_sensor.validate_label("   "))
        self.assertEqual(80, len(kali_sensor.validate_label("x" * 100)))

    def test_request_defaults_and_band(self):
        request = kali_sensor.parse_capture_request(
            {
                "bssid": "aa:bb:cc:dd:ee:ff",
                "channel": 6,
                "interface": "wlan1mon",
            }
        )
        self.assertEqual(300, request.duration_seconds)
        command = kali_sensor.build_airodump_command(
            "airodump-ng", "wlan1mon", request, Path("/tmp/capture")
        )
        self.assertIn("bg", command)
        self.assertIn("pcap,csv", command)


class TokenTest(unittest.TestCase):
    def test_token_is_created_private_and_reused(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "token"
            token, created = kali_sensor.load_token(path, None)
            self.assertTrue(created)
            self.assertGreaterEqual(len(token), 16)
            self.assertEqual(0o600, stat.S_IMODE(path.stat().st_mode))

            again, created_again = kali_sensor.load_token(path, None)
            self.assertEqual(token, again)
            self.assertFalse(created_again)


class HttpApiTest(unittest.TestCase):
    def setUp(self):
        self.temp_dir = tempfile.TemporaryDirectory()
        self.manager = kali_sensor.CaptureManager(Path(self.temp_dir.name))
        self.token = "test-token-1234567890"
        handler = kali_sensor.make_handler(self.manager, self.token)
        self.server = ThreadingHTTPServer(("127.0.0.1", 0), handler)
        self.server.daemon_threads = True
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()
        self.base = f"http://127.0.0.1:{self.server.server_port}"

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        self.thread.join(timeout=3)
        self.temp_dir.cleanup()

    def request(self, path, method="GET", payload=None, token=None):
        data = None
        headers = {}
        if payload is not None:
            data = json.dumps(payload).encode("utf-8")
            headers["Content-Type"] = "application/json"
        if token:
            headers["Authorization"] = f"Bearer {token}"
        request = urllib.request.Request(
            self.base + path, data=data, headers=headers, method=method
        )
        try:
            with urllib.request.urlopen(request, timeout=5) as response:
                return response.status, json.loads(response.read())
        except urllib.error.HTTPError as error:
            with error:
                return error.code, json.loads(error.read())

    def test_health_is_public_but_capabilities_are_not(self):
        status, body = self.request("/v1/health")
        self.assertEqual(200, status)
        self.assertEqual("ok", body["status"])

        status, _ = self.request("/v1/capabilities")
        self.assertEqual(401, status)

        status, body = self.request("/v1/capabilities", token=self.token)
        self.assertEqual(200, status)
        self.assertIn("interfaces", body)
        self.assertIn("authorization", body)

    def test_start_rejects_bad_bssid_before_touching_tools(self):
        status, body = self.request(
            "/v1/captures",
            method="POST",
            payload={"bssid": "nope", "channel": 6, "interface": "wlan1mon"},
            token=self.token,
        )
        self.assertEqual(400, status)
        self.assertIn("bssid", body["error"])

    def test_unknown_capture_and_path_traversal_are_404(self):
        status, _ = self.request("/v1/captures/" + "a" * 12, token=self.token)
        self.assertEqual(404, status)
        status, _ = self.request(
            "/v1/captures/" + "a" * 12 + "/files/..%2Ftoken", token=self.token
        )
        self.assertEqual(404, status)


if __name__ == "__main__":
    unittest.main()
