"""v0.4.6: 2026-12-29 Lee 캡처 사례로 효과 점수 튜닝.

헬퍼가 카모플라주(소멸)를 철벽(개전)보다 높게 본 오판을 포함해,
그날 실제로 고른 정답이 1순위가 되는지 검증한다.
"""

import unittest

from kazena_helper import cards, matching

SEP = f"\n{matching.CHOICE_SEPARATOR}\n"


class ScoreTuningTest(unittest.TestCase):
    def pick_name(self, *segments):
        result = matching.rank_choices(
            SEP.join(segments), card_info=cards.CARD_INFO)
        self.assertIsNotNone(result["pick"], result)
        return result["pick"]["name"]

    def test_opening_beats_exhaust_and_random(self):
        # 정답: 가운데 철벽 (개전·결의·불굴)
        name = self.pick_name(
            "2\n카모플라주\n스킬\n[소멸]\n회피 1\n다음 턴 드로우 2",
            "1\n철벽\n강화\n[개전]\n결의 1\n불굴 1",
            "2\n각오\n강화\n턴 시작 시 핸드의 무작위 공격 카드 1장 "
            "1턴간 피해량 +50%",
        )
        self.assertTrue(name.startswith("가운데"), name)

    def test_exhaust2_and_bigger_heal_wins(self):
        # 정답: 왼쪽 간식 시간 (소멸 2·치유 212%)
        name = self.pick_name(
            "0\n간식 시간\n스킬\n[소멸 2]\n핸드의 카드 1장 선택 소멸\n"
            "치유 212%\n드로우 1",
            "0\n간식 시간\n스킬\n[소멸]\n치유 159%\n"
            "뽑을 더미에서 1장까지 선택 소멸, 그 수만큼 드로우",
            "0\n간식 시간\n스킬\n[소멸]\n치유 159%\n"
            "핸드의 카드 2장까지 선택 소멸, 그 수만큼 드로우",
        )
        self.assertTrue(name.startswith("왼쪽"), name)

    def test_resolve_variant_wins(self):
        # 정답: 가운데 화룡의 보석 (결의 1)
        base = ("0\n화룡의 보석\n강화\n[유일 / 개전]\n"
                "자신의 공격 카드의 피해량 20% 증가\n"
                "자신의 공격 카드 발동 시 ")
        tail = "\n이 카드의 비용 1 감소"
        name = self.pick_name(
            base + "대상에게 잔불 1, 열정 약점 1" + tail,
            base + "대상에게 열정 약점 1\n결의 1" + tail,
            base + "대상에게 강인도 피해 1" + tail,
        )
        self.assertTrue(name.startswith("가운데"), name)

    def test_morale_variant_wins(self):
        # 정답: 가운데 무거운 강타 (사기 3)
        base = "2\n무거운 강타\n공격\n피해 200%\n취약 2\n약화 2\n"
        name = self.pick_name(
            base + "1턴간 결의 3",
            base + "1턴간 사기 3",
            base + "피해 감소 2",
        )
        self.assertTrue(name.startswith("가운데"), name)

    def test_chance_extra_summon_wins(self):
        # 정답: 오른쪽 발사 준비 (50% 확률 추가 생성)
        name = self.pick_name(
            "1\n발사 준비\n강화\n[유일 / 개전]\n연사 발리스타 1장 생성\n"
            "턴 시작 시 연사 발리스타 1장 생성",
            "1\n발사 준비\n강화\n[유일 / 개전]\n대형 발리스타 1장 생성\n"
            "턴 시작 시 대형 발리스타 1장 생성",
            "1\n발사 준비\n강화\n[유일 / 개전]\n발리스타 1장 생성\n"
            "턴 시작 시 발리스타 1장 생성, 50% 확률로 1장 추가 생성",
        )
        self.assertTrue(name.startswith("오른쪽"), name)

    def test_equipment_beats_epiphany_with_stress(self):
        # 정답: 오른쪽 후원한다 (장비 획득)
        name = self.pick_name(
            "예술 작품에 대해 묻는다\n정보 [미치광이 예술가] 확인",
            "예술 작품을 감상한다\n아군 스트레스 5 증가, 선택 카드 1장 번뜩임",
            "후원한다\n크레딧 80 감소, 장비 [미치광이의 예술작품] 획득",
        )
        self.assertTrue(name.startswith("오른쪽"), name)

    def test_god_epiphany_beats_neutral_card_and_equipment(self):
        # 정답: 오른쪽 육체를 바친다 (신 번뜩임)
        name = self.pick_name(
            "피를 바친다\n모든 중립 희귀-전설 카드 중 1장 선택 획득",
            "교도를 떠민다\n전투 발생, 장비 [혼돈의 주사위] 획득",
            "육체를 바친다\n선택 카드 1장 신 번뜩임 부여",
        )
        self.assertTrue(name.startswith("오른쪽"), name)

    def test_remove_two_beats_copy_and_equipment_curse(self):
        # 정답: 오른쪽 진화에 동참한다 (카드 2장 제거)
        name = self.pick_name(
            "복제한다\n선택 카드 1장 복제",
            "장비를 챙긴다\n장비 획득, 저주 카드 1장 획득",
            "진화에 동참한다\n카드 2장 제거",
        )
        self.assertTrue(name.startswith("오른쪽"), name)


if __name__ == "__main__":
    unittest.main()
