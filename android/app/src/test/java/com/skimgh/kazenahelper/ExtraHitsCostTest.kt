package com.skimgh.kazenahelper

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * v1.1.1: 추가 타격·코스트 효율 보정 회귀 테스트 (PC tests/test_v052_extra_hits_cost.py 와 같은 사례).
 *
 * 2026-12-30 실제 화면(메이린 '승룡각' 번뜩임 3선택):
 *  - 왼쪽 승룡각 IV (1코) 피해 100% / 다음 발동하는 1*장의 자신의 기본 공격 카드 타격 2회 추가
 *  - 가운데 승룡각 III (2코) 피해 200% / 다음 발동하는 1*장의 열정 카드 타격 1회 추가
 *  - 오른쪽 승룡각 I (1코) 피해 100% / 잔불 2 / 연속: 타격 2회 추가
 * 고친 뒤 오른쪽(승룡각 I)이 1순위, 승룡각 V가 섞이면 V가 1순위다.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExtraHitsCostTest {

    private lateinit var data: GameData
    private val sep = "\n" + Matching.CHOICE_SEPARATOR + "\n"
    private val party = listOf("메이린", "베로니카", "레이")

    private val screen = mapOf(
        "IV" to "1\n승룡각\n공격\n피해 100%\n다음 발동하는 1*장의\n" +
            "자신의 기본 공격 카드 타격\n2회 추가",
        "III" to "2\n승룡각\n공격\n피해 200%\n다음 발동하는 1*장의 열정\n" +
            "카드 타격 1회 추가",
        "I" to "1\n승룡각\n공격\n피해 100%\n잔불 2\n연속: 타격 2회 추가",
        "V" to "2\n승룡각\n공격\n피해 150%\n1턴간 발동한 열정 카드 수만큼\n" +
            "타격 1회 추가"
    )

    @Before
    fun setUp() {
        val context: Context = ApplicationProvider.getApplicationContext()
        data = DataRepository(context).loadBundled()
    }

    private fun score(text: String): Double {
        val scored = Matching.scoreEffectText(text)
        assertNotNull("점수가 나와야 한다: $text", scored)
        return scored!!.first
    }

    private fun reasons(text: String): String =
        Matching.scoreEffectText(text)!!.second.joinToString(" ")

    @Test
    fun screenshotScores() {
        assertEquals(66.0, score(screen["I"]!!), 0.05)
        assertEquals(63.5, score("1\n승룡각\n공격\n피해 150%\n잔불 3\n연속: 타격 1회 추가"), 0.05)
        assertEquals(47.4, score(screen["III"]!!), 0.05)
        assertEquals(52.0, score(screen["IV"]!!), 0.05)
        assertEquals(76.7, score(screen["V"]!!), 0.05)
    }

    @Test
    fun screenshotReasonsExplainExtraHitsAndCost() {
        assertTrue(reasons(screen["I"]!!).contains("연속: 타격 2회 추가"))
        assertTrue(reasons(screen["I"]!!).contains("총 타격 3회"))
        assertTrue(reasons(screen["III"]!!).contains("다음 열정 카드에 타격 1회 추가"))
        assertTrue(reasons(screen["III"]!!).contains("2코스트 카드 — AP 효율 보정"))
        assertTrue(reasons(screen["IV"]!!).contains("기본 공격"))
        assertTrue(reasons(screen["V"]!!).contains("수만큼 타격 1회 추가"))
    }

    @Test
    fun screenshotThreeChoicesPickRight() {
        val result = Matching.rankChoices(
            listOf(screen["IV"], screen["III"], screen["I"]).joinToString(sep), data
        )
        assertNotNull(result.pick)
        assertTrue(result.pick!!.name, result.pick!!.name.startsWith("오른쪽"))
    }

    @Test
    fun screenshotAdvisorPicksVariant1() {
        for (p in listOf(emptyList(), party)) {
            val adv = Advisor.epiphanyAdvice(
                listOf(screen["IV"], screen["III"], screen["I"]).joinToString(sep), p, data
            )
            assertNotNull(adv)
            assertEquals("번뜩임 1", adv!!.pick!!.variant)
            assertTrue(adv.pick!!.name.startsWith("오른쪽"))
        }
    }

    @Test
    fun vRanksAboveRungyonggak1() {
        val v = score(screen["V"]!!)
        val one = score(screen["I"]!!)
        assertTrue(v - one >= 5.0)
        val result = Matching.rankChoices(
            listOf(screen["IV"], screen["V"], screen["I"]).joinToString(sep), data
        )
        assertTrue(result.pick!!.name.startsWith("가운데"))
        for (p in listOf(emptyList(), party)) {
            val adv = Advisor.epiphanyAdvice(
                listOf(screen["IV"], screen["V"], screen["I"]).joinToString(sep), p, data
            )
            assertEquals("번뜩임 5", adv!!.pick!!.variant)
        }
    }

    @Test
    fun vAlsoWinsWhenWrittenWithSayeonghan() {
        val text = "2\n승룡각\n공격\n피해 150%\n1턴간 사용한 열정 카드 수만큼 타격 1회 추가"
        assertEquals(76.7, score(text), 0.05)
    }

    @Test
    fun ocrToleranceForChainAndStarHan() {
        val base = score(screen["I"]!!)
        val variants = listOf(
            "1\n승룡각\n공격\n피해 100%\n잔불 2\n연속 타격 2회 추가",
            "1\n승룡각\n공격\n피해 100%\n잔불 2\n연속: 타격\n2회 추가",
            "1\n승룡각\n공격\n피해100%\n잔불2\n연속: 타격 2회추가",
            "1\n승룡각\n공격\n피해 100%\n잔불 2\n연속: 2회 추가 타격",
            "1\n승룡각\n공격\n피해 100%\n잔불 2\n연 속 : 타 격 2 회 추 가"
        )
        for (text in variants) assertEquals(text, base, score(text), 0.05)
    }

    @Test
    fun starHanAndWrappedNextHitStillNextCard() {
        val a = score(screen["III"]!!)
        val b = "2\n승룡각\n공격\n피해 200%\n다음 발동하는 열정 카드\n타격 1회 추가"
        assertEquals(a, score(b), 0.05)
        assertTrue(reasons(b).contains("다음 열정 카드"))
        val basic = score("1\n승룡각\n공격\n피해 100%\n다음 발동하는 기본 공격 카드 타격 2회 추가")
        val passion = score("1\n승룡각\n공격\n피해 100%\n다음 발동하는 열정 카드 타격 2회 추가")
        assertTrue(passion > basic)
    }

    @Test
    fun conditionalHitWeakerThanChainHit() {
        val chain = score("1\n카드\n공격\n피해 100%\n연속: 타격 1회 추가")
        val cond = score("1\n카드\n공격\n피해 100%\n흑운태세: 타격 1회 추가")
        assertTrue(chain > cond)
    }

    @Test
    fun cappedScalingHitWeighsByCap() {
        val full = score("1\n카드\n공격\n피해 100%\n적 수만큼 타격 1회 추가")
        val capped = score("1\n카드\n공격\n피해 100%\n적 수만큼 타격 1회 추가 (최대 3회)")
        assertTrue(full > capped)
        assertTrue(capped > 42.0)
    }

    @Test
    fun twoCost200NotAboveOneCost100() {
        val one = score("1\n피해 100%")
        val two = score("2\n피해 200%")
        assertEquals(42.0, one, 0.05)
        assertTrue(Math.abs(two - one) < 1.0)
        assertTrue(reasons("2\n피해 200%").contains("AP 효율 보정"))
    }

    @Test
    fun costPenaltyGrowsWithCost() {
        val s1 = score("1\n피해 200%")
        val s2 = score("2\n피해 200%")
        val s3 = score("3\n피해 200%")
        assertTrue(s1 > s2)
        assertTrue(s2 > s3)
        assertEquals(s1, score("X\n피해 200%"), 0.05)
    }

    @Test
    fun zeroCostStillBonusAndCostOnlyStaysUnknown() {
        assertEquals(60.0, score("0\n피해 100%"), 0.05)
        assertTrue(reasons("0\n피해 100%").contains("0코스트 카드"))
        assertNull(Matching.scoreEffectText("2\n뽑을 더미 맨 위의 카드 1장 기동"))
    }

    @Test
    fun costMergedWithNameLineAndTurnCountIsNotCost() {
        val merged = score("2 승룡각\n공격\n피해 200%\n다음 발동하는 열정 카드 타격 1회 추가")
        assertEquals(score(screen["III"]!!), merged, 0.05)
        val turn = Matching.scoreEffectText("1턴간 자신의 카드 발동 시 자신의 피해량 +20%")
        assertNotNull(turn)
        assertTrue(turn!!.second.none { it.contains("코스트") })
    }

    @Test
    fun datasetSmokeAllEpiphanyVariants() {
        var cardsWithEpiphanies = 0
        var epiphanyCount = 0
        for ((_, cards) in data.guideCards) {
            for (card in cards) {
                if (card.epiphanies.size == 5) cardsWithEpiphanies++
                epiphanyCount += card.epiphanies.size
            }
        }
        assertEquals(164, cardsWithEpiphanies)
        assertEquals(820, epiphanyCount)
        for ((_, cards) in data.guideCards) {
            for (card in cards) {
                for (ep in card.epiphanies) {
                    val text = "${ep.cost}\n${card.name}\n${ep.type}\n${ep.effect}"
                    val scored = Matching.scoreEffectText(text)
                    if (scored != null) {
                        assertTrue(scored.second.isNotEmpty())
                        assertTrue(!scored.first.isNaN() && !scored.first.isInfinite())
                    }
                }
            }
        }
    }

    @Test
    fun rungyonggakAllCombinations() {
        val card = data.guideCards["메이린"]!!.first { it.name == "승룡각" }
        val eps = card.epiphanies
        val segs = eps.map { "${it.cost}\n${card.name}\n${it.type}\n${it.effect}" }
        val expected = mapOf(
            listOf(1, 2, 3) to 1,
            listOf(1, 2, 4) to 1,
            listOf(1, 2, 5) to 5,
            listOf(1, 3, 4) to 1,
            listOf(1, 3, 5) to 5,
            listOf(2, 3, 4) to 2,
            listOf(2, 3, 5) to 5,
            listOf(2, 4, 5) to 5,
            listOf(3, 4, 5) to 5,
            listOf(1, 4, 5) to 5
        )
        for ((idx, want) in expected) {
            val result = Matching.rankChoices(
                idx.joinToString(sep) { segs[it - 1] }, data
            )
            assertNotNull("$idx", result.pick)
            val wantScore = Math.round(score(segs[want - 1])).toInt()
            assertEquals("$idx -> 번뜩임 $want", wantScore, result.pick!!.score)
        }
    }
}
