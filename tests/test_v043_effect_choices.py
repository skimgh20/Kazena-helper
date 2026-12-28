"""v0.4.3: 이름 데이터 없는 선택지(운명·장비·이벤트) 효과 문구 비교.

Lee가 2026-12-28 실제로 물어본 선택지들로 검증한다.
"""

import unittest

from kazena_helper import cards, matching

SEP = f"\n{matching.CHOICE_SEPARATOR}\n"


class EffectChoiceTest(unittest.TestCase):
    def rank(self, *segments):
        return matching.rank_choices(
            SEP.join(segments), card_info=cards.CARD_INFO)

    def test_fate_choice_avoids_cost_penalty(self):
        result = self.rank(
            "연주를 부탁한다\n무작위 운명 3갈래 중 1갈래 선택 획득",
            "여정의 가락을 청한다\n예견된 운명 [방랑자의 길] 획득\n"
            "매 턴 처음 발동하는 카드의 비용이 1 증가합니다",
        )
        self.assertIsNotNone(result["pick"])
        self.assertTrue(result["pick"]["name"].endswith("연주를 부탁한다"))

    def test_cost_zero_beats_percent_and_credits(self):
        result = self.rank(
            "기초 설계\n매 턴 처음 발동하는 기본 카드의 비용이 0이 됩니다",
            "기본기 강화\n전투 시작 시 아군이 기본 카드의 피해량, 실드 획득량, "
            "치유량이 30% 증가합니다",
            "약속된 운명\n100 크레딧을 획득합니다. "
            "777 크레딧을 모을 시 희귀 운명 1개를 획득합니다",
        )
        self.assertIsNotNone(result["pick"])
        self.assertTrue(result["pick"]["name"].endswith("기초 설계"))

    def test_card_choice_beats_dice_and_event(self):
        result = self.rank(
            "[위기] 탈출을 시도한다\n주사위 합이 6\n성공 시 무작위 위기-전설 장비 획득",
            "돌아가려고 한다\n무작위 중립-귀가 카드 3장 중 1장 선택 획득",
            "함선 안에 들어간다\n이벤트 [함선 잔해 인으로] 발생",
        )
        self.assertIsNotNone(result["pick"])
        self.assertTrue(result["pick"]["name"].endswith("돌아가려고 한다"))

    def test_card_reward_costs_compared(self):
        # Lee 화면: 카드 보상 3장, 비용 0/X/2, 이름 데이터 없음.
        result = self.rank(
            "0\n피해 120%",
            "X\n피해 200%",
            "2\n치유 80%",
        )
        self.assertTrue(result["choices"])
        self.assertIsNotNone(result["pick"])

    def test_gibberish_stays_unknown(self):
        result = matching.rank_choices(
            "알 수 없는 글자", card_info=cards.CARD_INFO)
        self.assertEqual(result["choices"], [])
        self.assertIsNone(result["pick"])

    def test_effect_note_marks_unverified(self):
        result = self.rank(
            "기초 설계\n기본 카드의 비용이 0이 됩니다",
            "약속된 운명\n100 크레딧을 획득합니다",
        )
        self.assertIn("미확인", result["note"])


if __name__ == "__main__":
    unittest.main()
