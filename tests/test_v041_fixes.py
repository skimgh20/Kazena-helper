"""v0.4.1 점검 수정 회귀 테스트 (PC 중간 M1~M7 + 낮음 일부).

- M1 원격 캐시: 설정 꺼짐이면 미적용, 해시 재검증, 미래 날짜 거부,
  오래된 원격으로 롤백 금지
- M2 combos alternatives/note 누락 거부 + 안전 읽기
- M3 3칸 분할 일부만 찾으면 전체 재시도 후 합치기
- M4 다운로드 상한·digest fail-closed·허용 호스트 축소
- M5 복사본 실행 중 업데이트 시 정식 이름 백업·롤백
- M6 복사본/사용자 백업 삭제 금지
- M7 번들 JSON 깨져도 data_bundle 폴백
"""

import copy
import hashlib
import io
import json
import os
import sys
import tempfile
import unittest
from datetime import date
from unittest import mock

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

from kazena_helper import (__version__, capture, data, imaging, logic, ocr,
                           remote_data, schedule, storage, updater, validation)

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DATA_PATH = os.path.join(ROOT, "kazena_helper", "data", "game_data.json")
TODAY = date(2026, 12, 29)


def load_base_payload():
    with open(DATA_PATH, encoding="utf-8") as f:
        return json.load(f)


class FakeResponse:
    def __init__(self, body, url):
        self._body = body
        self._pos = 0
        self._url = url

    def __enter__(self):
        return self

    def __exit__(self, *args):
        return False

    def read(self, size=-1):
        if size is None or size < 0:
            size = len(self._body) - self._pos
        chunk = self._body[self._pos:self._pos + size]
        self._pos += len(chunk)
        return chunk

    def geturl(self):
        return self._url


def fake_opener(body_map):
    def opener(request, timeout=None):
        url = getattr(request, "full_url", request)
        if url not in body_map:
            raise OSError("not found")
        return FakeResponse(body_map[url], url)
    return opener


def manifest_for(body):
    return json.dumps({
        "schema_version": 1, "file": "game_data.json",
        "size": len(body), "sha256": hashlib.sha256(body).hexdigest(),
        "updated": "2026-12-27",
    }).encode("utf-8")


def sync_payload(payload, cache, **kwargs):
    body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
    opener = fake_opener({
        remote_data.MANIFEST_URL: manifest_for(body),
        remote_data.DATA_URL: body,
    })
    kwargs.setdefault("today", TODAY)
    return remote_data.sync(opener=opener, cache_path=cache, **kwargs)


class RemoteCacheM1Test(unittest.TestCase):
    def setUp(self):
        self.payload = load_base_payload()

    def test_cache_hash_reverified_and_meta_required(self):
        with tempfile.TemporaryDirectory() as tmp:
            cache = os.path.join(tmp, "cache.json")
            result = sync_payload(self.payload, cache)
            self.assertEqual(result["status"], "updated", result)
            self.assertIsNotNone(remote_data.read_cached(cache, today=TODAY))
            # 캐시 파일을 손대면 해시 불일치로 무시된다.
            with open(cache, "ab") as f:
                f.write(b" ")
            self.assertIsNone(remote_data.read_cached(cache, today=TODAY))
            # 메타가 없는 캐시(옛 버전/수동 복사)도 적용하지 않는다.
            sync_payload(self.payload, cache)
            os.unlink(remote_data.cache_meta_path(cache))
            self.assertIsNone(remote_data.read_cached(cache, today=TODAY))

    def test_sync_off_means_cache_not_applied(self):
        payload = copy.deepcopy(self.payload)
        payload["data_source"] = "원격 테스트 출처"
        with tempfile.TemporaryDirectory() as tmp:
            cache = os.path.join(tmp, "kazena-helper-game-data.json")
            self.assertEqual(sync_payload(payload, cache)["status"], "updated")
            settings = os.path.join(tmp, "kazena-helper-settings.json")
            with open(settings, "w", encoding="utf-8") as f:
                json.dump({"remote_sync": False}, f)
            loaded = data.load_game_data(cache_path=cache, today=TODAY)
            self.assertNotEqual(loaded["data_source"], "원격 테스트 출처")
            with open(settings, "w", encoding="utf-8") as f:
                json.dump({"remote_sync": True}, f)
            loaded = data.load_game_data(cache_path=cache, today=TODAY)
            self.assertEqual(loaded["data_source"], "원격 테스트 출처")
            # 설정 파일이 없으면 꺼진 것으로 본다.
            os.unlink(settings)
            loaded = data.load_game_data(cache_path=cache, today=TODAY)
            self.assertNotEqual(loaded["data_source"], "원격 테스트 출처")

    def test_remote_sync_enabled_requires_true_bool(self):
        with tempfile.TemporaryDirectory() as tmp:
            settings = os.path.join(tmp, "settings.json")
            for value, expected in ((True, True), (False, False),
                                    ("true", False), (1, False)):
                with open(settings, "w", encoding="utf-8") as f:
                    json.dump({"remote_sync": value}, f)
                self.assertEqual(
                    remote_data.remote_sync_enabled(settings_path=settings),
                    expected, value)

    def test_future_remote_rejected(self):
        payload = copy.deepcopy(self.payload)
        payload["data_date"] = "2099-01-01"
        with tempfile.TemporaryDirectory() as tmp:
            cache = os.path.join(tmp, "cache.json")
            result = sync_payload(payload, cache)
            self.assertEqual(result["status"], "invalid")
            self.assertFalse(os.path.exists(cache))

    def test_future_cache_not_applied_even_with_valid_hash(self):
        payload = copy.deepcopy(self.payload)
        payload["data_date"] = "2099-01-01"
        body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        with tempfile.TemporaryDirectory() as tmp:
            cache = os.path.join(tmp, "cache.json")
            with open(cache, "wb") as f:
                f.write(body)
            meta = {"schema_version": 1,
                    "sha256": hashlib.sha256(body).hexdigest(),
                    "size": len(body), "data_date": "2099-01-01"}
            with open(remote_data.cache_meta_path(cache), "w",
                      encoding="utf-8") as f:
                json.dump(meta, f)
            self.assertIsNone(remote_data.read_cached(cache, today=TODAY))
            loaded = data.load_game_data(
                cache_path=cache, remote_sync_enabled=True, today=TODAY)
            self.assertNotEqual(loaded["data_date"], "2099-01-01")

    def test_older_remote_does_not_roll_back_cache(self):
        with tempfile.TemporaryDirectory() as tmp:
            cache = os.path.join(tmp, "cache.json")
            self.assertEqual(sync_payload(self.payload, cache)["status"],
                             "updated")
            older = copy.deepcopy(self.payload)
            older["data_date"] = "2026-12-26"
            older["card_data_date"] = "2026-12-26"
            result = sync_payload(older, cache)
            self.assertEqual(result["status"], "stale")
            cached = remote_data.read_cached(cache, today=TODAY)
            self.assertEqual(cached["data_date"], self.payload["data_date"])

    def test_older_than_bundled_rejected(self):
        older = copy.deepcopy(self.payload)
        older["data_date"] = "2026-12-26"
        older["card_data_date"] = "2026-12-26"
        with tempfile.TemporaryDirectory() as tmp:
            cache = os.path.join(tmp, "cache.json")
            result = sync_payload(
                older, cache, bundled_data_date=self.payload["data_date"])
            self.assertEqual(result["status"], "stale")
            self.assertFalse(os.path.exists(cache))


class ComboValidationM2Test(unittest.TestCase):
    def setUp(self):
        self.payload = load_base_payload()

    def test_missing_alternatives_rejected(self):
        payload = copy.deepcopy(self.payload)
        del payload["combos"][0]["alternatives"]
        errors = validation.validate_payload(payload)
        self.assertTrue(any("alternatives" in e for e in errors), errors)

    def test_missing_note_rejected(self):
        payload = copy.deepcopy(self.payload)
        del payload["combos"][0]["note"]
        errors = validation.validate_payload(payload)
        self.assertTrue(any("note" in e for e in errors), errors)

    def test_logic_and_normalize_survive_missing_keys(self):
        combo = {"name": "테스트", "members": ["레이"]}
        status, missing, alt = logic.combo_status(combo, {"레이"})
        self.assertEqual(status, "완성")
        normalized = data._normalize_combo(combo)
        self.assertEqual(normalized["alternatives"], [])
        self.assertEqual(normalized["note"], "")


class OcrSplitM3Test(unittest.TestCase):
    def _image(self):
        return imaging.PixelImage(6, 2, bytes(36))

    @staticmethod
    def _probe(text):
        return sum(1 for name in ("카드A", "카드B", "카드C") if name in text)

    def test_partial_split_retries_full_and_merges(self):
        results = iter(["카드A", "", "카드C", "카드B"])
        calls = []

        def fake(img):
            calls.append(img.width)
            return next(results), "fake"

        with mock.patch.object(ocr, "ocr_image", fake):
            text, _engine, used = ocr.ocr_with_split(
                self._image(), True, probe=self._probe)
        self.assertTrue(used)
        self.assertEqual(calls, [2, 2, 2, 6])
        for name in ("카드A", "카드B", "카드C"):
            self.assertIn(name, text)

    def test_middle_missing_retries_even_if_total_three(self):
        results = iter(["카드A 카드B", "", "카드C", "카드B"])
        calls = []

        def fake(img):
            calls.append(img.width)
            return next(results), "fake"

        with mock.patch.object(ocr, "ocr_image", fake):
            text, _engine, _used = ocr.ocr_with_split(
                self._image(), True, probe=self._probe)
        self.assertEqual(calls, [2, 2, 2, 6])
        self.assertIn("카드B", text)

    def test_complete_split_skips_full(self):
        results = iter(["카드A", "카드B", "카드C"])
        calls = []

        def fake(img):
            calls.append(img.width)
            return next(results), "fake"

        with mock.patch.object(ocr, "ocr_image", fake):
            _text, _engine, used = ocr.ocr_with_split(
                self._image(), True, probe=self._probe)
        self.assertTrue(used)
        self.assertEqual(calls, [2, 2, 2])

    def test_slot_failure_partial_result_merged_with_full(self):
        calls = []

        def fake(img):
            calls.append(img.width)
            if img.width == 2 and len(calls) == 2:
                raise ocr.OcrFailed("가운데 칸 실패")
            if img.width == 6:
                return "카드B", "fake"
            return "카드A" if len(calls) == 1 else "카드C", "fake"

        with mock.patch.object(ocr, "ocr_image", fake):
            text, _engine, _used = ocr.ocr_with_split(
                self._image(), True, probe=self._probe)
        self.assertEqual(calls, [2, 2, 2, 6])
        for name in ("카드A", "카드B", "카드C"):
            self.assertIn(name, text)


class UpdaterDownloadM4Test(unittest.TestCase):
    def release(self, body=b"MZ" + b"x" * 100, size=None, digest=None):
        return updater.ReleaseInfo(
            tag="v0.4.1", version="0.4.1",
            asset_url="https://github.com/skimgh20/Kazena-helper/releases/"
                      "download/v0.4.1/Kazena-Helper.exe",
            asset_size=len(body) if size is None else size,
            asset_digest=("sha256:" + hashlib.sha256(body).hexdigest()
                          if digest is None else digest))

    def test_streaming_cap_with_unknown_size(self):
        body = b"MZ" + b"x" * 1000
        consumed = []

        class Chunked:
            def __enter__(self):
                return self

            def __exit__(self, *args):
                return False

            def read(self, n=-1):
                chunk = body[sum(consumed):sum(consumed) + 10]
                consumed.append(len(chunk))
                return chunk

            def geturl(self):
                return ("https://github.com/skimgh20/Kazena-helper/releases/"
                        "download/v0.4.1/Kazena-Helper.exe")

        with tempfile.TemporaryDirectory() as folder:
            with mock.patch.object(updater, "MAX_DOWNLOAD_BYTES", 100):
                with self.assertRaises(updater.UpdateError):
                    updater.download_update(
                        self.release(body, size=0), folder,
                        opener=lambda req, timeout=None: Chunked(),
                        fallback_dir=folder)
            self.assertEqual(os.listdir(folder), [])
        self.assertLessEqual(sum(consumed), 110)

    def test_oversized_asset_rejected_before_download(self):
        called = []

        def opener(req, timeout=None):
            called.append(1)
            raise OSError("호출되면 안 됨")

        with tempfile.TemporaryDirectory() as folder:
            with self.assertRaises(updater.UpdateError):
                updater.download_update(
                    self.release(size=updater.MAX_DOWNLOAD_BYTES + 1),
                    folder, opener=opener, fallback_dir=folder)
        self.assertEqual(called, [])

    def test_missing_or_malformed_digest_fails_closed(self):
        for digest in ("", "sha1:" + "a" * 40, "sha256:xyz",
                       "sha256:" + "g" * 64):
            called = []

            def opener(req, timeout=None):
                called.append(1)
                raise OSError("호출되면 안 됨")

            with tempfile.TemporaryDirectory() as folder:
                with self.assertRaises(updater.UpdateError, msg=digest):
                    updater.download_update(
                        self.release(digest=digest), folder,
                        opener=opener, fallback_dir=folder)
            self.assertEqual(called, [], digest)

    def test_malformed_digest_preserved_from_payload(self):
        payload = {
            "tag_name": "v0.4.1",
            "assets": [{
                "name": "Kazena-Helper.exe",
                "browser_download_url":
                    "https://github.com/skimgh20/Kazena-helper/releases/"
                    "download/v0.4.1/Kazena-Helper.exe",
                "size": 10, "digest": "md5:abc",
            }],
        }
        release = updater._release_from_payload(payload)
        self.assertEqual(release.asset_digest, "md5:abc")

    def test_check_for_update_rejects_missing_digest(self):
        payload = {
            "tag_name": "v9.9.9",
            "html_url": "https://github.com/skimgh20/Kazena-helper/releases/tag/v9.9.9",
            "assets": [{
                "name": "Kazena-Helper.exe",
                "browser_download_url":
                    "https://github.com/skimgh20/Kazena-helper/releases/"
                    "download/v9.9.9/Kazena-Helper.exe",
                "size": 10,
            }],
        }
        body = json.dumps(payload).encode("utf-8")

        class Resp(io.BytesIO):
            def __enter__(self):
                return self

            def __exit__(self, *args):
                self.close()
                return False

        result = updater.check_for_update(
            "0.4.0", opener=lambda req, timeout=None: Resp(body))
        self.assertEqual(result.status, "error")
        self.assertIn("해시", result.message)

    def test_allowed_hosts_narrowed(self):
        self.assertTrue(updater._is_allowed_url(
            "https://github.com/skimgh20/Kazena-helper/releases/download/"
            "v0.4.1/Kazena-Helper.exe"))
        self.assertFalse(updater._is_allowed_url(
            "https://github.com/other/repo/releases/download/v1/Kazena-Helper.exe"))
        self.assertTrue(updater._is_allowed_url(
            "https://objects.githubusercontent.com/abc"))
        self.assertTrue(updater._is_allowed_url(
            "https://release-assets.githubusercontent.com/abc"))
        self.assertFalse(updater._is_allowed_url(
            "https://raw.githubusercontent.com/skimgh20/Kazena-helper/main/x"))
        self.assertFalse(updater._is_allowed_url(
            "https://evil.githubusercontent.com/abc"))


class ReplaceM5M6Test(unittest.TestCase):
    def setUp(self):
        self.folder = tempfile.mkdtemp()
        self.backup_dir = tempfile.mkdtemp()
        self.canonical = os.path.join(self.folder, "Kazena-Helper.exe")
        self.copy_path = os.path.join(self.folder, "Kazena-Helper (2).exe")
        self.new = os.path.join(self.folder, "new.tmp")
        with open(self.canonical, "wb") as fh:
            fh.write(b"MZ-canonical-old")
        with open(self.copy_path, "wb") as fh:
            fh.write(b"MZ-copy-old")
        with open(self.new, "wb") as fh:
            fh.write(b"MZ-new")

    def _read(self, path):
        with open(path, "rb") as fh:
            return fh.read()

    def test_copy_update_launch_failure_restores_both(self):
        def boom(cmd, **kw):
            raise OSError("실행 불가")

        with self.assertRaises(updater.UpdateError):
            updater.replace_and_restart(
                self.new, current_exe=self.copy_path, popen=boom,
                backup_dir=self.backup_dir, launch_wait_seconds=0)
        self.assertEqual(self._read(self.copy_path), b"MZ-copy-old")
        self.assertEqual(self._read(self.canonical), b"MZ-canonical-old")

    def test_copy_update_immediate_death_rolls_back(self):
        class DeadProc:
            def poll(self):
                return 1

        with self.assertRaises(updater.UpdateError):
            updater.replace_and_restart(
                self.new, current_exe=self.copy_path,
                popen=lambda cmd, **kw: DeadProc(),
                backup_dir=self.backup_dir, launch_wait_seconds=0.2,
                sleep=lambda _s: None)
        self.assertEqual(self._read(self.copy_path), b"MZ-copy-old")
        self.assertEqual(self._read(self.canonical), b"MZ-canonical-old")

    def test_copy_update_success_backs_up_canonical(self):
        target = updater.replace_and_restart(
            self.new, current_exe=self.copy_path,
            popen=lambda cmd, **kw: None,
            backup_dir=self.backup_dir, launch_wait_seconds=0)
        self.assertEqual(target, self.canonical)
        self.assertEqual(self._read(self.canonical), b"MZ-new")
        self.assertFalse(os.path.exists(self.copy_path))
        backups = [os.path.join(self.backup_dir, name)
                   for name in os.listdir(self.backup_dir)]
        contents = {self._read(path) for path in backups}
        self.assertIn(b"MZ-canonical-old", contents)
        self.assertIn(b"MZ-copy-old", contents)


class BundleFallbackM7Test(unittest.TestCase):
    def test_broken_bundled_json_falls_back(self):
        cases = {
            "syntax": "{깨진 json".encode("utf-8"),
            "encoding": b"\xff\xfe\x00bad",
            "schema": b"{}",
            "not_object": b"[1, 2]",
        }
        for name, body in cases.items():
            with tempfile.TemporaryDirectory() as tmp:
                path = os.path.join(tmp, "game_data.json")
                with open(path, "wb") as f:
                    f.write(body)
                with mock.patch.object(data, "resolve_data_path",
                                       lambda p=path: p):
                    payload = data.load_payload()
                self.assertEqual(payload["data_date"],
                                 load_base_payload()["data_date"], name)

    def test_directory_instead_of_json_falls_back(self):
        with tempfile.TemporaryDirectory() as tmp:
            with mock.patch.object(data, "resolve_data_path", lambda: tmp):
                payload = data.load_payload()
            self.assertIn("combos", payload)

    def test_explicit_path_still_raises(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = os.path.join(tmp, "game_data.json")
            with open(path, "wb") as f:
                f.write(b"{broken")
            with self.assertRaises(ValueError):
                data.load_payload(path)


class LowFixesTest(unittest.TestCase):
    def test_version_and_readme_match(self):
        self.assertEqual(__version__, "0.4.5")
        with open(os.path.join(ROOT, "README.md"), encoding="utf-8") as f:
            self.assertIn("v0.4.5", f.readline())

    def test_image_file_size_cap(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = os.path.join(tmp, "big.png")
            with open(path, "wb") as f:
                f.write(b"\x89PNG\r\n\x1a\n" + b"x" * 100)
            with mock.patch.object(imaging, "MAX_IMAGE_FILE_BYTES", 50):
                with self.assertRaises(imaging.ImageError):
                    imaging.load_image_file(path)

    def test_ppm_first_pixel_whitespace_preserved(self):
        img = imaging.decode_ppm(
            b"P6\n2 1\n255\n" + bytes([10, 32, 9, 1, 2, 3]))
        self.assertEqual(list(img.rgb), [10, 32, 9, 1, 2, 3])
        img = imaging.decode_ppm(
            b"P6 # comment\n1 1\n255\r\n" + bytes([32, 10, 13]))
        self.assertEqual(list(img.rgb), [32, 10, 13])

    def test_pickup_end_unknown_not_claimed_ongoing(self):
        status = schedule.event_status("2027-01-13", None,
                                       schedule.parse_point("2027-06-01"))
        self.assertEqual(status["label"], "종료일 미정")
        self.assertEqual(status["phase"], "unknown_end")
        lines = schedule.build_schedule_lines(
            data.GAME_DATA, schedule.parse_point("2027-02-01"))
        joined = "\n".join(line for line, _style in lines)
        self.assertIn("종료일 미정", joined)
        self.assertNotIn("진행 중", joined)

    def test_mini_geometry_not_saved_and_sanitized(self):
        self.assertEqual(storage.sanitize_geometry("400x165"), "560x720")
        self.assertEqual(storage.sanitize_geometry("700x800+10+10"),
                         "700x800+10+10")
        self.assertEqual(storage.sanitize_geometry("엉망"), "560x720")
        self.assertEqual(
            storage.geometry_for_save(
                "400x165", mini_mode=True, normal_geometry="700x800"),
            "700x800")
        self.assertEqual(
            storage.geometry_for_save("700x800", mini_mode=False), "700x800")

    def test_corrupt_settings_do_not_overwrite_backup(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = os.path.join(tmp, "settings.json")
            storage.save_json(path, {"owned": ["베로니카"]})
            storage.save_json(path, {"owned": ["휴고"]})
            with open(path, "w", encoding="utf-8") as f:
                f.write("{깨짐")
            storage.save_json(path, {"owned": ["레이"]})
            with open(path + ".bak", encoding="utf-8") as f:
                self.assertEqual(json.load(f), {"owned": ["베로니카"]})
            self.assertEqual(storage.load_json(path, {}), {"owned": ["레이"]})

    def test_scrcpy_path_validation(self):
        with tempfile.TemporaryDirectory() as tmp:
            good = os.path.join(tmp, "scrcpy.exe")
            bad = os.path.join(tmp, "evil.exe")
            for path in (good, bad):
                with open(path, "wb") as f:
                    f.write(b"MZ")
            self.assertTrue(capture.is_scrcpy_path(good))
            self.assertFalse(capture.is_scrcpy_path(bad))
            self.assertFalse(capture.is_scrcpy_path(
                os.path.join(tmp, "scrcpy2.exe")))
            self.assertFalse(capture.is_scrcpy_path(""))


if __name__ == "__main__":
    unittest.main()
