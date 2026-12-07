#!/usr/bin/env python3
"""WiFi Audit Kali sensor.

A small, dependency-free HTTP service for a rooted Kali phone with an external
Wi-Fi adapter. It starts and stops fixed airodump-ng captures and serves the
resulting CSV/PCAP files to the WiFi Audit Android app.

It deliberately does not expose a generic shell. Every command is built from
validated fields, and only one capture can run at a time.

Run as root in the Kali chroot/NetHunter environment:

    python3 kali_sensor.py --host 0.0.0.0 --allow-lan

The bearer token is created on first run at
~/.config/wifi-audit-sensor/token (mode 0600). Read it with:

    cat ~/.config/wifi-audit-sensor/token
"""

from __future__ import annotations

import argparse
import hmac
import json
import os
import re
import secrets
import shutil
import signal
import socket
import subprocess
import sys
import threading
import time
import traceback
import uuid
from dataclasses import asdict, dataclass, field
from datetime import datetime, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Any
from urllib.parse import quote, unquote, urlparse

VERSION = "0.1.0"
MAX_BODY_BYTES = 64 * 1024
TOOLS = ("iw", "ip", "airodump-ng", "airmon-ng", "hcxdumptool", "hcxpcapngtool")

BSSID_RE = re.compile(r"^[0-9A-F]{2}(?::[0-9A-F]{2}){5}$")
INTERFACE_RE = re.compile(r"^[A-Za-z0-9_.:-]{1,32}$")
CAPTURE_ID_RE = re.compile(r"^[0-9a-f]{12}$")
CONTROL_CHARS_RE = re.compile(r"[\x00-\x1f\x7f]")


def utc_now() -> str:
    return datetime.now(timezone.utc).isoformat(timespec="seconds").replace("+00:00", "Z")


class ApiError(Exception):
    def __init__(self, status: int, message: str) -> None:
        super().__init__(message)
        self.status = status
        self.message = message


# ---------------------------------------------------------------------------
# Validation
# ---------------------------------------------------------------------------

def normalize_bssid(value: Any) -> str:
    if not isinstance(value, str):
        raise ApiError(400, "bssid must be a string")
    bssid = value.strip().replace("-", ":").upper()
    if not BSSID_RE.fullmatch(bssid):
        raise ApiError(400, "bssid must look like AA:BB:CC:DD:EE:FF")
    if bssid == "00:00:00:00:00:00":
        raise ApiError(400, "bssid cannot be all zeroes")
    if int(bssid[:2], 16) & 1:
        raise ApiError(400, "bssid must be a unicast access-point address")
    return bssid


def validate_channel(value: Any) -> int:
    if isinstance(value, bool):
        raise ApiError(400, "channel must be an integer")
    try:
        channel = int(value)
    except (TypeError, ValueError):
        raise ApiError(400, "channel must be an integer") from None
    # 2.4 GHz channels 1-14, 5 GHz channels 32-196. 6 GHz is not supported by
    # airodump-ng reliably, so reject it rather than silently doing nothing.
    if channel < 1 or channel > 196 or 15 <= channel <= 31:
        raise ApiError(400, "channel must be 1-14 or 32-196")
    return channel


def validate_duration(value: Any) -> int:
    if isinstance(value, bool):
        raise ApiError(400, "duration_seconds must be an integer")
    try:
        duration = int(value)
    except (TypeError, ValueError):
        raise ApiError(400, "duration_seconds must be an integer") from None
    if duration < 10 or duration > 3600:
        raise ApiError(400, "duration_seconds must be between 10 and 3600")
    return duration


def validate_interface(value: Any) -> str:
    if not isinstance(value, str):
        raise ApiError(400, "interface must be a string")
    interface = value.strip()
    if not INTERFACE_RE.fullmatch(interface) or interface in (".", ".."):
        raise ApiError(400, "interface contains invalid characters")
    return interface


def validate_label(value: Any) -> str | None:
    if value is None:
        return None
    if not isinstance(value, str):
        raise ApiError(400, "label must be a string")
    label = CONTROL_CHARS_RE.sub("", value).strip()
    if not label:
        return None
    return label[:80]


@dataclass(frozen=True)
class CaptureRequest:
    bssid: str
    channel: int
    interface: str
    duration_seconds: int
    label: str | None = None


def parse_capture_request(payload: Any) -> CaptureRequest:
    if not isinstance(payload, dict):
        raise ApiError(400, "JSON object expected")
    bssid = normalize_bssid(payload.get("bssid"))
    channel = validate_channel(payload.get("channel"))
    duration = validate_duration(payload.get("duration_seconds", 300))

    raw_interface = payload.get("interface")
    if raw_interface is None:
        monitors = [item["name"] for item in list_interfaces() if item["type"] == "monitor"]
        if len(monitors) != 1:
            raise ApiError(
                400,
                "interface is required when zero or multiple monitor interfaces exist",
            )
        interface = monitors[0]
    else:
        interface = validate_interface(raw_interface)

    return CaptureRequest(
        bssid=bssid,
        channel=channel,
        interface=interface,
        duration_seconds=duration,
        label=validate_label(payload.get("label")),
    )


# ---------------------------------------------------------------------------
# Host inspection
# ---------------------------------------------------------------------------

def run_quick(command: list[str], timeout: float = 3.0) -> str:
    try:
        result = subprocess.run(
            command,
            capture_output=True,
            text=True,
            timeout=timeout,
            check=False,
        )
        return result.stdout
    except (OSError, subprocess.TimeoutExpired):
        return ""


def list_interfaces() -> list[dict[str, Any]]:
    """Return name/type/channel for interfaces, using iw when available."""
    output = run_quick(["iw", "dev"])
    interfaces: list[dict[str, Any]] = []
    current: dict[str, Any] | None = None

    for line in output.splitlines():
        stripped = line.strip()
        match = re.match(r"Interface\s+(\S+)", stripped)
        if match:
            current = {
                "name": match.group(1),
                "type": "unknown",
                "channel": None,
                "address": None,
            }
            interfaces.append(current)
            continue
        if current is None:
            continue
        match = re.match(r"type\s+(\S+)", stripped)
        if match:
            current["type"] = match.group(1)
            continue
        match = re.match(r"addr\s+(\S+)", stripped)
        if match:
            current["address"] = match.group(1)
            continue
        match = re.match(r"channel\s+(\d+)", stripped)
        if match:
            current["channel"] = int(match.group(1))

    if interfaces:
        return sorted(interfaces, key=lambda item: item["name"])

    # Fallback for a minimal chroot without iw: names only.
    for line in run_quick(["ip", "-o", "link", "show"]).splitlines():
        match = re.match(r"\d+:\s+([^:@]+)", line)
        if match:
            name = match.group(1)
            interfaces.append(
                {"name": name, "type": "unknown", "channel": None, "address": None}
            )
    return sorted(interfaces, key=lambda item: item["name"])


def interface_type(name: str) -> str:
    for item in list_interfaces():
        if item["name"] == name:
            return str(item["type"])
    return "unknown"


def tool_status() -> dict[str, bool]:
    return {name: shutil.which(name) is not None for name in TOOLS}


def build_airodump_command(
    airodump: str,
    interface: str,
    request: CaptureRequest,
    output_prefix: Path,
) -> list[str]:
    # Airodump needs the band hint when the channel is above 14.
    band = "bg" if request.channel <= 14 else "a"
    return [
        airodump,
        "--bssid",
        request.bssid,
        "--channel",
        str(request.channel),
        "--band",
        band,
        "--write",
        str(output_prefix),
        "--output-format",
        "pcap,csv",
        "--write-interval",
        "1",
        interface,
    ]


# ---------------------------------------------------------------------------
# Capture lifecycle
# ---------------------------------------------------------------------------

@dataclass
class Capture:
    id: str
    directory: Path
    request: CaptureRequest
    started_at: str
    status: str = "starting"
    stopped_at: str | None = None
    error: str | None = None
    process: subprocess.Popen | None = field(default=None, repr=False)
    timer: threading.Timer | None = field(default=None, repr=False)


class CaptureManager:
    def __init__(self, capture_dir: Path, airodump: str | None = None) -> None:
        self.capture_dir = capture_dir
        self.capture_dir.mkdir(parents=True, exist_ok=True, mode=0o700)
        self.airodump = airodump or shutil.which("airodump-ng") or "airodump-ng"
        self._lock = threading.Lock()
        self._current: Capture | None = None

    # -- public API ---------------------------------------------------------

    def capabilities(self) -> dict[str, Any]:
        interfaces = list_interfaces()
        with self._lock:
            active = self._public(self._current) if self._current else None
        return {
            "version": VERSION,
            "running_as_root": os.geteuid() == 0,
            "tools": tool_status(),
            "interfaces": interfaces,
            "monitor_interfaces": [
                item["name"] for item in interfaces if item["type"] == "monitor"
            ],
            "capture_dir": str(self.capture_dir),
            "active_capture": active,
            "authorization": (
                "Only capture networks you own or have written permission to test."
            ),
        }

    def start(self, payload: Any) -> dict[str, Any]:
        request = parse_capture_request(payload)

        with self._lock:
            current = self._current
            if current and current.process and current.process.poll() is None:
                raise ApiError(409, "a capture is already running")
            self._current = None

        if os.geteuid() != 0:
            raise ApiError(409, "the sensor must run as root (airodump-ng needs raw sockets)")

        airodump_path = shutil.which(self.airodump)
        if not airodump_path and not Path(self.airodump).is_file():
            raise ApiError(503, "airodump-ng is not installed (install aircrack-ng)")

        kind = interface_type(request.interface)
        if kind not in ("monitor", "unknown"):
            raise ApiError(
                409,
                f"interface {request.interface} is {kind}; enable monitor mode first "
                f"(for example: airmon-ng start {request.interface})",
            )

        capture_id = uuid.uuid4().hex[:12]
        directory = self.capture_dir / capture_id
        directory.mkdir(mode=0o700)
        output_prefix = directory / "capture"
        command = build_airodump_command(
            airodump_path or self.airodump, request.interface, request, output_prefix
        )

        try:
            log_file = (directory / "airodump.log").open("ab")
            try:
                process = subprocess.Popen(
                    command,
                    stdout=log_file,
                    stderr=subprocess.STDOUT,
                    stdin=subprocess.DEVNULL,
                    start_new_session=True,
                    close_fds=True,
                )
            finally:
                log_file.close()
        except OSError as error:
            shutil.rmtree(directory, ignore_errors=True)
            raise ApiError(500, f"could not start airodump-ng: {error}") from error

        capture = Capture(
            id=capture_id,
            directory=directory,
            request=request,
            started_at=utc_now(),
            status="running",
            process=process,
        )
        with self._lock:
            self._current = capture

        timer = threading.Timer(request.duration_seconds, self._auto_stop, args=(capture_id,))
        timer.daemon = True
        capture.timer = timer
        timer.start()

        self._write_metadata(capture)
        threading.Thread(target=self._watch, args=(capture,), daemon=True).start()
        return self._public(capture)

    def stop(self, capture_id: str) -> dict[str, Any]:
        with self._lock:
            capture = self._current
        if not capture or capture.id != capture_id:
            raise ApiError(409, "that capture is not running")

        if capture.timer:
            capture.timer.cancel()

        process = capture.process
        if process is None or process.poll() is not None:
            self._finish(capture, "finished" if process and process.returncode == 0 else "failed")
            return self._public(capture)

        with self._lock:
            capture.status = "stopping"

        try:
            os.killpg(os.getpgid(process.pid), signal.SIGINT)
        except (ProcessLookupError, PermissionError):
            pass

        try:
            process.wait(timeout=8)
        except subprocess.TimeoutExpired:
            try:
                os.killpg(os.getpgid(process.pid), signal.SIGTERM)
            except (ProcessLookupError, PermissionError):
                pass
            try:
                process.wait(timeout=3)
            except subprocess.TimeoutExpired:
                try:
                    os.killpg(os.getpgid(process.pid), signal.SIGKILL)
                except (ProcessLookupError, PermissionError):
                    pass
                try:
                    process.wait(timeout=3)
                except subprocess.TimeoutExpired:
                    pass

        self._finish(capture, "stopped")
        return self._public(capture)

    def stop_all(self) -> None:
        with self._lock:
            capture = self._current
        if capture:
            try:
                self.stop(capture.id)
            except ApiError:
                pass

    def list_captures(self) -> list[dict[str, Any]]:
        captures: dict[str, dict[str, Any]] = {}
        for metadata_path in self.capture_dir.glob("*/capture.json"):
            try:
                data = json.loads(metadata_path.read_text())
            except (OSError, ValueError):
                continue
            capture_id = data.get("id")
            if isinstance(capture_id, str) and CAPTURE_ID_RE.fullmatch(capture_id):
                captures[capture_id] = data

        with self._lock:
            if self._current:
                captures[self._current.id] = self._public(self._current)

        return sorted(
            captures.values(),
            key=lambda item: str(item.get("started_at", "")),
            reverse=True,
        )

    def get_capture(self, capture_id: str) -> dict[str, Any]:
        if not CAPTURE_ID_RE.fullmatch(capture_id):
            raise ApiError(404, "capture not found")
        with self._lock:
            if self._current and self._current.id == capture_id:
                return self._public(self._current)
        metadata_path = self.capture_dir / capture_id / "capture.json"
        try:
            return json.loads(metadata_path.read_text())
        except (OSError, ValueError):
            raise ApiError(404, "capture not found") from None

    def download_path(self, capture_id: str, filename: str) -> Path:
        if not CAPTURE_ID_RE.fullmatch(capture_id):
            raise ApiError(404, "capture not found")
        if not filename or Path(filename).name != filename or filename in (".", ".."):
            raise ApiError(404, "file not found")

        directory = (self.capture_dir / capture_id).resolve()
        path = (directory / filename).resolve()
        if not path.is_relative_to(directory) or not path.is_file():
            raise ApiError(404, "file not found")
        return path

    # -- internals ----------------------------------------------------------

    def _auto_stop(self, capture_id: str) -> None:
        try:
            self.stop(capture_id)
        except ApiError:
            pass

    def _watch(self, capture: Capture) -> None:
        process = capture.process
        if process is None:
            return
        code = process.wait()
        with self._lock:
            stopping = capture.status == "stopping"
        if stopping:
            return
        self._finish(
            capture,
            "finished" if code == 0 else "failed",
            None if code == 0 else f"airodump-ng exited with status {code}",
        )

    def _finish(self, capture: Capture, status: str, error: str | None = None) -> None:
        with self._lock:
            if capture.status in ("finished", "failed", "stopped"):
                return
            capture.status = status
            capture.stopped_at = utc_now()
            if error and not capture.error:
                capture.error = error
            if capture.timer:
                capture.timer.cancel()
            if self._current is capture:
                self._current = None
        self._write_metadata(capture)

    def _public(self, capture: Capture | None) -> dict[str, Any] | None:
        if capture is None:
            return None
        files: list[dict[str, Any]] = []
        try:
            entries = sorted(capture.directory.iterdir(), key=lambda path: path.name)
        except OSError:
            entries = []
        for entry in entries:
            if not entry.is_file() or entry.name in ("capture.json",) or entry.name.endswith(".tmp"):
                continue
            try:
                stat = entry.stat()
            except OSError:
                continue
            files.append(
                {
                    "name": entry.name,
                    "size": stat.st_size,
                    "modified_at": datetime.fromtimestamp(
                        stat.st_mtime, timezone.utc
                    ).isoformat(timespec="seconds").replace("+00:00", "Z"),
                }
            )
        return {
            "id": capture.id,
            "status": capture.status,
            "request": asdict(capture.request),
            "started_at": capture.started_at,
            "stopped_at": capture.stopped_at,
            "error": capture.error,
            "files": files,
        }

    def _write_metadata(self, capture: Capture) -> None:
        data = self._public(capture)
        if data is None:
            return
        temporary = capture.directory / "capture.json.tmp"
        try:
            temporary.write_text(json.dumps(data, indent=2) + "\n")
            os.replace(temporary, capture.directory / "capture.json")
        except OSError:
            pass


# ---------------------------------------------------------------------------
# HTTP API
# ---------------------------------------------------------------------------

class SensorHandler(BaseHTTPRequestHandler):
    manager: CaptureManager
    token: str
    server_version = f"WiFiAuditSensor/{VERSION}"
    protocol_version = "HTTP/1.1"

    def do_GET(self) -> None:  # noqa: N802 - http.server API
        self._handle("GET")

    def do_POST(self) -> None:  # noqa: N802 - http.server API
        self._handle("POST")

    def log_message(self, fmt: str, *args: Any) -> None:
        sys.stderr.write(f"[{utc_now()}] {self.address_string()} {self.command} {self.path}\n")

    def _handle(self, method: str) -> None:
        try:
            parts = [unquote(part) for part in urlparse(self.path).path.split("/") if part]

            if method == "GET" and parts == ["v1", "health"]:
                self._json(200, {"status": "ok"})
                return

            if not self._authorized():
                self._json(
                    401,
                    {"error": "missing or invalid bearer token"},
                    headers={"WWW-Authenticate": 'Bearer realm="wifi-audit-sensor"'},
                )
                return

            if method == "GET" and parts == ["v1", "capabilities"]:
                self._json(200, self.manager.capabilities())
                return

            if method == "GET" and parts == ["v1", "captures"]:
                self._json(200, {"captures": self.manager.list_captures()})
                return

            if method == "POST" and parts == ["v1", "captures"]:
                payload = self._read_json()
                self._json(201, self.manager.start(payload))
                return

            if len(parts) == 3 and parts[:2] == ["v1", "captures"]:
                if method == "GET":
                    self._json(200, self.manager.get_capture(parts[2]))
                    return
                raise ApiError(404, "not found")

            if len(parts) == 4 and parts[:2] == ["v1", "captures"] and parts[3] == "stop":
                if method == "POST":
                    self._json(200, self.manager.stop(parts[2]))
                    return
                raise ApiError(404, "not found")

            if (
                len(parts) == 5
                and parts[:2] == ["v1", "captures"]
                and parts[3] == "files"
            ):
                if method == "GET":
                    self._send_file(parts[2], parts[4])
                    return
                raise ApiError(404, "not found")

            raise ApiError(404, "not found")
        except ApiError as error:
            self._json(error.status, {"error": error.message})
        except (BrokenPipeError, ConnectionResetError):
            return
        except Exception:
            traceback.print_exc()
            self._json(500, {"error": "internal server error"})

    def _authorized(self) -> bool:
        header = self.headers.get("Authorization", "")
        prefix = "Bearer "
        if not header.startswith(prefix):
            return False
        return hmac.compare_digest(header[len(prefix):], self.token)

    def _read_json(self) -> Any:
        try:
            length = int(self.headers.get("Content-Length", "0") or "0")
        except ValueError:
            raise ApiError(400, "invalid Content-Length") from None
        if length <= 0:
            raise ApiError(400, "JSON body required")
        if length > MAX_BODY_BYTES:
            raise ApiError(413, "request body too large")
        raw = self.rfile.read(length)
        try:
            return json.loads(raw)
        except (UnicodeDecodeError, ValueError):
            raise ApiError(400, "invalid JSON") from None

    def _json(
        self,
        status: int,
        payload: Any,
        headers: dict[str, str] | None = None,
    ) -> None:
        body = json.dumps(payload).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        for key, value in (headers or {}).items():
            self.send_header(key, value)
        self.end_headers()
        self.wfile.write(body)

    def _send_file(self, capture_id: str, filename: str) -> None:
        path = self.manager.download_path(capture_id, filename)
        size = path.stat().st_size
        self.send_response(200)
        self.send_header("Content-Type", "application/octet-stream")
        self.send_header("Content-Length", str(size))
        self.send_header("Content-Disposition", f'attachment; filename="{quote(path.name)}"')
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        with path.open("rb") as handle:
            shutil.copyfileobj(handle, self.wfile)


def make_handler(manager: CaptureManager, token: str) -> type[SensorHandler]:
    return type(
        "BoundSensorHandler",
        (SensorHandler,),
        {"manager": manager, "token": token},
    )


# ---------------------------------------------------------------------------
# CLI
# ---------------------------------------------------------------------------

def default_token_path() -> Path:
    config_home = Path(os.environ.get("XDG_CONFIG_HOME", Path.home() / ".config"))
    return config_home / "wifi-audit-sensor" / "token"


def load_token(path: Path, explicit: str | None) -> tuple[str, bool]:
    if explicit:
        if len(explicit) < 16:
            raise SystemExit("--token must be at least 16 characters")
        return explicit, False

    try:
        path.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
    except OSError as error:
        raise SystemExit(f"could not create token directory {path.parent}: {error}") from error

    if path.exists():
        try:
            token = path.read_text().strip()
        except OSError as error:
            raise SystemExit(f"could not read token file {path}: {error}") from error
        if len(token) < 16:
            raise SystemExit(f"token file {path} is too short")
        try:
            os.chmod(path, 0o600)
        except OSError:
            pass
        return token, False

    token = secrets.token_urlsafe(32)
    try:
        descriptor = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
        with os.fdopen(descriptor, "w", encoding="utf-8") as handle:
            handle.write(token + "\n")
    except OSError as error:
        raise SystemExit(f"could not create token file {path}: {error}") from error
    return token, True


def parse_args(argv: list[str] | None = None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        description="WiFi Audit Kali sensor: fixed airodump-ng captures over HTTP."
    )
    parser.add_argument("--host", default="127.0.0.1", help="bind address (default: 127.0.0.1)")
    parser.add_argument("--port", type=int, default=8765, help="TCP port (default: 8765)")
    parser.add_argument(
        "--capture-dir",
        type=Path,
        default=Path.home() / "wifi-audit-captures",
        help="where captures are written",
    )
    parser.add_argument("--token", help="bearer token (otherwise read/create the token file)")
    parser.add_argument(
        "--token-file",
        type=Path,
        default=default_token_path(),
        help="token file path",
    )
    parser.add_argument(
        "--allow-lan",
        action="store_true",
        help="required when binding to a non-loopback address",
    )
    return parser.parse_args(argv)


def main(argv: list[str] | None = None) -> int:
    args = parse_args(argv)
    if not 1 <= args.port <= 65535:
        raise SystemExit("--port must be between 1 and 65535")

    loopback = {"127.0.0.1", "::1", "localhost"}
    if args.host not in loopback and not args.allow_lan:
        raise SystemExit(
            "refusing to bind to a non-loopback address without --allow-lan "
            "(the API is HTTP and token-protected, not TLS)"
        )

    token, created = load_token(args.token_file, args.token)
    manager = CaptureManager(args.capture_dir)

    if ":" in args.host:
        class Server(ThreadingHTTPServer):
            address_family = socket.AF_INET6
    else:
        class Server(ThreadingHTTPServer):
            daemon_threads = True
            allow_reuse_address = True

    try:
        server = Server((args.host, args.port), make_handler(manager, token))
    except OSError as error:
        raise SystemExit(f"could not bind {args.host}:{args.port}: {error}") from error

    server.daemon_threads = True

    # Serve forever in the main thread, but shut down cleanly on SIGINT or
    # SIGTERM. A background shell may start us with SIGINT ignored, so install
    # our own handlers rather than relying on KeyboardInterrupt.
    def request_stop(signum: int, frame: Any) -> None:
        threading.Thread(target=server.shutdown, daemon=True).start()

    signal.signal(signal.SIGINT, request_stop)
    signal.signal(signal.SIGTERM, request_stop)

    print(f"WiFi Audit sensor {VERSION} listening on http://{args.host}:{args.port}")
    print(f"token file: {args.token_file}" + (" (newly created)" if created else ""))
    print(f"capture dir: {args.capture_dir}")
    if args.host not in loopback:
        print("WARNING: HTTP without TLS. Use only on a trusted LAN or a VPN.", file=sys.stderr)
    print("Only capture networks you own or have written permission to test.")

    try:
        server.serve_forever()
    except KeyboardInterrupt:
        print("\nStopping...", file=sys.stderr)
    finally:
        manager.stop_all()
        server.server_close()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
