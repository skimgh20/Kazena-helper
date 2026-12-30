"""v0.5.3: 카드 제거·복제 화면 자동 인식 + DB에 없는 이벤트 안전 처리 회귀 테스트.

안드로이드 v1.1.2 `RemovalCopyTest.kt` 와 같은 사례다.
"""

import unittest

from kazena_helper import advisor, cards, chaos_guide, matching, removal_copy

PARTY = ["메이린", "베로니카", "레이"]
SEP = f"\n{matching.CHOICE_SEPARATOR}\n"

# 2026-12-30 실제 화면(복제할 카드를 1장 선택하세요) OCR 텍스트
COPY_SCREEN = """복제할 카드를 1장 선택하세요.
정보를 확인하려면 카드를 길게 누르세요.
메이린
20/110pt
1/3
1
향족의 정신
[보존]
1*턴간 자신의 카드 발동 시
자신의 피해량 +20%
2
승룡각
공격
피해 100%
잔불 2
연속: 타격 2회 추가
0
공방일체
[복제됨]
자신의 기본 카드 2장
핸드로 이동, 1턴간 발동
시까지 그 카드의 비용 1
감소
0
공방일체
자신의 기본 카드 드로우 2,
1턴간 발동 시까지 그 카드의
비용 1 감소
베로니카
60/110pt
0/3
0
기동 사격
[개전 / 소멸]
모든 적 피해 204%
드로우 1
1
코왈스키 경
스킬
핸드의 발리스타 카드 1장
선택, 발동 시까지 피해량
+150%
드로우 2
0
숨돌리기
스킬
다른 전투원의 카드
드로우 2"""

REMOVAL_SCREEN = """제거할 카드를 1장 선택하세요.
메이린
20/110pt
1
일격
기본 공격
피해 100%
1
화룡호신
방어
실드 100%
0
공방일체
스킬
자신의 기본 카드 드로우 2
1
승룡각
공격
피해 100%
1
울브즈 베인
공격
모든 적 피해 120%, 약화 2, 손상 2
2
화룡경천
공격
피해 300%"""

# 2026-12-30 실제 화면: DB에 없는 `성서의 감시자` 이벤트
UNKNOWN_EVENT_TEXT = """성서의 감시자가 금단의 성서에 다가오라 명한다.
명령을 따른다
체력 10% 감소,
이벤트 [감시자의 명령] 발생
가르침을 받는다
선택 카드 1장 번뜩임"""


class RemovalCopyTest(unittest.TestCase):

    def test_screen_headers_are_detected(self):
        for text in ("제거할 카드를 1장 선택하세요.", "삭제할 카드를 1장 선택하세요.",
                     "카드 제거", "정화를 요구한다\n선택 카드 1장 제거"):
            self.assertTrue(removal_copy.is_removal_screen(text), text)
        for text in ("복제할 카드를 1장 선택하세요.", "선택 카드 1장 복제"):
            self.assertTrue(removal_copy.is_copy_screen(text), text)
        self.assertFalse(removal_copy.is_removal_screen("복제할 카드를 1장 선택하세요."))
        self.assertFalse(removal_copy.is_copy_screen("제거할 카드를 1장 선택하세요."))
        # 번뜩임 3선택 화면은 제거 화면이 아니다
        self.assertFalse(removal_copy.is_removal_screen(
            "번뜩임 효과를 결정하세요.\n선택 카드 1장 제거"))
        self.assertEqual("removal", removal_copy.screen_detection("제거할 카드를 1장 선택하세요."))
        self.assertEqual("copy", removal_copy.screen_detection("복제할 카드를 1장 선택하세요."))
        self.assertEqual("removal_weak", removal_copy.screen_detection(
            "정화를 요구한다\n선택 카드 1장 제거"))

    def test_removal_screen_ranks_bloat_then_starter_and_protects_core(self):
        adv = advisor.advise(REMOVAL_SCREEN, party=PARTY, card_info=cards.CARD_INFO)
        self.assertEqual("removal", adv["primary"])
        removal = adv["removal"]
        self.assertFalse(removal["fallback"])
        self.assertEqual("울브즈 베인", removal["pick"]["name"])
        names = [c["name"] for c in removal["candidates"]]
        self.assertLess(names.index("울브즈 베인"), names.index("화룡호신"))
        starter = next(c for c in removal["candidates"] if c["name"] == "화룡호신")
        self.assertEqual("1순위", starter["tier"])
        self.assertTrue(any("메이린" in r for r in starter["reasons"]))
        protected = [c["name"] for c in removal["protected"]]
        self.assertEqual({"일격", "공방일체", "승룡각"}, set(protected))
        optional = next(c for c in removal["candidates"] if c["name"] == "화룡경천")
        self.assertEqual("3순위", optional["tier"])
        joined = "\n".join(removal["lines"])
        self.assertIn("유지! 제거 금지: ", joined)
        self.assertIn("일격", joined)
        self.assertIn("울브즈 베인", adv["headline"])

    def test_removal_without_bloat_picks_starter(self):
        screen = REMOVAL_SCREEN.replace("울브즈 베인", "강철의 맹세").replace(
            "모든 적 피해 120%, 약화 2, 손상 2", "방어 2")
        adv = advisor.advise(screen, party=PARTY, card_info=cards.CARD_INFO)
        self.assertEqual("removal", adv["primary"])
        self.assertEqual("화룡호신", adv["removal"]["pick"]["name"])
        self.assertIn("일격", [c["name"] for c in adv["removal"]["protected"]])

    def test_removal_fallback_shows_party_priority_when_only_header(self):
        adv = advisor.advise("제거할 카드를 1장 선택하세요.", party=PARTY,
                             card_info=cards.CARD_INFO)
        self.assertEqual("removal", adv["primary"])
        removal = adv["removal"]
        self.assertTrue(removal["fallback"])
        self.assertIsNone(removal["pick"])
        self.assertIn("우선순위", removal["headline"])
        joined = "\n".join(removal["lines"])
        self.assertIn("화룡호신(기본 방어) 1순위 제거", joined)
        self.assertIn("속사탄", joined)
        self.assertIn("간식 시간", joined)
        self.assertIn("제거 공통 순서", joined)

    def test_removal_fallback_without_party_uses_role_guide(self):
        adv = advisor.advise("제거할 카드를 1장 선택하세요.", party=[],
                             card_info=cards.CARD_INFO)
        joined = "\n".join(adv["removal"]["lines"])
        for role in ("딜러", "서포터", "탱커"):
            self.assertIn(role, joined)
        self.assertIn(chaos_guide.EMPTY_PARTY_HINT[:10], joined)

    def test_copy_screen_real_screenshot_picks_hand_move_over_draw_two(self):
        blocks = removal_copy.extract_card_blocks(COPY_SCREEN)
        self.assertEqual(2, sum(1 for b in blocks if b["name"] == "공방일체"))
        adv = advisor.advise(COPY_SCREEN, party=PARTY, card_info=cards.CARD_INFO)
        self.assertEqual("copy", adv["primary"])
        copy = adv["copy"]
        self.assertFalse(copy["fallback"])
        pick = copy["pick"]
        self.assertEqual("공방일체", pick["name"])
        self.assertEqual("번뜩임 2 (II)", pick["variant"])
        self.assertTrue(any("핸드로 이동" in r for r in pick["reasons"]))
        self.assertIn("공방일체 II", adv["headline"])
        base = next(c for c in copy["candidates"]
                    if c["name"] == "공방일체" and c["variant"] == "기본형")
        self.assertLess(base["score"], pick["score"])
        self.assertTrue(any("드로우 2" in r for r in base["reasons"]))
        # 1순위는 공방일체 II — 숨돌리기(베로니카 복제 우선 1순위)보다 위
        self.assertEqual("숨돌리기", copy["candidates"][1]["name"])
        self.assertGreater(pick["score"], copy["candidates"][1]["score"])

    def test_copy_fallback_shows_party_copy_priority(self):
        adv = advisor.advise("복제할 카드를 1장 선택하세요.", party=PARTY,
                             card_info=cards.CARD_INFO)
        self.assertEqual("copy", adv["primary"])
        copy = adv["copy"]
        self.assertTrue(copy["fallback"])
        self.assertIsNone(copy["pick"])
        self.assertIn("복제 우선순위", copy["headline"])
        joined = "\n".join(copy["lines"])
        self.assertIn("메이린: 공방일체 II(핸드로 이동)", joined)
        self.assertIn("베로니카: 숨돌리기", joined)
        self.assertIn("레이: 간식 시간", joined)

    def test_copy_penalizes_remove_recommended_card(self):
        screen = """복제할 카드를 1장 선택하세요.
1
속사탄
기본 공격
피해 100%
0
숨돌리기
스킬
다른 전투원의 카드 드로우 2"""
        adv = advisor.advise(screen, party=PARTY, card_info=cards.CARD_INFO)
        self.assertEqual("copy", adv["primary"])
        self.assertEqual("숨돌리기", adv["copy"]["pick"]["name"])
        soksatan = next(c for c in adv["copy"]["candidates"] if c["name"] == "속사탄")
        self.assertLess(soksatan["score"], 0)
        self.assertTrue(any("복제 비추천" in r for r in soksatan["reasons"]))

    def test_event_choice_screen_with_removal_phrase_stays_event_or_gear(self):
        text = SEP.join([
            "카오스 교단을 색출 중인 성전심사회를 만났다.\n금빛 가면 너머의 건조한 눈빛이 일행을 살핀다.\n정화를 요구한다\n선택 카드 1장 제거",
            "지원을 요청한다\n장비 [결사의 권갑] 획득",
            "기도를 받는다\n무작위 전투원 1회 번뜩임",
        ])
        adv = advisor.advise(text, party=PARTY, card_info=cards.CARD_INFO)
        self.assertNotIn(adv["primary"], ("removal", "copy"))
        self.assertEqual("gear", adv["primary"])
        self.assertEqual("removal_weak", removal_copy.screen_detection(text))

    def test_epiphany_three_choice_is_not_hijacked(self):
        text = SEP.join([
            "1\n승룡각\n공격\n피해 100%\n다음 발동하는 1*장의\n자신의 기본 공격 카드 타격\n2회 추가",
            "2\n승룡각\n공격\n피해 200%\n다음 발동하는 1*장의 열정\n카드 타격 1회 추가",
            "1\n승룡각\n공격\n피해 100%\n잔불 2\n연속: 타격 2회 추가",
        ])
        adv = advisor.advise(text, party=PARTY, card_info=cards.CARD_INFO)
        self.assertEqual("epiphany", adv["primary"])
        self.assertIsNotNone(adv["epiphany"])
        self.assertIsNone(adv["removal"])

    # ---------- DB에 없는 이벤트 (2026-12-30 실제 화면 회귀) ----------

    def test_unknown_event_does_not_match_bogus_db_event(self):
        adv = advisor.advise(UNKNOWN_EVENT_TEXT, party=PARTY, card_info=cards.CARD_INFO)
        self.assertEqual("event_unknown", adv["primary"])
        self.assertIsNone(adv["event"])
        unk = adv["event_unknown"]
        self.assertIsNotNone(unk["pick"])
        self.assertEqual("가르침을 받는다", unk["pick"]["title"])
        self.assertAlmostEqual(25.0, unk["pick"]["score"])
        left = next(o for o in unk["options"] if o["title"] == "명령을 따른다")
        self.assertLess(left["score"], 0)
        self.assertTrue(any("체력" in r for r in left["reasons"]))
        self.assertIn("이벤트 DB에 없는 이벤트", adv["headline"])
        joined = "\n".join(adv["lines"])
        self.assertNotIn("금서의 감시자", joined)
        self.assertIn("이벤트 DB에 없는 이벤트", joined)
        self.assertEqual([], advisor.find_events(UNKNOWN_EVENT_TEXT))

    def test_unknown_event_advice_works_with_column_separator_too(self):
        text = SEP.join([
            "성서의 감시자가 금단의 성서에 다가오라 명한다.\n명령을 따른다\n체력 10% 감소,\n이벤트 [감시자의 명령] 발생",
            "가르침을 받는다\n선택 카드 1장 번뜩임",
        ])
        adv = advisor.advise(text, party=PARTY, card_info=cards.CARD_INFO)
        self.assertEqual("event_unknown", adv["primary"])
        self.assertIsNone(adv["event"])
        self.assertEqual("가르침을 받는다", adv["event_unknown"]["pick"]["title"])

    def test_known_event_still_matches_exactly(self):
        text = ("숲이 묻는다\n[죽음이라고 답한다] 주사위 성공, 혹은 주사위 실패 후 전투\n"
                "[생명이라고 답한다] 주사위 성공")
        names = [ev["name"] for ev, _how in advisor.find_events(text)]
        self.assertEqual(["숲이 묻는다"], names)
        adv = advisor.advise(text, party=PARTY, card_info=cards.CARD_INFO)
        self.assertEqual("event", adv["primary"])

    def test_short_event_fuzzy_match_is_rejected(self):
        # 8자 미만 이벤트 이름은 1글자 차이 퍼지 매칭을 받지 않는다.
        names = [ev["name"] for ev, _how in advisor.find_events("금서의 감시자가 나타났다")]
        self.assertEqual(["금서의 감시자"], names)  # 정확 매칭은 유지
        names = [ev["name"] for ev, _how in advisor.find_events("성서의 감시자가 나타났다")]
        self.assertEqual([], names)

    # ---------- chaos_guide (PC 이식) ----------

    def test_chaos_guide_meilin_remove_note_mentions_hwaryong_hoshin(self):
        note = chaos_guide.for_member("메이린")
        self.assertEqual(
            "화룡호신(기본 방어) 1순위 제거 · 화룡경천(여유 시) · 일격 2장 유지",
            note["remove"])
        self.assertEqual(
            "공방일체 II·승룡각 V·화룡의 보석·향족의 정신 우선", note["pick"])
        self.assertEqual("special", note["source"])

    def test_chaos_guide_special_notes_match_android(self):
        expected = {
            "베로니카": (
                "기본 공격(속사탄)·금선화의 환상·결심의 펜던트·폭격 준비 제거",
                "숨돌리기·발사 준비·코왈스키 경 우선 (복제: 숨돌리기)",
            ),
            "레이": (
                "기본 방어·불필요 카드 제거 · 공격 카드 1장은 유지 (2돌 회복 트리거)",
                "공명하는 어둠·암흑 응집 우선 (공격 카드 1장 유지)",
            ),
            "미카": (
                "기본 공격(물의 화살)·물의 보호막·파도의 가호·소용돌이 제거",
                "물의 근원 우선 (복제 2회)",
            ),
        }
        for name, (remove, pick) in expected.items():
            note = chaos_guide.for_member(name)
            self.assertEqual(remove, note["remove"], name)
            self.assertEqual(pick, note["pick"], name)
            self.assertEqual("special", note["source"])

    def test_chaos_guide_save_data_parsing_matches_android(self):
        self.assertEqual("검광×2·검막 · 만인의 영웅 제거",
                         chaos_guide.for_member("하이데마리")["remove"])
        self.assertEqual("검의 비·극광 전개 복제 우선 (복제 2회)",
                         chaos_guide.for_member("하이데마리")["pick"])
        self.assertEqual("멀티 샷×2·보우 가드 · 볼텍스 애로우 제거",
                         chaos_guide.for_member("힐데")["remove"])
        self.assertEqual("팬 서비스 · 콜 & 리스폰스·포토 타임 제거",
                         chaos_guide.for_member("테네브리아")["remove"])
        self.assertEqual("자동 사격·임시 수리 제거",
                         chaos_guide.for_member("에테아")["remove"])

    def test_chaos_guide_role_fallback_and_party(self):
        hugo = chaos_guide.for_member("휴고")
        self.assertEqual("딜러", hugo["role"])
        self.assertEqual("기본 방어·실드 카드 제거 우선", hugo["remove"])
        self.assertTrue(hugo["pick"].startswith("고유 카드 먼저 — "))
        lucas = chaos_guide.for_member("루카스")
        self.assertEqual("고유 카드 먼저 — 대용량 탄창·S.S.S", lucas["pick"])
        self.assertEqual("role", lucas["source"])
        self.assertEqual("서포터", chaos_guide.for_member("니아")["role"])

        guide = chaos_guide.for_favorites([])
        self.assertFalse(guide["party_based"])
        self.assertEqual(["딜러", "서포터", "탱커"], [n["name"] for n in guide["notes"]])
        guide = chaos_guide.for_favorites(["메이린", "베로니카", "레이"])
        self.assertTrue(guide["party_based"])
        self.assertEqual(["메이린", "베로니카", "레이"], [n["name"] for n in guide["notes"]])
        self.assertEqual(chaos_guide.ROUTE_LINE, guide["route"])

    def test_extra_card_names_are_recognized(self):
        # game_data 카드 목록에 없는 화룡호신·울브즈 베인도 화면에서 읽는다.
        blocks = removal_copy.extract_card_blocks(REMOVAL_SCREEN)
        names = [b["name"] for b in blocks]
        self.assertIn("화룡호신", names)
        self.assertIn("울브즈 베인", names)


if __name__ == "__main__":
    unittest.main()
