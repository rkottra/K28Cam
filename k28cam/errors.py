"""Hibák, amelyek megmondják, melyik lépés akadt el és miért."""

from __future__ import annotations


class CameraError(Exception):
    """Lefordítható hiba.

    `code` a szöveg kulcsa a locales/*.json fájlokban (error.<code> és
    hint.<code>), `details` a behelyettesíthető technikai adat.
    """

    def __init__(self, code: str, **details: object) -> None:
        self.code = code
        self.details = details
        super().__init__(f"{code}: {details}" if details else code)


class ProfileError(CameraError):
    """Hibás vagy hiányos eszközprofil."""


class NotFound(CameraError):
    """A kamera válaszolt, de a kért fájl nincs meg rajta."""
