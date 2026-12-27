"""Feliratok. Hiányzó fordítás soha nem okozhat hibát.

Sorrend: kért nyelv, angol, végül maga a kulcs.
"""

from __future__ import annotations

import json
import locale
import os
from importlib import resources

FALLBACK = "en"


def available_languages() -> list[str]:
    folder = resources.files("k28cam") / "locales"
    return sorted(p.name[:-5] for p in folder.iterdir() if p.name.endswith(".json"))


def _load(language: str) -> dict[str, str]:
    try:
        path = resources.files("k28cam") / "locales" / f"{language}.json"
        return json.loads(path.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return {}


def system_language() -> str:
    raw = os.environ.get("K28CAM_LANG") or os.environ.get("LC_ALL") or os.environ.get("LANG")
    if not raw:
        try:
            raw = locale.getlocale()[0]
        except ValueError:
            raw = None
    code = (raw or FALLBACK).replace("-", "_").split("_")[0].lower()
    # A Windows a nyelv nevét adja vissza, nem a kódját.
    return {"hungarian": "hu", "english": "en"}.get(code, code)


class Translator:
    def __init__(self, language: str | None = None) -> None:
        self.language = (language or system_language()).lower()
        self._chain = [_load(self.language), _load(FALLBACK)]

    def __call__(self, key: str, **values: object) -> str:
        for table in self._chain:
            text = table.get(key)
            if text is not None:
                try:
                    return text.format(**values)
                except (KeyError, IndexError, ValueError):
                    return text
        return key

    def has(self, key: str) -> bool:
        return any(key in table for table in self._chain)
