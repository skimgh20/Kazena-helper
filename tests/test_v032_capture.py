"""실기기 피드백: scrcpy 콘솔 창을 미러링 창으로 오인하는 문제."""
import unittest

import os as _os
import sys as _sys

_sys.path.insert(0, _os.path.dirname(_os.path.dirname(_os.path.abspath(__file__))))

from kazena_helper import capture


class PickMirrorWindowTest(unittest.TestCase):
    def test_console_excluded_model_window_picked(self):
        windows = [
            (1, "scrcpy - SM-S942N", "ConsoleWindowClass", 800, 400),
            (2, "SM-S942N", "SDL_app", 450, 960),
        ]
        self.assertEqual(capture.pick_window(windows)[0], 2)

    def test_console_only_returns_none(self):
        windows = [(1, "scrcpy - SM-S942N", "ConsoleWindowClass", 800, 400)]
        self.assertIsNone(capture.pick_window(windows))

    def test_scrcpy_prefix_without_class_not_picked(self):
        # 클래스 정보가 없으면 'scrcpy - 모델명'은 콘솔일 수 있어 제외
        windows = [(1, "scrcpy - SM-S942N"), (2, "SM-S942N")]
        self.assertEqual(capture.pick_window(windows)[0], 2)

    def test_sdl_window_preferred_largest(self):
        windows = [
            (1, "SM-S942N", "SDL_app", 300, 600),
            (2, "SM-S942N", "SDL_app", 450, 960),
        ]
        self.assertEqual(capture.pick_window(windows)[0], 2)

    def test_helper_title_still_first(self):
        windows = [
            (1, "SM-S942N", "SDL_app", 450, 960),
            (2, capture.MIRROR_WINDOW_TITLE, "SDL_app", 450, 960),
        ]
        self.assertEqual(capture.pick_window(windows)[0], 2)


if __name__ == "__main__":
    unittest.main()
