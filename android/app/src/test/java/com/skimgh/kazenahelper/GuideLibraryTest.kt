package com.skimgh.kazenahelper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 공략 가이드 모음(통합 정보글 12개 링크) 데이터 검증.
 * PC `tests/test_v054_guide_library.py` 와 같은 기준이다.
 */
class GuideLibraryTest {

    @Test
    fun twelveLinksInFiveCategories() {
        assertEquals(12, GuideLibrary.GUIDES.size)
        assertEquals(
            listOf(
                "입문·유입" to 4, "적응" to 2, "일반" to 3, "시즌" to 1, "공략 사이트" to 2
            ),
            GuideLibrary.categoryCounts()
        )
        val ids = GuideLibrary.GUIDES.map { it.id }.toSet()
        assertEquals(ids.size, GuideLibrary.GUIDES.size)
        assertEquals(12, ids.size)
        for (g in GuideLibrary.GUIDES) {
            assertTrue(g.category in GuideLibrary.CATEGORIES)
            assertEquals("https://arca.live/b/chaoszeronightmare/${g.id}", g.url)
        }
        assertEquals("https://arca.live/b/chaoszeronightmare/186516833", GuideLibrary.INDEX_URL)
    }

    @Test
    fun statusBreakdownIsHonest() {
        val counts = GuideLibrary.GUIDES.groupingBy { it.status }.eachCount()
        assertEquals(9, counts["body"])
        assertEquals(1, counts["partial"])
        assertEquals(2, counts["link_only"])
        assertEquals("partial", GuideLibrary.find("186374272")!!.status)
        assertEquals("link_only", GuideLibrary.find("186659852")!!.status)
        assertEquals("link_only", GuideLibrary.find("169321029")!!.status)
        assertTrue(GuideLibrary.find("186659852")!!.sections[0].items.joinToString().contains("이미지"))
        assertTrue(GuideLibrary.find("169321029")!!.sections[0].items.joinToString().contains("비어 있어"))
        for (g in GuideLibrary.GUIDES) assertTrue(g.status in GuideLibrary.STATUS_LABELS)
    }

    @Test
    fun noPostNumbersOrRawUrlsInDisplayText() {
        val url = Regex("https?://")
        val number = Regex("\\d{6,}")
        for (g in GuideLibrary.GUIDES) {
            val texts = mutableListOf(g.title, g.category, g.summary, g.author, g.updated)
            g.note?.let { texts.add(it) }
            for (sec in g.sections) {
                texts.add(sec.heading)
                texts.addAll(sec.items)
            }
            for (t in texts) {
                assertFalse("URL 노출 ${g.id}: $t", url.containsMatchIn(t))
                assertFalse("게시글 번호 노출 ${g.id}: $t", number.containsMatchIn(t))
            }
            for ((label, link) in g.links) {
                assertFalse("링크 라벨 URL 노출: $label", url.containsMatchIn(label))
                assertFalse("링크 라벨 번호 노출: $label", number.containsMatchIn(label))
                assertTrue(link.startsWith("https://"))
            }
        }
    }

    @Test
    fun allGuidesHaveStructuredSections() {
        for (g in GuideLibrary.GUIDES) {
            assertTrue(g.title.isNotBlank())
            assertTrue(g.summary.isNotBlank())
            assertTrue(g.author.isNotBlank())
            assertTrue(Regex("\\d{4}-\\d{2}-\\d{2}").matches(g.updated))
            assertTrue("${g.id} 섹션 없음", g.sections.isNotEmpty())
            for (sec in g.sections) {
                assertTrue(sec.heading.isNotBlank())
                assertTrue("${g.id} 불릿 없음", sec.items.isNotEmpty())
                for (item in sec.items) {
                    assertTrue(item.isNotBlank())
                    assertTrue("${g.id} 불릿이 너무 김: $item", item.length < 220)
                }
            }
        }
    }

    @Test
    fun keyFactsFromEachOriginal() {
        fun text(id: String): String {
            val g = GuideLibrary.find(id)!!
            return buildString {
                append(g.title).append('\n').append(g.summary).append('\n')
                g.note?.let { append(it).append('\n') }
                for (sec in g.sections) {
                    append(sec.heading).append('\n')
                    for (item in sec.items) append(item).append('\n')
                }
            }
        }
        assertTrue(text("188438174").contains("잠재력작"))
        assertTrue(text("188438174").contains("7/3/3"))
        assertTrue(text("188438174").contains("집행자의 도구"))
        assertTrue(text("188438174").contains("1,700개"))
        assertTrue(text("186782680").contains("플레이 패스"))
        assertTrue(text("186782680").contains("반 천장"))
        assertTrue(text("186782680").contains("쌍성의 그림자"))
        assertTrue(text("186659852").contains("미카"))
        assertTrue(text("186659852").contains("시리즈 목차"))
        assertTrue(text("185568168").contains("사고 재구성"))
        assertTrue(text("185568168").contains("식별 신호 복제"))
        assertTrue(text("185568168").contains("세넥투스"))
        assertTrue(text("185588992").contains("180Pt"))
        assertTrue(text("185588992").contains("빌드 프리셋"))
        assertTrue(text("183166674").contains("전술 최적화"))
        assertTrue(text("183166674").contains("가벼운 몸놀림"))
        assertTrue(text("185778588").contains("40레벨"))
        assertTrue(text("185778588").contains("절규의 나선탑"))
        assertTrue(text("186374272").contains("트럭 패키지"))
        assertTrue(text("190991484").contains("카오스 위임 1회"))
        assertTrue(text("190991484").contains("누적 점수 60만점"))
        assertTrue(text("187296420").contains("CZN 길잡이"))
        assertTrue(text("187296420").contains("덱 시뮬"))
        assertTrue(text("169321029").contains("비어 있어"))
        assertTrue(text("193159802").contains("불멸에 대한 가설"))
        assertTrue(text("193159802").contains("오염 징후"))
        assertTrue(text("193159802").contains("브라우니 꼬리"))
    }

    @Test
    fun relatedLinksAreAttachedToButtonsOnly() {
        assertEquals(5, GuideLibrary.find("186782680")!!.links.size)
        assertTrue(
            GuideLibrary.find("186782680")!!.links.any { it.second == "https://cznmetadecks.com/ko/meta" }
        )
        assertEquals(
            "https://loadczn.pages.dev/#/",
            GuideLibrary.find("187296420")!!.links.single().second
        )
        assertEquals(2, GuideLibrary.find("193159802")!!.links.size)
        assertEquals(
            listOf("참고: 카오스 입문 가이드 열기" to "https://arca.live/b/chaoszeronightmare/185568168"),
            GuideLibrary.find("188438174")!!.links
        )
    }

    @Test
    fun lookupHelpers() {
        assertEquals(12, GuideLibrary.byCategory("전체").size)
        assertEquals(12, GuideLibrary.byCategory(null).size)
        assertEquals(listOf("193159802"), GuideLibrary.byCategory("시즌").map { it.id })
        assertEquals("숙제 리스트", GuideLibrary.find("190991484")!!.title)
        assertNull(GuideLibrary.find("없는글"))
        assertNotNull(GuideLibrary.STATUS_LABELS["body"])
    }

    @Test
    fun privacyCheckPassesOnGuideCopy() {
        for (g in GuideLibrary.GUIDES) {
            val texts = mutableListOf(g.title, g.category, g.summary, g.author, g.updated)
            g.note?.let { texts.add(it) }
            for (sec in g.sections) {
                texts.add(sec.heading)
                texts.addAll(sec.items)
            }
            for (label in g.links.map { it.first }) texts.add(label)
            for (t in texts) assertNull("금지 문자열: $t", PrivacyCheck.findForbidden(t))
        }
    }
}
