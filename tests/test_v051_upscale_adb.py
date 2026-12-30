"""v0.5.1: 작은 미러링 창 자동 확대(OCR 전) + 최소화 시 ADB 직접 캡처.

- decode_png_bytes: RGB/RGBA PNG(필터 0~4, 다중 IDAT), 손상 데이터 예외 처리
- upscale / prepare_for_ocr: 작은 이미지 확대, 큰 이미지 원본 유지, MAX_PIXELS 상한
- capture_via_adb: 정상 PNG, adb 없음, 기기 미연결·unauthorized·offline·다중 기기,
  타임아웃, 읽기 전용(exec-out screencap -p만 — input/shell 미사용) 검증
- capture_mirror_smart: 최소화(iconic) 폴백, 창 캡처 실패 폴백, 옵션 OFF 동작
"""

import os
import struct
import subprocess
import sys
import tempfile
import types
import unittest
import zlib
from unittest import mock

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

from kazena_helper import __version__, capture, imaging

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def make_image(w=6, h=4, seed=7):
    rgb = bytes((i * 37 + seed * 11) % 256 for i in range(w * h * 3))
    return imaging.PixelImage(w, h, rgb)


def _paeth(a, b, c):
    p = a + b - c
    pa, pb, pc = abs(p - a), abs(p - b), abs(p - c)
    if pa <= pb and pa <= pc:
        return a
    if pb <= pc:
        return b
    return c


def _chunk(tag, payload):
    body = tag + payload
    return struct.pack(">I", len(payload)) + body + struct.pack(
        ">I", zlib.crc32(body) & 0xFFFFFFFF)


def encode_png(img, color_type=6, filter_type=0, split_idat=False):
    """테스트용 PNG 인코더. filter_type 0~4, color_type 2(RGB)/6(RGBA)."""
    bpp = 3 if color_type == 2 else 4 if color_type == 6 else 1
    stride = img.width * bpp
    rows = []
    prev = bytearray(stride)
    for y in range(img.height):
        raw = bytearray()
        for x in range(img.width):
            s = (y * img.width + x) * 3
            raw += img.rgb[s:s + 3]
            if color_type == 6:
                raw.append(255)
        line = bytearray(stride)
        for i in range(stride):
            a = raw[i - bpp] if i >= bpp else 0
            b = prev[i]
            c = prev[i - bpp] if i >= bpp else 0
            if filter_type == 0:
                pred = 0
            elif filter_type == 1:
                pred = a
            elif filter_type == 2:
                pred = b
            elif filter_type == 3:
                pred = (a + b) // 2
            else:
                pred = _paeth(a, b, c)
            line[i] = (raw[i] - pred) & 0xFF
        rows.append(bytes([filter_type]) + bytes(line))
        prev = raw
    compressed = zlib.compress(b"".join(rows), 6)
    ihdr = struct.pack(">IIBBBBB", img.width, img.height, 8, color_type, 0, 0, 0)
    out = b"\x89PNG\r\n\x1a\n" + _chunk(b"IHDR", ihdr)
    if split_idat and len(compressed) > 4:
        mid = len(compressed) // 2
        out += _chunk(b"IDAT", compressed[:mid]) + _chunk(b"IDAT", compressed[mid:])
    else:
        out += _chunk(b"IDAT", compressed)
    return out + _chunk(b"IEND", b"")


def make_adb_file(tmp):
    path = os.path.join(tmp, "adb.exe")
    with open(path, "wb") as f:
        f.write(b"MZ")
    return path


def run_result(returncode=0, stdout=b"", stderr=b""):
    return types.SimpleNamespace(returncode=returncode, stdout=stdout, stderr=stderr)


class DecodePngBytesTest(unittest.TestCase):
    def test_rgba_all_filters(self):
        img = make_image(9, 5, seed=3)
        for filter_type in range(5):
            png = encode_png(img, color_type=6, filter_type=filter_type)
            back = imaging.decode_png_bytes(png)
            self.assertEqual((back.width, back.height), (9, 5), f"filter={filter_type}")
            self.assertEqual(back.rgb, img.rgb, f"filter={filter_type}")

    def test_rgb_all_filters_and_split_idat(self):
        img = make_image(7, 4, seed=11)
        for filter_type in range(5):
            png = encode_png(img, color_type=2, filter_type=filter_type,
                             split_idat=(filter_type % 2 == 0))
            back = imaging.decode_png_bytes(png)
            self.assertEqual(back.rgb, img.rgb, f"filter={filter_type}")

    def test_roundtrip_to_png(self):
        img = make_image(5, 3)
        back = imaging.decode_png_bytes(img.to_png())
        self.assertEqual(back.rgb, img.rgb)

    def test_damaged_data_raises_image_error(self):
        good = encode_png(make_image(4, 3), color_type=6, filter_type=0)
        # IDAT 압축 데이터 중간을 망가뜨린다 (길이는 그대로).
        broken = bytearray(good)
        idat_pos = broken.find(b"IDAT")
        for i in range(idat_pos + 4, idat_pos + 12):
            broken[i] ^= 0xFF
        cases = {
            "not_png": b"not a png",
            "empty": b"",
            "signature_only": b"\x89PNG\r\n\x1a\n",
            "truncated": good[:30],
            "corrupt_idat": bytes(broken),
            "none": None,
            "str": "PNG",
        }
        for name, data in cases.items():
            with self.subTest(name=name):
                with self.assertRaises(imaging.ImageError):
                    imaging.decode_png_bytes(data)

    def test_short_pixel_data_raises(self):
        ihdr = struct.pack(">IIBBBBB", 10, 10, 8, 2, 0, 0, 0)
        png = (b"\x89PNG\r\n\x1a\n" + _chunk(b"IHDR", ihdr)
               + _chunk(b"IDAT", zlib.compress(b"\x00" * 4))
               + _chunk(b"IEND", b""))
        with self.assertRaises(imaging.ImageError):
            imaging.decode_png_bytes(png)

    def test_oversize_dimensions_rejected(self):
        ihdr = struct.pack(">IIBBBBB", 9000, 9000, 8, 2, 0, 0, 0)
        png = (b"\x89PNG\r\n\x1a\n" + _chunk(b"IHDR", ihdr)
               + _chunk(b"IDAT", zlib.compress(b"\x00" * 16))
               + _chunk(b"IEND", b""))
        with self.assertRaises(imaging.ImageError):
            imaging.decode_png_bytes(png)


class UpscaleTest(unittest.TestCase):
    def test_upscale_bilinear_smooth(self):
        # 2x2 세로 줄무늬: 검정 | 흰색 → 2배 확대 시 중간값이 생겨야 한다.
        img = imaging.PixelImage(2, 2, bytes([
            0, 0, 0, 255, 255, 255,
            0, 0, 0, 255, 255, 255,
        ]))
        out = imaging.upscale(img, 2.0)
        self.assertEqual((out.width, out.height), (4, 4))
        first_row = [out.rgb[x * 3] for x in range(4)]
        self.assertEqual(first_row, [0, 64, 191, 255])
        # 세로도 같은 값: 첫 열은 전부 0, 마지막 열은 전부 255.
        self.assertTrue(all(out.rgb[y * 12] == 0 for y in range(4)))
        self.assertTrue(all(out.rgb[y * 12 + 9] == 255 for y in range(4)))

    def test_upscale_solid_color_preserved(self):
        rgb = bytes([12, 200, 99]) * (10 * 6)
        img = imaging.PixelImage(10, 6, rgb)
        out = imaging.upscale(img, 2.0)
        self.assertEqual((out.width, out.height), (20, 12))
        self.assertEqual(out.rgb, bytes([12, 200, 99]) * (20 * 12))
        # 확대본도 PNG로 저장·디코드된다.
        back = imaging.decode_png_bytes(out.to_png())
        self.assertEqual(back.rgb, out.rgb)

    def test_upscale_noop_for_factor_one_or_less(self):
        img = make_image(5, 4)
        self.assertIs(imaging.upscale(img, 1.0), img)
        self.assertIs(imaging.upscale(img, 0.5), img)
        self.assertIs(imaging.upscale(img, 0), img)

    def test_prepare_for_ocr_upscales_small_600x340(self):
        img = imaging.PixelImage(600, 340, bytes(600 * 340 * 3))
        before = img.rgb
        out = imaging.prepare_for_ocr(img)
        self.assertIsNot(out, img)
        self.assertEqual((out.width, out.height), (1200, 680))
        self.assertGreaterEqual(out.width, 2 * img.width)
        # 원본은 그대로 (미리보기·영역 좌표 보존).
        self.assertEqual(img.rgb, before)
        self.assertEqual((img.width, img.height), (600, 340))

    def test_prepare_for_ocr_reaches_min_size_for_narrow_image(self):
        img = imaging.PixelImage(300, 170, bytes(300 * 170 * 3))
        out = imaging.prepare_for_ocr(img)
        self.assertIsNot(out, img)
        self.assertGreaterEqual(out.width, imaging.OCR_MIN_WIDTH)
        self.assertGreaterEqual(out.height, imaging.OCR_MIN_HEIGHT)
        self.assertGreaterEqual(out.width, 2 * img.width)

    def test_prepare_for_ocr_keeps_large_1920x1080(self):
        img = imaging.PixelImage(1920, 1080, bytes(1920 * 1080 * 3))
        self.assertIs(imaging.prepare_for_ocr(img), img)

    def test_prepare_for_ocr_skips_phone_native_capture(self):
        # ADB로 받은 폰 원본(1080x2400)은 가로만 1100 미만이지만 이미 크므로 원본 유지.
        img = imaging.PixelImage(1080, 2400, bytes(1080 * 2400 * 3))
        self.assertIs(imaging.prepare_for_ocr(img), img)

    def test_max_pixels_cap_never_exceeded(self):
        img = imaging.PixelImage(900, 600, bytes(900 * 600 * 3))
        with mock.patch.object(imaging, "MAX_PIXELS", 1_000_000):
            out = imaging.prepare_for_ocr(img)
        self.assertIsNot(out, img)
        self.assertLessEqual(out.width * out.height, 1_000_000)
        self.assertGreaterEqual(out.width, img.width)
        self.assertGreaterEqual(out.height, img.height)
        self.assertEqual(out.width * out.height, 1224 * 816)

    def test_upscale_returns_original_when_cap_below_source(self):
        img = make_image(10, 10)
        with mock.patch.object(imaging, "MAX_PIXELS", 50):
            self.assertIs(imaging.upscale(img, 2.0), img)

    def test_upscale_factor_capped_by_max_pixels(self):
        img = imaging.PixelImage(10, 10, bytes(10 * 10 * 3))
        with mock.patch.object(imaging, "MAX_PIXELS", 10_000):
            out = imaging.upscale(img, 50.0)
        self.assertLessEqual(out.width * out.height, 10_000)
        self.assertEqual((out.width, out.height), (100, 100))


class CaptureViaAdbTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.adb = make_adb_file(self.tmp.name)
        self.image = make_image(12, 8, seed=5)
        self.png = self.image.to_png()

    def tearDown(self):
        self.tmp.cleanup()

    def test_normal_png_returns_pixel_image(self):
        captured = {}

        def fake_run(cmd, **kwargs):
            captured["cmd"] = cmd
            captured.update(kwargs)
            return run_result(0, self.png, b"")

        with mock.patch.object(capture.subprocess, "run", fake_run):
            out = capture.capture_via_adb(self.adb)
        self.assertEqual((out.width, out.height), (12, 8))
        self.assertEqual(out.rgb, self.image.rgb)
        self.assertEqual(captured["cmd"], [self.adb, "exec-out", "screencap", "-p"])
        self.assertTrue(captured.get("capture_output"))
        self.assertEqual(captured.get("timeout"), capture.ADB_TIMEOUT)

    def test_only_read_only_screencap_command_used(self):
        # input·shell 같은 조작 명령은 절대 쓰지 않는다.
        self.assertEqual(capture.ADB_SCREENCAP_ARGS, ("exec-out", "screencap", "-p"))
        for token in capture.ADB_SCREENCAP_ARGS:
            self.assertNotIn(token, ("input", "shell", "tap", "swipe", "keyevent"))
        # capture.py 안의 subprocess 실행 지점은 capture_via_adb 한 곳뿐이고,
        # 그 명령줄은 [adb_path, 'exec-out', 'screencap', '-p'] 뿐이다(위 정상 테스트에서 검증).
        import ast
        with open(os.path.join(ROOT, "kazena_helper", "capture.py"), encoding="utf-8") as f:
            tree = ast.parse(f.read())
        call_sites = [
            node for node in ast.walk(tree)
            if isinstance(node, ast.Call) and isinstance(node.func, ast.Attribute)
            and node.func.attr in ("run", "Popen", "call", "check_output", "check_call")
        ]
        self.assertEqual(len(call_sites), 1)

    def test_uses_create_no_window_on_windows(self):
        captured = {}

        def fake_run(cmd, **kwargs):
            captured.update(kwargs)
            return run_result(0, self.png, b"")

        with mock.patch.object(capture.os, "name", "nt"), \
                mock.patch.object(subprocess, "CREATE_NO_WINDOW", 0x08000000, create=True), \
                mock.patch.object(capture.subprocess, "run", fake_run):
            capture.capture_via_adb(self.adb)
        self.assertEqual(captured.get("creationflags"), 0x08000000)

    def test_missing_adb_guidance(self):
        for path in ("", None, os.path.join(self.tmp.name, "no-such-adb.exe")):
            with self.subTest(path=path):
                with self.assertRaises(capture.CaptureError) as ctx:
                    capture.capture_via_adb(path)
                self.assertIn("ADB를 못 찾았어", str(ctx.exception))

    def test_no_device_connected_message(self):
        with mock.patch.object(
                capture.subprocess, "run",
                lambda cmd, **kw: run_result(1, b"", b"error: no devices/emulators found\n")):
            with self.assertRaises(capture.CaptureError) as ctx:
                capture.capture_via_adb(self.adb)
        self.assertIn("연결된 기기가 없어", str(ctx.exception))

    def test_unauthorized_message(self):
        with mock.patch.object(
                capture.subprocess, "run",
                lambda cmd, **kw: run_result(1, b"", b"error: device unauthorized.\n")):
            with self.assertRaises(capture.CaptureError) as ctx:
                capture.capture_via_adb(self.adb)
        self.assertIn("USB 디버깅 허용", str(ctx.exception))

    def test_offline_message(self):
        with mock.patch.object(
                capture.subprocess, "run",
                lambda cmd, **kw: run_result(1, b"", b"error: device offline\n")):
            with self.assertRaises(capture.CaptureError) as ctx:
                capture.capture_via_adb(self.adb)
        self.assertIn("offline", str(ctx.exception))

    def test_multiple_devices_message(self):
        with mock.patch.object(
                capture.subprocess, "run",
                lambda cmd, **kw: run_result(
                    1, b"", b"error: more than one device/emulator\n")):
            with self.assertRaises(capture.CaptureError) as ctx:
                capture.capture_via_adb(self.adb)
        self.assertIn("여러 대", str(ctx.exception))
        self.assertIn("한 대만", str(ctx.exception))

    def test_timeout_message(self):
        def boom(cmd, **kw):
            raise subprocess.TimeoutExpired(cmd, kw.get("timeout", 6.0))

        with mock.patch.object(capture.subprocess, "run", boom):
            with self.assertRaises(capture.CaptureError) as ctx:
                capture.capture_via_adb(self.adb, timeout=6.0)
        self.assertIn("초 안에 끝나지 않았어", str(ctx.exception))

    def test_os_error_message(self):
        def boom(cmd, **kw):
            raise OSError("permission denied")

        with mock.patch.object(capture.subprocess, "run", boom):
            with self.assertRaises(capture.CaptureError) as ctx:
                capture.capture_via_adb(self.adb)
        self.assertIn("ADB를 실행하지 못했어", str(ctx.exception))

    def test_non_png_output_raises(self):
        with mock.patch.object(
                capture.subprocess, "run",
                lambda cmd, **kw: run_result(0, b"garbage output", b"")):
            with self.assertRaises(capture.CaptureError):
                capture.capture_via_adb(self.adb)
        with mock.patch.object(
                capture.subprocess, "run",
                lambda cmd, **kw: run_result(
                    0, b"\x89PNG\r\n\x1a\n" + b"broken-rest", b"")):
            with self.assertRaises(capture.CaptureError) as ctx:
                capture.capture_via_adb(self.adb)
        self.assertIn("읽지 못했어", str(ctx.exception))

    def test_find_adb_exe_next_to_scrcpy(self):
        scrcpy = os.path.join(self.tmp.name, "scrcpy.exe")
        with open(scrcpy, "wb") as f:
            f.write(b"MZ")
        self.assertEqual(capture.find_adb_exe(scrcpy), self.adb)

    def test_find_adb_exe_falls_back_to_path(self):
        with mock.patch.object(capture.shutil, "which", lambda name: None):
            self.assertEqual(capture.find_adb_exe(""), "")
        with mock.patch.object(capture.shutil, "which",
                               lambda name: self.adb if name == "adb" else None):
            self.assertEqual(capture.find_adb_exe(""), self.adb)


class IconicFallbackTest(unittest.TestCase):
    def setUp(self):
        self.image = make_image(10, 5, seed=2)
        self.minimized = [(1, capture.MIRROR_WINDOW_TITLE, "SDL_app", 450, 960, True)]
        self.restored = [(1, capture.MIRROR_WINDOW_TITLE, "SDL_app", 450, 960, False)]

    def test_iconic_uses_adb_direct_capture(self):
        calls = []

        def adb_capture(path):
            calls.append(path)
            return self.image

        def window_capture():
            raise AssertionError("최소화 상태에서는 창 캡처를 시도하지 않아야 한다")

        image, label = capture.capture_mirror_smart(
            "C:/scrcpy/scrcpy.exe", allow_adb=True, windows=self.minimized,
            window_capture=window_capture, adb_capture=adb_capture,
            find_adb=lambda path: "C:/scrcpy/adb.exe")
        self.assertIs(image, self.image)
        self.assertEqual(calls, ["C:/scrcpy/adb.exe"])
        self.assertEqual(label, "폰 원본 직접 캡처 (ADB · 10×5)")

    def test_restored_window_uses_window_capture_without_adb(self):
        def find_adb(path):
            raise AssertionError("창 캡처가 되면 ADB를 찾지 않아야 한다")

        image, label = capture.capture_mirror_smart(
            "", allow_adb=True, windows=self.restored,
            window_capture=lambda: self.image,
            adb_capture=lambda p: (_ for _ in ()).throw(AssertionError("adb 불필요")),
            find_adb=find_adb)
        self.assertIs(image, self.image)
        self.assertEqual(label, "미러링 창")

    def test_window_capture_failure_falls_back_to_adb(self):
        def fail_window():
            raise capture.CaptureError("캡처에 실패했어.")

        image, label = capture.capture_mirror_smart(
            "C:/scrcpy/scrcpy.exe", allow_adb=True, windows=self.restored,
            window_capture=fail_window, adb_capture=lambda p: self.image,
            find_adb=lambda path: "C:/scrcpy/adb.exe")
        self.assertIs(image, self.image)
        self.assertEqual(label, "폰 원본 직접 캡처 (ADB · 10×5)")

    def test_iconic_without_adb_explains_minimized(self):
        with self.assertRaises(capture.CaptureError) as ctx:
            capture.capture_mirror_smart(
                "", allow_adb=True, windows=self.minimized,
                window_capture=lambda: self.image,
                adb_capture=lambda p: self.image, find_adb=lambda path: "")
        text = str(ctx.exception)
        self.assertIn("최소화", text)
        self.assertIn("adb.exe", text)

    def test_iconic_with_failing_adb_reports_both(self):
        def fail_adb(path):
            raise capture.CaptureError("ADB에 연결된 기기가 없어.")

        with self.assertRaises(capture.CaptureError) as ctx:
            capture.capture_mirror_smart(
                "C:/scrcpy/scrcpy.exe", allow_adb=True, windows=self.minimized,
                window_capture=lambda: self.image, adb_capture=fail_adb,
                find_adb=lambda path: "C:/scrcpy/adb.exe")
        text = str(ctx.exception)
        self.assertIn("최소화", text)
        self.assertIn("연결된 기기가 없어", text)

    def test_allow_adb_off_keeps_window_capture_error(self):
        def fail_window():
            raise capture.CaptureError("미러링 창이 최소화돼 있어.")

        with self.assertRaises(capture.CaptureError) as ctx:
            capture.capture_mirror_smart(
                "C:/scrcpy/scrcpy.exe", allow_adb=False, windows=self.minimized,
                window_capture=fail_window,
                adb_capture=lambda p: (_ for _ in ()).throw(
                    AssertionError("옵션이 꺼져 있으면 ADB를 쓰지 않는다")),
                find_adb=lambda path: "C:/scrcpy/adb.exe")
        self.assertIn("최소화", str(ctx.exception))

    def test_non_windows_error_kept_when_adb_unavailable(self):
        error = capture.CaptureError(
            "화면 캡처는 윈도우에서만 돼. 지금 환경에서는 이미지 파일을 열어 인식할 수 있어.")
        with mock.patch.object(capture, "mirror_is_iconic", side_effect=error):
            with self.assertRaises(capture.CaptureError) as ctx:
                capture.capture_mirror_smart(
                    "", allow_adb=True,
                    window_capture=lambda: self.image,
                    adb_capture=lambda p: self.image, find_adb=lambda path: "")
        self.assertIn("윈도우", str(ctx.exception))

    def test_mirror_is_iconic_pure(self):
        self.assertTrue(capture.mirror_is_iconic(self.minimized))
        self.assertFalse(capture.mirror_is_iconic(self.restored))
        self.assertFalse(capture.mirror_is_iconic([]))


class AppWiringTest(unittest.TestCase):
    """tkinter 없이도 앱 소스가 v0.5.1 기능과 연결돼 있는지 확인한다."""

    def test_version_bumped(self):
        self.assertEqual(__version__, "0.5.3")

    def test_app_wires_upscale_and_adb_checkbox(self):
        with open(os.path.join(ROOT, "kazena_helper", "app.py"), encoding="utf-8") as f:
            source = f.read()
        self.assertIn("최소화 시 ADB 직접 캡처", source)
        self.assertIn("capture_mirror_smart", source)
        self.assertIn("prepare_for_ocr", source)
        self.assertIn("adb_capture_var", source)
        # 읽기 전용 원칙: 앱 어디에도 adb 조작 명령이 없다.
        self.assertNotIn("shell input", source)
        self.assertNotIn("input tap", source)

    def test_capture_module_has_no_input_manipulation(self):
        with open(os.path.join(ROOT, "kazena_helper", "capture.py"), encoding="utf-8") as f:
            source = f.read()
        self.assertIn('ADB_SCREENCAP_ARGS = ("exec-out", "screencap", "-p")', source)
        self.assertNotIn("keyevent", source)
        self.assertNotIn("swipe", source)


if __name__ == "__main__":
    unittest.main()
