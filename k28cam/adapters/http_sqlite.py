"""HTTP-n elérhető fájlokat és SQLite-fájllistát adó kamerák."""

from __future__ import annotations

import re
import sqlite3
import tempfile
from contextlib import closing
from pathlib import Path

from ..errors import CameraError, NotFound
from ..http_client import ReadOnlyHttp
from ..profile import Profile
from .base import CameraAdapter, MediaFile

PHOTO_SUFFIXES = (".jpg", ".jpeg", ".dng", ".raw", ".png")


def _quote_identifier(name: str) -> str:
    return '"' + name.replace('"', '""') + '"'


def _column_index(column: object, columns: list[str]) -> int | None:
    """Az oszlop megadható névvel vagy nullától számolt sorszámmal."""
    if isinstance(column, str):
        return columns.index(column) if column in columns else None
    if isinstance(column, int) and not isinstance(column, bool) and 0 <= column < len(columns):
        return column
    return None


class HttpSqliteAdapter(CameraAdapter):
    def __init__(self, profile: Profile) -> None:
        super().__init__(profile)
        self.http = ReadOnlyHttp(profile)
        self.options = profile.options

    @property
    def log(self) -> list[str]:
        return self.http.log

    def identify(self) -> dict[str, str]:
        path = self._option("identity_path", str)
        text = self.http.get(path).decode("utf-8", "replace")
        found = dict(re.findall(r'^\s*(version|build_time)\s*=\s*"([^"]*)"', text, re.MULTILINE))
        if not found:
            raise CameraError("not_a_camera", host=self.profile.host, path=path)
        return found

    def optional_files(self, language: str) -> dict[str, str | None]:
        paths = list(self.options.get("info_paths", []))
        template = self.options.get("language_path")
        codes = self.options.get("language_codes", {})
        if template:
            for lang in dict.fromkeys((language, "en")):
                if lang in codes:
                    paths.append(template.format(code=codes[lang]))
        result: dict[str, str | None] = {}
        for path in paths:
            try:
                result[path] = self.http.get(path).decode("utf-8", "replace")
            except NotFound:
                result[path] = None
        return result

    def database(self) -> tuple[str, bytes]:
        paths = self._option("database_paths", list)
        for path in paths:
            try:
                data = self.http.get(path)
            except NotFound:
                continue
            if data.startswith(b"SQLite format 3\x00"):
                return path, data
        raise CameraError("no_database", paths=", ".join(paths))

    def database_schema(self) -> list[str]:
        """Táblák és oszlopok nevei, a felvételek adatai nélkül."""
        with self._opened() as db:
            return [f"{table}({', '.join(cols)})" for table, cols in self._tables(db).items()]

    def list_media(self) -> list[MediaFile]:
        wanted = self._option("media_tables", list)
        column = self.options.get("path_column", 2)
        items: dict[str, MediaFile] = {}
        with self._opened() as db:
            tables = self._tables(db)
            present = [t for t in wanted if t in tables]
            if not present:
                raise CameraError("no_media_table", tables=", ".join(tables) or "-")
            for table in present:
                columns = tables[table]
                index = _column_index(column, columns)
                if index is None:
                    raise CameraError("bad_column", table=table, column=column, columns=", ".join(columns))
                order = ' ORDER BY "id" DESC' if "id" in columns else ""
                for row in db.execute(f"SELECT * FROM {_quote_identifier(table)}{order}"):
                    path = row[index]
                    if not isinstance(path, str) or not path.strip():
                        continue
                    record = dict(zip(columns, row))
                    size = record.get("size")
                    items.setdefault(path, MediaFile(
                        path=path,
                        kind="photo" if path.lower().endswith(PHOTO_SUFFIXES) else "video",
                        size=size if isinstance(size, int) and size > 0 else None,
                        created=str(record.get("createtime") or ""),
                    ))
        return list(items.values())

    def download(self, item: MediaFile, target: Path, progress=None) -> int:
        tried = []
        for prefix in self.options.get("media_prefixes", ["/"]):
            # Az eszköz útvonala gyakran perjellel kezdődik, ezért mindkét forma szóba jöhet.
            for path in dict.fromkeys((prefix + item.path, prefix + item.path.lstrip("/"))):
                try:
                    return self.http.download(path, target, progress)
                except NotFound:
                    tried.append(path)
        raise NotFound("media_not_found", name=item.name, paths=", ".join(tried))

    def _option(self, name: str, kind: type):
        value = self.options.get(name)
        if not isinstance(value, kind) or not value:
            raise CameraError("option_missing", name=name)
        return value

    @staticmethod
    def _tables(db: sqlite3.Connection) -> dict[str, list[str]]:
        names = [r[0] for r in db.execute("SELECT name FROM sqlite_master WHERE type='table' ORDER BY name")]
        return {n: [c[1] for c in db.execute(f"PRAGMA table_info({_quote_identifier(n)})")] for n in names}

    def _opened(self):
        return _DownloadedDatabase(self.database()[1])


class _DownloadedDatabase:
    """A letöltött adatbázis ideiglenes, csak olvasható másolata."""

    def __init__(self, data: bytes) -> None:
        self._data = data

    def __enter__(self) -> sqlite3.Connection:
        self._folder = tempfile.TemporaryDirectory(prefix="k28cam-", ignore_cleanup_errors=True)
        file = Path(self._folder.name) / "media.sqlite"
        file.write_bytes(self._data)
        self._db = sqlite3.connect(f"{file.as_uri()}?mode=ro&immutable=1", uri=True)
        return self._db

    def __exit__(self, exc_type, exc, tb) -> bool:
        with closing(self._db):
            pass
        self._folder.cleanup()
        if isinstance(exc, sqlite3.Error):
            raise CameraError("bad_database", reason=str(exc)) from exc
        return False
