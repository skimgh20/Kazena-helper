"""화면 안내가 실제로 뜨는지 확인하는 UI 테스트.

디스플레이가 없으면 건너뛴다. 실패 경로(창 없음/OCR 없음/캡처 없음)에서
안내 문구가 상태 라벨·결과 칸에 표시되는지 본다.
"""

import os
import sys
import tempfile
import tkinter as tk
import unittest

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

from kazena_helper import app as app_module
from kazena_helper import capture, storage


class AppUiTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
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

    def test_seven_tabs(self):
        self.assertEqual(self.app.notebook.index("end"), 7)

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
        self.assertIn("숨 고르기", text)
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


if __name__ == "__main__":
    unittest.main()
