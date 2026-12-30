"""v0.5.4: 공략 가이드 모음(통합 정보글 12개 링크) 회귀 테스트.

PC `guide_library.py` 와 Android `GuideLibrary.kt` 가 같은 내용인지,
화면에 게시글 번호·생 URL 이 노출되지 않는지, 본문 수록/링크만 수록 구분이
정직한지 확인한다.
"""

import os
import re
import unittest

from kazena_helper import __version__, guide_library

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
KT_FILE = os.path.join(
    ROOT, "android", "app", "src", "main", "java", "com", "skimgh", "kazenahelper",
    "GuideLibrary.kt",
)

EXPECTED_IDS = {
    "188438174", "186782680", "186659852", "185568168", "185588992", "183166674",
    "185778588", "186374272", "190991484", "187296420", "169321029", "193159802",
}


def _kstr(s):
    return '"' + s.replace("\\", "\\\\").replace('"', '\\"').replace("$", "\\$").replace("\n", "\\n") + '"'


class GuideLibraryDataTest(unittest.TestCase):
    def test_version_bumped(self):
        self.assertEqual(__version__, "0.5.4")

    def test_twelve_links_in_five_categories(self):
        guides = guide_library.GUIDES
        self.assertEqual(len(guides), 12)
        self.assertEqual({g["id"] for g in guides}, EXPECTED_IDS)
        self.assertEqual(len({g["id"] for g in guides}), 12)
        self.assertEqual(
            dict(guide_library.category_counts()),
            {"입문·유입": 4, "적응": 2, "일반": 3, "시즌": 1, "공략 사이트": 2},
        )
        self.assertEqual(sum(guide_library.category_counts()[i][1] for i in range(5)), 12)
        for g in guides:
            self.assertIn(g["category"], guide_library.CATEGORIES)
            self.assertEqual(g["url"], guide_library._ARCA + g["id"])
            self.assertTrue(g["url"].startswith("https://"))

    def test_status_is_honest(self):
        by_id = {g["id"]: g for g in guide_library.GUIDES}
        statuses = [g["status"] for g in guide_library.GUIDES]
        self.assertEqual(statuses.count("body"), 9)
        self.assertEqual(statuses.count("partial"), 1)
        self.assertEqual(statuses.count("link_only"), 2)
        self.assertEqual(by_id["186374272"]["status"], "partial")
        self.assertEqual(by_id["186659852"]["status"], "link_only")
        self.assertEqual(by_id["169321029"]["status"], "link_only")
        self.assertIn("이미지", " ".join(by_id["186659852"]["sections"][0]["items"]))
        self.assertIn("비어 있어", " ".join(by_id["169321029"]["sections"][0]["items"]))
        for g in guide_library.GUIDES:
            self.assertIn(g["status"], guide_library.STATUS_LABELS)

    def test_no_post_numbers_or_raw_urls_in_display_text(self):
        for g in guide_library.GUIDES:
            texts = [g["title"], g["category"], g["summary"], g["author"], g["updated"],
                     g.get("note") or ""]
            for sec in g["sections"]:
                texts.append(sec["heading"])
                texts.extend(sec["items"])
            for t in texts:
                self.assertNotRegex(t, r"https?://", f"{g['id']}: {t}")
                self.assertNotRegex(t, r"\d{6,}", f"{g['id']}: {t}")
            self.assertNotRegex(g["title"], r"\d{6,}")
        # 링크 버튼 라벨에도 주소를 넣지 않는다
        for g in guide_library.GUIDES:
            for label, url in g.get("links", []):
                self.assertNotRegex(label, r"https?://")
                self.assertNotRegex(label, r"\d{6,}")
                self.assertTrue(url.startswith("https://"))

    def test_all_guides_have_structured_sections(self):
        for g in guide_library.GUIDES:
            self.assertTrue(g["title"].strip())
            self.assertTrue(g["summary"].strip())
            self.assertTrue(g["author"].strip())
            self.assertRegex(g["updated"], r"^\d{4}-\d{2}-\d{2}$")
            self.assertGreaterEqual(len(g["sections"]), 1, g["id"])
            for sec in g["sections"]:
                self.assertTrue(sec["heading"].strip())
                self.assertGreaterEqual(len(sec["items"]), 1, g["id"])
                for item in sec["items"]:
                    self.assertTrue(item.strip())
                    self.assertLess(len(item), 220, f"{g['id']} 불릿이 너무 길어: {item}")

    def test_key_facts_from_each_original(self):
        by_id = {g["id"]: g for g in guide_library.GUIDES}

        def text(guide_id):
            g = by_id[guide_id]
            parts = [g["title"], g["summary"], g.get("note") or ""]
            for sec in g["sections"]:
                parts.append(sec["heading"])
                parts.extend(sec["items"])
            return "\n".join(parts)

        self.assertIn("잠재력작", text("188438174"))
        self.assertIn("7/3/3", text("188438174"))
        self.assertIn("집행자의 도구", text("188438174"))
        self.assertIn("초공간의 유역", text("188438174"))
        self.assertIn("1,700개", text("188438174"))

        self.assertIn("플레이 패스", text("186782680"))
        self.assertIn("반 천장", text("186782680"))
        self.assertIn("방주도시", text("186782680"))
        self.assertIn("쌍성의 그림자", text("186782680"))

        self.assertIn("미카", text("186659852"))
        self.assertIn("에테아", text("186659852"))
        self.assertIn("시리즈 목차", text("186659852"))

        self.assertIn("사고 재구성", text("185568168"))
        self.assertIn("식별 신호 복제", text("185568168"))
        self.assertIn("세넥투스", text("185568168"))
        self.assertIn("난이도 9 이상", text("185568168"))

        self.assertIn("180Pt", text("185588992"))
        self.assertIn("빌드 프리셋", text("185588992"))
        self.assertIn("각인 >>> 장비", text("185588992"))

        self.assertIn("전술 최적화", text("183166674"))
        self.assertIn("선별 전투원", text("183166674"))
        self.assertIn("가벼운 몸놀림", text("183166674"))
        self.assertIn("불신자의 길", text("183166674"))

        self.assertIn("40레벨", text("185778588"))
        self.assertIn("절규의 나선탑", text("185778588"))
        self.assertIn("마스터 구간", text("185778588"))

        self.assertIn("플레이패스", text("186374272"))
        self.assertIn("트럭 패키지", text("186374272"))
        self.assertIn("이미지", text("186374272"))

        self.assertIn("카오스 위임 1회", text("190991484"))
        self.assertIn("함께 시간보내기 5회", text("190991484"))
        self.assertIn("누적 점수 60만점", text("190991484"))
        self.assertIn("프리즘 렌즈", text("190991484"))

        self.assertIn("CZN 길잡이", text("187296420"))
        self.assertIn("덱 시뮬", text("187296420"))
        self.assertIn("효과 사전", text("187296420"))

        self.assertIn("비어 있어", text("169321029"))

        self.assertIn("불멸에 대한 가설", text("193159802"))
        self.assertIn("오염 징후", text("193159802"))
        self.assertIn("브라우니 꼬리", text("193159802"))
        self.assertIn("신화 장비", text("193159802"))

    def test_related_links_are_attached_to_buttons_only(self):
        by_id = {g["id"]: g for g in guide_library.GUIDES}
        self.assertEqual(len(by_id["186782680"]["links"]), 5)
        self.assertIn("https://cznmetadecks.com/ko/meta",
                      [u for _l, u in by_id["186782680"]["links"]])
        self.assertIn("https://loadczn.pages.dev/#/",
                      [u for _l, u in by_id["187296420"]["links"]])
        self.assertEqual(len(by_id["193159802"]["links"]), 2)
        self.assertIn("https://arca.live/b/chaoszeronightmare/193160000",
                      [u for _l, u in by_id["193159802"]["links"]])
        self.assertEqual(by_id["188438174"]["links"],
                         [("참고: 카오스 입문 가이드 열기", guide_library._ARCA + "185568168")])
        self.assertEqual(guide_library.INDEX_URL,
                         "https://arca.live/b/chaoszeronightmare/186516833")

    def test_lookup_helpers(self):
        self.assertEqual(len(guide_library.by_category("전체")), 12)
        self.assertEqual(len(guide_library.by_category(None)), 12)
        self.assertEqual([g["id"] for g in guide_library.by_category("시즌")], ["193159802"])
        self.assertEqual(guide_library.find("190991484")["title"], "숙제 리스트")
        self.assertIsNone(guide_library.find("없는글"))
        urls = guide_library.all_links()
        self.assertIn(guide_library.INDEX_URL, urls)
        self.assertIn("https://arca.live/b/chaoszeronightmare/188438174", urls)
        self.assertEqual(len(urls), 1 + 12 + 12)

    def test_android_kotlin_file_has_identical_content(self):
        # PC 와 Android 가 같은 문구를 쓰는지: 모든 표시 문자열이 Kotlin 소스에 그대로 있는지 확인
        with open(KT_FILE, encoding="utf-8") as f:
            kt = f.read()
        self.assertIn("object GuideLibrary", kt)
        self.assertIn(_kstr(guide_library.INDEX_URL), kt)
        self.assertIn(_kstr(guide_library.INDEX_TITLE), kt)
        for g in guide_library.GUIDES:
            for field in ("title", "category", "author", "updated", "url", "status", "summary"):
                self.assertIn(_kstr(g[field]), kt, f"{g['id']} {field}")
            for sec in g["sections"]:
                self.assertIn(_kstr(sec["heading"]), kt, f"{g['id']} heading")
                for item in sec["items"]:
                    self.assertIn(_kstr(item), kt, f"{g['id']} item")
            for label, url in g.get("links", []):
                self.assertIn(_kstr(label) + " to " + _kstr(url), kt, f"{g['id']} link")
            if g.get("note"):
                self.assertIn(_kstr(g["note"]), kt, f"{g['id']} note")

    def test_pc_guide_tab_uses_guide_library(self):
        app_py = os.path.join(ROOT, "kazena_helper", "app.py")
        with open(app_py, encoding="utf-8") as f:
            source = f.read()
        self.assertIn("guide_library", source)
        self.assertIn("Guide.Treeview", source)
        self.assertIn("원문 열기", source)
        self.assertIn("_open_url", source)
        self.assertIn("한눈에", source)
        self.assertIn("CZN 통합 정보글 열기", source)


if __name__ == "__main__":
    unittest.main()
