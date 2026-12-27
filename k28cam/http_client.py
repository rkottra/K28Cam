"""Csak olvasó HTTP-kliens.

A http.client közvetlen kapcsolatot nyit, a rendszer proxyját nem használja,
és szükség esetén megadott helyi IP-címhez köti a forgalmat. Így több élő
hálózat mellett is a kamera wifijén marad.
"""

from __future__ import annotations

import errno
import http.client
import socket
import time
from pathlib import Path
from urllib.parse import quote

from .errors import CameraError, NotFound
from .profile import Profile

# Ezeken az utakon a kamera állapota is megváltozhat, GET kéréssel is.
FORBIDDEN = ("/api/set", "cmd=")
MAX_IN_MEMORY = 64 * 1024 * 1024
CHUNK = 64 * 1024


class ReadOnlyHttp:
    def __init__(self, profile: Profile) -> None:
        self.profile = profile
        self.log: list[str] = []

    def get(self, path: str) -> bytes:
        response, connection = self._open(path)
        try:
            body = response.read(MAX_IN_MEMORY + 1)
        except (OSError, http.client.HTTPException) as exc:
            raise CameraError("interrupted", path=path, reason=str(exc)) from exc
        finally:
            connection.close()
        if len(body) > MAX_IN_MEMORY:
            raise CameraError("too_large", path=path)
        if _looks_missing(body):
            raise NotFound("not_found", path=path, status=404)
        return body

    def download(self, path: str, target: Path, progress=None) -> int:
        """Fájlba tölt. Félbeszakadt letöltésből nem marad hibás fájl."""
        response, connection = self._open(path)
        part = target.with_name(target.name + ".part")
        expected = response.length
        size = 0
        try:
            with part.open("wb") as out:
                while chunk := response.read(CHUNK):
                    if size == 0 and len(chunk) < 512 and _looks_missing(chunk):
                        raise NotFound("not_found", path=path, status=404)
                    out.write(chunk)
                    size += len(chunk)
                    if progress:
                        progress(size, expected)
            if expected is not None and size != expected:
                raise CameraError("incomplete", path=path, received=size, expected=expected)
            part.replace(target)
            return size
        except (OSError, http.client.HTTPException) as exc:
            raise CameraError("interrupted", path=path, reason=str(exc)) from exc
        finally:
            connection.close()
            part.unlink(missing_ok=True)

    def _open(self, path: str):
        lowered = path.lower()
        if any(token in lowered for token in FORBIDDEN):
            raise CameraError("read_only", path=path)
        attempts = self.profile.retries + 1
        for attempt in range(1, attempts + 1):
            try:
                return self._request(path)
            except NotFound:
                raise
            except CameraError as exc:
                if attempt == attempts or exc.code in ("bind_failed", "http_status"):
                    raise
                time.sleep(min(0.3 * attempt, 1.0))
        raise AssertionError("elérhetetlen")

    def _request(self, path: str):
        p = self.profile
        source = (p.bind_address, 0) if p.bind_address else None
        connection = http.client.HTTPConnection(
            p.host, p.http_port, timeout=p.timeout, source_address=source
        )
        where = {"host": p.host, "port": p.http_port, "path": path}
        started = time.monotonic()
        try:
            connection.request("GET", quote(path, safe="/%?=&:@+,;~"), headers={"Connection": "close"})
            response = connection.getresponse()
        except (OSError, http.client.HTTPException) as exc:
            connection.close()
            code = _classify(exc)
            self._note(path, code, started)
            raise CameraError(code, reason=str(exc) or type(exc).__name__,
                              timeout=p.timeout, bind=p.bind_address, **where) from exc
        self._note(path, response.status, started)
        if response.status == 404:
            connection.close()
            raise NotFound("not_found", path=path, status=404)
        if response.status != 200:
            connection.close()
            raise CameraError("http_status", status=response.status, **where)
        return response, connection

    def _note(self, path: str, result: object, started: float) -> None:
        ms = round((time.monotonic() - started) * 1000)
        self.log.append(f"GET {self.profile.host}:{self.profile.http_port}{path} -> {result} ({ms} ms)")


def _looks_missing(body: bytes) -> bool:
    """Egyes kamerák 200-as kóddal, szövegben jelzik a hiányzó fájlt."""
    return len(body) < 512 and body.lstrip().lower().startswith(b"error 404")


def _classify(exc: Exception) -> str:
    if isinstance(exc, (TimeoutError, socket.timeout)):
        return "timeout"
    if isinstance(exc, ConnectionRefusedError):
        return "refused"
    if isinstance(exc, socket.gaierror):
        return "bad_host"
    if isinstance(exc, OSError):
        if exc.errno == errno.EADDRNOTAVAIL or getattr(exc, "winerror", None) == 10049:
            return "bind_failed"
        if exc.errno in (errno.ENETUNREACH, errno.EHOSTUNREACH):
            return "unreachable"
    return "interrupted"
