"""v0.4.5: CZN 길잡이(loadczn.pages.dev) 데이터 적용 검증.

- 전투원 42명 전원 카드 데이터 (기존 24명 + 길잡이 18명, 에테아는 기존 유지)
- 길잡이 조합 256개가 조합 완성 판정에 쓰임
- 장비 512·파트너 54 데이터 존재, 출처 기록
- 티어는 사이트에 없어 기존 갤러리 티어 유지 (추측으로 채우지 않음)
"""
import unittest

from kazena_helper import cards, data, logic


class GuideDataTest(unittest.TestCase):
    def test_all_combatants_have_cards(self):
        roster = set(data.JOB_OF)
        self.assertEqual(len(roster), 42)
        self.assertEqual(set(cards.COMBATANT_CARDS), roster)

    def test_new_combatants_from_guide(self):
        for name in ("니아", "로스바이세", "달리아", "아델하이트"):
            info = cards.COMBATANT_CARDS[name]
            self.assertTrue(info["cards"], name)
            self.assertIn("loadczn.pages.dev", info["source"])
            self.assertIn("guide", info)

    def test_filled_missing_unique_cards(self):
        self.assertIn("포식자의 칼날", cards.COMBATANT_CARDS["레이"]["cards"])
        self.assertIn("조커", cards.COMBATANT_CARDS["카시우스"]["cards"])

    def test_guide_teams_loaded_and_used(self):
        self.assertEqual(len(data.GUIDE_TEAMS), 256)
        rec = logic.recommend(["레이", "메이린", "베로니카"])
        self.assertTrue(rec["complete"])

    def test_equipment_partners_present(self):
        self.assertEqual(len(data.GAME_DATA["guide_equipment"]), 512)
        self.assertEqual(len(data.GAME_DATA["guide_partners"]), 54)
        self.assertIn("loadczn", data.GAME_DATA["guide_source"]["url"])

    def test_tier_not_invented(self):
        # 사이트에 티어가 없어 기존 10명만 유지한다.
        self.assertEqual(len(data.TIER), 10)


if __name__ == "__main__":
    unittest.main()
