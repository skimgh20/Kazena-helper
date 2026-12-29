"""v0.4.0 회귀 테스트.

- 데이터 분리(game_data.json) + 검증 스크립트
- F-1 오를레아 고유 카드 / R-3 누락 카드·태그 / R-4 활성 8명
- R-1 다른 SDL 앱 오인 방지 / L-4 최소화 창 / R-2 OCR 콘솔 창 숨김
- 3칸 분할 인식 기하 / D-Day / L-2 혼합 안내 / 체크리스트 저장
- 원격 데이터 SHA-256 검증 캐시
"""

import copy
import hashlib
import json
import os
import subprocess
import sys
import tempfile
import types
import unittest
from datetime import date, datetime
from unittest import mock

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

from kazena_helper import (capture, cards, data, data_bundle, imaging, matching,
                           ocr, remote_data, schedule, storage, validation)

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DATA_PATH = os.path.join(ROOT, "kazena_helper", "data", "game_data.json")
MANIFEST_PATH = os.path.join(ROOT, "kazena_helper", "data", "sync_manifest.json")
BUNDLE_PATH = os.path.join(ROOT, "kazena_helper", "data_bundle.py")


class DataSeparationTest(unittest.TestCase):
    def test_game_data_json_exists_and_is_valid(self):
        self.assertTrue(os.path.isfile(DATA_PATH))
        self.assertEqual(validation.validate_file(DATA_PATH, MANIFEST_PATH, BUNDLE_PATH), [])

    def test_embedded_bundle_matches_json_and_acts_as_fallback(self):
        with open(DATA_PATH, encoding="utf-8") as f:
            payload = json.load(f)
        self.assertEqual(json.loads(data_bundle.GAME_DATA_JSON), payload)
        self.assertEqual(validation.validate_bundle(DATA_PATH, BUNDLE_PATH), [])
        missing = os.path.join(ROOT, "no-such-game-data.json")
        with mock.patch.object(data, "resolve_data_path", lambda: missing):
            self.assertEqual(data.load_payload(), payload)

    def test_module_constants_loaded_from_json(self):
        with open(DATA_PATH, encoding="utf-8") as f:
            payload = json.load(f)
        self.assertEqual(data.DATA_DATE, payload["data_date"])
        self.assertEqual(data.ALL_COMBATANTS, [
            name for names in payload["combatants_by_job"].values() for name in names
        ])
        self.assertEqual(cards.COMBATANT_CARDS, payload["cards"]["combatant_cards"])
        self.assertEqual(cards.CARD_DATA_DATE, payload["card_data_date"])

    def test_backward_compatible_exports(self):
        for name in ("JOB_ROLE", "COMBATANTS_BY_JOB", "ALL_COMBATANTS", "JOB_OF",
                     "UNRELEASED", "TIER", "TIER_ORDER", "NOTES", "COMBOS",
                     "PARTY_PRESETS", "SPECIAL_POOL", "SPECIAL_RULES",
                     "REROLL_VERDICT", "COUPONS", "PICKUPS", "EVENTS", "SCHEDULE",
                     "DATA_DATE", "DATA_SOURCE"):
            self.assertTrue(hasattr(data, name), name)
        self.assertIsInstance(data.REROLL_VERDICT["베로니카"], tuple)
        self.assertEqual(len(data.REROLL_VERDICT["베로니카"]), 2)
        for name in ("COMBATANT_CARDS", "CARD_INFO", "CARD_ALIASES",
                     "CARD_DATA_DATE", "CARD_SOURCE", "COPY_CARDS", "REMOVE_CARDS"):
            self.assertTrue(hasattr(cards, name), name)

    def test_validate_cli_passes(self):
        proc = subprocess.run(
            [sys.executable, os.path.join(ROOT, "scripts", "validate_data.py")],
            capture_output=True, text=True, encoding="utf-8", errors="replace",
            timeout=60,
        )
        self.assertEqual(proc.returncode, 0, proc.stdout + proc.stderr)


class ValidationRulesTest(unittest.TestCase):
    def setUp(self):
        with open(DATA_PATH, encoding="utf-8") as f:
            self.base = json.load(f)

    def _errors(self, mutate):
        payload = copy.deepcopy(self.base)
        mutate(payload)
        return validation.validate_payload(payload)

    def test_missing_required_key(self):
        errors = self._errors(lambda p: p.pop("coupons"))
        self.assertTrue(any("coupons" in e for e in errors), errors)

    def test_duplicate_and_empty_card_rejected(self):
        def dup(p):
            p["cards"]["combatant_cards"]["레이"]["cards"].append("어둠의 참격")
        self.assertTrue(any("중복" in e for e in self._errors(dup)))

        def empty(p):
            p["cards"]["combatant_cards"]["레이"]["cards"].append("  ")
        self.assertTrue(any("빈 문자열" in e for e in self._errors(empty)))

    def test_empty_card_list_rejected(self):
        def clear(p):
            p["cards"]["combatant_cards"]["레이"]["cards"] = []
        self.assertTrue(any("비어 있음" in e for e in self._errors(clear)))

    def test_coupon_iso_date_required(self):
        def bad(p):
            p["coupons"][0]["until"] = "2026-12-31 23:59"
        self.assertTrue(any("until" in e for e in self._errors(bad)))

        def wrong_deadline(p):
            p["coupons"][0]["until"] = "2026-12-30T23:59:59+09:00"
        self.assertTrue(any("ROAD2027MAP" in e for e in self._errors(wrong_deadline)))

    def test_pickup_and_event_dates_checked(self):
        def bad_pickup(p):
            p["pickups"][0]["end"] = "2026-12-01"
        self.assertTrue(any("앞섬" in e for e in self._errors(bad_pickup)))

        def bad_event(p):
            p["events"][0]["start"] = "12/19 11:00"
        self.assertTrue(any("events[0].start" in e for e in self._errors(bad_event)))

        def bad_event_order(p):
            p["events"][0]["end"] = "2026-12-18T00:00:00+09:00"
        self.assertTrue(any("앞섬" in e for e in self._errors(bad_event_order)))

    def test_tag_consistency_checked(self):
        def unknown_remove(p):
            p["cards"]["remove_cards"].append("없는 카드")
        self.assertTrue(any("remove_cards" in e for e in self._errors(unknown_remove)))

        def overlap(p):
            p["cards"]["copy_cards"].append("속사탄")
        self.assertTrue(any("동시에" in e for e in self._errors(overlap)))

        def missing_copy_tag(p):
            p["cards"]["copy_cards"].remove("검의 비")
        self.assertTrue(any("검의 비" in e for e in self._errors(missing_copy_tag)))

    def test_manifest_mismatch_detected(self):
        with tempfile.TemporaryDirectory() as tmp:
            manifest = os.path.join(tmp, "sync_manifest.json")
            with open(manifest, "w", encoding="utf-8") as f:
                json.dump({"schema_version": 1, "file": "game_data.json",
                           "size": 1, "sha256": "0" * 64}, f)
            errors = validation.validate_manifest(DATA_PATH, manifest)
            self.assertTrue(any("size" in e for e in errors))
            self.assertTrue(any("sha256" in e for e in errors))


class CardDataFixesTest(unittest.TestCase):
    def test_f1_orlea_unique_cards(self):
        self.assertEqual(
            cards.COMBATANT_CARDS["오를레아"]["cards"],
            ["성스러운 향로", "성장 촉진", "귀찮아", "성장하는 피조물", "빛의 의지"],
        )
        for old in ("공격해, 얘들아", "빛의 치유", "구원"):
            self.assertNotIn(old, cards.COMBATANT_CARDS["오를레아"]["cards"])
        result = matching.rank_choices("성스러운 향로 성장 촉진", card_info=cards.CARD_INFO)
        names = [c["name"] for c in result["choices"]]
        self.assertEqual(set(names), {"성스러운 향로", "성장 촉진"})
        self.assertEqual(cards.CARD_INFO["성스러운 향로"]["owner"], "오를레아")

    def test_r3_missing_unique_cards_present(self):
        expected = {
            "칼리페": ["대검 아퀼라", "위압", "재집결"],
            "티페라": ["형상 결집", "창조와 파괴", "쌍생성"],
            "루크": ["은밀한 장전"],
            "하이데마리": ["한 줄기 빛"],
        }
        for owner, names in expected.items():
            for name in names:
                with self.subTest(card=name):
                    self.assertIn(name, cards.COMBATANT_CARDS[owner]["cards"])
                    self.assertIn(name, cards.CARD_INFO)
                    self.assertEqual(cards.CARD_INFO[name]["owner"], owner)

    def test_r3_copy_and_remove_tags(self):
        for name in ("검의 비", "극광 전개", "비명을 질러 봐", "공허한 선고"):
            self.assertEqual(cards.CARD_INFO[name]["tag"], "복제 추천", name)
        for name in ("형상 결집", "창조와 파괴", "파도의 가호", "소용돌이",
                     "콜 & 리스폰스", "포토 타임"):
            self.assertEqual(cards.CARD_INFO[name]["tag"], "제거 추천", name)
        # 추천 태그가 실제 순위에 반영되는지
        cases = [
            ("검의 비 검막", "검의 비"),
            ("비명을 질러 봐 해체의 미학", "비명을 질러 봐"),
            ("숨돌리기 속사탄", "숨돌리기"),
        ]
        for text, winner in cases:
            with self.subTest(text=text):
                result = matching.rank_choices(text, card_info=cards.CARD_INFO)
                self.assertIsNotNone(result["pick"])
                self.assertEqual(result["pick"]["name"], winner)
        # 둘 다 제거 추천인 선택지는 이제 둘 다 인식되고, 막지 않고 미확인 처리
        for text, names in [
            ("파도의 가호 물의 화살", {"파도의 가호", "물의 화살"}),
            ("콜 & 리스폰스 팬 서비스", {"콜 & 리스폰스", "팬 서비스"}),
            ("형상 결집 물질 분해", {"형상 결집", "물질 분해"}),
        ]:
            with self.subTest(text=text):
                result = matching.rank_choices(text, card_info=cards.CARD_INFO)
                self.assertIsNone(result["pick"])
                self.assertEqual({c["name"] for c in result["choices"]}, names)
                self.assertTrue(all(c["score"] == -20 for c in result["choices"]))
                self.assertIn("제거 추천", result["note"])
        # 새로 인식된 카드 + 제거 추천 카드가 섞이면 경고가 남는다
        mixed = matching.rank_choices("한 줄기 빛 검광", card_info=cards.CARD_INFO)
        self.assertIsNone(mixed["pick"])
        self.assertIn("한 줄기 빛", [c["name"] for c in mixed["choices"]])
        self.assertIn("검광", mixed["note"])
        self.assertIn("제거 추천", mixed["note"])

    def test_r4_active_eight_combatants(self):
        expected = {
            "레이": (["어둠의 참격", "공명하는 어둠", "간식 시간", "암흑 응집", "포식자의 칼날"],
                     "공허", "4★", "컨트롤러"),
            "블레이즈벨": (["흩날리는 불꽃", "화염의 손길", "프레이야의 축복", "공명하는 불꽃", "불꽃의 잔영"],
                         "정의", "5★", "컨트롤러"),
            "베릴": (["빈틈 발견", "충전탄", "숨겨온 초코바", "무제한 화력", "중화기 전문가"],
                     "정의", "4★", "레인저"),
            "카시우스": (["팝 아이드 파퍼", "데블 다이스", "카드 섞기", "다이스 트릭", "조커"],
                       "본능", "4★", "컨트롤러"),
            "트리사": (["단검 꺼내기", "저주 부여", "그림자 장전", "급소 공격", "저주 도려내기"],
                      "공허", "4★", "사이오닉"),
            "아니카": (["이그니션 슬래시", "쇼크 건", "리로딩", "워밍 업", "램페이지 트리거"],
                      "본능", "4★", "스트라이커"),
            "아미르": (["호버링 메탈", "메탈 피어스", "금속 추출", "풀 메탈 허리케인", "아이언 스킨"],
                      "질서", "4★", "뱅가드"),
            "에테아": (["채집 시간이야", "검수 프로토콜", "충전 타임", "오늘의 당번은"],
                      "공허", "5★", "컨트롤러"),
        }
        for name, (card_names, element, rarity, job) in expected.items():
            with self.subTest(name=name):
                info = cards.COMBATANT_CARDS[name]
                self.assertEqual(info["cards"], card_names)
                self.assertEqual(info["element"], element)
                self.assertEqual(info["rarity"], rarity)
                self.assertEqual(info["job"], job)
                self.assertEqual(data.JOB_OF[name], job)
                self.assertTrue(info["source"].startswith("https://kazena.co.kr/"))
                result = matching.rank_choices(" ".join(card_names), card_info=cards.CARD_INFO)
                found = {c["name"] for c in result["choices"]}
                self.assertEqual(found, set(card_names))


class CaptureWindowTest(unittest.TestCase):
    def test_r1_other_sdl_game_ignored(self):
        windows = [
            (1, "Other SDL Game", "SDL_app", 1920, 1080),
            (2, "SM-S942N", "SDL_app", 450, 960),
        ]
        self.assertEqual(capture.pick_window(windows)[0], 2)

    def test_r1_only_other_sdl_returns_none(self):
        windows = [
            (1, "Other SDL Game", "SDL_app", 1920, 1080),
            (2, "RetroArch", "SDL_app", 1280, 720),
        ]
        self.assertIsNone(capture.pick_window(windows))

    def test_r1_sdl_scrcpy_hints(self):
        self.assertEqual(
            capture.pick_window([(1, "scrcpy - phone", "SDL_app", 400, 800)])[0], 1)
        self.assertEqual(
            capture.pick_window([(1, capture.MIRROR_WINDOW_TITLE, "SDL_app", 400, 800)])[0], 1)
        self.assertEqual(
            capture.pick_window([(1, "카제나 미러링", "SDL_app", 400, 800)])[0], 1)

    def test_l4_minimized_window_deprioritized(self):
        windows = [
            (1, "SM-S942N", "SDL_app", 450, 960, True),
            (2, "SM-S942N", "SDL_app", 300, 600, False),
        ]
        self.assertEqual(capture.pick_window(windows)[0], 2)

    def test_l4_only_minimized_still_found_for_hint(self):
        windows = [(1, "SM-S942N", "SDL_app", 450, 960, True)]
        self.assertEqual(capture.pick_window(windows)[0], 1)

    def test_l4_exact_title_prefers_restored(self):
        windows = [
            (1, capture.MIRROR_WINDOW_TITLE, "SDL_app", 450, 960, True),
            (2, capture.MIRROR_WINDOW_TITLE, "SDL_app", 450, 960, False),
        ]
        self.assertEqual(capture.pick_window(windows)[0], 2)


class OcrNoWindowTest(unittest.TestCase):
    def _capture_creationflags(self, func):
        captured = {}

        def fake_run(cmd, **kwargs):
            captured.update(kwargs)
            return types.SimpleNamespace(returncode=0, stdout="베로니카\n", stderr="")

        with mock.patch.object(ocr.os, "name", "nt"), \
                mock.patch.object(subprocess, "CREATE_NO_WINDOW", 0x08000000, create=True), \
                mock.patch.object(subprocess, "run", fake_run), \
                mock.patch.object(ocr.shutil, "which", lambda name: name):
            func("/tmp/not-used.png")
        return captured

    def test_r2_windows_ocr_uses_create_no_window(self):
        kwargs = self._capture_creationflags(ocr._windows_ocr)
        self.assertEqual(kwargs.get("creationflags"), 0x08000000)

    def test_r2_tesseract_uses_create_no_window(self):
        kwargs = self._capture_creationflags(ocr._tesseract_ocr)
        self.assertEqual(kwargs.get("creationflags"), 0x08000000)

    def test_r2_non_windows_flags_zero(self):
        with mock.patch.object(ocr.os, "name", "posix"):
            self.assertEqual(ocr._subprocess_creationflags(), 0)


class ThreeSlotCropTest(unittest.TestCase):
    def test_geometry_equal_thirds(self):
        self.assertEqual(
            ocr.three_slot_regions(300, 100),
            [(0, 0, 100, 100), (100, 0, 200, 100), (200, 0, 300, 100)],
        )

    def test_geometry_remainder_goes_to_last(self):
        regions = ocr.three_slot_regions(301, 90)
        self.assertEqual(regions, [(0, 0, 100, 90), (100, 0, 200, 90), (200, 0, 301, 90)])
        self.assertEqual(regions[0][2], regions[1][0])
        self.assertEqual(regions[1][2], regions[2][0])
        self.assertEqual(regions[2][2], 301)

    def test_geometry_overlap_clamped(self):
        self.assertEqual(
            ocr.three_slot_regions(300, 100, overlap=5),
            [(0, 0, 105, 100), (95, 0, 205, 100), (195, 0, 300, 100)],
        )

    def test_tiny_width_single_region(self):
        self.assertEqual(ocr.three_slot_regions(2, 10), [(0, 0, 2, 10)])

    def test_split_three_slots_pixels(self):
        # x=0..5 각 열의 R값을 10*x로 둔다 (2행).
        row = b"".join(bytes([x * 10, 0, 0]) for x in range(6))
        img = imaging.PixelImage(6, 2, row + row)
        slots = ocr.split_three_slots(img)
        self.assertEqual([(s.width, s.height) for s in slots], [(2, 2), (2, 2), (2, 2)])
        self.assertEqual(slots[0].rgb[0], 0)
        self.assertEqual(slots[1].rgb[0], 20)
        self.assertEqual(slots[2].rgb[0], 40)


class OcrSplitFallbackTest(unittest.TestCase):
    def _image(self):
        return imaging.PixelImage(6, 2, bytes(36))

    def test_split_used_when_probe_finds_choice(self):
        calls = []

        def fake(img):
            calls.append(img.width)
            return "베로니카", "fake"

        with mock.patch.object(ocr, "ocr_image", fake):
            text, engine, used = ocr.ocr_with_split(
                self._image(), True, probe=lambda t: "베로니카" in t)
        self.assertTrue(used)
        self.assertEqual(calls, [2, 2, 2])
        # v0.4.3부터 칸 경계를 구분자로 남긴다(선택지별 효과 비교용).
        self.assertEqual(
            text,
            "베로니카\n---선택지---\n베로니카\n---선택지---\n베로니카")
        self.assertEqual(engine, "fake")

    def test_split_falls_back_to_full_when_no_match(self):
        calls = []

        def fake(img):
            calls.append(img.width)
            return "알 수 없는 글자", "fake"

        with mock.patch.object(ocr, "ocr_image", fake):
            text, engine, used = ocr.ocr_with_split(
                self._image(), True, probe=lambda t: False)
        # 전체 재시도 결과를 분할 결과와 합친다(중복 줄은 한 번만).
        self.assertTrue(used)
        self.assertEqual(calls, [2, 2, 2, 6])
        self.assertEqual(text, "알 수 없는 글자")

    def test_split_failure_falls_back_to_full(self):
        calls = []

        def fake(img):
            calls.append(img.width)
            if img.width == 2:
                raise ocr.OcrFailed("칸 인식 실패")
            return "베로니카", "fake"

        with mock.patch.object(ocr, "ocr_image", fake):
            text, engine, used = ocr.ocr_with_split(
                self._image(), True, probe=lambda t: True)
        self.assertFalse(used)
        self.assertEqual(text, "베로니카")
        self.assertEqual(calls, [2, 2, 2, 6])

    def test_split_disabled_reads_full_image_only(self):
        calls = []

        def fake(img):
            calls.append(img.width)
            return "베로니카", "fake"

        with mock.patch.object(ocr, "ocr_image", fake):
            text, engine, used = ocr.ocr_with_split(self._image(), False)
        self.assertFalse(used)
        self.assertEqual(calls, [6])


class DDayTest(unittest.TestCase):
    def at(self, y, m, d, h=10):
        return datetime(y, m, d, h, 0, tzinfo=schedule.KST)

    def test_coupon_d_day_labels(self):
        deadline = "2026-12-31T23:59:59+09:00"
        self.assertEqual(schedule.d_day(deadline, self.at(2026, 12, 27))["label"], "D-4")
        self.assertFalse(schedule.d_day(deadline, self.at(2026, 12, 27))["urgent"])
        three = schedule.d_day(deadline, self.at(2026, 12, 28))
        self.assertEqual(three["label"], "D-3")
        self.assertTrue(three["urgent"])
        today = schedule.d_day(deadline, self.at(2026, 12, 31, 23))
        self.assertEqual(today["label"], "오늘 마감")
        self.assertTrue(today["urgent"])
        closed = schedule.d_day(deadline, self.at(2027, 1, 1, 0))
        self.assertEqual(closed["label"], "마감")
        self.assertTrue(closed["closed"])
        self.assertFalse(closed["urgent"])

    def test_road2027map_deadline_exact(self):
        coupon = [c for c in data.COUPONS if c["code"] == "ROAD2027MAP"][0]
        self.assertEqual(coupon["until"], "2026-12-31T23:59:59+09:00")
        self.assertEqual(schedule.d_day(coupon["until"], self.at(2026, 12, 27))["label"], "D-4")

    def test_event_status_pickup_and_event(self):
        pickup = data.PICKUPS[0]
        self.assertEqual(
            schedule.event_status(pickup["start"], pickup["end"], self.at(2026, 12, 27))["label"],
            "D-17")
        self.assertTrue(
            schedule.event_status(pickup["start"], pickup["end"], self.at(2027, 1, 11))["urgent"])
        self.assertEqual(
            schedule.event_status(pickup["start"], pickup["end"], self.at(2027, 1, 14))["label"],
            "마감")
        self.assertEqual(
            schedule.event_status(pickup["start"], pickup["end"], self.at(2026, 12, 20))["phase"],
            "upcoming")
        future = data.PICKUPS[1]
        self.assertEqual(
            schedule.event_status(future["start"], future["end"], self.at(2026, 12, 27))["phase"],
            "upcoming")
        # 종료일 미정 일정은 진행 중이라고 단정하지 않는다
        self.assertEqual(
            schedule.event_status(future["start"], future["end"], self.at(2027, 2, 1))["label"],
            "종료일 미정")

    def test_drop_event_ends_today(self):
        event = data.EVENTS[0]
        self.assertEqual(event["end"], "2026-12-27T23:59:59+09:00")
        status = schedule.event_status(event["start"], event["end"], self.at(2026, 12, 27))
        self.assertEqual(status["label"], "오늘 마감")
        self.assertTrue(status["urgent"])

    def test_schedule_lines_badges(self):
        lines = schedule.build_schedule_lines(data.GAME_DATA, self.at(2026, 12, 27))
        coupon_line = [l for l in lines if "ROAD2027MAP" in l[0]][0]
        self.assertIn("[D-4]", coupon_line[0])
        self.assertEqual(coupon_line[1], "")
        event_line = [l for l in lines if "로드맵 쇼케이스" in l[0]][0]
        self.assertIn("오늘 마감", event_line[0])
        self.assertEqual(event_line[1], "urgent")
        # 12/31 당일에는 쿠폰이 강조된다
        lines_later = schedule.build_schedule_lines(data.GAME_DATA, self.at(2026, 12, 31))
        coupon_later = [l for l in lines_later if "ROAD2027MAP" in l[0]][0]
        self.assertIn("오늘 마감", coupon_later[0])
        self.assertEqual(coupon_later[1], "urgent")


class MixedGuidanceTest(unittest.TestCase):
    def test_l2_negative_combatant_with_unknown(self):
        result = matching.rank_choices("린 오웬", card_info=cards.CARD_INFO)
        self.assertIsNone(result["pick"])
        self.assertIn("린", result["note"])
        self.assertIn("리세 고민", result["note"])
        self.assertIn("오웬", [c["name"] for c in result["choices"]])

    def test_l2_negative_card_with_unknown(self):
        result = matching.rank_choices("속사탄 오웬", card_info=cards.CARD_INFO)
        self.assertIsNone(result["pick"])
        self.assertIn("속사탄", result["note"])
        self.assertIn("제거 추천", result["note"])

    def test_l2_only_unknown_has_no_negative_note(self):
        result = matching.rank_choices("오웬 루카스", card_info=cards.CARD_INFO)
        self.assertNotIn("참고:", result["note"])


class ChecklistTest(unittest.TestCase):
    def test_presets_are_generic_and_valid(self):
        self.assertEqual(len(data.PARTY_PRESETS), 2)
        self.assertEqual(data.PARTY_PRESETS[0]["members"], ["메이린", "베로니카", "레이"])
        self.assertEqual(data.PARTY_PRESETS[1]["members"], ["베릴", "블레이즈벨", "미카"])
        for preset in data.PARTY_PRESETS:
            for name in preset["members"]:
                self.assertIn(name, data.ALL_COMBATANTS)

    def test_normalize_checklist_filters_and_dedupes(self):
        raw = {
            "favorite_combatants": ["레이", "레이", "없는사람", "", 3, "미카"],
            "target_cards": ["검의 비", "없는카드", "검의 비", None],
        }
        clean = storage.normalize_checklist(
            raw, set(data.ALL_COMBATANTS), set(cards.CARD_INFO))
        self.assertEqual(clean, {
            "favorite_combatants": ["레이", "미카"],
            "target_cards": ["검의 비"],
        })
        self.assertEqual(storage.normalize_checklist(None), storage.default_checklist())

    def test_checklist_persistence_roundtrip(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = os.path.join(tmp, "settings.json")
            storage.save_json(path, {"owned": ["레이"], "checklist": {
                "favorite_combatants": ["메이린", "베로니카", "레이"],
                "target_cards": ["검의 비", "형상 결집"],
            }})
            loaded = storage.load_json(path, {})
            clean = storage.normalize_checklist(
                loaded.get("checklist"), set(data.ALL_COMBATANTS), set(cards.CARD_INFO))
            self.assertEqual(clean["favorite_combatants"], ["메이린", "베로니카", "레이"])
            self.assertEqual(clean["target_cards"], ["검의 비", "형상 결집"])

    def test_targets_annotate_without_changing_score(self):
        plain = matching.rank_choices("숨돌리기 속사탄", card_info=cards.CARD_INFO)
        marked = matching.rank_choices(
            "숨돌리기 속사탄", card_info=cards.CARD_INFO, targets={"숨돌리기"})
        self.assertEqual(plain["pick"]["score"], marked["pick"]["score"])
        self.assertEqual(plain["pick"]["name"], marked["pick"]["name"])
        self.assertIn("체크리스트 목표 카드", " ".join(marked["pick"]["reasons"]))
        combat = matching.rank_choices(
            "베로니카 린", card_info=cards.CARD_INFO, targets={"베로니카"})
        self.assertIn("체크리스트 즐겨찾기 전투원", " ".join(combat["pick"]["reasons"]))


class _FakeResponse:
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


def _fake_opener(body_map):
    def opener(request, timeout=None):
        url = getattr(request, "full_url", request)
        if url not in body_map:
            raise OSError("not found")
        return _FakeResponse(body_map[url], url)
    return opener


class RemoteDataTest(unittest.TestCase):
    def setUp(self):
        with open(DATA_PATH, "rb") as f:
            self.data_bytes = f.read()
        self.payload = json.loads(self.data_bytes.decode("utf-8"))

    def _manifest(self, body):
        return json.dumps({
            "schema_version": 1, "file": "game_data.json",
            "size": len(body), "sha256": hashlib.sha256(body).hexdigest(),
            "updated": "2026-12-27",
        }).encode("utf-8")

    def test_sync_verifies_sha256_and_caches(self):
        body = self.data_bytes
        opener = _fake_opener({
            remote_data.MANIFEST_URL: self._manifest(body),
            remote_data.DATA_URL: body,
        })
        with tempfile.TemporaryDirectory() as tmp:
            cache = os.path.join(tmp, "cache.json")
            result = remote_data.sync(opener=opener, cache_path=cache)
            self.assertEqual(result["status"], "updated", result)
            self.assertEqual(result["sha256"], hashlib.sha256(body).hexdigest())
            cached = remote_data.read_cached(cache)
            self.assertEqual(cached["data_date"], self.payload["data_date"])

    def test_sync_rejects_bad_sha256(self):
        body = self.data_bytes
        manifest = json.loads(self._manifest(body))
        manifest["sha256"] = "0" * 64
        opener = _fake_opener({
            remote_data.MANIFEST_URL: json.dumps(manifest).encode("utf-8"),
            remote_data.DATA_URL: body,
        })
        with tempfile.TemporaryDirectory() as tmp:
            cache = os.path.join(tmp, "cache.json")
            result = remote_data.sync(opener=opener, cache_path=cache)
            self.assertEqual(result["status"], "error")
            self.assertFalse(os.path.exists(cache))

    def test_sync_rejects_invalid_payload(self):
        payload = copy.deepcopy(self.payload)
        payload["coupons"][0]["until"] = "not-a-date"
        body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        opener = _fake_opener({
            remote_data.MANIFEST_URL: self._manifest(body),
            remote_data.DATA_URL: body,
        })
        with tempfile.TemporaryDirectory() as tmp:
            cache = os.path.join(tmp, "cache.json")
            result = remote_data.sync(opener=opener, cache_path=cache)
            self.assertEqual(result["status"], "invalid")
            self.assertFalse(os.path.exists(cache))

    def test_sync_offline_falls_back_without_exception(self):
        def broken(request, timeout=None):
            raise OSError("offline")
        with tempfile.TemporaryDirectory() as tmp:
            result = remote_data.sync(opener=broken, cache_path=os.path.join(tmp, "c.json"))
            self.assertEqual(result["status"], "error")

    def test_non_allowlisted_url_rejected(self):
        self.assertFalse(remote_data.is_allowed_url("https://evil.example.com/data.json"))
        self.assertFalse(remote_data.is_allowed_url(
            "https://raw.githubusercontent.com/other/repo/main/data.json"))
        self.assertTrue(remote_data.is_allowed_url(remote_data.DATA_URL))

    def test_tampered_cache_ignored(self):
        with tempfile.TemporaryDirectory() as tmp:
            cache = os.path.join(tmp, "cache.json")
            with open(cache, "w", encoding="utf-8") as f:
                json.dump({"schema_version": 1, "data_date": "2099-01-01"}, f)
            self.assertIsNone(remote_data.read_cached(cache))

    def test_newer_verified_cache_used_by_data_loader(self):
        payload = copy.deepcopy(self.payload)
        payload["data_date"] = "2026-12-30"
        body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.assertEqual(validation.validate_payload(payload), [])
        with tempfile.TemporaryDirectory() as tmp:
            cache = os.path.join(tmp, "cache.json")
            opener = _fake_opener({
                remote_data.MANIFEST_URL: self._manifest(body),
                remote_data.DATA_URL: body,
            })
            self.assertEqual(remote_data.sync(
                opener=opener, cache_path=cache,
                today=date(2026, 12, 30))["status"], "updated")
            loaded = data.load_game_data(
                cache_path=cache, remote_sync_enabled=True,
                today=date(2026, 12, 30))
            self.assertEqual(loaded["data_date"], "2026-12-30")


if __name__ == "__main__":
    unittest.main()
