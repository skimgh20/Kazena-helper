"""v0.5.2: 추가 타격·코스트 효율 보정 회귀 테스트.

2026-12-30 관형 님이 보낸 실제 화면(메이린 '승룡각' 번뜩임 3선택)이 발단.
- 왼쪽: 승룡각 IV (1코) 피해 100% / 다음 발동하는 1*장의 자신의 기본 공격 카드 타격 2회 추가
- 가운데: 승룡각 III (2코) 피해 200% / 다음 발동하는 1*장의 열정 카드 타격 1회 추가
- 오른쪽: 승룡각 I (1코) 피해 100% / 잔불 2 / 연속: 타격 2회 추가

기존 점수는 42.0 / 57.0(가운데 오판) / 46.0 이었고, 고친 뒤에는
52.0 / 47.4 / 66.0 으로 오른쪽(승룡각 I)이 1순위다.
승룡각 V (2코, 피해 150% / 1턴간 발동한 열정 카드 수만큼 타격 1회 추가)는 76.7 로
승룡각 I(66.0)보다 확실히 위다.
"""

import unittest
from itertools import combinations

from kazena_helper import advisor, cards, data, matching

SEP = f"\n{matching.CHOICE_SEPARATOR}\n"

# 실제 화면 OCR 흉내: 비용·이름·종류가 줄마다, 효과는 줄바꿈이 섞여 있다.
SCREEN = {
    "IV": "1\n승룡각\n공격\n피해 100%\n다음 발동하는 1*장의\n"
          "자신의 기본 공격 카드 타격\n2회 추가",
    "III": "2\n승룡각\n공격\n피해 200%\n다음 발동하는 1*장의 열정\n"
           "카드 타격 1회 추가",
    "I": "1\n승룡각\n공격\n피해 100%\n잔불 2\n연속: 타격 2회 추가",
    "V": "2\n승룡각\n공격\n피해 150%\n1턴간 발동한 열정 카드 수만큼\n"
         "타격 1회 추가",
}

PARTY = ["메이린", "베로니카", "레이"]


class ExtraHitScoringTest(unittest.TestCase):
    def test_screenshot_scores(self):
        expected = {"I": 66.0, "II": 63.5, "III": 47.4, "IV": 52.0, "V": 76.7}
        texts = dict(SCREEN)
        texts["II"] = ("1\n승룡각\n공격\n피해 150%\n잔불 3\n연속: 타격 1회 추가")
        for key, value in expected.items():
            scored = matching.score_effect_text(texts[key])
            self.assertIsNotNone(scored, key)
            self.assertEqual(scored["score"], value, key)

    def test_screenshot_reasons_explain_extra_hits_and_cost(self):
        right = matching.score_effect_text(SCREEN["I"])
        joined = " ".join(right["reasons"])
        self.assertIn("연속: 타격 2회 추가", joined)
        self.assertIn("총 타격 3회", joined)
        middle = matching.score_effect_text(SCREEN["III"])
        joined_mid = " ".join(middle["reasons"])
        self.assertIn("다음 열정 카드에 타격 1회 추가", joined_mid)
        self.assertIn("2코스트 카드 — AP 효율 보정", joined_mid)
        left = matching.score_effect_text(SCREEN["IV"])
        self.assertIn("기본 공격", " ".join(left["reasons"]))
        scaling = matching.score_effect_text(SCREEN["V"])
        self.assertIn("수만큼 타격 1회 추가", " ".join(scaling["reasons"]))

    def test_screenshot_three_choices_pick_right(self):
        # 실제 화면 순서: 왼쪽 IV, 가운데 III, 오른쪽 I
        result = matching.rank_choices(
            SEP.join([SCREEN["IV"], SCREEN["III"], SCREEN["I"]]),
            card_info=cards.CARD_INFO)
        self.assertIsNotNone(result["pick"])
        self.assertTrue(result["pick"]["name"].startswith("오른쪽"), result["pick"])
        scores = {c["name"].split(" ")[0]: c["score"] for c in result["choices"]}
        self.assertGreater(scores["오른쪽"], scores["왼쪽"])
        self.assertGreater(scores["왼쪽"], scores["가운데"])

    def test_screenshot_advisor_picks_variant_1(self):
        for party in ([], PARTY):
            adv = advisor.epiphany_advice(
                SEP.join([SCREEN["IV"], SCREEN["III"], SCREEN["I"]]), party)
            self.assertIsNotNone(adv)
            self.assertEqual(adv["pick"]["variant"], "번뜩임 1", adv["headline"])
            self.assertTrue(adv["pick"]["name"].startswith("오른쪽"))
            self.assertIn("승룡각", adv["pick"]["name"])

    def test_v_ranks_above_rungyonggak_1(self):
        # 승룡각 V(2코, 150%, 카드 수만큼 타격 추가) > 승룡각 I(1코, 100%, 연속 2회)
        v = matching.score_effect_text(SCREEN["V"])["score"]
        one = matching.score_effect_text(SCREEN["I"])["score"]
        self.assertGreaterEqual(v - one, 5.0, (v, one))
        # 화면: 왼쪽 IV, 가운데 V, 오른쪽 I
        result = matching.rank_choices(
            SEP.join([SCREEN["IV"], SCREEN["V"], SCREEN["I"]]),
            card_info=cards.CARD_INFO)
        self.assertIsNotNone(result["pick"])
        self.assertTrue(result["pick"]["name"].startswith("가운데"), result["pick"])
        for party in ([], PARTY):
            adv = advisor.epiphany_advice(
                SEP.join([SCREEN["IV"], SCREEN["V"], SCREEN["I"]]), party)
            self.assertEqual(adv["pick"]["variant"], "번뜩임 5", adv["headline"])

    def test_v_also_wins_when_written_with_사용한(self):
        # brief 표기: "1턴간 사용한 열정 카드 수만큼 타격 1회 추가"
        text = ("2\n승룡각\n공격\n피해 150%\n"
                "1턴간 사용한 열정 카드 수만큼 타격 1회 추가")
        self.assertEqual(matching.score_effect_text(text)["score"], 76.7)

    def test_ocr_tolerance_for_chain_and_star_han(self):
        base = matching.score_effect_text(SCREEN["I"])["score"]
        variants = [
            "1\n승룡각\n공격\n피해 100%\n잔불 2\n연속 타격 2회 추가",      # 콜론 누락
            "1\n승룡각\n공격\n피해 100%\n잔불 2\n연속: 타격\n2회 추가",    # 줄바꿈
            "1\n승룡각\n공격\n피해100%\n잔불2\n연속: 타격 2회추가",        # 띄어쓰기 흘림
            "1\n승룡각\n공격\n피해 100%\n잔불 2\n연속: 2회 추가 타격",     # 어순 반대
            "1\n승룡각\n공격\n피해 100%\n잔불 2\n연 속 : 타 격 2 회 추 가",  # 글자 사이 공백
        ]
        for text in variants:
            scored = matching.score_effect_text(text)
            self.assertIsNotNone(scored, text)
            self.assertEqual(scored["score"], base, text)

    def test_star_han_and_wrapped_next_hit_still_next_card(self):
        # "1*장의"가 흘려지거나 줄바꿈이 끼어도 '다음 열정 카드' 추가 타격으로 판정
        a = matching.score_effect_text(SCREEN["III"])["score"]
        b = matching.score_effect_text(
            "2\n승룡각\n공격\n피해 200%\n다음 발동하는 열정 카드\n타격 1회 추가")
        self.assertEqual(b["score"], a)
        self.assertIn("다음 열정 카드", " ".join(b["reasons"]))
        # 기본 공격은 열정보다 조금 좁게(낮게) 본다
        basic = matching.score_effect_text(
            "1\n승룡각\n공격\n피해 100%\n다음 발동하는 기본 공격 카드 타격 2회 추가")
        passion = matching.score_effect_text(
            "1\n승룡각\n공격\n피해 100%\n다음 발동하는 열정 카드 타격 2회 추가")
        self.assertGreater(passion["score"], basic["score"])

    def test_conditional_hit_weaker_than_chain_hit(self):
        chain = matching.score_effect_text(
            "1\n카드\n공격\n피해 100%\n연속: 타격 1회 추가")["score"]
        cond = matching.score_effect_text(
            "1\n카드\n공격\n피해 100%\n흑운태세: 타격 1회 추가")["score"]
        self.assertGreater(chain, cond)

    def test_capped_scaling_hit_weighs_by_cap(self):
        full = matching.score_effect_text(
            "1\n카드\n공격\n피해 100%\n적 수만큼 타격 1회 추가")["score"]
        capped = matching.score_effect_text(
            "1\n카드\n공격\n피해 100%\n적 수만큼 타격 1회 추가 (최대 3회)")["score"]
        self.assertGreater(full, capped)
        self.assertGreater(capped, 42.0)


class CostEfficiencyTest(unittest.TestCase):
    def test_two_cost_200_not_above_one_cost_100(self):
        one = matching.score_effect_text("1\n피해 100%")
        two = matching.score_effect_text("2\n피해 200%")
        self.assertEqual(one["score"], 42.0)
        # 2코 피해 200%는 1코 피해 100%와 비슷한 AP 효율로 본다
        self.assertLess(abs(two["score"] - one["score"]), 1.0, (one, two))
        self.assertIn("AP 효율 보정", " ".join(two["reasons"]))

    def test_cost_penalty_grows_with_cost(self):
        s1 = matching.score_effect_text("1\n피해 200%")["score"]
        s2 = matching.score_effect_text("2\n피해 200%")["score"]
        s3 = matching.score_effect_text("3\n피해 200%")["score"]
        self.assertGreater(s1, s2)
        self.assertGreater(s2, s3)
        # X 코스트는 보정하지 않는다
        sx = matching.score_effect_text("X\n피해 200%")["score"]
        self.assertEqual(sx, s1)

    def test_zero_cost_still_bonus(self):
        zero = matching.score_effect_text("0\n피해 100%")
        self.assertEqual(zero["score"], 60.0)
        self.assertIn("0코스트 카드", " ".join(zero["reasons"]))

    def test_cost_only_text_stays_unknown(self):
        # 비용만 있고 아는 효과가 없으면 점수를 만들지 않는다(예전처럼 미확인)
        self.assertIsNone(matching.score_effect_text(
            "2\n뽑을 더미 맨 위의 카드 1장 기동"))

    def test_cost_merged_with_name_line(self):
        # OCR이 "2 승룡각"처럼 비용과 이름을 한 줄로 읽어도 코스트로 본다
        merged = matching.score_effect_text(
            "2 승룡각\n공격\n피해 200%\n다음 발동하는 열정 카드 타격 1회 추가")
        split = matching.score_effect_text(SCREEN["III"])
        self.assertEqual(merged["score"], split["score"])

    def test_turn_count_text_is_not_cost(self):
        # "1턴간 ..."의 1은 코스트가 아니다
        text = "1턴간 자신의 카드 발동 시 자신의 피해량 +20%"
        scored = matching.score_effect_text(text)
        self.assertNotIn("코스트", " ".join(scored["reasons"]))


class EpiphanyDatasetSmokeTest(unittest.TestCase):
    """loadczn 번뜩임 820종 데이터 전체를 점수 규칙으로 훑는다."""

    def _cards(self):
        out = []
        for owner, box in data.GUIDE_CARDS.items():
            for card in box["cards"]:
                eps = card.get("epiphanies") or []
                if len(eps) == 5:
                    out.append((owner, card, eps))
        return out

    def test_dataset_smoke_all_triples(self):
        cases = self._cards()
        self.assertEqual(len(cases), 164)
        total = 0
        picks = 0
        for _owner, card, eps in cases:
            segs = [
                f"{e['cost']}\n{card['name']}\n{e['type']}\n"
                f"{' / '.join(e.get('tags') or [])}\n{e['effect']}"
                for e in eps
            ]
            for idx in combinations(range(5), 3):
                total += 1
                result = matching._rank_effect_choices(
                    SEP.join(segs[i] for i in idx))
                if result is None:
                    continue
                self.assertTrue(1 <= len(result["choices"]) <= 3)
                for choice in result["choices"]:
                    self.assertIsInstance(choice["score"], (int, float))
                    self.assertTrue(choice["reasons"])
                if result["pick"] is not None:
                    picks += 1
                    self.assertGreater(result["pick"]["score"], 0)
        self.assertEqual(total, 1640)
        # 대부분의 3선택에서 1순위가 나와야 한다(전부 미확인으로 떨어지지 않음)
        self.assertGreaterEqual(picks, 1400)

    def test_rungyonggak_all_combinations(self):
        card = [c for c in data.GUIDE_CARDS["메이린"]["cards"]
                if c["name"] == "승룡각"][0]
        eps = card["epiphanies"]
        segs = [
            f"{e['cost']}\n{card['name']}\n{e['type']}\n{e['effect']}"
            for e in eps
        ]
        expected = {
            (1, 2, 3): 1,  # I > II > III
            (1, 2, 4): 1,
            (1, 2, 5): 5,
            (1, 3, 4): 1,  # 실제 화면: IV / III / I → I
            (1, 3, 5): 5,
            (2, 3, 4): 2,
            (2, 3, 5): 5,
            (2, 4, 5): 5,
            (3, 4, 5): 5,
            (1, 4, 5): 5,
        }
        for idx, want in expected.items():
            result = matching._rank_effect_choices(
                SEP.join(segs[i - 1] for i in idx))
            self.assertIsNotNone(result["pick"], idx)
            # 1순위가 기대한 변형(승룡각 I~V)인지 점수로 확인
            want_score = matching.score_effect_text(segs[want - 1])["score"]
            self.assertEqual(result["pick"]["score"], want_score, (idx, want))
            # 다른 변형은 모두 이 점수보다 낮아야 한다
            others = [matching.score_effect_text(segs[i - 1])["score"]
                      for i in idx if i != want]
            for other in others:
                self.assertLess(other, want_score, (idx, want))


if __name__ == "__main__":
    unittest.main()
