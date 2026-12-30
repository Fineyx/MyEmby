#!/usr/bin/env python3
"""MyEmby Helper: LAN caching relay for Emby direct-play streams.

Only original bytes are cached and forwarded. No transcoding, no prefetching,
no parallel speed tests. Credentials are never stored: the TV passes its own
Emby token per request and the helper forwards it only to the configured server.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import shutil
import socket
import ssl
import sys
import threading
import time
import http.client
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qsl, parse_qs, urlencode, urljoin, urlsplit, urlunsplit

VERSION = "0.1.2"
DISCOVERY_MAGIC = b"MYEMBY_HELPER_DISCOVER_V1"
CHUNK_SIZE = 4 * 1024 * 1024
IO_CHUNK = 256 * 1024
MAX_REDIRECTS = 5
AUTH_HEADERS = ("X-Emby-Token", "X-Emby-Authorization")
# Query parameters that change between sessions or carry credentials.
EPHEMERAL_PARAMS = {"playsessionid", "api_key", "token", "x-emby-token", "x-emby-authorization"}

DEFAULT_CONFIG = {
    "port": 8099,
    "bind": "0.0.0.0",
    "server": "",
    "cache_dir": "cache",
    "cache_limit_gb": 20,
    "connect_timeout": 15,
    "read_timeout": 20,
}


def _default_port(scheme):
    return 443 if scheme == "https" else 80


def canonical_url(url):
    """Stable cache identity: no session ids, tokens or query ordering noise."""
    parts = urlsplit(url.strip())
    scheme = parts.scheme.lower()
    host = (parts.hostname or "").lower()
    port = parts.port or _default_port(scheme)
    if ":" in host and not host.startswith("["):
        host = "[" + host + "]"
    netloc = host if port == _default_port(scheme) else "%s:%d" % (host, port)
    params = [(k, v) for k, v in parse_qsl(parts.query, keep_blank_values=True)
              if k.lower() not in EPHEMERAL_PARAMS]
    params.sort(key=lambda item: (item[0].lower(), item[1]))
    return urlunsplit((scheme, netloc, parts.path or "/", urlencode(params), ""))


def cache_key(url):
    return hashlib.sha256(canonical_url(url).encode("utf-8")).hexdigest()


class RangeNotSatisfiable(Exception):
    def __init__(self, total):
        super().__init__("range not satisfiable")
        self.total = total


class UpstreamStatus(Exception):
    def __init__(self, status, headers=None):
        super().__init__("upstream HTTP %s" % status)
        self.status = status
        self.headers = headers or {}


def parse_content_range(value):
    match = re.match(r"bytes\s+(?:(\d+)-(\d+)|\*)/(\d+|\*)", value or "", re.I)
    if not match:
        return None
    start = int(match.group(1)) if match.group(1) is not None else None
    end = int(match.group(2)) if match.group(2) is not None else None
    total = int(match.group(3)) if match.group(3) != "*" else None
    return start, end, total


def parse_range_header(value, total):
    """Returns (start, end_inclusive_or_None). Suffix ranges need total."""
    if not value:
        return None
    text = value.strip()
    if not text.lower().startswith("bytes="):
        raise ValueError("unsupported range unit")
    spec = text[6:].strip()
    if "," in spec:
        raise ValueError("multiple ranges are not supported")
    if "-" not in spec:
        raise ValueError("invalid range")
    left, right = spec.split("-", 1)
    left, right = left.strip(), right.strip()
    if left == "":
        if not right.isdigit() or int(right) <= 0:
            raise ValueError("invalid suffix range")
        if total is None:
            raise ValueError("total size unknown")
        return max(0, total - int(right)), total - 1
    if not left.isdigit():
        raise ValueError("invalid range start")
    start = int(left)
    if right == "":
        end = None
    else:
        if not right.isdigit():
            raise ValueError("invalid range end")
        end = int(right)
        if end < start:
            raise ValueError("invalid range end")
    if total is not None:
        if start >= total:
            raise RangeNotSatisfiable(total)
        if end is not None and end >= total:
            end = total - 1
    return start, end


class Upstream:
    """Configured Emby root. Only URLs below this server are proxied."""

    def __init__(self, server):
        self.raw = (server or "").strip().rstrip("/")
        parts = urlsplit(self.raw) if self.raw else None
        self.scheme = parts.scheme.lower() if parts else ""
        self.host = (parts.hostname or "").lower() if parts else ""
        self.port = (parts.port or _default_port(self.scheme)) if parts else 0
        self.path = parts.path.rstrip("/") if parts else ""

    @property
    def configured(self):
        return self.scheme in ("http", "https") and bool(self.host)

    def origin(self):
        return self.scheme, self.host, self.port

    def allowed(self, url):
        if not self.configured:
            return False
        try:
            parts = urlsplit(url)
            scheme = parts.scheme.lower()
            host = (parts.hostname or "").lower()
            port = parts.port or _default_port(scheme)
        except ValueError:
            return False
        if (scheme, host, port) != self.origin():
            return False
        path = parts.path or "/"
        return path == self.path or path.startswith(self.path + "/")

    def same_origin(self, url):
        try:
            parts = urlsplit(url)
            scheme = parts.scheme.lower()
            return (scheme, (parts.hostname or "").lower(),
                    parts.port or _default_port(scheme)) == self.origin()
        except ValueError:
            return False

    def redirect_allowed(self, url):
        try:
            parts = urlsplit(url)
            scheme = parts.scheme.lower()
        except ValueError:
            return False
        if not parts.hostname:
            return False
        if scheme == "https":
            return True
        return scheme == "http" and self.scheme == "http"

    def matches(self, server):
        try:
            parts = urlsplit((server or "").strip())
            scheme = parts.scheme.lower()
            host = (parts.hostname or "").lower()
            port = parts.port or _default_port(scheme)
            path = (parts.path or "").rstrip("/")
        except ValueError:
            return False
        return (scheme, host, port, path) == (self.scheme, self.host, self.port, self.path)


def _open_connection(scheme, host, port, timeout):
    if scheme == "https":
        return http.client.HTTPSConnection(host, port, timeout=timeout,
                                           context=ssl.create_default_context())
    return http.client.HTTPConnection(host, port, timeout=timeout)


def open_upstream(upstream, url, start, end, auth, connect_timeout, read_timeout):
    """Opens a ranged GET, following redirects without leaking auth cross-origin."""
    current = url
    for _ in range(MAX_REDIRECTS + 1):
        parts = urlsplit(current)
        scheme = parts.scheme.lower()
        host = parts.hostname or ""
        port = parts.port or _default_port(scheme)
        target = parts.path or "/"
        if parts.query:
            target += "?" + parts.query
        headers = {"User-Agent": "MyEmbyHelper/%s" % VERSION, "Accept-Encoding": "identity"}
        if upstream.same_origin(current):
            headers.update(auth)
        headers["Range"] = "bytes=%d-%s" % (start, "" if end is None else str(end))
        conn = _open_connection(scheme, host, port, connect_timeout)
        try:
            conn.request("GET", target, headers=headers)
            if conn.sock is not None:
                conn.sock.settimeout(read_timeout)
            resp = conn.getresponse()
        except Exception:
            conn.close()
            raise
        if resp.status in (301, 302, 303, 307, 308):
            location = resp.getheader("Location")
            try:
                resp.read(1024)
            except Exception:
                pass
            conn.close()
            if not location:
                raise UpstreamStatus(resp.status)
            current = urljoin(current, location)
            if not upstream.redirect_allowed(current):
                raise UpstreamStatus(502)
            continue
        return conn, resp, current
    raise UpstreamStatus(502)


def probe_total(upstream, url, auth, connect_timeout, read_timeout):
    """Authorize this request and read current metadata with a single ranged GET."""
    conn, resp, _ = open_upstream(upstream, url, 0, 0, auth, connect_timeout, read_timeout)
    try:
        status = resp.status
        headers = {
            "Content-Type": resp.getheader("Content-Type") or "application/octet-stream",
            "ETag": resp.getheader("ETag") or "",
            "Last-Modified": resp.getheader("Last-Modified") or "",
        }
        if status == 206:
            parsed = parse_content_range(resp.getheader("Content-Range"))
            total = parsed[2] if parsed else None
        elif status == 200:
            length = resp.getheader("Content-Length")
            total = int(length) if length and length.isdigit() else None
        else:
            # An error (even a 416 with a known size) cannot authorize a cache hit.
            extra = {"Retry-After": resp.getheader("Retry-After") or ""}
            if status == 416:
                parsed = parse_content_range(resp.getheader("Content-Range"))
                if parsed and parsed[2] is not None:
                    extra["Content-Range"] = "bytes */%d" % parsed[2]
            raise UpstreamStatus(status, extra)
        return total, headers
    finally:
        try:
            resp.close()
        except Exception:
            pass
        conn.close()


class CacheEntry:
    def __init__(self, key, directory, meta):
        self.key = key
        self.dir = directory
        self.lock = threading.RLock()
        self.total = meta.get("total")
        self.content_type = meta.get("content_type") or "application/octet-stream"
        self.etag = meta.get("etag") or ""
        self.last_modified = meta.get("last_modified") or ""
        self.ranges = [[int(r[0]), int(r[1])] for r in meta.get("ranges", [])
                       if len(r) == 2 and int(r[1]) > int(r[0])]
        self.created = meta.get("created", time.time())
        self.last_access = meta.get("last_access", self.created)
        self._dirty = False
        self._last_save = 0.0

    def cached_bytes(self):
        with self.lock:
            return sum(end - start for start, end in self.ranges)

    def refresh(self, total, info):
        with self.lock:
            if (total != self.total or info["ETag"] != self.etag
                    or info["Last-Modified"] != self.last_modified
                    or info["Content-Type"] != self.content_type):
                self.ranges.clear()
            self.total = total
            self.content_type = info["Content-Type"]
            self.etag = info["ETag"]
            self.last_modified = info["Last-Modified"]
            self.last_access = time.time()
            self._dirty = True

    def add_range(self, start, end):
        if end <= start:
            return
        with self.lock:
            merged = []
            for s, e in sorted(self.ranges + [[start, end]]):
                if merged and s <= merged[-1][1]:
                    if e > merged[-1][1]:
                        merged[-1][1] = e
                else:
                    merged.append([s, e])
            self.ranges = merged
            self._dirty = True

    def span(self, pos, limit):
        """Return (cached, exclusive end) for the next uninterrupted span."""
        if limit is None:
            return False, None
        with self.lock:
            for start, end in self.ranges:
                if start <= pos < end:
                    return True, min(end, limit)
                if start > pos:
                    return False, min(start, limit)
        return False, limit

    def chunk_path(self, index):
        return self.dir / ("%08d.part" % index)

    def write(self, pos, data):
        with self.lock:
            view = memoryview(data)
            while view:
                index, offset = divmod(pos, CHUNK_SIZE)
                take = min(len(view), CHUNK_SIZE - offset)
                path = self.chunk_path(index)
                mode = "r+b" if path.exists() else "w+b"
                with open(path, mode) as handle:
                    handle.seek(offset)
                    handle.write(view[:take])
                pos += take
                view = view[take:]

    def read(self, pos, size):
        out = bytearray()
        with self.lock:
            while size > 0:
                index, offset = divmod(pos, CHUNK_SIZE)
                take = min(size, CHUNK_SIZE - offset)
                path = self.chunk_path(index)
                if not path.exists():
                    break
                with open(path, "rb") as handle:
                    handle.seek(offset)
                    data = handle.read(take)
                if not data:
                    break
                out.extend(data)
                pos += len(data)
                size -= len(data)
        return bytes(out)

    def meta(self):
        with self.lock:
            return {
                "key": self.key,
                "total": self.total,
                "content_type": self.content_type,
                "etag": self.etag,
                "last_modified": self.last_modified,
                "ranges": [list(r) for r in self.ranges],
                "created": self.created,
                "last_access": self.last_access,
            }

    def save(self, force=False):
        with self.lock:
            now = time.time()
            if not self._dirty and not force:
                return
            if not force and now - self._last_save < 2.0:
                return
            self.dir.mkdir(parents=True, exist_ok=True)
            tmp = self.dir / ("meta.json.%d.%d.tmp" % (os.getpid(), threading.get_ident()))
            tmp.write_text(json.dumps(self.meta(), ensure_ascii=False), encoding="utf-8")
            target = self.dir / "meta.json"
            for attempt in range(6):
                try:
                    os.replace(tmp, target)
                    break
                except PermissionError:
                    if attempt == 5:
                        try:
                            tmp.unlink()
                        except OSError:
                            pass
                        raise
                    time.sleep(0.02 * (attempt + 1))
            self._dirty = False
            self._last_save = now


class CacheStore:
    def __init__(self, root, limit_bytes):
        self.root = Path(root)
        self.limit_bytes = limit_bytes
        self.root.mkdir(parents=True, exist_ok=True)
        self.lock = threading.RLock()
        self.entries = {}
        self.active = {}
        self._load()

    def _load(self):
        for directory in self.root.iterdir():
            if not directory.is_dir():
                continue
            meta_path = directory / "meta.json"
            try:
                meta = json.loads(meta_path.read_text(encoding="utf-8"))
            except Exception:
                continue
            key = directory.name
            if meta.get("key", key) != key:
                continue
            self.entries[key] = CacheEntry(key, directory, meta)
        self.evict()

    def get_or_create(self, key):
        with self.lock:
            entry = self.entries.get(key)
            if entry is None:
                entry = CacheEntry(key, self.root / key, {"key": key, "created": time.time()})
                entry.dir.mkdir(parents=True, exist_ok=True)
                self.entries[key] = entry
                entry.save(force=True)
            return entry

    def begin(self, key):
        with self.lock:
            self.active[key] = self.active.get(key, 0) + 1

    def end(self, key):
        with self.lock:
            count = self.active.get(key, 0) - 1
            if count <= 0:
                self.active.pop(key, None)
            else:
                self.active[key] = count

    def stats(self):
        with self.lock:
            entries = list(self.entries.values())
            return {
                "entries": len(entries),
                "cached_bytes": sum(entry.cached_bytes() for entry in entries),
                "limit_bytes": self.limit_bytes,
            }

    def evict(self, protect=()):
        if self.limit_bytes <= 0:
            return
        with self.lock:
            total = sum(entry.cached_bytes() for entry in self.entries.values())
            if total <= self.limit_bytes:
                return
            for entry in sorted(self.entries.values(), key=lambda item: item.last_access):
                if total <= self.limit_bytes:
                    break
                if entry.key in self.active or entry.key in protect:
                    continue
                total -= entry.cached_bytes()
                self.entries.pop(entry.key, None)
                shutil.rmtree(entry.dir, ignore_errors=True)


class HelperApp:
    def __init__(self, config):
        self.config = config
        self.upstream = Upstream(config.get("server", ""))
        limit_gb = float(config.get("cache_limit_gb", 20))
        limit_bytes = int(limit_gb * 1024 * 1024 * 1024) if limit_gb > 0 else 0
        self.cache = CacheStore(Path(config["cache_dir"]), limit_bytes)
        self.active_lock = threading.Lock()
        self.active_requests = {}
        self.log_lock = threading.Lock()

    def log(self, message):
        line = time.strftime("%H:%M:%S ") + message
        with self.log_lock:
            try:
                print(line, flush=True)
            except Exception:
                pass


def _collect_auth(headers):
    result = {}
    for name in AUTH_HEADERS:
        value = headers.get(name)
        if value:
            result[name] = value
    return result


class HelperHandler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    server_version = "MyEmbyHelper/" + VERSION
    sys_version = ""

    def log_message(self, fmt, *args):
        pass

    def do_GET(self):
        self._route(head_only=False)

    def do_HEAD(self):
        self._route(head_only=True)

    def _route(self, head_only):
        self._headers_sent = False
        path = urlsplit(self.path).path
        if path in ("/", "/health", "/status"):
            return self._send_status(head_only)
        if path in ("/stream", "/proxy"):
            return self._handle_stream(head_only)
        return self._send_json(404, {"error": "not found"}, head_only)

    def _send_json(self, code, obj, head_only=False, extra=None):
        data = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        self._headers_sent = True
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-store")
        for name, value in (extra or {}).items():
            if value:
                self.send_header(name, str(value))
        self.end_headers()
        if not head_only:
            self.wfile.write(data)

    def _send_status(self, head_only):
        app = self.server.app
        stats = app.cache.stats()
        with app.active_lock:
            active = len(app.active_requests)
        payload = {
            "ok": True,
            "version": VERSION,
            "configured": app.upstream.configured,
            "active_streams": active,
            "cache": stats,
        }
        query = parse_qs(urlsplit(self.path).query)
        requested = (query.get("server") or [""])[0].strip()
        if requested:
            payload["server_match"] = app.upstream.matches(requested)
        self._send_json(200, payload, head_only)

    def _forward_status(self, exc, head_only):
        status = exc.status if 400 <= exc.status <= 599 else 502
        self._send_json(status, {"error": "上游返回 HTTP %s" % exc.status}, head_only, exc.headers)

    def _handle_stream(self, head_only):
        app = self.server.app
        query = parse_qs(urlsplit(self.path).query, keep_blank_values=True)
        raw = (query.get("url") or [""])[0].strip()
        if not raw:
            return self._send_json(400, {"error": "missing url parameter"}, head_only)
        if not raw.lower().startswith(("http://", "https://")):
            return self._send_json(400, {"error": "invalid url"}, head_only)
        if not app.upstream.configured:
            return self._send_json(503, {"error": "helper 未配置 server，请编辑 config.json"}, head_only)
        if not app.upstream.allowed(raw):
            return self._send_json(403, {"error": "url 不在已配置的服务器范围内"}, head_only)

        auth = _collect_auth(self.headers)
        key = cache_key(raw)
        label = key[:12]
        # Cache keys intentionally span sessions. Check access before even touching
        # the cache or cancelling the previous stream for this key.
        try:
            total, info = probe_total(app.upstream, raw, auth,
                                      app.config["connect_timeout"], app.config["read_timeout"])
        except UpstreamStatus as exc:
            return self._forward_status(exc, head_only)
        except (OSError, http.client.HTTPException, ValueError) as exc:
            app.log("probe failed %s: %s" % (label, type(exc).__name__))
            return self._send_json(502, {"error": "上游连接失败"}, head_only)

        cancel = threading.Event()
        with app.active_lock:
            previous = app.active_requests.get(key)
            if previous is not None:
                previous.set()
            app.active_requests[key] = cancel
        app.cache.begin(key)
        entry = app.cache.get_or_create(key)
        entry.refresh(total, info)
        try:
            self._serve_stream(app, entry, raw, auth, cancel, head_only, label)
        except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
            self.close_connection = True
        except Exception as exc:
            app.log("stream error %s: %s" % (label, type(exc).__name__))
            if not self._headers_sent:
                try:
                    self._send_json(502, {"error": "上游连接失败"}, head_only)
                except Exception:
                    pass
            else:
                self.close_connection = True
        finally:
            cancel.set()
            with app.active_lock:
                if app.active_requests.get(key) is cancel:
                    app.active_requests.pop(key, None)
            try:
                entry.save(force=True)
            except Exception as exc:
                app.log("save failed %s: %s" % (label, exc))
            app.cache.end(key)
            app.cache.evict()

    def _serve_stream(self, app, entry, raw, auth, cancel, head_only, label):
        cfg = app.config
        total = entry.total
        range_header = self.headers.get("Range")
        if range_header:
            try:
                start, end = parse_range_header(range_header, total)
            except RangeNotSatisfiable as exc:
                self._headers_sent = True
                self.send_response(416)
                self.send_header("Content-Range", "bytes */%d" % exc.total)
                self.send_header("Content-Length", "0")
                self.end_headers()
                return
            except ValueError:
                return self._send_json(416, {"error": "invalid range"}, head_only)
            status = 206
        else:
            start = 0
            end = (total - 1) if total is not None else None
            status = 200

        if total is None:
            # Upstream did not report a size; only full sequential streams are possible.
            start, end, status = 0, None, 200
        else:
            if start >= total:
                self._headers_sent = True
                self.send_response(416)
                self.send_header("Content-Range", "bytes */%d" % total)
                self.send_header("Content-Length", "0")
                self.end_headers()
                return
            if end is None or end >= total:
                end = total - 1
        length = None if end is None else end - start + 1

        self._headers_sent = True
        self.send_response(status)
        self.send_header("Content-Type", entry.content_type or "application/octet-stream")
        if length is not None:
            self.send_header("Accept-Ranges", "bytes")
            self.send_header("Content-Length", str(length))
            if status == 206:
                self.send_header("Content-Range", "bytes %d-%d/%d" % (start, end, total))
        else:
            self.close_connection = True
            self.send_header("Connection", "close")
        self.end_headers()
        if head_only:
            return

        pos = start
        limit = None if end is None else end + 1
        last_save = time.monotonic()
        served_from_cache = 0
        served_from_upstream = 0
        while (limit is None or pos < limit) and not cancel.is_set():
            cached, stop = entry.span(pos, limit)
            if cached:
                take = min(IO_CHUNK, stop - pos)
                data = entry.read(pos, take)
                if not data:
                    break
                self.wfile.write(data)
                pos += len(data)
                served_from_cache += len(data)
                continue
            fetch_start = pos
            fetch_end = None if stop is None else stop - 1
            conn = None
            try:
                conn, resp, _ = open_upstream(app.upstream, raw, pos, fetch_end, auth,
                                              cfg["connect_timeout"], cfg["read_timeout"])
                upstream_status = resp.status
                if upstream_status == 416:
                    break
                if upstream_status not in (200, 206):
                    app.log("upstream HTTP %s for %s at %d" % (upstream_status, label, pos))
                    break
                skip = 0
                if upstream_status == 200:
                    skip = pos
                else:
                    parsed = parse_content_range(resp.getheader("Content-Range"))
                    if parsed and parsed[0] is not None:
                        if parsed[0] < pos:
                            skip = pos - parsed[0]
                        elif parsed[0] > pos:
                            app.log("unexpected Content-Range start %d for %s at %d"
                                    % (parsed[0], label, pos))
                            break
                    if parsed and parsed[2] is not None and entry.total is None:
                        with entry.lock:
                            entry.total = parsed[2]
                            entry._dirty = True
                while skip > 0 and not cancel.is_set():
                    chunk = _read_some(resp, min(IO_CHUNK, skip))
                    if not chunk:
                        break
                    skip -= len(chunk)
                while (stop is None or pos < stop) and not cancel.is_set():
                    want = IO_CHUNK if stop is None else min(IO_CHUNK, stop - pos)
                    chunk = _read_some(resp, want)
                    if not chunk:
                        break
                    # A newer request may have invalidated these bytes while we read.
                    with entry.lock:
                        if cancel.is_set():
                            break
                        if stop is not None:
                            entry.write(pos, chunk)
                            entry.add_range(pos, pos + len(chunk))
                    self.wfile.write(chunk)
                    pos += len(chunk)
                    served_from_upstream += len(chunk)
                    now = time.monotonic()
                    if now - last_save >= 2.0:
                        entry.save()
                        last_save = now
            finally:
                if conn is not None:
                    try:
                        resp.close()
                        conn.close()
                    except Exception:
                        pass
            # Unknown-size streams end at EOF. A short response must not cause an endless retry.
            if stop is None or pos == fetch_start:
                break
        if limit is not None and pos < limit:
            self.close_connection = True
        entry.save()
        app.log("stream %s %d-%s cache=%dB upstream=%dB" % (
            label, start, "?" if end is None else end, served_from_cache, served_from_upstream))


def _read_some(resp, amount):
    reader = getattr(resp, "read1", None)
    if reader is not None:
        return reader(amount)
    return resp.read(amount)


class HelperServer(ThreadingHTTPServer):
    daemon_threads = True
    allow_reuse_address = os.name != "nt"

    def __init__(self, address, app):
        self.app = app
        super().__init__(address, HelperHandler)


def create_server(app, host, port):
    return HelperServer((host, port), app)


def load_config(path, overrides=None):
    path = Path(path)
    config = dict(DEFAULT_CONFIG)
    if path.exists():
        try:
            data = json.loads(path.read_text(encoding="utf-8"))
            if isinstance(data, dict):
                config.update(data)
        except Exception as exc:
            raise SystemExit("无法读取配置文件 %s: %s" % (path, exc))
    else:
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(json.dumps(config, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    for key, value in (overrides or {}).items():
        if value is not None:
            config[key] = value
    config["port"] = int(config["port"])
    config["connect_timeout"] = int(config.get("connect_timeout", 15))
    config["read_timeout"] = int(config.get("read_timeout", 20))
    cache_dir = Path(config.get("cache_dir") or "cache")
    if not cache_dir.is_absolute():
        cache_dir = (path.parent / cache_dir).resolve()
    config["cache_dir"] = str(cache_dir)
    return config


def local_addresses():
    addresses = []
    try:
        hostname = socket.gethostname()
        for info in socket.getaddrinfo(hostname, None, socket.AF_INET):
            ip = info[4][0]
            if ip not in addresses and not ip.startswith("127."):
                addresses.append(ip)
    except OSError:
        pass
    return addresses


def start_discovery(port, version, configured):
    """Answer UDP LAN discovery broadcasts with this helper's address."""
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        sock.bind(("", 8098))
    except OSError:
        print("局域网自动发现端口 8098 已被占用，电视端需手动填写地址", flush=True)
        sock.close()
        return None

    def serve():
        while True:
            try:
                data, addr = sock.recvfrom(256)
            except OSError:
                return
            if data.strip() != DISCOVERY_MAGIC:
                continue
            payload = json.dumps({
                "ok": True,
                "version": version,
                "port": port,
                "configured": bool(configured),
                "addresses": local_addresses(),
            }, separators=(",", ":")).encode("utf-8")
            try:
                sock.sendto(payload, addr)
            except OSError:
                pass

    thread = threading.Thread(target=serve, name="helper-discovery", daemon=True)
    thread.start()
    return sock


def main(argv=None):
    parser = argparse.ArgumentParser(description="MyEmby Helper 局域网缓存转发服务")
    parser.add_argument("--config", default=str(Path(__file__).resolve().parent / "config.json"))
    parser.add_argument("--port", type=int)
    parser.add_argument("--bind")
    parser.add_argument("--server", help="Emby 服务器地址，例如 https://media.example.com/emby")
    parser.add_argument("--cache-dir")
    parser.add_argument("--limit-gb", type=float)
    parser.add_argument("--version", action="store_true")
    args = parser.parse_args(argv)
    if args.version:
        print("MyEmby Helper %s" % VERSION)
        return 0
    try:
        sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    except Exception:
        pass
    config = load_config(args.config, {
        "port": args.port,
        "bind": args.bind,
        "server": args.server,
        "cache_dir": args.cache_dir,
        "cache_limit_gb": args.limit_gb,
    })
    app = HelperApp(config)
    try:
        server = create_server(app, config["bind"], config["port"])
    except OSError as exc:
        print("无法监听 %s:%s: %s" % (config["bind"], config["port"], exc))
        return 1
    port = server.server_address[1]
    print("MyEmby Helper %s" % VERSION, flush=True)
    print("配置文件: %s" % Path(args.config).resolve(), flush=True)
    print("Emby 服务器: %s" % (app.upstream.host if app.upstream.configured
                              else "未配置，请编辑 config.json 填写 server"), flush=True)
    stats = app.cache.stats()
    print("缓存目录: %s (上限 %.1f GB, 已有 %.1f MB)" % (
        config["cache_dir"], stats["limit_bytes"] / 1024 ** 3, stats["cached_bytes"] / 1024 ** 2), flush=True)
    if config["bind"] in ("0.0.0.0", "::"):
        for ip in local_addresses():
            print("电视端 Helper 地址: http://%s:%d" % (ip, port), flush=True)
    else:
        print("电视端 Helper 地址: http://%s:%d" % (config["bind"], port), flush=True)
    discovery = None
    if config["bind"] in ("0.0.0.0", "::"):
        discovery = start_discovery(port, VERSION, app.upstream.configured)
        if discovery is not None:
            print("局域网自动发现已开启（UDP 8098）", flush=True)
    print("按 Ctrl+C 停止", flush=True)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        print("\n已停止")
    finally:
        if discovery is not None:
            discovery.close()
        server.server_close()
    return 0


if __name__ == "__main__":
    sys.exit(main())
