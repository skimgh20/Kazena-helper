"""v0.3.1 — 검수 전달문 실측 케이스 회귀 테스트."""

import hashlib
import unittest

import os as _os
import sys as _sys

_sys.path.insert(0, _os.path.dirname(_os.path.dirname(_os.path.abspath(__file__))))

from kazena_helper import cards, logic, matching, ocr, updater


def names(result):
    return [c["name"] for c in result["choices"]]


class CardNameFixes(unittest.TestCase):
    def test_h1_sumdorigi_matches_and_is_pick(self):
        result = matching.rank_choices("숨돌리기 속사탄", card_info=cards.CARD_INFO)
        self.assertIn("숨돌리기", names(result))
        self.assertEqual(result["pick"]["name"], "숨돌리기")

    def test_h1_old_spelling_alias(self):
        result = matching.rank_choices("숨 고르기", card_info=cards.CARD_INFO)
        self.assertEqual(names(result), ["숨돌리기"])

    def test_h2_previously_missing_cards_match(self):
        missing = [
            "발사 준비", "코왈스키 경", "사냥 본능", "단검 방사", "빠른 해결법",
            "딩고 하울링", "화룡의 보석", "승룡각", "공방일체", "향족의 정신",
            "비탄의 메아리", "즉결 심판", "칠흑의 송시", "운명을 삼킨 꽃",
            "발도", "흑운 오의 : 잔", "흑운 오의 : 멸", "흑운 심법",
            "검의 비", "극광 전개", "파도의 가호", "작전 분석", "소용돌이",
            "사운드 체크", "뮤직 스타트", "비명을 질러 봐",
        ]
        for card in missing:
            with self.subTest(card=card):
                result = matching.rank_choices(card, card_info=cards.CARD_INFO)
                self.assertIn(card, names(result))


class ShortNameBoundary(unittest.TestCase):
    def test_m1_no_substring_false_positives(self):
        for text in ("플레이", "디스플레이", "릴레이", "그린", "페이지", "구원의 빛"):
            with self.subTest(text=text):
                result = matching.rank_choices(text, card_info=cards.CARD_INFO)
                self.assertEqual(result["choices"], [])

    def test_m1_short_names_still_match_as_words(self):
        result = matching.rank_choices("레이 린 페이", card_info=cards.CARD_INFO)
        self.assertEqual(set(names(result)), {"레이", "린", "페이"})


class WordingFixes(unittest.TestCase):
    def test_m2_combo_missing_wording(self):
        # 로스바이세+티페라 보유 시 마지막 자리는 딜러/탱커 포함이라 서포터로 단정하면 안 됨
        rec = logic.recommend({"로스바이세", "티페라"})
        joined = " ".join(" ".join(missing) for _combo, missing in rec["near"])
        self.assertNotIn("서포터 1명", joined)
        self.assertIn("마지막 1자리", joined)

    def test_removal_only_note(self):
        result = matching.rank_choices("속사탄", card_info=cards.CARD_INFO)
        self.assertIsNone(result["pick"])
        self.assertIn("제거 추천", result["note"])
        self.assertNotIn("근거 데이터가 없어서", result["note"])

    def test_h3_tie_note_has_role_hint(self):
        result = matching.rank_choices("휴고 메이린", card_info=cards.CARD_INFO)
        self.assertIsNone(result["pick"])
        self.assertIn("차선 기준", result["note"])


class UpdaterDigest(unittest.TestCase):
    def test_m6_digest_parsed_and_verified(self):
        body = b"MZ" + b"x" * 100
        digest = "sha256:" + hashlib.sha256(body).hexdigest()
        payload = {
            "tag_name": "v9.9.9",
            "html_url": "https://github.com/skimgh20/Kazena-helper/releases/tag/v9.9.9",
            "assets": [{
                "name": "Kazena-Helper.exe",
                "browser_download_url": "https://github.com/skimgh20/Kazena-helper/releases/download/v9.9.9/Kazena-Helper.exe",
                "size": len(body),
                "digest": digest,
            }],
        }
        release = updater._release_from_payload(payload)
        self.assertEqual(release.asset_digest, digest)

        class Resp:
            def __enter__(self):
                return self

            def __exit__(self, *a):
                return False

            def read(self, n=-1):
                chunk, self._b = self._b[:n], self._b[n:]
                return chunk

            def geturl(self):
                return "https://objects.githubusercontent.com/x"

            _b = body

        import tempfile
        with tempfile.TemporaryDirectory() as tmp:
            path = updater.download_update(
                release, tmp, opener=lambda req, timeout=0: Resp())
            self.assertTrue(path.endswith(".tmp"))

    def test_m6_bad_digest_rejected(self):
        body = b"MZ" + b"x" * 10
        release = updater.ReleaseInfo(
            tag="v9.9.9", version="9.9.9",
            asset_url="https://github.com/a/b/releases/download/v9.9.9/Kazena-Helper.exe",
            asset_size=len(body),
            asset_digest="sha256:" + "0" * 64,
        )

        class Resp:
            _b = body

            def __enter__(self):
                return self

            def __exit__(self, *a):
                return False

            def read(self, n=-1):
                chunk, self._b = self._b[:n], self._b[n:]
                return chunk

            def geturl(self):
                return release.asset_url

        import tempfile
        with tempfile.TemporaryDirectory() as tmp:
            with self.assertRaises(updater.UpdateError):
                updater.download_update(
                    release, tmp, opener=lambda req, timeout=0: Resp())


class OcrBom(unittest.TestCase):
    def test_bom_stripped(self):
        self.assertEqual(ocr.parse_ocr_output("\ufeff베로니카\n휴고"), "베로니카\n휴고")


if __name__ == "__main__":
    unittest.main()
