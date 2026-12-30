import http.client
import json
import os
import shutil
import socket
import sys
import tempfile
import threading
import time
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from unittest.mock import patch
from urllib.parse import quote, urlsplit

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import myemby_helper as helper

DATA = bytes((i * 31 + 7) % 256 for i in range(2_500_000))
TOKEN = "secret-token"


def _serve_range(handler, data):
    rng = handler.headers.get("Range")
    start, end = 0, len(data) - 1
    status = 200
    if rng and rng.startswith("bytes="):
        spec = rng[6:]
        left, right = spec.split("-", 1)
        if left == "":
            start = max(0, len(data) - int(right))
            end = len(data) - 1
        else:
            start = int(left)
            end = min(int(right), len(data) - 1) if right else len(data) - 1
        if start >= len(data):
            handler.send_response(416)
            handler.send_header("Content-Range", "bytes */%d" % len(data))
            handler.send_header("Content-Length", "0")
            handler.end_headers()
            return
        status = 206
    body = data[start:end + 1]
    handler.send_response(status)
    handler.send_header("Content-Type", "video/mp4")
    if hasattr(handler.server, "etag"):
        handler.send_header("ETag", handler.server.etag)
    handler.send_header("Accept-Ranges", "bytes")
    handler.send_header("Content-Length", str(len(body)))
    if status == 206:
        handler.send_header("Content-Range", "bytes %d-%d/%d" % (start, end, len(data)))
    handler.end_headers()
    if handler.command != "HEAD":
        try:
            handler.wfile.write(body)
        except OSError:
            pass


class FakeEmbyHandler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt, *args):
        pass

    def do_GET(self):
        path = urlsplit(self.path).path
        record = {
            "path": path,
            "range": self.headers.get("Range"),
            "token": self.headers.get("X-Emby-Token"),
            "auth": self.headers.get("X-Emby-Authorization"),
        }
        self.server.records.append(record)
        if path.startswith("/emby/Videos/"):
            if self.headers.get("X-Emby-Token") != TOKEN:
                body = b"unauthorized"
                self.send_response(401)
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)
                return
            status = getattr(self.server, "denied", None)
            if status:
                self.send_response(status)
                if status == 429:
                    self.send_header("Retry-After", "7")
                if status == 416:
                    self.send_header("Content-Range", "bytes */%d" % len(DATA))
                self.send_header("Content-Length", "0")
                self.end_headers()
                return
            if getattr(self.server, "unknown_length", False):
                self.send_response(200)
                self.send_header("Connection", "close")
                self.end_headers()
                self.close_connection = True
                self.wfile.write(b"stream without a size")
                return
            return _serve_range(self, getattr(self.server, "data", DATA))
        if path == "/emby/redirect":
            if self.headers.get("X-Emby-Token") != TOKEN:
                self.send_response(401)
                self.send_header("Content-Length", "0")
                self.end_headers()
                return
            self.send_response(302)
            self.send_header("Location", "http://127.0.0.1:%d/cdn/file.mp4" % self.server.cdn_port)
            self.send_header("Content-Length", "0")
            self.end_headers()
            return
        if path == "/emby/limited":
            body = b"slow down"
            self.send_response(429)
            self.send_header("Retry-After", "7")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
            return
        if path == "/emby/forbidden":
            self.send_response(403)
            self.send_header("Content-Length", "0")
            self.end_headers()
            return
        self.send_response(404)
        self.send_header("Content-Length", "0")
        self.end_headers()


class FakeCdnHandler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt, *args):
        pass

    def do_GET(self):
        path = urlsplit(self.path).path
        self.server.records.append({
            "path": path,
            "range": self.headers.get("Range"),
            "token": self.headers.get("X-Emby-Token"),
            "auth": self.headers.get("X-Emby-Authorization"),
        })
        if path == "/cdn/file.mp4":
            return _serve_range(self, DATA)
        self.send_response(404)
        self.send_header("Content-Length", "0")
        self.end_headers()


class QuietServer(ThreadingHTTPServer):
    def handle_error(self, request, client_address):
        pass


class HelperTestBase(unittest.TestCase):
    limit_gb = 1.0

    def setUp(self):
        self.tmp = tempfile.mkdtemp(prefix="myemby-helper-")
        self.emby = QuietServer(("127.0.0.1", 0), FakeEmbyHandler)
        self.emby.records = []
        self.cdn = QuietServer(("127.0.0.1", 0), FakeCdnHandler)
        self.cdn.records = []
        self.emby.cdn_port = self.cdn.server_address[1]
        self._start(self.emby)
        self._start(self.cdn)
        self.emby_root = "http://127.0.0.1:%d/emby" % self.emby.server_address[1]
        self.cdn_root = "http://127.0.0.1:%d" % self.cdn.server_address[1]
        self.app = helper.HelperApp({
            "server": self.emby_root,
            "cache_dir": os.path.join(self.tmp, "cache"),
            "cache_limit_gb": self.limit_gb,
            "connect_timeout": 5,
            "read_timeout": 5,
        })
        self.helper = helper.create_server(self.app, "127.0.0.1", 0)
        self.helper_port = self.helper.server_address[1]
        self._start(self.helper)

    def tearDown(self):
        for server in (self.helper, self.emby, self.cdn):
            try:
                server.shutdown()
                server.server_close()
            except Exception:
                pass
        shutil.rmtree(self.tmp, ignore_errors=True)

    def _start(self, server):
        thread = threading.Thread(target=server.serve_forever, kwargs={"poll_interval": 0.05}, daemon=True)
        thread.start()

    def fetch(self, url=None, headers=None, method="GET", raw_path=None):
        path = raw_path if raw_path is not None else "/stream?url=" + quote(url, safe="")
        conn = http.client.HTTPConnection("127.0.0.1", self.helper_port, timeout=15)
        conn.request(method, path, headers=headers or {})
        resp = conn.getresponse()
        body = resp.read()
        result = {
            "status": resp.status,
            "headers": {k.lower(): v for k, v in resp.getheaders()},
            "body": body,
        }
        conn.close()
        return result

    def auth(self):
        return {"X-Emby-Token": TOKEN, "X-Emby-Authorization": 'MediaBrowser Client="Test"'}


class HelperTests(HelperTestBase):
    def test_canonical_url_and_range_parsing(self):
        a = helper.canonical_url(
            "HTTPS://Example.COM:443/emby/Videos/1/stream.mp4?PlaySessionId=s1&Static=true&MediaSourceId=m1&token=x")
        b = helper.canonical_url(
            "https://example.com/emby/Videos/1/stream.mp4?MediaSourceId=m1&Static=true&PlaySessionId=s2")
        self.assertEqual(a, b)
        self.assertNotIn("token", a)
        self.assertNotIn("PlaySessionId", a)
        self.assertEqual(helper.cache_key(a), helper.cache_key(b))

        self.assertEqual(helper.parse_range_header("bytes=10-19", 100), (10, 19))
        self.assertEqual(helper.parse_range_header("bytes=10-", 100), (10, None))
        self.assertEqual(helper.parse_range_header("bytes=-10", 100), (90, 99))
        self.assertEqual(helper.parse_range_header("bytes=10-500", 100), (10, 99))
        with self.assertRaises(helper.RangeNotSatisfiable):
            helper.parse_range_header("bytes=100-", 100)
        with self.assertRaises(ValueError):
            helper.parse_range_header("items=0-1", 100)
        with self.assertRaises(ValueError):
            helper.parse_range_header("bytes=0-1,3-4", 100)
        self.assertEqual(helper.parse_content_range("bytes 0-0/1234"), (0, 0, 1234))
        self.assertEqual(helper.parse_content_range("bytes */1234"), (None, None, 1234))

    def test_full_stream_cache_hit_and_session_key(self):
        url1 = self.emby_root + "/Videos/1/stream.mp4?Static=true&MediaSourceId=m1&PlaySessionId=sid1"
        first = self.fetch(url1, self.auth())
        self.assertEqual(first["status"], 200)
        self.assertEqual(first["body"], DATA)
        self.assertEqual(first["headers"]["content-length"], str(len(DATA)))
        self.assertEqual(first["headers"]["accept-ranges"], "bytes")

        upstream_count = len(self.emby.records)
        self.assertEqual(upstream_count, 2)  # probe + stream
        self.assertTrue(all(r["token"] == TOKEN for r in self.emby.records))

        url2 = self.emby_root + "/Videos/1/stream.mp4?PlaySessionId=sid2&MediaSourceId=m1&Static=true"
        second = self.fetch(url2, self.auth())
        self.assertEqual(second["status"], 200)
        self.assertEqual(second["body"], DATA)
        self.assertEqual(len(self.emby.records), upstream_count + 1)
        self.assertEqual(self.emby.records[-1]["range"], "bytes=0-0")

        meta_files = list((helper.Path(self.app.config["cache_dir"])).rglob("meta.json"))
        self.assertEqual(len(meta_files), 1)
        text = meta_files[0].read_text(encoding="utf-8")
        self.assertNotIn(TOKEN, text)
        self.assertNotIn("sid1", text)
        self.assertNotIn("PlaySessionId", text)
        self.assertNotIn("url", json.loads(text))

        status = self.fetch(raw_path="/health")
        self.assertEqual(status["status"], 200)
        info = json.loads(status["body"].decode("utf-8"))
        self.assertTrue(info["ok"])
        self.assertTrue(info["configured"])
        self.assertEqual(info["cache"]["entries"], 1)
        self.assertEqual(info["cache"]["cached_bytes"], len(DATA))

        matched = json.loads(self.fetch(raw_path="/health?server=" + quote(self.emby_root, safe=""))["body"])
        self.assertTrue(matched["server_match"])
        mismatch = json.loads(self.fetch(raw_path="/health?server=" + quote("https://other.example/emby", safe=""))["body"])
        self.assertFalse(mismatch["server_match"])

    def test_cached_ranges_and_head_still_require_permission(self):
        url = self.emby_root + "/Videos/5/stream.mp4?MediaSourceId=m5"
        first = self.fetch(url, dict(self.auth(), Range="bytes=0-99"))
        self.assertEqual(first["body"], DATA[:100])
        previous = self.app.cache.stats()
        for method, requested in (("GET", "bytes=0-49"), ("GET", "bytes=50-150"),
                                  ("GET", "bytes=300-"), ("HEAD", "bytes=0-99")):
            with self.subTest(method=method, requested=requested):
                count = len(self.emby.records)
                denied = self.fetch(url, {"Range": requested}, method)
                self.assertEqual(denied["status"], 401)
                self.assertNotIn("content-range", denied["headers"])
                self.assertNotIn("accept-ranges", denied["headers"])
                self.assertEqual(len(self.emby.records), count + 1)
                self.assertEqual(self.emby.records[-1]["range"], "bytes=0-0")
                self.assertEqual(self.app.cache.stats(), previous)

    def test_revoked_or_limited_session_cannot_use_full_cache(self):
        url = self.emby_root + "/Videos/6/stream.mp4?MediaSourceId=m6"
        self.assertEqual(self.fetch(url, self.auth())["body"], DATA)
        for status in (401, 403, 429, 416):
            with self.subTest(status=status):
                self.emby.denied = status
                result = self.fetch(raw_path="/proxy?url=" + quote(url, safe=""), headers=self.auth())
                self.assertEqual(result["status"], status)
                self.assertEqual(result["headers"]["content-type"], "application/json; charset=utf-8")
                if status == 429:
                    self.assertEqual(result["headers"]["retry-after"], "7")
                if status == 416:
                    self.assertEqual(result["headers"]["content-range"], "bytes */%d" % len(DATA))

    def test_unreachable_upstream_never_exposes_cache_or_logs_credentials(self):
        url = self.emby_root + "/Videos/8/stream.mp4?token=" + TOKEN
        messages = []
        self.app.log = messages.append
        self.assertEqual(self.fetch(url, self.auth())["body"], DATA)
        with patch.object(helper, "open_upstream", side_effect=OSError(url)):
            failed = self.fetch(url, self.auth())
        self.assertEqual(failed["status"], 502)
        self.assertNotIn(TOKEN, failed["body"].decode("utf-8"))
        self.assertNotIn(TOKEN, "\n".join(messages))

    def test_changed_media_invalidates_cached_ranges(self):
        url = self.emby_root + "/Videos/7/stream.mp4"
        self.emby.data = b"old data"
        self.emby.etag = '"v1"'
        self.assertEqual(self.fetch(url, self.auth())["body"], b"old data")
        self.emby.data = b"new data"
        self.emby.etag = '"v2"'
        self.assertEqual(self.fetch(url, self.auth())["body"], b"new data")
        self.emby.data = b"short"
        self.assertEqual(self.fetch(url, self.auth())["body"], b"short")

    def test_partial_ranges_seek_and_fill(self):
        url = self.emby_root + "/Videos/2/stream.mp4?Static=true&MediaSourceId=m2"
        total = len(DATA)

        r1 = self.fetch(url, dict(self.auth(), Range="bytes=1000000-1000999"))
        self.assertEqual(r1["status"], 206)
        self.assertEqual(r1["body"], DATA[1000000:1001000])
        self.assertEqual(r1["headers"]["content-range"], "bytes 1000000-1000999/%d" % total)

        r2 = self.fetch(url, dict(self.auth(), Range="bytes=2000000-2000999"))
        self.assertEqual(r2["status"], 206)
        self.assertEqual(r2["body"], DATA[2000000:2001000])

        r3 = self.fetch(url, dict(self.auth(), Range="bytes=500000-1500999"))
        self.assertEqual(r3["status"], 206)
        self.assertEqual(r3["body"], DATA[500000:1501000])
        self.assertEqual(r3["headers"]["content-range"], "bytes 500000-1500999/%d" % total)

        r4 = self.fetch(url, dict(self.auth(), Range="bytes=-1000"))
        self.assertEqual(r4["status"], 206)
        self.assertEqual(r4["body"], DATA[-1000:])
        self.assertEqual(r4["headers"]["content-range"], "bytes %d-%d/%d" % (total - 1000, total - 1, total))

        full = self.fetch(url, self.auth())
        self.assertEqual(full["status"], 200)
        self.assertEqual(full["body"], DATA)

        ranges = [r["range"] for r in self.emby.records if r["path"].endswith("2/stream.mp4")]
        self.assertIn("bytes=1000000-1000999", ranges)
        self.assertIn("bytes=2000000-2000999", ranges)
        self.assertIn("bytes=500000-999999", ranges)
        self.assertIn("bytes=1001000-1500999", ranges)
        self.assertNotIn("bytes=500000-1500999", ranges)
        self.assertIn("bytes=0-0", ranges)

    def test_unknown_length_finishes_at_eof(self):
        self.emby.unknown_length = True
        url = self.emby_root + "/Videos/9/stream.mp4"
        result = self.fetch(url, self.auth())
        self.assertEqual(result["status"], 200)
        self.assertEqual(result["body"], b"stream without a size")
        self.assertNotIn("accept-ranges", result["headers"])
        self.assertEqual([r["range"] for r in self.emby.records], ["bytes=0-0", "bytes=0-"])
        self.assertEqual(self.app.cache.stats()["cached_bytes"], 0)

    def test_auth_and_status_passthrough(self):
        url = self.emby_root + "/Videos/3/stream.mp4?Static=true&MediaSourceId=m3"
        denied = self.fetch(url)
        self.assertEqual(denied["status"], 401)
        self.assertEqual(len(self.emby.records), 1)
        self.assertEqual(self.app.cache.stats()["entries"], 0)

        forbidden = self.fetch(self.emby_root + "/forbidden", self.auth())
        self.assertEqual(forbidden["status"], 403)

        limited = self.fetch(self.emby_root + "/limited", self.auth())
        self.assertEqual(limited["status"], 429)
        self.assertEqual(limited["headers"]["retry-after"], "7")

        ok = self.fetch(url, self.auth())
        self.assertEqual(ok["status"], 200)
        self.assertEqual(ok["body"], DATA)
        last = [r for r in self.emby.records if r["path"].endswith("3/stream.mp4") and r["token"]][0]
        self.assertEqual(last["auth"], 'MediaBrowser Client="Test"')

    def test_redirect_drops_auth_and_caches(self):
        url = self.emby_root + "/redirect?MediaSourceId=m9"
        first = self.fetch(url, self.auth())
        self.assertEqual(first["status"], 200)
        self.assertEqual(first["body"], DATA)
        self.assertTrue(any(r["path"] == "/emby/redirect" and r["token"] == TOKEN for r in self.emby.records))
        self.assertTrue(self.cdn.records)
        for record in self.cdn.records:
            self.assertIsNone(record["token"])
            self.assertIsNone(record["auth"])

        cdn_count = len(self.cdn.records)
        second = self.fetch(url, self.auth())
        self.assertEqual(second["status"], 200)
        self.assertEqual(second["body"], DATA)
        self.assertEqual(len(self.cdn.records), cdn_count + 1)
        self.assertEqual(self.cdn.records[-1]["range"], "bytes=0-0")
        self.assertIsNone(self.cdn.records[-1]["token"])
        self.assertIsNone(self.cdn.records[-1]["auth"])
        self.assertEqual(self.fetch(url)["status"], 401)
        self.assertEqual(len(self.cdn.records), cdn_count + 1)

    def test_rejects_foreign_and_missing_url(self):
        foreign = self.fetch(self.cdn_root + "/cdn/file.mp4", self.auth())
        self.assertEqual(foreign["status"], 403)
        self.assertEqual(self.cdn.records, [])

        wrong_path = self.fetch("http://127.0.0.1:%d/other/file" % self.emby.server_address[1], self.auth())
        self.assertEqual(wrong_path["status"], 403)
        self.assertEqual(self.emby.records, [])

        missing = self.fetch(raw_path="/stream", headers=self.auth())
        self.assertEqual(missing["status"], 400)

        app = helper.HelperApp({
            "server": "",
            "cache_dir": os.path.join(self.tmp, "cache2"),
            "cache_limit_gb": 1,
            "connect_timeout": 5,
            "read_timeout": 5,
        })
        server = helper.create_server(app, "127.0.0.1", 0)
        self._start(server)
        try:
            conn = http.client.HTTPConnection("127.0.0.1", server.server_address[1], timeout=10)
            conn.request("GET", "/stream?url=" + quote(self.emby_root + "/Videos/1/stream.mp4", safe=""),
                         headers=self.auth())
            resp = conn.getresponse()
            resp.read()
            self.assertEqual(resp.status, 503)
            conn.close()
        finally:
            server.shutdown()
            server.server_close()

    def test_head_and_416(self):
        url = self.emby_root + "/Videos/4/stream.mp4?Static=true&MediaSourceId=m4"
        head = self.fetch(url, self.auth(), method="HEAD")
        self.assertEqual(head["status"], 200)
        self.assertEqual(head["body"], b"")
        self.assertEqual(head["headers"]["content-length"], str(len(DATA)))
        self.assertEqual(head["headers"]["accept-ranges"], "bytes")

        out_of_range = self.fetch(url, dict(self.auth(), Range="bytes=%d-" % len(DATA)))
        self.assertEqual(out_of_range["status"], 416)
        self.assertEqual(out_of_range["headers"]["content-range"], "bytes */%d" % len(DATA))

        invalid = self.fetch(url, dict(self.auth(), Range="items=0-1"))
        self.assertEqual(invalid["status"], 416)


class EvictionTests(HelperTestBase):
    limit_gb = 4.0 / 1024.0  # 4 MB

    def test_evicts_least_recently_used_entry(self):
        url1 = self.emby_root + "/Videos/10/stream.mp4?Static=true&MediaSourceId=m10"
        url2 = self.emby_root + "/Videos/11/stream.mp4?Static=true&MediaSourceId=m11"
        r1 = self.fetch(url1, self.auth())
        self.assertEqual(r1["status"], 200)
        self.assertEqual(len(self.app.cache.entries), 1)
        time.sleep(0.05)
        r2 = self.fetch(url2, self.auth())
        self.assertEqual(r2["status"], 200)
        deadline = time.time() + 2
        while len(self.app.cache.entries) > 1 and time.time() < deadline:
            time.sleep(0.02)
        self.assertEqual(len(self.app.cache.entries), 1)
        self.assertNotIn(helper.cache_key(url1), self.app.cache.entries)
        self.assertIn(helper.cache_key(url2), self.app.cache.entries)
        self.assertLessEqual(self.app.cache.stats()["cached_bytes"], self.app.cache.limit_bytes)


class DiscoveryTests(unittest.TestCase):
    def test_discovery_answers_with_helper_address(self):
        sock = helper.start_discovery(8099, "0.1.2", True)
        self.assertIsNotNone(sock)
        try:
            probe = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
            probe.settimeout(3)
            try:
                probe.sendto(helper.DISCOVERY_MAGIC, ("127.0.0.1", 8098))
                data, _ = probe.recvfrom(2048)
            finally:
                probe.close()
            reply = json.loads(data.decode("utf-8"))
            self.assertTrue(reply["ok"])
            self.assertEqual(reply["version"], "0.1.2")
            self.assertEqual(reply["port"], 8099)
            self.assertTrue(reply["configured"])
            self.assertIsInstance(reply["addresses"], list)
        finally:
            sock.close()


if __name__ == "__main__":
    unittest.main(verbosity=2)
