package com.skimgh.kazenahelper

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * v1.0.3: PC v0.4.3·v0.4.4 효과 문구 비교 포팅 검증.
 * Lee가 2026-12-28 실제로 물어본 선택지들로 검증한다
 * (PC tests/test_v043_effect_choices.py · test_v044_position_names.py 와 동일 케이스).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EffectChoicesTest {

    private lateinit var data: GameData

    @Before
    fun setUp() {
        val context: Context = ApplicationProvider.getApplicationContext()
        data = DataRepository(context).loadBundled()
    }

    private fun rank(vararg segments: String): Matching.RankResult =
        Matching.rankChoices(
            segments.joinToString("\n" + Matching.CHOICE_SEPARATOR + "\n"),
            data
        )

    @Test
    fun fateChoiceAvoidsCostPenalty() {
        val result = rank(
            "연주를 부탁한다\n무작위 운명 3갈래 중 1갈래 선택 획득",
            "여정의 가락을 청한다\n예견된 운명 [방랑자의 길] 획득\n" +
                "매 턴 처음 발동하는 카드의 비용이 1 증가합니다"
        )
        assertNotNull(result.pick)
        assertTrue(result.pick!!.name.endsWith("연주를 부탁한다"))
    }

    @Test
    fun costZeroBeatsPercentAndCredits() {
        val result = rank(
            "기초 설계\n매 턴 처음 발동하는 기본 카드의 비용이 0이 됩니다",
            "기본기 강화\n전투 시작 시 아군이 기본 카드의 피해량, 실드 획득량, " +
                "치유량이 30% 증가합니다",
            "약속된 운명\n100 크레딧을 획득합니다. " +
                "777 크레딧을 모을 시 희귀 운명 1개를 획득합니다"
        )
        assertNotNull(result.pick)
        assertTrue(result.pick!!.name.endsWith("기초 설계"))
        assertTrue(result.note.contains("미확인"))
    }

    @Test
    fun cardChoiceBeatsDiceAndEvent() {
        val result = rank(
            "[위기] 탈출을 시도한다\n주사위 합이 6\n성공 시 무작위 위기-전설 장비 획득",
            "돌아가려고 한다\n무작위 중립-귀가 카드 3장 중 1장 선택 획득",
            "함선 안에 들어간다\n이벤트 [함선 잔해 인으로] 발생"
        )
        assertNotNull(result.pick)
        assertTrue(result.pick!!.name.endsWith("돌아가려고 한다"))
    }

    @Test
    fun typeWordIsNotAName() {
        // Lee 화면 재현: 종류 표기·깨진 조각이 이름으로 잡히면 안 된다.
        val result = rank(
            "1\n스킬」\n피해 150%",
            "0\n스킬」\n치유 200%",
            "1\n카드,y\n피해 100%"
        )
        assertEquals("가운데 카드", result.pick!!.name)
        for (choice in result.choices) {
            assertFalse(choice.name.contains("스킬"))
            assertFalse(choice.name.contains(","))
        }
    }

    @Test
    fun confidentNameKeepsPosition() {
        val result = rank(
            "연주를 부탁한다\n무작위 운명 3갈래 중 1갈래 선택 획득",
            "여정의 가락을 청한다\n매 턴 처음 발동하는 카드의 비용이 1 증가"
        )
        assertEquals("왼쪽 선택지 · 연주를 부탁한다", result.pick!!.name)
    }

    @Test
    fun epiphanyVariantsRankedByEffect() {
        // 번뜩임: 같은 카드 이름 3종, 드로우 붙은 오른쪽이 1순위.
        val result = rank(
            "화룡의 보석\n강화\n자신의 공격 카드의 피해량 30% 증가\n" +
                "자신의 공격 카드 발동 시 대상에게 열정 약점 1",
            "화룡의 보석\n강화\n자신의 공격 카드의 피해량 20% 증가\n" +
                "자신의 공격 카드 발동 시 대상에게 열정 약점 1\n사기 1",
            "화룡의 보석\n강화\n자신의 공격 카드의 피해량 20% 증가\n" +
                "자신의 공격 카드 발동 시 대상에게 잔불 1, 열정 약점 1\n" +
                "자신의 카드 드로우 1"
        )
        assertNotNull(result.pick)
        assertTrue(result.pick!!.name.startsWith("오른쪽 카드"))
    }

    @Test
    fun equipmentBeatsRemovalAndDice() {
        val result = rank(
            "[분석] 뒷면 단계를 입력한다\n주사위 굴림 10\n" +
                "성공 시 선택 일반 카드를 무작위 공용 희귀-전설 카드로 변환",
            "예를 맞춘다\n선택 카드 1장 제거",
            "마지막 기록을 복구한다\n무작위 희귀-전설 장비 획득"
        )
        val names = result.choices.map { it.name }
        assertTrue(names[0].endsWith("마지막 기록을 복구한다"))
        assertTrue(names[1].endsWith("예를 맞춘다"))
    }

    @Test
    fun equipmentBeatsStressAndCredits() {
        val result = rank(
            "밀담문을 읽어 준다\n무작위 전투원 1획득, 아군 스트레스 3 감소",
            "소지품을 챙긴다\n무작위 희귀-전설 장비 획득",
            "새벽을 챙긴다\n크레딧 100 증가"
        )
        val names = result.choices.map { it.name }
        assertTrue(names[0].endsWith("소지품을 챙긴다"))
        assertTrue(names.last().endsWith("새벽을 챙긴다"))
    }

    @Test
    fun gibberishStaysUnknown() {
        val result = Matching.rankChoices("알 수 없는 글자", data)
        assertTrue(result.choices.isEmpty())
        assertNull(result.pick)
    }
}
