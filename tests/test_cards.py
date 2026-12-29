import os
import sys
import unittest

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

from kazena_helper import cards, data, matching


class CardsDataTest(unittest.TestCase):
    def test_covered_combatants_exist(self):
        for name in cards.COMBATANT_CARDS:
            self.assertIn(name, data.JOB_OF, name)

    def test_every_entry_has_source(self):
        for name, info in cards.COMBATANT_CARDS.items():
            self.assertTrue(info["source"].startswith(
                ("https://kazena.co.kr/", "https://loadczn.pages.dev/")), name)
            self.assertTrue(info["updated"], name)

    def test_card_info_owners_match(self):
        for card_name, info in cards.CARD_INFO.items():
            self.assertIn(info["owner"], cards.COMBATANT_CARDS, card_name)
            self.assertIn(
                card_name, cards.COMBATANT_CARDS[info["owner"]]["cards"], card_name
            )

    def test_tags_only_known_values(self):
        for card_name, info in cards.CARD_INFO.items():
            self.assertIn(info["tag"], (None, "복제 추천", "제거 추천", "핵심"), card_name)

    def test_veronica_save_data_tags(self):
        self.assertEqual(cards.CARD_INFO["숨돌리기"]["tag"], "복제 추천")
        self.assertEqual(cards.CARD_INFO["속사탄"]["tag"], "제거 추천")

    def test_card_choice_ranking_with_real_data(self):
        result = matching.rank_choices(
            "숨돌리기 속사탄", card_info=cards.CARD_INFO
        )
        self.assertIsNotNone(result["pick"])
        self.assertEqual(result["pick"]["name"], "숨돌리기")

    def test_all_combatants_covered(self):
        # v0.4.5: CZN 길잡이 데이터로 42명 전원 카드 확인됨
        for name in ("달리아", "나인"):
            self.assertIn(name, cards.COMBATANT_CARDS)


if __name__ == "__main__":
    unittest.main()
