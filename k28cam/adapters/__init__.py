"""Illesztőmodulok. Új kameracsalád új modulként és egy sorral kerül be."""

from __future__ import annotations

from ..errors import ProfileError
from ..profile import Profile
from .base import CameraAdapter, MediaFile
from .http_sqlite import HttpSqliteAdapter

ADAPTERS: dict[str, type[CameraAdapter]] = {
    "http_sqlite": HttpSqliteAdapter,
}


def create(profile: Profile) -> CameraAdapter:
    try:
        return ADAPTERS[profile.adapter](profile)
    except KeyError:
        raise ProfileError("adapter_unknown", name=profile.adapter, known=", ".join(ADAPTERS)) from None


__all__ = ["ADAPTERS", "CameraAdapter", "MediaFile", "create"]
