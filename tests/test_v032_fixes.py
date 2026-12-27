"""v0.3.2 점검 회귀 N-1/N-2/N-3/N-5 재현 테스트."""
import os
import tempfile
import unittest
from unittest import mock

import os as _os
import sys as _sys

_sys.path.insert(0, _os.path.dirname(_os.path.dirname(_os.path.abspath(__file__))))

from kazena_helper import cards, matching, storage, updater


class TestN1NegativeNote(unittest.TestCase):
    def test_reroll_combatants_not_described_as_card_removal(self):
        r = matching.rank_choices("루크 카일론 린 칼리페 마그나",
                                  card_info=cards.CARD_INFO)
        self.assertIsNone(r["pick"])
        self.assertNotIn("세이브 데이터 제거 추천", r["note"])
        self.assertIn("리세 고민", r["note"])
        for name in ("루크", "카일론", "린", "칼리페", "마그나"):
            self.assertIn(name, r["note"])  # 동점 힌트에 전부 표시

    def test_card_removal_still_described_as_removal(self):
        removal = [n for n, i in cards.CARD_INFO.items()
                   if i.get("tag") == "제거 추천"]
        self.assertTrue(removal)
        r = matching.rank_choices(removal[0], card_info=cards.CARD_INFO)
        self.assertIsNone(r["pick"])
        self.assertIn("제거 추천", r["note"])


class TestN2StorageOSError(unittest.TestCase):
    def test_unreadable_existing_file_does_not_crash(self):
        with tempfile.TemporaryDirectory() as d:
            path = os.path.join(d, "settings.json")
            with open(path, "w", encoding="utf-8") as f:
                f.write("{}")
            real_open = open

            def flaky(file, *a, **kw):
                if str(file) == path and "rb" in (a[0] if a else kw.get("mode", "")):
                    raise OSError("읽기 실패 흉내")
                return real_open(file, *a, **kw)

            with mock.patch("builtins.open", flaky):
                self.assertTrue(storage.save_json(path, {"owned": ["린"]}))
            self.assertEqual(storage.load_json(path, {}), {"owned": ["린"]})


class TestN3RedirectHandle(unittest.TestCase):
    def test_redirect_reject_closes_output(self):
        release = updater.ReleaseInfo(
            tag="v9.9.9", version="9.9.9",
            asset_url="https://github.com/skimgh20/Kazena-helper/releases/download/v9.9.9/Kazena-Helper.exe",
            asset_size=10, html_url="", asset_digest="")
        response = mock.Mock()
        response.geturl.return_value = "https://evil.example.com/x.exe"
        closed = []
        real_close = os.close

        def tracking_close(fd):
            closed.append(fd)
            return real_close(fd)

        with tempfile.TemporaryDirectory() as d:
            with mock.patch.object(updater.os, "close", tracking_close):
                with self.assertRaises(updater.UpdateError):
                    updater._download_once(
                        release, d,
                        opener=lambda req, timeout=None: response)
        response.close.assert_called()
        self.assertTrue(closed, "리다이렉트 거부 시 출력 파일 핸들이 안 닫힘")


class TestN5ParticleEdge(unittest.TestCase):
    def test_short_name_before_particle_not_matched(self):
        names = matching.match_names("구원\n의 빛", ["구원"])
        self.assertEqual(names, [])

    def test_short_name_alone_still_matched(self):
        names = matching.match_names("구원", ["구원"])
        self.assertEqual([n["name"] for n in names], ["구원"])


if __name__ == "__main__":
    unittest.main()
