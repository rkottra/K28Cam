"""Az a felület, amelyet minden kameracsaládnak meg kell valósítania."""

from __future__ import annotations

from abc import ABC, abstractmethod
from dataclasses import dataclass
from pathlib import Path, PurePosixPath

from ..profile import Profile


@dataclass(frozen=True)
class MediaFile:
    path: str
    kind: str  # "photo" vagy "video"
    size: int | None = None
    created: str = ""

    @property
    def name(self) -> str:
        return PurePosixPath(self.path.replace("\\", "/")).name


class CameraAdapter(ABC):
    def __init__(self, profile: Profile) -> None:
        self.profile = profile

    @abstractmethod
    def identify(self) -> dict[str, str]:
        """Ellenőrzi, hogy kamera válaszol-e. Az eszköz adatait adja vissza."""

    @abstractmethod
    def optional_files(self, language: str) -> dict[str, str | None]:
        """Hasznos, de nem kötelező fájlok. None, ha az adott fájl hiányzik."""

    @abstractmethod
    def list_media(self) -> list[MediaFile]:
        """Felvételek, a legújabb elöl."""

    @abstractmethod
    def download(self, item: MediaFile, target: Path, progress=None) -> int:
        """Letölti a felvételt, és a bájtok számát adja vissza."""

    @property
    @abstractmethod
    def log(self) -> list[str]:
        """A kérések technikai naplója."""
