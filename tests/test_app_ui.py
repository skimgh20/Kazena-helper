"""화면 안내가 실제로 뜨는지 확인하는 UI 테스트.

디스플레이가 없으면 건너뛴다. 실패 경로(창 없음/OCR 없음/캡처 없음)에서
안내 문구가 상태 라벨·결과 칸에 표시되는지 본다.
"""

import os
import sys
import tempfile
import time
import unittest
from unittest import mock

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

# tkinter(libtk)가 없는 헤드리스 환경에서도 discover가 깨지지 않게 건너뛴다.
try:
    import tkinter as tk
    from kazena_helper import app as app_module
    _UI_IMPORT_ERROR = None
except Exception as _exc:  # ImportError, OSError(libtk 없음) 등
    tk = None
    app_module = None
    _UI_IMPORT_ERROR = _exc

from kazena_helper import capture, storage


class AppUiTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        if app_module is None:
            raise unittest.SkipTest(f"tkinter 사용 불가: {_UI_IMPORT_ERROR}")
        cls.tmp = tempfile.TemporaryDirectory()
        cls._orig_settings_path = app_module.settings_path
        settings_file = os.path.join(cls.tmp.name, "settings.json")
        app_module.settings_path = lambda: settings_file
        cls.settings_file = settings_file
        try:
            cls.app = app_module.KazenaHelper()
        except tk.TclError:
            app_module.settings_path = cls._orig_settings_path
            raise unittest.SkipTest("디스플레이 없음")
        cls.app.update_idletasks()

    @classmethod
    def tearDownClass(cls):
        if hasattr(cls, "app"):
            cls.app.destroy()
        app_module.settings_path = cls._orig_settings_path
        cls.tmp.cleanup()

    def test_tabs(self):
        # 가이드·보유·추천·리세·인식·카드·검색·체크·일정 = 9탭 (v0.5.0 검색 탭 추가)
        self.assertEqual(self.app.notebook.index("end"), 9)

    def test_capture_without_window_shows_guidance(self):
        if capture.is_windows():
            self.skipTest("윈도우에서는 실제 창 상태에 따라 달라짐")
        self.app._capture_mirror()
        self.assertIn("윈도우", self.app.capture_status.cget("text"))

    def test_ocr_without_image_shows_guidance(self):
        self.app.capture_image = None
        self.app._run_ocr()
        self.assertIn("먼저 캡처", self.app.capture_status.cget("text"))

    def test_save_without_capture_shows_guidance(self):
        self.app.capture_image = None
        self.app._save_capture()
        self.assertIn("저장할 캡처가 없어", self.app.capture_status.cget("text"))

    def test_manual_rank_pick(self):
        self.app.manual_var.set("베로니카 린")
        self.app._manual_rank()
        self.assertIn("1순위: 베로니카", self.app.pick_label.cget("text"))

    def test_manual_rank_unknown(self):
        self.app.manual_var.set("오웬 루카스")
        self.app._manual_rank()
        self.assertIn("미확인", self.app.pick_label.cget("text"))

    def test_manual_empty_shows_guidance(self):
        self.app.manual_var.set("   ")
        self.app._manual_rank()
        self.assertIn("먼저 적어줘", self.app.capture_status.cget("text"))

    def test_card_detail_unknown_combatant(self):
        from kazena_helper import data

        idx = data.ALL_COMBATANTS.index("달리아")
        self.app.card_listbox.selection_clear(0, "end")
        self.app.card_listbox.selection_set(idx)
        self.app._show_card_detail()
        text = self.app.card_detail.get("1.0", "end")
        self.assertIn("미확인", text)

    def test_card_detail_known_combatant(self):
        from kazena_helper import data

        idx = data.ALL_COMBATANTS.index("베로니카")
        self.app.card_listbox.selection_clear(0, "end")
        self.app.card_listbox.selection_set(idx)
        self.app._show_card_detail()
        text = self.app.card_detail.get("1.0", "end")
        self.assertIn("숨돌리기", text)
        self.assertIn("파티와 AP", text)
        self.assertIn("kazena.co.kr", text)

    def test_settings_saved_with_tab(self):
        self.app.notebook.select(4)
        self.app.save_settings()
        saved = storage.load_json(self.settings_file, {})
        self.assertEqual(saved.get("tab"), 4)
        self.assertIn("owned", saved)

    def test_corrupt_settings_backup_recovery(self):
        path = os.path.join(self.tmp.name, "corrupt.json")
        storage.save_json(path, {"owned": ["베로니카"], "tab": 2})
        storage.save_json(path, {"owned": ["휴고"], "tab": 3})
        with open(path, "w", encoding="utf-8") as f:
            f.write("{깨짐")
        recovered = storage.load_json(path, {})
        self.assertEqual(recovered.get("owned"), ["베로니카"])

    def test_checklist_preset_persists(self):
        self.app._apply_party_preset(["메이린", "베로니카", "레이"])
        self.assertEqual(set(self.app.checklist["favorite_combatants"]),
                         {"메이린", "베로니카", "레이"})
        saved = storage.load_json(self.settings_file, {})
        self.assertIn("메이린", saved.get("checklist", {}).get("favorite_combatants", []))

    def test_mini_mode_toggle(self):
        self.app._enter_mini()
        self.assertTrue(self.app.mini_mode)
        self.app._exit_mini()
        self.assertFalse(self.app.mini_mode)

    def test_schedule_tab_has_coupon_and_d_day(self):
        self.app._refresh_schedule_text()
        text = self.app.schedule_text.get("1.0", "end")
        self.assertIn("ROAD2027MAP", text)
        self.assertIn("시즌6 픽업 일정", text)

    def test_capture_tab_has_split_toggle(self):
        self.assertIsNotNone(self.app.split_three_var)
        self.assertIn(self.app.split_three_var.get(), (True, False))

    def test_adb_capture_checkbox_default_on_and_saved(self):
        # v0.5.1: "최소화 시 ADB 직접 캡처" 체크박스 기본 ON, 설정 저장.
        self.assertTrue(self.app.adb_capture_var.get())
        self.app.adb_capture_var.set(False)
        self.app.save_settings()
        saved = storage.load_json(self.settings_file, {})
        self.assertIs(saved.get("adb_capture"), False)
        self.app.adb_capture_var.set(True)
        self.app.save_settings()

    def test_capture_mirror_uses_smart_adb_fallback(self):
        from kazena_helper import imaging

        img = imaging.PixelImage(4, 3, bytes(36))
        label = "폰 원본 직접 캡처 (ADB · 4×3)"
        with mock.patch.object(app_module.capture, "capture_mirror_smart",
                               return_value=(img, label)) as smart:
            self.app._capture_mirror()
        self.assertTrue(smart.called)
        self.assertEqual(smart.call_args.kwargs.get("allow_adb"), True)
        self.assertIn(label, self.app.capture_status.cget("text"))

    def test_run_ocr_upscales_small_image_for_ocr_only(self):
        # v0.5.1: 작은 캡처는 OCR에만 확대본을 넘기고 원본 좌표계는 유지한다.
        from kazena_helper import imaging

        img = imaging.PixelImage(300, 170, bytes(300 * 170 * 3))
        self.app._set_capture_image(img, "테스트")
        expected = imaging.prepare_for_ocr(img)
        self.assertGreater(expected.width, img.width)
        seen = {}

        def fake_ocr(image, split, owned, targets):
            seen["size"] = (image.width, image.height)
            return "베로니카 린", "fake", False

        self.app.capture_status.configure(text="")
        with mock.patch.object(self.app, "_ocr_with_split", fake_ocr):
            self.app._run_ocr()
            deadline = time.time() + 10
            while time.time() < deadline:
                self.app.update()
                if ("size" in seen
                        and "인식 완료" in self.app.capture_status.cget("text")):
                    break
                time.sleep(0.02)
        self.assertEqual(seen.get("size"), (expected.width, expected.height))
        self.assertEqual((self.app.capture_image.width, self.app.capture_image.height),
                         (300, 170))
        self.assertIn("인식 완료", self.app.capture_status.cget("text"))


if __name__ == "__main__":
    unittest.main()
