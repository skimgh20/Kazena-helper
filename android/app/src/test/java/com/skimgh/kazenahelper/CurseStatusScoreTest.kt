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
 * v1.1.4: 저주·상태이상 카드 페널티 · 장비 보상 점수 회귀 테스트.
 * PC `tests/test_v055_curse_status_score.py` 와 같은 사례.
 *
 * 2026-12-30 카오스 '운명 선택' 실제 화면(`당신의 운명을 선택하세요.`) 3선택지:
 *  - 왼쪽 탐구: `무작위 희귀 장비를 2개\n획득합니다.`
 *  - 가운데 도벽: `저주 카드 빈혈을 1장\n획득합니다.\n무작위 전설 장비를 1개\n획득합니다.`
 *  - 오른쪽 공전: `기본 카드를 1장까지\n선택하여 제거합니다.\n전투 시작 시 상태이상 카드\n과부하를 1장 생성합니다.`
 *
 * 고치기 전: 왼쪽은 점수 규칙에 안 걸려 누락, 가운데 25(1순위로 잘못 권함), 오른쪽 8.
 * 고친 뒤: 왼쪽 24(1순위), 오른쪽 −9, 가운데 −15.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CurseStatusScoreTest {

    private lateinit var data: GameData
    private val sep = "\n" + Matching.CHOICE_SEPARATOR + "\n"

    private val left = "탐구\n무작위 희귀 장비를 2개\n획득합니다."
    private val middle = "도벽\n저주 카드 빈혈을 1장\n획득합니다.\n" +
        "무작위 전설 장비를 1개\n획득합니다."
    private val right = "공전\n기본 카드를 1장까지\n선택하여 제거합니다.\n" +
        "전투 시작 시 상태이상 카드\n과부하를 1장 생성합니다."

    @Before
    fun setUp() {
        val context: Context = ApplicationProvider.getApplicationContext()
        data = DataRepository(context).loadBundled()
    }

    private fun scored(text: String): Pair<Double, List<String>> {
        val s = Matching.scoreEffectText(text)
        assertNotNull("점수가 나와야 한다: $text", s)
        return s!!
    }

    private fun score(text: String): Double = scored(text).first

    private fun reasons(text: String): String = scored(text).second.joinToString(" ")

    // ---------- 운명 선택 화면 3선택지 ----------

    @Test
    fun screenshotScores() {
        assertEquals(24.0, score(left), 0.05)
        assertEquals(-15.0, score(middle), 0.05)
        assertEquals(-9.0, score(right), 0.05)
    }

    @Test
    fun screenshotThreeChoicesRankLeftRightMiddle() {
        val result = Matching.rankChoices(listOf(left, middle, right).joinToString(sep), data)
        assertNotNull(result.pick)
        assertTrue(result.pick!!.name, result.pick!!.name.startsWith("왼쪽"))
        val scores = result.choices.associate { it.name.split(" ")[0] to it.score }
        assertEquals(mapOf("왼쪽" to 24, "오른쪽" to -9, "가운데" to -15), scores)
    }

    @Test
    fun screenshotRawDescriptionOnly() {
        val result = Matching.rankChoices(
            listOf(
                "무작위 희귀 장비를 2개\n획득합니다.",
                "저주 카드 빈혈을 1장\n획득합니다.\n무작위 전설 장비를 1개\n획득합니다.",
                "기본 카드를 1장까지\n선택하여 제거합니다.\n" +
                    "전투 시작 시 상태이상 카드\n과부하를 1장 생성합니다."
            ).joinToString(sep),
            data
        )
        assertNotNull(result.pick)
        assertTrue(result.pick!!.name, result.pick!!.name.startsWith("왼쪽"))
        assertEquals(listOf(24, -9, -15), result.choices.map { it.score })
    }

    @Test
    fun screenshotReasons() {
        assertTrue(reasons(left).contains("희귀 장비 2개 획득"))
        assertTrue(reasons(middle).contains("전설 등급 보상"))
        assertTrue(reasons(middle).contains("저주 카드 강제 획득"))
        assertTrue(reasons(right).contains("상태이상 카드 생성 페널티"))
        assertTrue(reasons(right).contains("카드 1장 제거 (덱 압축)"))
        assertFalse(reasons(right).contains("카드 생성 효과"))
    }

    // ---------- 저주 카드 ----------

    @Test
    fun curseCardAcrossNewline() {
        val variants = listOf(
            "저주 카드 빈혈을 1장\n획득합니다.",
            "저주 카드 빈혈을 1장 획득합니다.",
            "저주 카드를 1장\n획득합니다.",
            "저주 카드 1장 획득",
            "저주 카드 1장\n추가",
            "저주 카드 2장",
            "저주 카드 빈혈을 1장\n받습니다."
        )
        for (text in variants) assertEquals(text, -40.0, score(text), 0.05)
    }

    @Test
    fun curseCardInHandSynergyIsNotPenalized() {
        val texts = listOf(
            "상태이상, 저주 카드 드로우 시 1턴간 피해량 +12%",
            "턴 시작 시 핸드의 상태이상, 저주 카드 수만큼 치유 60%",
            "핸드의 모든 상태이상, 저주 카드 비용 1 감소",
            "핸드의 허무, 상태이상, 저주 카드 모두 소멸\n그 수만큼 드로우"
        )
        for (text in texts) {
            val s = Matching.scoreEffectText(text)
            val joined = s?.second?.joinToString(" ") ?: ""
            assertFalse(text, joined.contains("저주 카드 강제 획득"))
        }
    }

    // ---------- 상태이상 카드 ----------

    @Test
    fun statusCardCreationPenaltyWithoutCreateBonus() {
        val variants = listOf(
            "전투 시작 시 상태이상 카드\n과부하를 1장 생성합니다.",
            "전투 시작 시 상태이상 카드 과부하를 1장 생성합니다.",
            "상태이상 카드 과부하를 1장\n추가합니다.",
            "상태이상 카드 과부하를 1장 획득"
        )
        for (text in variants) {
            assertEquals(text, -25.0, score(text), 0.05)
            assertTrue(text, reasons(text).contains("상태이상 카드 생성 페널티"))
            assertFalse(text, scored(text).second.contains("카드 생성 효과"))
        }
    }

    @Test
    fun normalCardCreationStillBonus() {
        assertEquals(8.0, score("발리스타 1장 생성"), 0.05)
        assertTrue(reasons("발리스타 1장 생성").contains("카드 생성 효과"))
    }

    // ---------- 장비 보상 ----------

    @Test
    fun rareGearCountScalesWithCap() {
        assertEquals(24.0, score("무작위 희귀 장비를 2개\n획득합니다."), 0.05)
        assertEquals(12.0, score("무작위 희귀 장비를 1개 획득"), 0.05)
        assertEquals(36.0, score("무작위 희귀 장비를 3개 획득"), 0.05)
        assertEquals(36.0, score("무작위 희귀 장비를 5개 획득"), 0.05)
        assertEquals(12.0, score("무작위 희귀 장비 획득"), 0.05)
    }

    @Test
    fun legendaryGearFlat25() {
        for (text in listOf(
            "무작위 전설 장비를 1개\n획득합니다.",
            "무작위 전설 장비 1개 획득",
            "무작위 전설 장비를 획득"
        )) {
            assertEquals(text, 25.0, score(text), 0.05)
            assertTrue(text, reasons(text).contains("전설 등급 보상"))
        }
    }

    @Test
    fun rareToLegendaryRangeStillGenericGear() {
        assertEquals(55.0, score("마지막 기록을 복구한다\n무작위 희귀-전설 장비 획득"), 0.05)
        assertEquals(
            listOf("전설 등급 보상", "장비 획득", "효과 문구 기준 비교 (등급 데이터 미확인)"),
            scored("무작위 희귀-전설 장비 획득").second
        )
    }

    @Test
    fun genericGearAcquisitionWithCount() {
        for (text in listOf(
            "장비를 2개\n획득합니다.",
            "장비 1개 획득",
            "장비 획득",
            "장비 [결사의 권갑] 획득"
        )) {
            assertEquals(text, 30.0, score(text), 0.05)
            assertTrue(text, reasons(text).contains("장비 획득"))
        }
    }

    @Test
    fun gearWithCurseStillNegative() {
        assertEquals(-10.0, score("장비를 챙긴다\n장비 획득, 저주 카드 1장 획득"), 0.05)
    }

    // ---------- 카드 제거 ----------

    @Test
    fun removalAcrossNewlineWithKkajiSeontaek() {
        assertEquals(16.0, score("기본 카드를 1장까지\n선택하여 제거합니다."), 0.05)
    }

    @Test
    fun removalVariants() {
        val one = listOf("카드 1장 제거", "선택 카드 1장 제거", "카드 1장까지 선택 제거")
        for (text in one) assertEquals(text, 16.0, score(text), 0.05)
        assertEquals(32.0, score("카드를 2장까지\n선택하여 제거합니다."), 0.05)
    }

    @Test
    fun removalDoesNotHitCardExhaust() {
        val text = "0\n간식 시간\n스킬\n[소멸 2]\n핸드의 카드 1장 선택 소멸\n치유 212%\n드로우 1"
        val r = scored(text).second
        assertFalse(r.contains("카드 1장 제거 (덱 압축)"))
        assertFalse(r.contains("카드 제거 (덱 압축)"))
    }
}
