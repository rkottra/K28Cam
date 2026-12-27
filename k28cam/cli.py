"""Parancssori felület."""

from __future__ import annotations

import argparse
import re
import sys
from pathlib import Path

from . import __version__, adapters, diagnostics, network
from .errors import CameraError
from .i18n import Translator, available_languages
from .profile import Profile, builtin_profiles, resolve

MARKS = {"ok": "[OK]", "warning": "[!]", "failed": "[X]", "skipped": "[-]"}


def _parser(t: Translator) -> argparse.ArgumentParser:
    common = argparse.ArgumentParser(add_help=False)
    common.add_argument("--lang", help=t("help.lang", languages=", ".join(available_languages())))
    common.add_argument("--details", action="store_true", help=t("help.details"))

    device = argparse.ArgumentParser(add_help=False)
    device.add_argument("-p", "--profile", default="k28", help=t("help.profile"))
    device.add_argument("--host", help=t("help.host"))
    device.add_argument("--port", type=int, help=t("help.port"))
    device.add_argument("--timeout", type=float, help=t("help.timeout"))
    device.add_argument("--bind", help=t("help.bind"))

    parser = argparse.ArgumentParser(prog="k28cam", description=t("help.about"))
    parser.add_argument("--lang", help=t("help.lang", languages=", ".join(available_languages())))
    parser.add_argument("--version", action="version", version=__version__)
    sub = parser.add_subparsers(dest="command", required=True)
    sub.add_parser("profiles", parents=[common], help=t("help.profiles"))
    export = sub.add_parser("export", parents=[common, device], help=t("help.export"))
    export.add_argument("file", type=Path)
    sub.add_parser("discover", parents=[common, device], help=t("help.discover"))
    sub.add_parser("test", parents=[common, device], help=t("help.test"))
    rep = sub.add_parser("report", parents=[common, device], help=t("help.report"))
    rep.add_argument("file", type=Path, nargs="?", default=Path("k28cam-report.txt"))
    sub.add_parser("list", parents=[common, device], help=t("help.list"))
    get = sub.add_parser("download", parents=[common, device], help=t("help.download"))
    get.add_argument("names", nargs="*", help=t("help.names"))
    get.add_argument("--latest", type=int, metavar="N", help=t("help.latest"))
    get.add_argument("-o", "--output", type=Path, default=Path("downloads"))
    get.add_argument("--overwrite", action="store_true", help=t("help.overwrite"))
    return parser


def main(argv: list[str] | None = None) -> int:
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, "reconfigure"):
            stream.reconfigure(errors="replace")
    # A súgó is a kért nyelven jelenik meg, ezért a nyelvet előbb olvassuk ki.
    first = argparse.ArgumentParser(add_help=False, allow_abbrev=False)
    first.add_argument("--lang")
    t = Translator(first.parse_known_args(argv)[0].lang)
    args = _parser(t).parse_args(argv)
    try:
        return COMMANDS[args.command](args, t)
    except CameraError as exc:
        _print_error(exc, t, args.details)
        return 1
    except KeyboardInterrupt:
        print(t("ui.cancelled"), file=sys.stderr)
        return 130


def _print_error(exc: CameraError, t: Translator, details: bool, indent: str = "") -> None:
    print(f"{indent}{t('error.' + exc.code, **exc.details)}", file=sys.stderr)
    if t.has("hint." + exc.code):
        print(f"{indent}{t('ui.hint')} {t('hint.' + exc.code, **exc.details)}", file=sys.stderr)
    if details:
        for key, value in exc.details.items():
            print(f"{indent}  {key} = {value}", file=sys.stderr)


def _profile(args) -> Profile:
    base = resolve(args.profile)
    chosen = base.with_overrides(
        host=args.host, http_port=args.port, timeout=args.timeout, bind_address=args.bind
    )
    if not chosen.bind_address:
        # Több élő hálózatnál a kamerával azonos hálózatban lévő címet használjuk.
        chosen = chosen.with_overrides(
            bind_address=network.matching_local_address(chosen.host, network.local_addresses())
        )
    return chosen


def _profiles(args, t) -> int:
    for p in builtin_profiles().values():
        print(f"{p.id:12} {p.name}  ({p.host}:{p.http_port}, {p.adapter})")
    return 0


def _export(args, t) -> int:
    if args.file.exists():
        raise CameraError("file_exists", path=args.file)
    # A saját gép címe nem való a profilba, csak ha a felhasználó megadta.
    _profile(args).with_overrides(bind_address=args.bind or "").save(args.file)
    print(t("ui.saved", path=args.file))
    return 0


def _discover(args, t) -> int:
    base = resolve(args.profile).with_overrides(
        host=args.host, http_port=args.port, timeout=args.timeout, bind_address=args.bind
    )
    others = [p for p in builtin_profiles().values() if p.id != base.id]
    options = network.candidates(base, others, network.local_addresses())
    print(t("ui.searching", hosts=", ".join(p.host for p in options)))
    found = network.discover(options, lambda p: adapters.create(p).identify())
    print(t("ui.found", host=found.host, port=found.http_port))
    if found.host != base.host:
        print(t("ui.found_other", host=found.host, expected=base.host))
    return 0


def _test(args, t) -> int:
    profile = _profile(args)
    print(t("ui.testing", name=profile.name, host=profile.host, port=profile.http_port))
    adapter = adapters.create(profile)
    failed = False
    for result in diagnostics.run(adapter, t.language):
        print(f"{MARKS[result.status]:5}{t('step.' + result.step)}", flush=True)
        if result.error:
            _print_error(result.error, t, args.details, indent="     ")
        if result.step == "reach" and result.data:
            print("     " + ", ".join(f"{k}: {v}" for k, v in result.data.items()))
        if result.step == "media" and result.status == "ok":
            print("     " + t("ui.count", count=len(result.data["files"])))
        failed |= result.status == "failed"
    if args.details:
        print("\n".join(adapter.log))
    print(t("ui.test_failed" if failed else "ui.test_ok"))
    return 1 if failed else 0


def _report(args, t) -> int:
    if args.file.exists():
        raise CameraError("file_exists", path=args.file)
    args.file.write_text(diagnostics.report(adapters.create(_profile(args)), t.language), encoding="utf-8")
    print(t("ui.report_saved", path=args.file))
    return 0


def _list(args, t) -> int:
    items = adapters.create(_profile(args)).list_media()
    for item in items:
        size = f"{item.size / 1_000_000:.1f} MB" if item.size else ""
        print(f"{t('kind.' + item.kind):8} {item.name:32} {size:>10}  {item.created}".rstrip())
    print(t("ui.count", count=len(items)))
    return 0


def _safe_name(name: str) -> str:
    """A kamera által küldött név nem léphet ki a célmappából."""
    cleaned = re.sub(r'[\x00-\x1f<>:"/\\|?*]', "_", name).strip(" .")
    if not cleaned:
        raise CameraError("bad_name", name=name)
    return cleaned


def _download(args, t) -> int:
    if not args.names and not args.latest:
        raise CameraError("nothing_selected")
    adapter = adapters.create(_profile(args))
    items = adapter.list_media()
    chosen = items[: args.latest] if args.latest else []
    by_name = {item.name: item for item in items}
    for name in args.names:
        if name not in by_name:
            raise CameraError("name_unknown", name=name)
        chosen.append(by_name[name])
    args.output.mkdir(parents=True, exist_ok=True)
    failures = 0
    for item in dict.fromkeys(chosen):
        target = args.output / _safe_name(item.name)
        if target.exists() and not args.overwrite:
            print(t("ui.skipped", path=target))
            continue
        try:
            size = adapter.download(item, target)
            print(t("ui.downloaded", path=target, size=f"{size / 1_000_000:.1f}"))
        except CameraError as exc:
            failures += 1
            _print_error(exc, t, args.details)
    return 1 if failures else 0


COMMANDS = {
    "profiles": _profiles,
    "export": _export,
    "discover": _discover,
    "test": _test,
    "report": _report,
    "list": _list,
    "download": _download,
}
