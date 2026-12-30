package com.skimgh.kazenahelper

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 카오스 제거·선택 공략이 game_data.json의 확인된 정보에서만 나오는지 검증한다.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChaosGuideTest {

    private lateinit var data: GameData

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        data = DataRepository(context).loadBundled()
    }

    @Test
    fun routeConstantsMatchGuideCopy() {
        assertEquals("물음표(사건) → 상점(노랑) → 엘리트(보라) → 일반 전투(빨강)", ChaosGuide.ROUTE_ORDER)
        assertEquals("1층 엘리트·상점 제거 → 2층 물음표 → 붕괴 시 심리 상담", ChaosGuide.ROUTE_LINE)
    }

    @Test
    fun emptyFavoritesFallBackToRoleGeneralGuide() {
        val guide = ChaosGuide.forFavorites(emptyList(), data)
        assertFalse(guide.partyBased)
        assertEquals(listOf("딜러", "서포터", "탱커"), guide.notes.map { it.name })
        val byRole = guide.notes.associateBy { it.name }
        assertTrue(byRole.getValue("딜러").remove.contains("기본 방어·실드 카드 제거 우선"))
        assertTrue(byRole.getValue("서포터").remove.contains("기본 공격 카드 제거 우선"))
        assertTrue(byRole.getValue("탱커").remove.contains("기본 공격"))
        assertTrue(guide.notes.all { it.source == "role" })
        assertEquals(ChaosGuide.ROUTE_LINE, guide.route)
    }

    @Test
    fun unknownFavoriteNamesAreIgnored() {
        val guide = ChaosGuide.forFavorites(listOf("없는캐릭터"), data)
        assertFalse(guide.partyBased)
        assertEquals(3, guide.notes.size)
    }

    @Test
    fun specialNotesForFourKeyCombatantsAreExact() {
        val expected = mapOf(
            "메이린" to Pair(
                "화룡호신(기본 방어) 1순위 제거 · 화룡경천(여유 시) · 일격 2장 유지",
                "공방일체 II·승룡각 V·화룡의 보석·향족의 정신 우선"
            ),
            "베로니카" to Pair(
                "기본 공격(속사탄)·금선화의 환상·결심의 펜던트·폭격 준비 제거",
                "숨돌리기·발사 준비·코왈스키 경 우선 (복제: 숨돌리기)"
            ),
            "레이" to Pair(
                "기본 방어·불필요 카드 제거 · 공격 카드 1장은 유지 (2돌 회복 트리거)",
                "공명하는 어둠·암흑 응집 우선 (공격 카드 1장 유지)"
            ),
            "미카" to Pair(
                "기본 공격(물의 화살)·물의 보호막·파도의 가호·소용돌이 제거",
                "물의 근원 우선 (복제 2회)"
            )
        )
        for ((name, pair) in expected) {
            val note = ChaosGuide.forMember(name, data)
            assertEquals("$name 제거 메모", pair.first, note.remove)
            assertEquals("$name 선택 메모", pair.second, note.pick)
            assertEquals("$name 출처", "special", note.source)
        }
    }

    @Test
    fun specialNotesOnlyUseCardNamesVerifiedInGameData() {
        val verified = mapOf(
            "메이린" to listOf("화룡경천", "공방일체", "승룡각", "화룡의 보석", "향족의 정신"),
            "베로니카" to listOf(
                "속사탄", "금선화의 환상", "결심의 펜던트", "폭격 준비",
                "숨돌리기", "발사 준비", "코왈스키 경"
            ),
            "레이" to listOf("공명하는 어둠", "암흑 응집"),
            "미카" to listOf("물의 화살", "물의 보호막", "파도의 가호", "소용돌이", "물의 근원")
        )
        for ((name, cards) in verified) {
            val info = data.combatantCards[name]
            assertNotNull("$name 카드 데이터 없음", info)
            val note = ChaosGuide.forMember(name, data)
            for (card in cards) {
                assertTrue("$name 카드 목록에 '$card' 없음: ${info!!.cards}", info.cards.contains(card))
                assertTrue(
                    "$name 메모에 확인된 카드 '$card'가 빠짐 — ${note.remove} / ${note.pick}",
                    note.remove.contains(card) || note.pick.contains(card)
                )
            }
        }
        // 로마숫자 강화 표기(II·V)는 기본 카드 이름이 game_data에 있어야 한다
        val meilin = ChaosGuide.forMember("메이린", data)
        assertTrue(meilin.pick.contains("공방일체 II"))
        assertTrue(data.combatantCards.getValue("메이린").cards.contains("공방일체"))
        assertTrue(meilin.pick.contains("승룡각 V"))
        assertTrue(data.combatantCards.getValue("메이린").cards.contains("승룡각"))
    }

    @Test
    fun saveDataRemoveAndCopyAreParsed() {
        val haide = ChaosGuide.forMember("하이데마리", data)
        assertEquals("data", haide.source)
        assertEquals("검광×2·검막 · 만인의 영웅 제거", haide.remove)
        assertEquals("검의 비·극광 전개 복제 우선 (복제 2회)", haide.pick)

        val hilde = ChaosGuide.forMember("힐데", data)
        assertEquals("멀티 샷×2·보우 가드 · 볼텍스 애로우 제거", hilde.remove)
        assertEquals("드로우 & 릴리즈×2 복제 우선 (복제 2회)", hilde.pick)

        val tenebria = ChaosGuide.forMember("테네브리아", data)
        assertEquals("팬 서비스 · 콜 & 리스폰스·포토 타임 제거", tenebria.remove)
        assertEquals("앙코르×2 복제 우선 (복제 2회)", tenebria.pick)
    }

    @Test
    fun allRemoveSentenceIsParsedForEthea() {
        val ethea = ChaosGuide.forMember("에테아", data)
        assertEquals("자동 사격·임시 수리 제거", ethea.remove)
        assertEquals("data", ethea.source)
        assertFalse(ethea.pick.contains("자동 사격"))
    }

    @Test
    fun combatantWithoutSaveDataFallsBackToRoleButKeepsVerifiedCards() {
        val hugo = ChaosGuide.forMember("휴고", data)
        assertEquals("딜러", hugo.role)
        assertEquals("기본 방어·실드 카드 제거 우선", hugo.remove)
        assertTrue(hugo.pick.startsWith("고유 카드 먼저 — "))
        val shown = hugo.pick.removePrefix("고유 카드 먼저 — ").split("·")
        assertTrue(shown.isNotEmpty())
        for (card in shown) {
            assertTrue("휴고 카드 목록에 '$card' 없음", data.combatantCards.getValue("휴고").cards.contains(card))
        }
    }

    @Test
    fun combatantWithoutCardDataUsesRoleFallbackOnly() {
        val lucas = ChaosGuide.forMember("루카스", data)
        assertEquals("딜러", lucas.role)
        assertEquals("기본 방어·실드 카드 제거 우선", lucas.remove)
        assertEquals("고유 카드 먼저 — 대용량 탄창·S.S.S", lucas.pick)
        assertEquals("role", lucas.source)

        val supporter = ChaosGuide.forMember("니아", data)
        assertEquals("서포터", supporter.role)
        assertEquals("기본 공격 카드 제거 우선", supporter.remove)
    }

    @Test
    fun everyCombatantGetsNonEmptyNotes() {
        assertTrue(data.allCombatants.size >= 40)
        for (name in data.allCombatants) {
            val note = ChaosGuide.forMember(name, data)
            assertEquals(name, note.name)
            assertTrue("$name 역할 비어 있음", note.role.isNotBlank())
            assertTrue("$name 제거 메모 비어 있음", note.remove.isNotBlank())
            assertTrue("$name 선택 메모 비어 있음", note.pick.isNotBlank())
            assertTrue("$name 출처 이상: ${note.source}", note.source in setOf("special", "data", "role"))
        }
    }

    @Test
    fun favoritesGuideKeepsOrderAndPartyFlag() {
        val guide = ChaosGuide.forFavorites(listOf("메이린", "베로니카", "레이"), data)
        assertTrue(guide.partyBased)
        assertEquals(listOf("메이린", "베로니카", "레이"), guide.notes.map { it.name })
        assertEquals(listOf("딜러", "딜러", "서포터"), guide.notes.map { it.role })
        assertEquals(ChaosGuide.ROUTE_LINE, guide.route)
    }
}
