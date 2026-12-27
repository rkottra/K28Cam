"""Eszközprofil: minden eszközfüggő érték itt van, nem a kódban."""

from __future__ import annotations

import json
from dataclasses import asdict, dataclass, field, fields, replace
from importlib import resources
from pathlib import Path

from .errors import ProfileError


@dataclass(frozen=True)
class Profile:
    id: str
    name: str
    adapter: str
    host: str
    http_port: int = 80
    timeout: float = 5.0
    retries: int = 2
    wifi_name_prefix: str = ""
    # A kapcsolathoz használt helyi IP-cím. Üresen az operációs rendszer választ.
    bind_address: str = ""
    # Az illesztőmodul saját beállításai, például a fájlok útvonalai.
    options: dict[str, object] = field(default_factory=dict)

    def __post_init__(self) -> None:
        for name in ("id", "adapter", "host"):
            value = getattr(self, name)
            if not isinstance(value, str) or not value.strip():
                raise ProfileError("profile_missing", field=name)
        if isinstance(self.http_port, bool) or not isinstance(self.http_port, int):
            raise ProfileError("profile_invalid", field="http_port", value=self.http_port)
        if not 1 <= self.http_port <= 65535:
            raise ProfileError("profile_invalid", field="http_port", value=self.http_port)
        if not isinstance(self.timeout, (int, float)) or not 0 < self.timeout <= 120:
            raise ProfileError("profile_invalid", field="timeout", value=self.timeout)
        if not isinstance(self.retries, int) or not 0 <= self.retries <= 10:
            raise ProfileError("profile_invalid", field="retries", value=self.retries)
        if not isinstance(self.options, dict):
            raise ProfileError("profile_invalid", field="options", value=self.options)

    @classmethod
    def from_dict(cls, data: object) -> "Profile":
        if not isinstance(data, dict):
            raise ProfileError("profile_unreadable", path="-", reason="nem JSON-objektum")
        known = {f.name for f in fields(cls)}
        unknown = sorted(set(data) - known)
        if unknown:
            raise ProfileError("profile_unknown_field", field=", ".join(unknown))
        for name in ("id", "name", "adapter", "host"):
            if name not in data:
                raise ProfileError("profile_missing", field=name)
        return cls(**data)

    @classmethod
    def load(cls, path: str | Path) -> "Profile":
        try:
            data = json.loads(Path(path).read_text(encoding="utf-8-sig"))
        except (OSError, ValueError) as exc:
            raise ProfileError("profile_unreadable", path=str(path), reason=str(exc)) from exc
        return cls.from_dict(data)

    def save(self, path: str | Path) -> None:
        text = json.dumps(asdict(self), ensure_ascii=False, indent=2) + "\n"
        Path(path).write_text(text, encoding="utf-8")

    def with_overrides(self, **values: object) -> "Profile":
        """Csatlakozás előtti pontosítás. A None azt jelenti: marad az eredeti."""
        return replace(self, **{k: v for k, v in values.items() if v is not None})


def builtin_profiles() -> dict[str, Profile]:
    folder = resources.files("k28cam") / "profiles"
    found = {}
    for entry in sorted(folder.iterdir(), key=lambda p: p.name):
        if entry.name.endswith(".json"):
            profile = Profile.from_dict(json.loads(entry.read_text(encoding="utf-8")))
            found[profile.id] = profile
    return found


def resolve(name_or_path: str) -> Profile:
    """Beépített profil azonosítója vagy egy JSON-fájl útvonala."""
    builtin = builtin_profiles()
    if name_or_path in builtin:
        return builtin[name_or_path]
    if Path(name_or_path).is_file():
        return Profile.load(name_or_path)
    raise ProfileError("profile_not_found", name=name_or_path, known=", ".join(builtin))
