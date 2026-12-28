"""v0.4.4: 효과 비교 표시 이름을 위치 기준으로, 번뜩임·이벤트 키워드 보강.

Lee 실기기 피드백 2026-12-28: 1순위가 "스킬」 (효과 비교)"로 떠서
어느 카드인지 알 수 없었다.
"""

import unittest

from kazena_helper import cards, matching

SEP = f"\n{matching.CHOICE_SEPARATOR}\n"


class PositionNameTest(unittest.TestCase):
    def rank(self, *segments):
        return matching.rank_choices(
            SEP.join(segments), card_info=cards.CARD_INFO)

    def test_type_word_is_not_a_name(self):
        # Lee 화면 재현: 종류 표기·깨진 조각이 이름으로 잡히면 안 된다.
        result = self.rank(
            "1\n스킬」\n피해 150%",
            "0\n스킬」\n치유 200%",
            "1\n카드,y\n피해 100%",
        )
        self.assertEqual(result["pick"]["name"], "가운데 카드")
        for choice in result["choices"]:
            self.assertNotIn("스킬", choice["name"])
            self.assertNotIn(",", choice["name"])

    def test_confident_name_keeps_position(self):
        result = self.rank(
            "연주를 부탁한다\n무작위 운명 3갈래 중 1갈래 선택 획득",
            "여정의 가락을 청한다\n매 턴 처음 발동하는 카드의 비용이 1 증가",
        )
        self.assertEqual(
            result["pick"]["name"], "왼쪽 선택지 · 연주를 부탁한다")

    def test_epiphany_variants_ranked_by_effect(self):
        # 번뜩임: 같은 카드 이름 3종, 드로우 붙은 오른쪽이 1순위.
        result = self.rank(
            "화룡의 보석\n강화\n자신의 공격 카드의 피해량 30% 증가\n"
            "자신의 공격 카드 발동 시 대상에게 열정 약점 1",
            "화룡의 보석\n강화\n자신의 공격 카드의 피해량 20% 증가\n"
            "자신의 공격 카드 발동 시 대상에게 열정 약점 1\n사기 1",
            "화룡의 보석\n강화\n자신의 공격 카드의 피해량 20% 증가\n"
            "자신의 공격 카드 발동 시 대상에게 잔불 1, 열정 약점 1\n"
            "자신의 카드 드로우 1",
        )
        self.assertIsNotNone(result["pick"])
        self.assertTrue(result["pick"]["name"].startswith("오른쪽 카드"))

    def test_equipment_beats_removal_and_dice(self):
        result = self.rank(
            "[분석] 뒷면 단계를 입력한다\n주사위 굴림 10\n"
            "성공 시 선택 일반 카드를 무작위 공용 희귀-전설 카드로 변환",
            "예를 맞춘다\n선택 카드 1장 제거",
            "마지막 기록을 복구한다\n무작위 희귀-전설 장비 획득",
        )
        names = [c["name"] for c in result["choices"]]
        self.assertTrue(names[0].endswith("마지막 기록을 복구한다"))
        self.assertTrue(names[1].endswith("예를 맞춘다"))

    def test_equipment_beats_stress_and_credits(self):
        result = self.rank(
            "밀담문을 읽어 준다\n무작위 전투원 1획득, 아군 스트레스 3 감소",
            "소지품을 챙긴다\n무작위 희귀-전설 장비 획득",
            "새벽을 챙긴다\n크레딧 100 증가",
        )
        names = [c["name"] for c in result["choices"]]
        self.assertTrue(names[0].endswith("소지품을 챙긴다"))
        self.assertTrue(names[-1].endswith("새벽을 챙긴다"))


if __name__ == "__main__":
    unittest.main()
