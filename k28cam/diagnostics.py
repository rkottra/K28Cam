"""Lépésenkénti kapcsolatteszt és megosztható, kitakart jelentés."""

from __future__ import annotations

import platform
import re
from collections.abc import Callable, Iterator
from dataclasses import dataclass, field

from . import __version__
from .adapters import CameraAdapter
from .errors import CameraError

SECRET_LINE = re.compile(
    r"(pass(?:word|wd)?|pwd|psk|secret|token|uid|uuid|serial|ssid|mac(?:_?addr\w*)?|(?:api|secret|private)_?key)"
    r"(\w*[\"'\]]*\s*[:=]\s*)(\"[^\"]*\"|'[^']*'|[^\s,;}]+)",
    re.IGNORECASE,
)
MAC = re.compile(r"\b(?:[0-9a-f]{2}[:-]){5}[0-9a-f]{2}\b", re.IGNORECASE)


@dataclass
class StepResult:
    step: str
    status: str  # "ok", "warning", "failed", "skipped"
    error: CameraError | None = None
    data: dict[str, object] = field(default_factory=dict)


def redact(text: str) -> str:
    text = SECRET_LINE.sub(lambda m: f"{m[1]}{m[2]}***", text)
    return MAC.sub("**:**:**:**:**:**", text)


def run(adapter: CameraAdapter, language: str) -> Iterator[StepResult]:
    """Egy nem létfontosságú lépés hibája nem állítja meg a többit."""
    first = _attempt("reach", adapter.identify, "failed")
    yield first
    if first.status == "failed":
        yield StepResult("config", "skipped")
        yield StepResult("media", "skipped")
        return
    config = _attempt("config", lambda: {"files": adapter.optional_files(language)}, "warning")
    if config.status == "ok":
        missing = [p for p, body in config.data["files"].items() if body is None]
        if missing:
            config.status = "warning"
            config.error = CameraError("optional_missing", paths=", ".join(missing))
    yield config
    yield _attempt("media", lambda: {"files": adapter.list_media()}, "failed")


def _attempt(step: str, action: Callable[[], dict], on_error: str) -> StepResult:
    try:
        return StepResult(step, "ok", data=dict(action()))
    except CameraError as exc:
        return StepResult(step, on_error, error=exc)


def report(adapter: CameraAdapter, language: str) -> str:
    """Szöveges jelentés hibajegyhez. Fájlnevet és jelszót nem tartalmaz."""
    p = adapter.profile
    lines = [
        f"k28cam {__version__}, Python {platform.python_version()}, {platform.system()} {platform.release()}",
        f"profil: {p.id}, illesztő: {p.adapter}, cím: {p.host}:{p.http_port}, időkorlát: {p.timeout} s",
        "",
    ]
    for result in run(adapter, language):
        lines.append(f"[{result.status}] {result.step}")
        if result.error:
            lines.append(f"    {result.error}")
        if result.step == "reach":
            lines += [f"    {k} = {v}" for k, v in result.data.items()]
        elif result.step == "config":
            for path, body in result.data.get("files", {}).items():
                lines.append(f"--- {path}")
                lines.append(body.strip() if body is not None else "(hiányzik)")
        elif result.step == "media" and result.status == "ok":
            lines.append(f"    felvételek száma: {len(result.data['files'])}")
    schema = getattr(adapter, "database_schema", None)
    if schema:
        lines += ["", "adatbázis:"]
        try:
            lines += [f"    {row}" for row in schema()]
        except CameraError as exc:
            lines.append(f"    {exc}")
    lines += ["", "kérések:"] + [f"    {row}" for row in adapter.log]
    return redact("\n".join(lines)) + "\n"
