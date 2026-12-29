"""v0.5.0: CZN 길잡이 이벤트·장비·번뜩임 데이터와 즉답 조언(advisor) 검증."""

import os
import unittest

from kazena_helper import advisor, cards, data, matching, roles

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SEP = f"\n{matching.CHOICE_SEPARATOR}\n"
PARTY = ["메이린", "베로니카", "레이"]
PARTY2 = ["베릴", "블레이즈벨", "미카"]


class GuideDataV050Test(unittest.TestCase):
    def test_events_db_counts(self):
        events = data.GUIDE_EVENTS
        self.assertEqual(len(events), 75)
        areas = {e["area"] for e in events}
        self.assertEqual(len(areas), 10)
        self.assertIn("심판의 늪", areas)
        self.assertEqual(sum(len(e["steps"]) for e in events), 124)
        for ev in events:
            self.assertTrue(ev["name"])
            self.assertTrue(ev["steps"])
            for st in ev["steps"]:
                info = data.GUIDE_EQUIPMENT[st["item"]]
                self.assertEqual(st["rarity"], info["rarity"])
                self.assertEqual(st["slot"], info["slot"])
                self.assertEqual(st["effect"], info["effect"])

    def test_events_lookup_examples(self):
        all_events = {(e["area"], e["name"]): e for e in data.GUIDE_EVENTS}
        forest = all_events[("심판의 늪", "숲이 묻는다")]
        items = [st["item"] for st in forest["steps"]]
        self.assertEqual(set(items), {"심록의 밤", "심록의 낮", "심록의 굴레"})
        # 죽음 선택지 → 심록의 밤 (전설 장신구)
        night = [st for st in forest["steps"] if st["item"] == "심록의 밤"][0]
        self.assertIn("죽음이라고 답한다", night["choice"])
        self.assertEqual(night["rarity"], "전설")
        self.assertEqual(night["slot"], "장신구")
        # 만종의 프레스코
        frieze = all_events[("허상의 극장", "만종의 프레스코")]
        self.assertEqual(len(frieze["steps"]), 2)
        # 만화경의 부화장 (선택지 정보 없음)
        hatch = all_events[("만화경의 부화장", "이성의 찌꺼기")]
        self.assertEqual(hatch["steps"][0]["choice"], "")
        self.assertEqual(hatch["steps"][0]["stage"], "1")

    def test_cards_db_counts(self):
        guide_cards = data.GUIDE_CARDS
        self.assertEqual(len(guide_cards), 41)
        self.assertNotIn("에테아", guide_cards)
        total_cards = sum(len(v["cards"]) for v in guide_cards.values())
        total_epi = sum(len(c.get("epiphanies") or [])
                        for v in guide_cards.values() for c in v["cards"])
        self.assertEqual(total_cards, 211)
        self.assertEqual(total_epi, 820)
        for owner, box in guide_cards.items():
            self.assertIn(owner, data.JOB_OF)
            for card in box["cards"]:
                self.assertTrue(card["name"])
                self.assertTrue(card["effect"])
                eps = card.get("epiphanies")
                if eps is not None:
                    self.assertEqual([e["n"] for e in eps], [1, 2, 3, 4, 5])
                self.assertTrue(eps or card.get("mythic") or card.get("gen")
                                or owner == "달리아")

    def test_equipment_and_partner_aliases_resolve(self):
        self.assertEqual(len(data.GUIDE_EQUIPMENT), 512)
        self.assertEqual(len(data.GUIDE_PARTNERS), 54)
        self.assertEqual(advisor.resolve_gear_name("타이탄 강화복"),
                         "타이탄 전투 강화복")
        self.assertEqual(advisor.resolve_gear_name("사이오닉 강화복"),
                         "사이오닉 전투 강화복")
        partners = advisor.guide_partners_of("치즈루")
        self.assertEqual(partners[0]["name"], "이즈쿠")
        self.assertEqual(partners[0]["cls"], data.GUIDE_PARTNERS["이츠쿠"]["cls"])

    def test_android_assets_match(self):
        pc = os.path.join(ROOT, "kazena_helper", "data", "game_data.json")
        android = os.path.join(ROOT, "android", "app", "src", "main", "assets",
                               "game_data.json")
        with open(pc, "rb") as f:
            pc_bytes = f.read()
        with open(android, "rb") as f:
            android_bytes = f.read()
        self.assertEqual(pc_bytes, android_bytes)


class RolesTest(unittest.TestCase):
    def test_role_weights(self):
        self.assertEqual(roles.role_weights("메이린")["offense"], 1.0)
        veronica = roles.role_weights("베로니카")
        self.assertEqual(veronica["support"], 1.0)
        self.assertEqual(veronica["offense"], 0.7)
        self.assertEqual(roles.role_weights("레이")["support"], 1.0)

    def test_category_scores(self):
        off = roles.category_scores("공격력 +18%\n치명타 피해 20% 증가")
        self.assertGreater(off["offense"][0], off["support"][0])
        sup = roles.category_scores("아군이 능력으로 치유 혹은 회복 시 회복량의 35%")
        self.assertGreater(sup["support"][0], sup["offense"][0])

    def test_party_role_bonus_only_with_party(self):
        text = "드로우 2\n치유 200%"
        self.assertEqual(roles.party_role_bonus(text, []), (0.0, []))
        bonus, reasons = roles.party_role_bonus(text, PARTY)
        self.assertGreater(bonus, 0)
        self.assertTrue(any("서포터" in r for r in reasons))


class GearAdviceTest(unittest.TestCase):
    def test_simrok_night_goes_to_meilin(self):
        result = advisor.gear_advice("심록의 밤", PARTY)
        self.assertEqual(result["found"], "심록의 밤")
        self.assertIsNotNone(result["pick"])
        self.assertEqual(result["pick"]["name"], "메이린")
        self.assertTrue(result["pick"]["guide_recommended"])
        self.assertIn("메이린 추천", result["headline"])
        self.assertIn("전설", result["gear"]["rarity"])
        self.assertIn("장신구", result["gear"]["slot"])
        self.assertEqual(result["gear"]["rarity"], "전설")
        # 파티원별 순위가 3명 모두 있다
        self.assertEqual([r["name"] for r in result["ranking"]][0], "메이린")
        self.assertEqual(len(result["ranking"]), 3)
        # 추천 파트너(guide_partners 54)가 이유에 붙는다
        self.assertTrue(result["pick"]["partners"])

    def test_party2_picks_bearyl(self):
        result = advisor.gear_advice("심록의 밤", PARTY2)
        self.assertEqual(result["pick"]["name"], "베릴")
        self.assertTrue(result["pick"]["guide_recommended"])

    def test_no_party_asks_for_party(self):
        result = advisor.gear_advice("심록의 밤", [])
        self.assertIsNone(result["pick"])
        self.assertIn("파티", result["summary"])

    def test_keyword_fallback_tie(self):
        # 신목의 가지는 길잡이 추천 목록에 없고, 치유·회복 키워드로 서포터에게 맞는다.
        result = advisor.gear_advice("신목의 가지", PARTY)
        self.assertIsNone(result["pick"])
        self.assertIn("동률", result["headline"])
        self.assertGreater(result["ranking"][0]["fit"], 0)
        self.assertIn("치유", " ".join(result["ranking"][0]["reasons"]))

    def test_alias_gear(self):
        result = advisor.gear_advice("타이탄 강화복", ["오를레아"])
        self.assertEqual(result["found"], "타이탄 전투 강화복")
        self.assertTrue(result["pick"]["guide_recommended"])

    def test_unknown_gear(self):
        result = advisor.gear_advice("없는장비이름", PARTY)
        self.assertIsNone(result["found"])
        self.assertIn("못 찾았", result["headline"])

    def test_find_gear_names_in_text(self):
        self.assertIn("심록의 밤", advisor.find_gear_names(
            "심록의\n밤\n짝수 턴에 공격력 +12%"))
        self.assertEqual(advisor.find_gear_names("오늘 날씨 좋다"), [])


class EventAdviceTest(unittest.TestCase):
    def test_forest_event_maps_reward_to_meilin(self):
        adv = advisor.event_advice_from_text("숲이 묻는다", PARTY)
        self.assertIsNotNone(adv)
        self.assertEqual(adv["name"], "숲이 묻는다")
        self.assertEqual(adv["area"], "심판의 늪")
        self.assertEqual(len(adv["stages"]), 2)
        stage1 = adv["stages"][0]
        by_item = {o["item"]: o for o in stage1["options"]}
        self.assertIn("심록의 밤", by_item)
        self.assertEqual(by_item["심록의 밤"]["party_note"], "메이린 추천!")
        self.assertTrue(by_item["심록의 밤"]["direct"])
        self.assertIn("1단계", adv["headline"])
        self.assertIn("메이린 추천", adv["headline"])
        joined = "\n".join(adv["lines"])
        self.assertIn("심록의 밤", joined)
        self.assertIn("메이린 추천!", joined)
        # 2단계 심록의 굴레는 신화
        stage2 = adv["stages"][1]
        self.assertEqual(stage2["options"][0]["item"], "심록의 굴레")
        self.assertEqual(stage2["options"][0]["rarity"], "신화")

    def test_event_ocr_choice_text_links_reward(self):
        text = (SEP.join([
            "숲이 묻는다\n[죽음이라고 답한다] 주사위 성공, 혹은 주사위 실패 후 전투",
            "[생명이라고 답한다] 주사위 성공",
            "[어두운 쪽을 살핀다] 선택",
        ]))
        adv = advisor.advise(text, party=PARTY, card_info=cards.CARD_INFO)
        self.assertEqual(adv["primary"], "event")
        joined = "\n".join(adv["lines"])
        self.assertIn("심록의 밤", joined)
        self.assertIn("메이린 추천!", joined)
        self.assertIn("심록의 낮", joined)

    def test_event_by_choice_bracket_and_reward_item(self):
        hits = advisor.find_events("[성서를 훔친다] 혹은 [공격하기] 선택")
        names = [ev["name"] for ev, _how in hits]
        self.assertIn("금서의 감시자", names)
        hits = advisor.find_events("획득한 장비: 금지된 성서")
        names = [ev["name"] for ev, _how in hits]
        self.assertIn("금서의 감시자", names)

    def test_event_by_short_name_does_not_false_match_card(self):
        # '간식 시간'(레이 카드)이 이벤트 '배식 시간'으로 잘못 잡히면 안 된다.
        names = [ev["name"] for ev, _how in advisor.find_events("간식 시간\n스킬")]
        self.assertNotIn("배식 시간", names)

    def test_all_75_events_render(self):
        for ev in data.GUIDE_EVENTS:
            adv = advisor.event_advice(ev, PARTY)
            self.assertTrue(adv["headline"])
            self.assertTrue(adv["lines"])
            for st in adv["stages"]:
                self.assertTrue(st["options"])


class EpiphanyAdviceTest(unittest.TestCase):
    def test_three_variants_identified_and_corrected(self):
        text = SEP.join([
            "1\n화룡의 보석\n강화\n유일 / 개전\n자신의 공격 카드의 피해량 3O% 증가\n"
            "공격 카드 발동 시 대상에게 열정 약점 1",
            "1\n화룡의 보석\n강화\n유일 / 개전\n자신의 공격 카드의 피해량 20% 증가\n"
            "공격 카드 발동 시 대상에게 강인도 피해 1",
            "1\n화룡의 보석\n강화\n유일\n자신의 공격 카드의 피해량 20% 증가\n"
            "공격 카드 발동 시 잔불 1 열정 약점 1",
        ])
        adv = advisor.epiphany_advice(text, PARTY)
        self.assertIsNotNone(adv)
        self.assertEqual(len(adv["choices"]), 3)
        variants = {c["variant"] for c in adv["choices"]}
        self.assertEqual(variants, {"번뜩임 1", "번뜩임 2", "번뜩임 3"})
        self.assertTrue(all(c["corrected"] for c in adv["choices"]))
        self.assertEqual(adv["pick"]["variant"], "번뜩임 1")
        self.assertIn("실제 문구 매칭", adv["pick"]["reasons"][0])
        self.assertIn("화룡의 보석", adv["pick"]["name"])
        self.assertTrue(adv["pick"]["party_bonus"] > 0)

    def test_corrected_effect_text_drops_garbage(self):
        seg = ("1\n화룡의 보석\n강화\n유일 / 개전\n자신의 공격 카드의 피해량 2O% 증가\n"
               "공격 카드 발동 시 대상에게 잔불 1, 열정 약점 1")
        match = advisor.match_epiphany_variant(seg)
        self.assertIsNotNone(match)
        self.assertEqual(match["guide_title"], "화룡의 보석")
        self.assertEqual(match["variant"]["n"], 3)
        ch = advisor._epiphany_choice(seg, 0, 3, PARTY)
        self.assertIn("잔불 1, 열정 약점 1", ch["corrected_effect"])

    def test_v046_tests_still_same_pick_with_party(self):
        # 1) 카모플라주 vs 철벽 vs 각오 → 가운데
        adv = advisor.advise(SEP.join([
            "2\n카모플라주\n스킬\n[소멸]\n회피 1\n다음 턴 드로우 2",
            "1\n철벽\n강화\n[개전]\n결의 1\n불굴 1",
            "2\n각오\n강화\n턴 시작 시 핸드의 무작위 공격 카드 1장 1턴간 피해량 +50%",
        ]), party=PARTY, card_info=cards.CARD_INFO)
        self.assertTrue(adv["rank"]["pick"]["name"].startswith("가운데"), adv["headline"])
        # 2) 간식 시간 → 왼쪽 (번뜩임 1 보정)
        adv = advisor.advise(SEP.join([
            "0\n간식 시간\n스킬\n[소멸 2]\n핸드의 카드 1장 선택 소멸\n치유 212%\n드로우 1",
            "0\n간식 시간\n스킬\n[소멸]\n치유 159%\n뽑을 더미에서 1장까지 선택 소멸, 그 수만큼 드로우",
            "0\n간식 시간\n스킬\n[소멸]\n치유 159%\n핸드의 카드 2장까지 선택 소멸, 그 수만큼 드로우",
        ]), party=PARTY, card_info=cards.CARD_INFO)
        self.assertEqual(adv["primary"], "epiphany")
        self.assertTrue(adv["epiphany"]["pick"]["name"].startswith("왼쪽"))
        # 3) 화룡의 보석 (비용 1 감소 변형) → 가운데
        base = ("0\n화룡의 보석\n강화\n[유일 / 개전]\n자신의 공격 카드의 피해량 20% 증가\n"
                "자신의 공격 카드 발동 시 ")
        tail = "\n이 카드의 비용 1 감소"
        adv = advisor.advise(SEP.join([
            base + "대상에게 잔불 1, 열정 약점 1" + tail,
            base + "대상에게 열정 약점 1\n결의 1" + tail,
            base + "대상에게 강인도 피해 1" + tail,
        ]), party=PARTY, card_info=cards.CARD_INFO)
        self.assertTrue(adv["rank"]["pick"]["name"].startswith("가운데"), adv["headline"])
        # 4) 발사 준비 3변형 → 오른쪽 (확률 추가 생성)
        adv = advisor.advise(SEP.join([
            "1\n발사 준비\n강화\n[유일 / 개전]\n연사 발리스타 1장 생성\n턴 시작 시 연사 발리스타 1장 생성",
            "1\n발사 준비\n강화\n[유일 / 개전]\n대형 발리스타 1장 생성\n턴 시작 시 대형 발리스타 1장 생성",
            "1\n발사 준비\n강화\n[유일 / 개전]\n발리스타 1장 생성\n턴 시작 시 발리스타 1장 생성, 50% 확률로 1장 추가 생성",
        ]), party=PARTY, card_info=cards.CARD_INFO)
        self.assertEqual(adv["primary"], "epiphany")
        self.assertTrue(adv["epiphany"]["pick"]["name"].startswith("오른쪽"))

    def test_single_segment_is_not_epiphany(self):
        self.assertIsNone(advisor.epiphany_advice("화룡의 보석\n강화", PARTY))


class AdviseAndSearchTest(unittest.TestCase):
    def test_advise_gear_name(self):
        adv = advisor.advise("심록의 밤", party=PARTY, card_info=cards.CARD_INFO)
        self.assertEqual(adv["primary"], "gear")
        self.assertIn("메이린 추천", adv["headline"])
        self.assertEqual(adv["gear"]["pick"]["name"], "메이린")
        self.assertTrue(adv["lines"])

    def test_search_all(self):
        res = advisor.search_all("심록", PARTY)
        self.assertTrue(res["events"])
        self.assertTrue(res["gears"])
        names = [e["name"] for e in res["events"]]
        self.assertIn("숲이 묻는다", names)
        gear_names = [g["found"] for g in res["gears"]]
        self.assertIn("심록의 밤", gear_names)
        res = advisor.search_all("화룡의 보석", PARTY)
        self.assertTrue(res["cards"])
        self.assertEqual(res["cards"][0]["name"], "화룡의 보석")
        self.assertTrue(any("번뜩임 1" in line for line in res["cards"][0]["lines"]))
        self.assertIn("이벤트 75개", "\n".join(advisor.events_overview()))

    def test_search_gear_by_effect_and_event_by_area(self):
        gears = advisor.search_gears("치유 혹은 회복", PARTY)
        self.assertTrue(any(g["found"] == "신목의 가지" for g in gears))
        events = advisor.search_events("만종의 프레스코", PARTY)
        self.assertEqual(events[0]["name"], "만종의 프레스코")
        events = advisor.search_events("심판의 늪", PARTY)
        self.assertTrue(any(e["name"] == "숲이 묻는다" for e in events))

    def test_party_of_takes_three(self):
        checklist = {"favorite_combatants": ["메이린", "없는사람", "베로니카", "레이", "미카"]}
        self.assertEqual(advisor.party_of(checklist), ["메이린", "베로니카", "레이"])


if __name__ == "__main__":
    unittest.main()
