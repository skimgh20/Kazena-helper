"""자동 업데이트 단위 테스트 — 네트워크 없이 가능한 범위 전부."""

import hashlib
import io
import json
import os
import tempfile
import unittest
import urllib.error

import os as _os
import sys as _sys

_sys.path.insert(0, _os.path.dirname(_os.path.dirname(_os.path.abspath(__file__))))

from kazena_helper import updater


def payload(tag="v0.4.0", assets=None):
    if assets is None:
        assets = [{
            "name": "Kazena-Helper.exe",
            "browser_download_url":
                "https://github.com/skimgh20/Kazena-helper/releases/download/"
                f"{tag}/Kazena-Helper.exe",
            "size": 12345,
            "digest": "sha256:" + "0" * 64,
        }]
    return {"tag_name": tag, "assets": assets,
            "html_url": "https://github.com/skimgh20/Kazena-helper/releases/tag/" + tag}


class FakeResponse(io.BytesIO):
    def __enter__(self):
        return self

    def __exit__(self, *args):
        self.close()
        return False


def opener_returning(data):
    def open_url(request, timeout=None):
        return FakeResponse(data)
    return open_url


class VersionTest(unittest.TestCase):
    def test_parse(self):
        self.assertEqual(updater.parse_version("v0.3.0"), (0, 3, 0))
        self.assertEqual(updater.parse_version("1.2"), (1, 2))
        self.assertEqual(updater.parse_version("v1.2.0-beta"), (1, 2, 0))
        self.assertIsNone(updater.parse_version("최신"))
        self.assertIsNone(updater.parse_version(""))
        self.assertIsNone(updater.parse_version(None))

    def test_is_newer(self):
        self.assertTrue(updater.is_newer("v0.4.0", "0.3.0"))
        self.assertTrue(updater.is_newer("0.3.1", "0.3"))
        self.assertFalse(updater.is_newer("v0.3.0", "0.3.0"))
        self.assertFalse(updater.is_newer("v0.2.9", "0.3.0"))
        self.assertFalse(updater.is_newer("엉망", "0.3.0"))


class PayloadTest(unittest.TestCase):
    def test_release_from_payload(self):
        release = updater._release_from_payload(payload())
        self.assertEqual(release.tag, "v0.4.0")
        self.assertEqual(release.version, "0.4.0")
        self.assertEqual(release.asset_size, 12345)

    def test_no_exe_asset(self):
        self.assertIsNone(updater._release_from_payload(payload(assets=[])))
        other = [{"name": "readme.txt",
                  "browser_download_url": "https://github.com/x/y", "size": 1}]
        self.assertIsNone(updater._release_from_payload(payload(assets=other)))

    def test_bad_url_rejected(self):
        evil = [{"name": "Kazena-Helper.exe",
                 "browser_download_url": "https://evil.example.com/Kazena-Helper.exe",
                 "size": 1}]
        self.assertIsNone(updater._release_from_payload(payload(assets=evil)))
        http = [{"name": "Kazena-Helper.exe",
                 "browser_download_url": "http://github.com/x/Kazena-Helper.exe",
                 "size": 1}]
        self.assertIsNone(updater._release_from_payload(payload(assets=http)))

    def test_bad_payload(self):
        self.assertIsNone(updater._release_from_payload(None))
        self.assertIsNone(updater._release_from_payload({"tag_name": "릴리스"}))


class CheckTest(unittest.TestCase):
    def test_update_available(self):
        data = json.dumps(payload()).encode()
        result = updater.check_for_update("0.3.0", opener=opener_returning(data))
        self.assertEqual(result.status, "update")
        self.assertEqual(result.release.tag, "v0.4.0")

    def test_latest(self):
        data = json.dumps(payload(tag="v0.3.0")).encode()
        result = updater.check_for_update("0.3.0", opener=opener_returning(data))
        self.assertEqual(result.status, "latest")

    def test_404_no_release_quiet(self):
        def open_url(request, timeout=None):
            raise urllib.error.HTTPError(request.full_url, 404, "Not Found", None, None)
        result = updater.check_for_update("0.3.0", opener=open_url)
        self.assertEqual(result.status, "no_release")

    def test_network_failure_no_exception(self):
        def open_url(request, timeout=None):
            raise OSError("연결 끊김")
        result = updater.check_for_update("0.3.0", opener=open_url)
        self.assertEqual(result.status, "error")


class DownloadTest(unittest.TestCase):
    def release(self, size, body=None):
        digest = "sha256:" + hashlib.sha256(body).hexdigest() if body else \
            "sha256:" + "0" * 64
        return updater.ReleaseInfo(
            tag="v0.4.0", version="0.4.0",
            asset_url="https://github.com/skimgh20/Kazena-helper/releases/"
                      "download/v0.4.0/Kazena-Helper.exe",
            asset_size=size, asset_digest=digest)

    def test_download_ok(self):
        body = b"MZ" + b"x" * 100
        with tempfile.TemporaryDirectory() as folder:
            path = updater.download_update(
                self.release(len(body), body), folder,
                opener=opener_returning(body), fallback_dir=folder)
            with open(path, "rb") as fh:
                self.assertEqual(fh.read(), body)

    def test_size_mismatch_rejected_and_cleaned(self):
        body = b"MZ" + b"x" * 10
        with tempfile.TemporaryDirectory() as folder:
            with self.assertRaises(updater.UpdateError):
                updater.download_update(
                    self.release(9999), folder,
                    opener=opener_returning(body), fallback_dir=folder)
            self.assertEqual(os.listdir(folder), [])

    def test_non_exe_rejected(self):
        body = b"<html>not exe</html>"
        with tempfile.TemporaryDirectory() as folder:
            with self.assertRaises(updater.UpdateError):
                updater.download_update(
                    self.release(len(body), body), folder,
                    opener=opener_returning(body), fallback_dir=folder)
            self.assertEqual(os.listdir(folder), [])


class ReplaceTest(unittest.TestCase):
    def setUp(self):
        self.folder = tempfile.mkdtemp()
        self.current = os.path.join(self.folder, "Kazena-Helper.exe")
        with open(self.current, "wb") as fh:
            fh.write(b"MZ-old")
        self.new = os.path.join(self.folder, "new.tmp")
        with open(self.new, "wb") as fh:
            fh.write(b"MZ-new")
        self.backup_dir = tempfile.mkdtemp()

    def test_replace_and_restart(self):
        launched = []
        target = updater.replace_and_restart(
            self.new, current_exe=self.current,
            popen=lambda cmd, **kw: launched.append(cmd),
            backup_dir=self.backup_dir)
        self.assertEqual(target, self.current)
        with open(self.current, "rb") as fh:
            self.assertEqual(fh.read(), b"MZ-new")
        self.assertEqual(launched, [[self.current]])

    def test_copy_name_merges_to_canonical(self):
        copy_path = os.path.join(self.folder, "Kazena-Helper (2).exe")
        os.replace(self.current, copy_path)
        launched = []
        target = updater.replace_and_restart(
            self.new, current_exe=copy_path,
            popen=lambda cmd, **kw: launched.append(cmd),
            backup_dir=self.backup_dir)
        self.assertEqual(target, self.current)
        with open(self.current, "rb") as fh:
            self.assertEqual(fh.read(), b"MZ-new")
        self.assertFalse(os.path.exists(copy_path))

    def test_launch_failure_restores_original(self):
        def boom(cmd, **kw):
            raise OSError("실행 불가")
        with self.assertRaises(updater.UpdateError):
            updater.replace_and_restart(
                self.new, current_exe=self.current, popen=boom,
                backup_dir=self.backup_dir)
        with open(self.current, "rb") as fh:
            self.assertEqual(fh.read(), b"MZ-old")

    def test_target_path(self):
        self.assertEqual(
            updater.target_exe_path(os.path.join(self.folder, "Kazena-Helper (3).exe")),
            self.current)
        custom = os.path.join(self.folder, "내헬퍼.exe")
        self.assertEqual(updater.target_exe_path(custom), custom)


class CleanupTest(unittest.TestCase):
    def test_cleanup_keeps_copies_and_user_backups(self):
        # 복사본·정식 이름·.old.exe 백업은 묻지 않고 지우지 않는다.
        # 확실히 이 프로그램이 만든 임시 파일만 정리한다.
        with tempfile.TemporaryDirectory() as folder:
            current = os.path.join(folder, "Kazena-Helper (2).exe")
            canonical = os.path.join(folder, "Kazena-Helper.exe")
            user_backup = os.path.join(folder, "Kazena-Helper.exe.old.exe")
            own_temp = os.path.join(
                folder, "kazena-helper-old-" + "a" * 32 + ".exe")
            own_tmp = os.path.join(
                folder, "Kazena-Helper.exe.kazena-update-ab12cd.tmp")
            for path in (current, canonical, user_backup, own_temp, own_tmp):
                with open(path, "wb") as fh:
                    fh.write(b"MZ")
            updater.cleanup_leftovers(current)
            self.assertTrue(os.path.exists(current))
            self.assertTrue(os.path.exists(canonical))
            self.assertTrue(os.path.exists(user_backup))
            self.assertFalse(os.path.exists(own_temp))
            self.assertFalse(os.path.exists(own_tmp))


class ApplyGuardTest(unittest.TestCase):
    def test_not_frozen_raises_guidance(self):
        release = updater.ReleaseInfo(
            tag="v0.4.0", version="0.4.0",
            asset_url="https://github.com/skimgh20/Kazena-helper/releases/"
                      "download/v0.4.0/Kazena-Helper.exe")
        with self.assertRaises(updater.UpdateError):
            updater.apply_update(release)


if __name__ == "__main__":
    unittest.main()
