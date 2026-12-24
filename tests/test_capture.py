import os
import struct
import sys
import unittest

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

from kazena_helper import capture, imaging, matching, ocr


def make_image(w=4, h=3):
    rgb = bytes((i * 37) % 256 for i in range(w * h * 3))
    return imaging.PixelImage(w, h, rgb)


def make_bmp(img, bpp=32, top_down=True):
    """테스트용 BMP 바이트 생성 (캡처 결과 형식 흉내)."""
    bytes_per_px = bpp // 8
    row_stride = ((img.width * bytes_per_px + 3) // 4) * 4
    rows = []
    ys = range(img.height) if top_down else reversed(range(img.height))
    for y in ys:
        row = bytearray()
        for x in range(img.width):
            s = (y * img.width + x) * 3
            r, g, b = img.rgb[s:s + 3]
            row += bytes([b, g, r]) + (b"\xff" if bpp == 32 else b"")
        row += b"\x00" * (row_stride - len(row))
        rows.append(bytes(row))
    pixels = b"".join(rows)
    offset = 14 + 40
    header = struct.pack(
        "<IiiHHIIiiII", 40, img.width, -img.height if top_down else img.height,
        1, bpp, 0, len(pixels), 0, 0, 0, 0,
    )
    return b"BM" + struct.pack("<IHHI", offset + len(pixels), 0, 0, offset) + header + pixels


class ImagingTest(unittest.TestCase):
    def test_png_roundtrip(self):
        img = make_image(7, 5)
        back = imaging.decode_png(img.to_png())
        self.assertEqual((back.width, back.height), (7, 5))
        self.assertEqual(back.rgb, img.rgb)

    def test_bmp_roundtrip_32_and_24(self):
        img = make_image(5, 4)
        for bpp in (32, 24):
            for top_down in (True, False):
                back = imaging.decode_bmp(make_bmp(img, bpp=bpp, top_down=top_down))
                self.assertEqual(back.rgb, img.rgb, f"bpp={bpp} top_down={top_down}")

    def test_ppm_roundtrip(self):
        img = make_image(3, 3)
        back = imaging.decode_ppm(img.to_ppm())
        self.assertEqual(back.rgb, img.rgb)

    def test_crop_clamps(self):
        img = make_image(10, 10)
        cropped = img.crop(-5, -5, 4, 4)
        self.assertEqual((cropped.width, cropped.height), (4, 4))
        cropped2 = img.crop(8, 8, 100, 100)
        self.assertEqual((cropped2.width, cropped2.height), (2, 2))

    def test_scaled_to_fit(self):
        img = make_image(100, 50)
        small, scale = img.scaled_to_fit(50, 50)
        self.assertEqual((small.width, small.height), (50, 25))
        self.assertAlmostEqual(scale, 0.5)
        same, scale2 = img.scaled_to_fit(200, 200)
        self.assertIs(same, img)
        self.assertEqual(scale2, 1.0)

    def test_bad_images_raise(self):
        with self.assertRaises(imaging.ImageError):
            imaging.decode_png(b"not a png")
        with self.assertRaises(imaging.ImageError):
            imaging.decode_bmp(b"BM" + b"\x00" * 10)
        with self.assertRaises(imaging.ImageError):
            imaging.PixelImage(2, 2, b"\x00" * 3)


class CapturePickTest(unittest.TestCase):
    def test_pick_exact_title_first(self):
        windows = [(1, "scrcpy"), (2, capture.MIRROR_WINDOW_TITLE)]
        self.assertEqual(capture.pick_window(windows)[0], 2)

    def test_pick_hint(self):
        # 'scrcpy - ...'는 콘솔 창일 수 있어 제외, 모델명 제목 창을 고른다
        windows = [(1, "메모장"), (2, "SM-S931N"), (3, "scrcpy - 폰")]
        self.assertEqual(capture.pick_window(windows)[0], 2)

    def test_pick_none(self):
        self.assertIsNone(capture.pick_window([(1, "메모장"), (2, "카카오톡")]))
        self.assertIsNone(capture.pick_window([]))

    def test_non_windows_capture_raises_with_guidance(self):
        if capture.is_windows():
            self.skipTest("윈도우 환경")
        with self.assertRaises(capture.CaptureError) as ctx:
            capture.capture_mirror_window()
        self.assertIn("윈도우", str(ctx.exception))
        with self.assertRaises(capture.CaptureError):
            capture.capture_full_screen()
        with self.assertRaises(capture.CaptureError):
            capture.find_mirror_window()


class OcrTest(unittest.TestCase):
    def test_parse_output(self):
        self.assertEqual(ocr.parse_ocr_output(" 베로니카 \r\n\r\n휴고\n"), "베로니카\n휴고")
        self.assertEqual(ocr.parse_ocr_output(""), "")
        self.assertEqual(ocr.parse_ocr_output(None), "")

    def test_missing_file(self):
        with self.assertRaises(ocr.OcrFailed):
            ocr.ocr_png("/nonexistent/kazena.png")

    def test_no_engine_guidance(self):
        # 이 환경(리눅스, tesseract 없음 가정)에서 안내 메시지가 나오는지.
        # tesseract가 있으면 실제 인식이 돌 수 있어 건너뛴다.
        if ocr.available_engines():
            self.skipTest(f"OCR 엔진 있음: {ocr.available_engines()}")
        img = make_image(20, 10)
        with self.assertRaises(ocr.OcrUnavailable) as ctx:
            ocr.ocr_image(img)
        self.assertIn("수동 입력", str(ctx.exception))


class MatchingTest(unittest.TestCase):
    def test_exact_match(self):
        found = matching.match_names("베로니카와 휴고 중 선택", ["베로니카", "휴고", "메이린"])
        self.assertEqual([f["name"] for f in found], ["베로니카", "휴고"])
        self.assertTrue(all(f["exact"] for f in found))

    def test_space_insensitive(self):
        found = matching.match_names("숨 고르기 카드", ["숨고르기"])
        self.assertEqual(len(found), 1)

    def test_one_char_misread_allowed_for_long_names(self):
        found = matching.match_names("베로니가 등장", ["베로니카"])
        self.assertEqual(len(found), 1)
        self.assertFalse(found[0]["exact"])

    def test_short_names_no_fuzzy(self):
        # 2글자 이름은 오인식 허용 안 함 (오탐 방지)
        found = matching.match_names("미가 등장", ["미카"])
        self.assertEqual(found, [])

    def test_no_match(self):
        self.assertEqual(matching.match_names("아무것도 없음", ["베로니카"]), [])
        self.assertEqual(matching.match_names("", ["베로니카"]), [])

    def test_long_name_preferred(self):
        found = matching.match_names(
            "진혼의 탄환 : 종언", ["진혼의 탄환", "진혼의 탄환 : 종언"]
        )
        names = [f["name"] for f in found]
        self.assertIn("진혼의 탄환 : 종언", names)

    def test_edit_distance(self):
        self.assertEqual(matching.edit_distance("베로니카", "베로니카"), 0)
        self.assertEqual(matching.edit_distance("베로니카", "베로니가"), 1)
        self.assertGreater(matching.edit_distance("베로니카", "휴고"), 1)


class RankTest(unittest.TestCase):
    def test_pick_higher_tier(self):
        result = matching.rank_choices("하이데마리와 베로니카")
        self.assertIsNotNone(result["pick"])
        self.assertEqual(result["pick"]["name"], "하이데마리")
        self.assertEqual(result["choices"][0]["name"], "하이데마리")

    def test_reroll_verdict_in_ranking(self):
        result = matching.rank_choices("베로니카 린")
        self.assertEqual(result["pick"]["name"], "베로니카")

    def test_unknown_no_pick(self):
        result = matching.rank_choices("오웬 루카스")
        self.assertIsNone(result["pick"])
        self.assertIn("미확인", result["note"])
        self.assertEqual(len(result["choices"]), 2)

    def test_no_choices(self):
        result = matching.rank_choices("알 수 없는 글자")
        self.assertEqual(result["choices"], [])
        self.assertIsNone(result["pick"])

    def test_owned_context(self):
        result = matching.rank_choices("테네브리아", owned={"테네브리아"})
        reasons = " ".join(result["choices"][0]["reasons"])
        self.assertIn("보유", reasons)

    def test_combo_completion_bonus(self):
        # 힐데+아라벨라 보유 중이면 올가가 조합 완성 보너스를 받는다
        result = matching.rank_choices("올가 오웬", owned={"힐데", "아라벨라"})
        olga = [c for c in result["choices"] if c["name"] == "올가"][0]
        self.assertIn("조합 완성", " ".join(olga["reasons"]))

    def test_card_ranking(self):
        card_info = {
            "숨 고르기": {"owner": "베로니카", "tag": "복제 추천"},
            "속사탄": {"owner": "베로니카", "tag": "제거 추천"},
        }
        result = matching.rank_choices("숨 고르기 속사탄", card_info=card_info)
        self.assertEqual(result["pick"]["name"], "숨 고르기")
        self.assertEqual(result["pick"]["kind"], "카드")


if __name__ == "__main__":
    unittest.main()
