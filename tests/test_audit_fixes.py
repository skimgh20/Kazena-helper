"""독립 점검에서 발견·수정한 오류의 회귀 테스트."""

import os
import struct
import sys
import unittest
import zlib

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

from kazena_helper import capture, cards, imaging, matching


def _chunk(tag, payload):
    body = tag + payload
    return struct.pack(">I", len(payload)) + body + struct.pack(
        ">I", zlib.crc32(body) & 0xFFFFFFFF
    )


class ImagingGuardTest(unittest.TestCase):
    def test_short_ihdr_is_image_error_not_struct_error(self):
        png = b"\x89PNG\r\n\x1a\n" + struct.pack(">I", 5) + b"IHDR" + b"\x00" * 9
        with self.assertRaises(imaging.ImageError):
            imaging.decode_png(png)

    def test_huge_dimensions_rejected(self):
        ihdr = struct.pack(">IIBBBBB", 100000, 100000, 8, 2, 0, 0, 0)
        png = b"\x89PNG\r\n\x1a\n" + _chunk(b"IHDR", ihdr) + _chunk(b"IEND", b"")
        with self.assertRaises(imaging.ImageError):
            imaging.decode_png(png)

    def test_png_roundtrip_still_works(self):
        img = imaging.PixelImage(2, 2, bytes(range(12)))
        back = imaging.decode_png(img.to_png())
        self.assertEqual((back.width, back.height), (2, 2))
        self.assertEqual(back.rgb, img.rgb)


class MatchingOverlapTest(unittest.TestCase):
    def test_no_fuzzy_ghost_inside_exact_name(self):
        result = matching.rank_choices(
            "베로니카 휴고 린", owned=set(), card_info=cards.CARD_INFO
        )
        names = [c["name"] for c in result["choices"]]
        self.assertNotIn("아니카", names)
        self.assertEqual(result["pick"]["name"], "베로니카")

    def test_long_card_name_wins_over_short(self):
        result = matching.rank_choices(
            "진혼의 탄환 종언", owned=set(), card_info=cards.CARD_INFO
        )
        names = [c["name"] for c in result["choices"]]
        self.assertEqual(names, ["진혼의 탄환 : 종언"])


class PickWindowTest(unittest.TestCase):
    def test_browser_and_explorer_not_picked(self):
        self.assertIsNone(
            capture.pick_window([(1, "Genymobile/scrcpy - GitHub - Chrome")])
        )
        self.assertIsNone(capture.pick_window([(1, "scrcpy 폴더 - 파일 탐색기")]))

    def test_exact_title_preferred(self):
        found = capture.pick_window(
            [(1, "scrcpy"), (2, capture.MIRROR_WINDOW_TITLE)]
        )
        self.assertEqual(found[0], 2)


if __name__ == "__main__":
    unittest.main()
