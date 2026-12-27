import contextlib
import io
import json
import string
import tempfile
import unittest
from importlib import resources
from pathlib import Path

from k28cam import adapters, cli, diagnostics, network
from k28cam.errors import CameraError, NotFound, ProfileError
from k28cam.i18n import Translator, available_languages
from k28cam.profile import Profile, builtin_profiles, resolve

from .fake_camera import NET_CONFIG, PHOTO, VIDEO, FakeCamera, default_files, media_database


def adapter_for(camera, **overrides):
    profile = resolve("k28").with_overrides(host="127.0.0.1", http_port=camera.port, timeout=3.0, **overrides)
    return adapters.create(profile)


def run_cli(*argv):
    out, err = io.StringIO(), io.StringIO()
    with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
        code = cli.main(list(argv))
    return code, out.getvalue(), err.getvalue()


class ProfileTests(unittest.TestCase):
    def test_builtin_profiles_have_adapters(self):
        for profile in builtin_profiles().values():
            self.assertIn(profile.adapter, adapters.ADAPTERS)

    def test_save_and_load(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "sajat.json"
            changed = resolve("k28").with_overrides(host="10.0.0.1", http_port=80)
            changed.save(path)
            self.assertEqual(resolve(str(path)), changed)

    def test_invalid_values_are_named(self):
        base = {"id": "x", "name": "X", "adapter": "http_sqlite", "host": "1.2.3.4"}
        for extra, code in (
            ({"http_port": 0}, "profile_invalid"),
            ({"http_port": "80"}, "profile_invalid"),
            ({"timeout": -1}, "profile_invalid"),
            ({"tipo": 1}, "profile_unknown_field"),
            ({"host": ""}, "profile_missing"),
        ):
            with self.subTest(extra), self.assertRaises(ProfileError) as caught:
                Profile.from_dict({**base, **extra})
            self.assertEqual(caught.exception.code, code)


class ConnectionTests(unittest.TestCase):
    def test_missing_language_file_is_not_fatal(self):
        for status in (404, 200):  # Van kamera, amelyik 200-as kóddal jelzi a hiányt.
            with self.subTest(status), FakeCamera(missing_status=status) as camera:
                results = {r.step: r for r in diagnostics.run(adapter_for(camera), "hu")}
                self.assertEqual(results["config"].status, "warning")
                self.assertIn("zh-HG.xml", results["config"].error.details["paths"])
                self.assertEqual(results["media"].status, "ok")

    def test_retries_after_dropped_connection(self):
        with FakeCamera(fail_first=1) as camera:
            self.assertEqual(adapter_for(camera).identify()["version"], "v0-teszt")

    def test_other_device_is_recognised(self):
        with FakeCamera({"/usr/share/app/sdv/build_info.lua": b"<html>router</html>"}) as camera:
            with self.assertRaises(CameraError) as caught:
                adapter_for(camera).identify()
            self.assertEqual(caught.exception.code, "not_a_camera")

    def test_refused_port(self):
        with FakeCamera() as camera:
            port = camera.port
        profile = resolve("k28").with_overrides(host="127.0.0.1", http_port=port, retries=0)
        with self.assertRaises(CameraError) as caught:
            adapters.create(profile).identify()
        self.assertIn(caught.exception.code, ("refused", "timeout"))

    def test_changing_requests_are_blocked(self):
        with FakeCamera() as camera:
            http = adapter_for(camera).http
            for path in ("/api/setdeviceinfo/?custom=1", "/API/SET", "/x?cmd=1"):
                with self.subTest(path), self.assertRaises(CameraError) as caught:
                    http.get(path)
                self.assertEqual(caught.exception.code, "read_only")
            self.assertEqual(camera.requests, [])


class MediaTests(unittest.TestCase):
    def test_newest_first(self):
        with FakeCamera() as camera:
            items = adapter_for(camera).list_media()
        self.assertEqual([(i.path, i.kind) for i in items], [(PHOTO, "photo"), (VIDEO, "video")])

    def test_path_column_by_name_or_number(self):
        with FakeCamera() as camera:
            for column in ("file", 2):
                options = {**resolve("k28").options, "path_column": column}
                self.assertEqual(len(adapter_for(camera, options=options).list_media()), 2)
            for column in ("nincs", 9, -1):
                options = {**resolve("k28").options, "path_column": column}
                with self.subTest(column), self.assertRaises(CameraError) as caught:
                    adapter_for(camera, options=options).list_media()
                self.assertEqual(caught.exception.code, "bad_column")

    def test_second_database_path(self):
        files = default_files()
        files["/tmp/.data/sqlite/sunxi.db"] = files.pop("/tmp/data/.data/sqlite/sunxi.db")
        with FakeCamera(files) as camera:
            self.assertEqual(len(adapter_for(camera).list_media()), 2)

    def test_unknown_table_is_listed(self):
        files = default_files()
        files["/tmp/data/.data/sqlite/sunxi.db"] = media_database(table="Masik")
        with FakeCamera(files) as camera, self.assertRaises(CameraError) as caught:
            adapter_for(camera).list_media()
        self.assertEqual(caught.exception.code, "no_media_table")
        self.assertIn("Masik", caught.exception.details["tables"])

    def test_damaged_database(self):
        files = default_files()
        files["/tmp/data/.data/sqlite/sunxi.db"] = b"SQLite format 3\x00" + b"x" * 3000
        with FakeCamera(files) as camera, self.assertRaises(CameraError) as caught:
            adapter_for(camera).list_media()
        self.assertEqual(caught.exception.code, "bad_database")

    def test_download_with_single_slash(self):
        files = default_files()
        files["/file/media" + PHOTO] = files.pop("/file/media/" + PHOTO)
        with FakeCamera(files) as camera, tempfile.TemporaryDirectory() as folder:
            adapter = adapter_for(camera)
            target = Path(folder) / "a.jpg"
            adapter.download(adapter.list_media()[0], target)
            self.assertEqual(target.read_bytes(), files["/file/media" + PHOTO])

    def test_broken_download_leaves_no_file(self):
        with FakeCamera(truncate=True) as camera, tempfile.TemporaryDirectory() as folder:
            adapter = adapter_for(camera)
            item = adapter.list_media()[0]
            with self.assertRaises(CameraError) as caught:
                adapter.download(item, Path(folder) / "a.jpg")
            self.assertIn(caught.exception.code, ("incomplete", "interrupted"))
            self.assertEqual(list(Path(folder).iterdir()), [])


class NetworkTests(unittest.TestCase):
    def test_binds_to_the_camera_network(self):
        addresses = ["192.168.1.20", "192.168.10.101"]
        self.assertEqual(network.matching_local_address("192.168.10.1", addresses), "192.168.10.101")
        self.assertEqual(network.matching_local_address("10.1.1.1", addresses), "")

    def test_same_range_twice_is_left_to_the_user(self):
        self.assertEqual(network.matching_local_address("192.168.10.1", ["192.168.10.5", "192.168.10.9"]), "")

    def test_candidates_include_guess_from_own_address(self):
        found = network.candidates(resolve("k28"), [], ["192.168.77.100"])
        self.assertEqual([(p.host, p.bind_address) for p in found],
                         [("192.168.10.1", ""), ("192.168.77.1", "192.168.77.100")])

    def test_discover_skips_silent_addresses(self):
        def identify(profile):
            if profile.host != "192.168.77.1":
                raise CameraError("timeout")

        options = network.candidates(resolve("k28"), [], ["192.168.77.100"])
        self.assertEqual(network.discover(options, identify).host, "192.168.77.1")


class LanguageTests(unittest.TestCase):
    def tables(self):
        folder = resources.files("k28cam") / "locales"
        return {n: json.loads((folder / f"{n}.json").read_text(encoding="utf-8")) for n in available_languages()}

    def test_hungarian_and_english_are_complete(self):
        tables = self.tables()
        self.assertEqual(set(tables["hu"]), set(tables["en"]))

    def test_every_language_uses_known_keys_and_fields(self):
        # Egy új nyelv lehet hiányos: ami nincs lefordítva, angolul jelenik meg.
        def fields(text):
            return {name for _, name, _, _ in string.Formatter().parse(text) if name}

        tables = self.tables()
        for name, table in tables.items():
            for key, text in table.items():
                with self.subTest(language=name, key=key):
                    self.assertIn(key, tables["en"])
                    self.assertLessEqual(fields(text), fields(tables["en"][key]))

    def test_partial_translation_falls_back_per_text(self):
        t = Translator("hu")
        t._chain[0] = {"ui.hint": "Teendő:"}
        self.assertEqual((t("ui.hint"), t("ui.cancelled")), ("Teendő:", "Cancelled."))

    def test_unknown_language_falls_back(self):
        t = Translator("xx")
        self.assertEqual(t("ui.cancelled"), "Cancelled.")
        self.assertEqual(t("nincs.ilyen"), "nincs.ilyen")

    def test_every_error_code_has_text(self):
        import re
        known = self.tables()["en"]
        for source in Path(cli.__file__).parent.rglob("*.py"):
            text = source.read_text(encoding="utf-8")
            for code in re.findall(r'(?:Error|NotFound)\(\s*"([a-z_]+)"', text):
                self.assertIn("error." + code, known, source.name)


class ReportTests(unittest.TestCase):
    def test_secrets_are_masked(self):
        text = diagnostics.redact(NET_CONFIG.decode() + 'ssid: K28 CAM-1234\n"wifi_pwd": "abc 123"\npassword=x')
        for secret in ("nagyontitkos", "aa:bb", "abc 123", "=x"):
            self.assertNotIn(secret, text)
        self.assertIn('producttype = "TESZT"', text)

    def test_report_has_schema_but_no_file_names(self):
        with FakeCamera() as camera:
            text = diagnostics.report(adapter_for(camera), "hu")
        self.assertIn("MediaFile100(id, group_id, file, mode, type, time)", text)
        self.assertIn('key="ml_record"', text)
        self.assertNotIn("IMG_0002", text)
        self.assertNotIn("nagyontitkos", text)


class CommandTests(unittest.TestCase):
    def device(self, camera):
        return ["--host", "127.0.0.1", "--port", str(camera.port), "--lang", "hu"]

    def test_test_list_and_download(self):
        with FakeCamera() as camera, tempfile.TemporaryDirectory() as folder:
            code, out, err = run_cli("test", *self.device(camera))
            self.assertEqual(code, 0, err)
            self.assertIn("A kamera használható", out)
            self.assertIn("zh-HG.xml", err)
            code, out, _ = run_cli("list", *self.device(camera))
            self.assertIn("IMG_0002.jpg", out)
            args = ["download", "--latest", "1", "-o", folder, *self.device(camera)]
            self.assertEqual(run_cli(*args)[0], 0)
            self.assertTrue((Path(folder) / "IMG_0002.jpg").is_file())
            self.assertIn("kihagyva", run_cli(*args)[1])

    def test_help_is_translated(self):
        for language, text in (("hu", "felvételek letöltése"), ("en", "download recordings")):
            out = io.StringIO()
            with contextlib.redirect_stdout(out), self.assertRaises(SystemExit):
                cli.main(["--lang", language, "--help"])
            self.assertIn(text, out.getvalue())

    def test_unknown_profile_is_explained(self):
        code, _, err = run_cli("test", "-p", "nincs", "--lang", "hu")
        self.assertEqual(code, 1)
        self.assertIn("Beépített profilok: k28", err)

    def test_names_cannot_leave_the_folder(self):
        self.assertEqual(cli._safe_name("..\\..\\a.jpg"), "_.._a.jpg")
        with self.assertRaises(CameraError):
            cli._safe_name("..")


if __name__ == "__main__":
    unittest.main()
