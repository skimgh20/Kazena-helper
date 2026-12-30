"""v0.5.5: 저주·상태이상 카드 페널티 · 장비 보상 점수 회귀 테스트.

2026-12-30 카오스 '운명 선택' 실제 화면(`당신의 운명을 선택하세요.`) 3선택지:
- 왼쪽 탐구: `무작위 희귀 장비를 2개\\n획득합니다.`
- 가운데 도벽: `저주 카드 빈혈을 1장\\n획득합니다.\\n무작위 전설 장비를 1개\\n획득합니다.`
- 오른쪽 공전: `기본 카드를 1장까지\\n선택하여 제거합니다.\\n전투 시작 시 상태이상 카드\\n과부하를 1장 생성합니다.`

고치기 전: 왼쪽은 점수 규칙에 안 걸려 누락, 가운데 25(1순위로 잘못 권함), 오른쪽 8.
고친 뒤: 왼쪽 24(1순위), 오른쪽 −9, 가운데 −15.
"""

import unittest

from kazena_helper import __version__, cards, matching

SEP = f"\n{matching.CHOICE_SEPARATOR}\n"

# 실제 화면 OCR 흉내 — 카드 이름과 설명이 줄바꿈으로 섞여 있다.
LEFT = "탐구\n무작위 희귀 장비를 2개\n획득합니다."
MIDDLE = ("도벽\n저주 카드 빈혈을 1장\n획득합니다.\n"
          "무작위 전설 장비를 1개\n획득합니다.")
RIGHT = ("공전\n기본 카드를 1장까지\n선택하여 제거합니다.\n"
         "전투 시작 시 상태이상 카드\n과부하를 1장 생성합니다.")


class FateChoiceScreenshotTest(unittest.TestCase):
    def test_version_bumped(self):
        self.assertEqual(__version__, "0.5.5")

    def test_screenshot_scores(self):
        self.assertEqual(matching.score_effect_text(LEFT)["score"], 24.0)
        self.assertEqual(matching.score_effect_text(MIDDLE)["score"], -15.0)
        self.assertEqual(matching.score_effect_text(RIGHT)["score"], -9.0)

    def test_screenshot_three_choices_rank_left_right_middle(self):
        # 실제 화면 순서: 왼쪽 탐구, 가운데 도벽, 오른쪽 공전
        result = matching.rank_choices(
            SEP.join([LEFT, MIDDLE, RIGHT]), card_info=cards.CARD_INFO)
        self.assertIsNotNone(result["pick"])
        self.assertTrue(result["pick"]["name"].startswith("왼쪽"), result["pick"])
        scores = {c["name"].split(" ")[0]: c["score"] for c in result["choices"]}
        self.assertEqual(scores, {"왼쪽": 24, "오른쪽": -9, "가운데": -15})
        self.assertGreater(scores["왼쪽"], scores["오른쪽"])
        self.assertGreater(scores["오른쪽"], scores["가운데"])

    def test_screenshot_raw_description_only(self):
        # 카드 이름 줄이 OCR에서 빠지고 설명만 남아도 같은 순위
        result = matching.rank_choices(
            SEP.join([
                "무작위 희귀 장비를 2개\n획득합니다.",
                "저주 카드 빈혈을 1장\n획득합니다.\n무작위 전설 장비를 1개\n획득합니다.",
                "기본 카드를 1장까지\n선택하여 제거합니다.\n"
                "전투 시작 시 상태이상 카드\n과부하를 1장 생성합니다.",
            ]),
            card_info=cards.CARD_INFO)
        self.assertIsNotNone(result["pick"])
        self.assertTrue(result["pick"]["name"].startswith("왼쪽"), result["pick"])
        self.assertEqual(
            [c["score"] for c in result["choices"]], [24, -9, -15])

    def test_screenshot_reasons(self):
        left = " ".join(matching.score_effect_text(LEFT)["reasons"])
        self.assertIn("희귀 장비 2개 획득", left)
        middle = " ".join(matching.score_effect_text(MIDDLE)["reasons"])
        self.assertIn("전설 등급 보상", middle)
        self.assertIn("저주 카드 강제 획득", middle)
        right = " ".join(matching.score_effect_text(RIGHT)["reasons"])
        self.assertIn("상태이상 카드 생성 페널티", right)
        self.assertIn("카드 1장 제거 (덱 압축)", right)
        # 상태이상 생성에 일반 '생성' +8이 겹쳐 붙으면 안 된다
        self.assertNotIn("카드 생성 효과", right)


class CurseCardPenaltyTest(unittest.TestCase):
    def test_curse_card_across_newline(self):
        for text in (
            "저주 카드 빈혈을 1장\n획득합니다.",
            "저주 카드 빈혈을 1장 획득합니다.",
            "저주 카드를 1장\n획득합니다.",
            "저주 카드 1장 획득",
            "저주 카드 1장\n추가",
            "저주 카드 2장",
            "저주 카드 빈혈을 1장\n받습니다.",
        ):
            scored = matching.score_effect_text(text)
            self.assertIsNotNone(scored, text)
            self.assertEqual(scored["score"], -40.0, text)

    def test_curse_card_in_hand_synergy_is_not_penalized(self):
        # 게임 데이터의 카드 효과 문구 — 저주 카드를 '활용'하는 이득이지 강제 획득이 아니다.
        for text in (
            "상태이상, 저주 카드 드로우 시 1턴간 피해량 +12%",
            "턴 시작 시 핸드의 상태이상, 저주 카드 수만큼 치유 60%",
            "핸드의 모든 상태이상, 저주 카드 비용 1 감소",
            "핸드의 허무, 상태이상, 저주 카드 모두 소멸\n그 수만큼 드로우",
        ):
            scored = matching.score_effect_text(text)
            reasons = " ".join(scored["reasons"]) if scored else ""
            self.assertNotIn("저주 카드 강제 획득", reasons, text)


class StatusCardPenaltyTest(unittest.TestCase):
    def test_status_card_creation_penalty_without_create_bonus(self):
        for text in (
            "전투 시작 시 상태이상 카드\n과부하를 1장 생성합니다.",
            "전투 시작 시 상태이상 카드 과부하를 1장 생성합니다.",
            "상태이상 카드 과부하를 1장\n추가합니다.",
            "상태이상 카드 과부하를 1장 획득",
        ):
            scored = matching.score_effect_text(text)
            self.assertIsNotNone(scored, text)
            self.assertEqual(scored["score"], -25.0, text)
            self.assertIn("상태이상 카드 생성 페널티", " ".join(scored["reasons"]))
            self.assertNotIn("카드 생성 효과", scored["reasons"])

    def test_normal_card_creation_still_bonus(self):
        # 상태이상이 아닌 일반 카드 생성은 기존처럼 +8
        scored = matching.score_effect_text("발리스타 1장 생성")
        self.assertEqual(scored["score"], 8.0)
        self.assertIn("카드 생성 효과", scored["reasons"])


class GearRewardTest(unittest.TestCase):
    def test_rare_gear_count_scales_with_cap(self):
        self.assertEqual(
            matching.score_effect_text("무작위 희귀 장비를 2개\n획득합니다.")["score"],
            24.0)
        self.assertEqual(
            matching.score_effect_text("무작위 희귀 장비를 1개 획득")["score"], 12.0)
        self.assertEqual(
            matching.score_effect_text("무작위 희귀 장비를 3개 획득")["score"], 36.0)
        # 상한 3개
        self.assertEqual(
            matching.score_effect_text("무작위 희귀 장비를 5개 획득")["score"], 36.0)

    def test_rare_gear_without_count_counts_as_one(self):
        self.assertEqual(matching.score_effect_text("무작위 희귀 장비 획득")["score"], 12.0)

    def test_legendary_gear_flat_25(self):
        for text in (
            "무작위 전설 장비를 1개\n획득합니다.",
            "무작위 전설 장비 1개 획득",
            "무작위 전설 장비를 획득",
        ):
            scored = matching.score_effect_text(text)
            self.assertIsNotNone(scored, text)
            self.assertEqual(scored["score"], 25.0, text)
            self.assertIn("전설 등급 보상", scored["reasons"])

    def test_rare_to_legendary_range_still_generic_gear(self):
        # '희귀-전설 장비 획득'은 범위 표기 — 기존처럼 전설 등급 보상(+25) + 장비 획득(+30) = 55
        self.assertEqual(
            matching.score_effect_text("마지막 기록을 복구한다\n무작위 희귀-전설 장비 획득")["score"],
            55.0)
        self.assertEqual(
            matching.score_effect_text("무작위 희귀-전설 장비 획득")["reasons"],
            ["전설 등급 보상", "장비 획득", "효과 문구 기준 비교 (등급 데이터 미확인)"])

    def test_generic_gear_acquisition_with_count(self):
        for text in (
            "장비를 2개\n획득합니다.",
            "장비 1개 획득",
            "장비 획득",
            "장비 [결사의 권갑] 획득",
        ):
            scored = matching.score_effect_text(text)
            self.assertIsNotNone(scored, text)
            self.assertEqual(scored["score"], 30.0, text)
            self.assertIn("장비 획득", scored["reasons"])

    def test_gear_with_curse_still_negative(self):
        # 기존 사례: 장비 획득(+30) + 저주 카드 1장 획득(−40) = −10
        scored = matching.score_effect_text("장비를 챙긴다\n장비 획득, 저주 카드 1장 획득")
        self.assertEqual(scored["score"], -10.0)


class CardRemovalRewardTest(unittest.TestCase):
    def test_removal_across_newline_with_kkaji_seontaek(self):
        self.assertEqual(
            matching.score_effect_text(
                "기본 카드를 1장까지\n선택하여 제거합니다.")["score"], 16.0)

    def test_removal_variants(self):
        for text in (
            "카드 1장 제거",
            "선택 카드 1장 제거",
            "카드 1장까지 선택 제거",
            "카드를 2장까지\n선택하여 제거합니다.",  # 2장 → 32
        ):
            scored = matching.score_effect_text(text)
            self.assertIsNotNone(scored, text)
            expected = 32.0 if "2장" in text else 16.0
            self.assertEqual(scored["score"], expected, text)

    def test_removal_does_not_hit_card_exhaust(self):
        # '선택 소멸'은 제거가 아니다 — 제거 점수가 붙으면 안 된다
        scored = matching.score_effect_text(
            "0\n간식 시간\n스킬\n[소멸 2]\n핸드의 카드 1장 선택 소멸\n치유 212%\n드로우 1")
        self.assertNotIn("카드 1장 제거 (덱 압축)", scored["reasons"])
        self.assertNotIn("카드 제거 (덱 압축)", scored["reasons"])


if __name__ == "__main__":
    unittest.main()
