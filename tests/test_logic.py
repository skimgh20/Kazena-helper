import os
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

from kazena_helper import data, logic, storage


class ComboTest(unittest.TestCase):
    def test_complete_with_alternative(self):
        combo = data.COMBOS[0]  # 로스바이세 기본
        status, missing, alt = logic.combo_status(combo, {"로스바이세", "티페라", "미카"})
        self.assertEqual(status, "완성")
        self.assertEqual(missing, [])
        self.assertEqual(alt, "미카")

    def test_one_missing(self):
        combo = data.COMBOS[4]  # 광역 3인방
        status, missing, _ = logic.combo_status(combo, {"힐데", "아라벨라"})
        self.assertEqual(status, "한 명 부족")
        self.assertEqual(missing, ["올가"])

    def test_alternative_missing_counts_one(self):
        combo = data.COMBOS[2]  # 테네브리아
        status, missing, _ = logic.combo_status(combo, {"테네브리아", "레이"})
        self.assertEqual(status, "한 명 부족")
        self.assertEqual(len(missing), 1)

    def test_far(self):
        combo = data.COMBOS[3]  # 하이데마리
        status, missing, _ = logic.combo_status(combo, set())
        self.assertEqual(status, "멀음")
        self.assertEqual(len(missing), 3)


class RecommendTest(unittest.TestCase):
    def test_empty(self):
        result = logic.recommend([])
        self.assertEqual(result["complete"], [])
        self.assertEqual(result["missing_roles"], ["딜러", "탱커", "서포터"])

    def test_roles_and_training_order(self):
        result = logic.recommend(["베로니카", "힐데", "칼리페", "미카"])
        self.assertEqual(result["missing_roles"], [])
        # S+ 힐데가 A+보다 앞, 티어 미확인 칼리페는 뒤
        self.assertEqual(result["train_first"], ["힐데", "미카", "베로니카", "칼리페"])

    def test_unknown_names_ignored(self):
        result = logic.recommend(["없는캐릭터", "베로니카"])
        self.assertEqual(result["train_first"], ["베로니카"])
        self.assertEqual(result["missing_roles"], ["탱커", "서포터"])

    def test_near_combo_reported(self):
        result = logic.recommend(["테네브리아", "레이", "베로니카"])
        names = [c["name"] for c in result["complete"]]
        self.assertIn("아르페지오 테네브리아", names)


class RerollTest(unittest.TestCase):
    def test_all_pool_members_have_verdict(self):
        for name in data.SPECIAL_POOL:
            self.assertIsNotNone(logic.reroll_verdict(name), name)

    def test_verdicts(self):
        self.assertEqual(logic.reroll_verdict("베로니카")[0], "정착")
        self.assertEqual(logic.reroll_verdict("휴고")[0], "정착 가능")
        self.assertEqual(logic.reroll_verdict("린")[0], "리세 고민")
        self.assertEqual(logic.reroll_verdict("칼리페")[0], "리세 고민")

    def test_not_in_pool(self):
        self.assertIsNone(logic.reroll_verdict("하이데마리"))


class StorageTest(unittest.TestCase):
    def test_save_and_load(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = os.path.join(tmp, "settings.json")
            storage.save_json(path, {"owned": ["베로니카"]})
            self.assertEqual(storage.load_json(path, {}), {"owned": ["베로니카"]})

    def test_backup_recovery(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = os.path.join(tmp, "settings.json")
            storage.save_json(path, {"owned": ["베로니카"]})
            storage.save_json(path, {"owned": ["휴고"]})  # .bak = 베로니카 버전
            with open(path, "w", encoding="utf-8") as f:
                f.write("{깨진 파일")
            self.assertEqual(storage.load_json(path, {}), {"owned": ["베로니카"]})

    def test_default_when_missing(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = os.path.join(tmp, "없음.json")
            self.assertEqual(storage.load_json(path, {"a": 1}), {"a": 1})


class DataTest(unittest.TestCase):
    def test_no_duplicate_combatants(self):
        self.assertEqual(len(data.ALL_COMBATANTS), len(set(data.ALL_COMBATANTS)))

    def test_combo_members_exist(self):
        for combo in data.COMBOS:
            for name in combo["members"] + combo["alternatives"]:
                self.assertIn(name, data.JOB_OF, name)

    def test_special_pool_size(self):
        self.assertEqual(len(data.SPECIAL_POOL), 10)


if __name__ == "__main__":
    unittest.main()
