package com.skimgh.kazenahelper

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * v1.0.5: 2026-12-29 Lee 캡처 사례로 효과 점수 튜닝.
 * PC tests/test_v046_score_tuning.py 와 동일 케이스.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScoreTuningTest {

    private lateinit var data: GameData

    @Before
    fun setUp() {
        val context: Context = ApplicationProvider.getApplicationContext()
        data = DataRepository(context).loadBundled()
    }

    private fun pickName(vararg segments: String): String {
        val result = Matching.rankChoices(
            segments.joinToString("\n" + Matching.CHOICE_SEPARATOR + "\n"),
            data
        )
        assertNotNull(result.pick)
        return result.pick!!.name
    }

    @Test
    fun openingBeatsExhaustAndRandom() {
        val name = pickName(
            "2\n카모플라주\n스킬\n[소멸]\n회피 1\n다음 턴 드로우 2",
            "1\n철벽\n강화\n[개전]\n결의 1\n불굴 1",
            "2\n각오\n강화\n턴 시작 시 핸드의 무작위 공격 카드 1장 " +
                "1턴간 피해량 +50%"
        )
        assertTrue(name, name.startsWith("가운데"))
    }

    @Test
    fun exhaust2AndBiggerHealWins() {
        val name = pickName(
            "0\n간식 시간\n스킬\n[소멸 2]\n핸드의 카드 1장 선택 소멸\n" +
                "치유 212%\n드로우 1",
            "0\n간식 시간\n스킬\n[소멸]\n치유 159%\n" +
                "뽑을 더미에서 1장까지 선택 소멸, 그 수만큼 드로우",
            "0\n간식 시간\n스킬\n[소멸]\n치유 159%\n" +
                "핸드의 카드 2장까지 선택 소멸, 그 수만큼 드로우"
        )
        assertTrue(name, name.startsWith("왼쪽"))
    }

    @Test
    fun resolveVariantWins() {
        val base = "0\n화룡의 보석\n강화\n[유일 / 개전]\n" +
            "자신의 공격 카드의 피해량 20% 증가\n자신의 공격 카드 발동 시 "
        val tail = "\n이 카드의 비용 1 감소"
        val name = pickName(
            base + "대상에게 잔불 1, 열정 약점 1" + tail,
            base + "대상에게 열정 약점 1\n결의 1" + tail,
            base + "대상에게 강인도 피해 1" + tail
        )
        assertTrue(name, name.startsWith("가운데"))
    }

    @Test
    fun moraleVariantWins() {
        val base = "2\n무거운 강타\n공격\n피해 200%\n취약 2\n약화 2\n"
        val name = pickName(
            base + "1턴간 결의 3",
            base + "1턴간 사기 3",
            base + "피해 감소 2"
        )
        assertTrue(name, name.startsWith("가운데"))
    }

    @Test
    fun chanceExtraSummonWins() {
        val name = pickName(
            "1\n발사 준비\n강화\n[유일 / 개전]\n연사 발리스타 1장 생성\n" +
                "턴 시작 시 연사 발리스타 1장 생성",
            "1\n발사 준비\n강화\n[유일 / 개전]\n대형 발리스타 1장 생성\n" +
                "턴 시작 시 대형 발리스타 1장 생성",
            "1\n발사 준비\n강화\n[유일 / 개전]\n발리스타 1장 생성\n" +
                "턴 시작 시 발리스타 1장 생성, 50% 확률로 1장 추가 생성"
        )
        assertTrue(name, name.startsWith("오른쪽"))
    }

    @Test
    fun equipmentBeatsEpiphanyWithStress() {
        val name = pickName(
            "예술 작품에 대해 묻는다\n정보 [미치광이 예술가] 확인",
            "예술 작품을 감상한다\n아군 스트레스 5 증가, 선택 카드 1장 번뜩임",
            "후원한다\n크레딧 80 감소, 장비 [미치광이의 예술작품] 획득"
        )
        assertTrue(name, name.startsWith("오른쪽"))
    }

    @Test
    fun godEpiphanyBeatsNeutralCardAndEquipment() {
        val name = pickName(
            "피를 바친다\n모든 중립 희귀-전설 카드 중 1장 선택 획득",
            "교도를 떠민다\n전투 발생, 장비 [혼돈의 주사위] 획득",
            "육체를 바친다\n선택 카드 1장 신 번뜩임 부여"
        )
        assertTrue(name, name.startsWith("오른쪽"))
    }

    @Test
    fun removeTwoBeatsCopyAndEquipmentCurse() {
        val name = pickName(
            "복제한다\n선택 카드 1장 복제",
            "장비를 챙긴다\n장비 획득, 저주 카드 1장 획득",
            "진화에 동참한다\n카드 2장 제거"
        )
        assertTrue(name, name.startsWith("오른쪽"))
    }
}
