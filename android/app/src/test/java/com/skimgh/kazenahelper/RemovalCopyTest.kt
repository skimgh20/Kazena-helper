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
 * v1.1.2: 카드 제거·복제 화면 자동 인식 + DB에 없는 이벤트 대응 (PC tests/test_v053_removal_copy.py 와 같은 사례).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RemovalCopyTest {

    private lateinit var data: GameData
    private val party = listOf("메이린", "베로니카", "레이")
    private val sep = "\n" + Matching.CHOICE_SEPARATOR + "\n"

    @Before
    fun setUp() {
        val context: Context = ApplicationProvider.getApplicationContext()
        data = DataRepository(context).loadBundled()
    }

    // 2026-12-30 실제 화면(복제할 카드를 1장 선택하세요) OCR 텍스트
    private val copyScreen = """
        복제할 카드를 1장 선택하세요.
        정보를 확인하려면 카드를 길게 누르세요.
        메이린
        20/110pt
        1/3
        1
        향족의 정신
        [보존]
        1*턴간 자신의 카드 발동 시
        자신의 피해량 +20%
        2
        승룡각
        공격
        피해 100%
        잔불 2
        연속: 타격 2회 추가
        0
        공방일체
        [복제됨]
        자신의 기본 카드 2장
        핸드로 이동, 1턴간 발동
        시까지 그 카드의 비용 1
        감소
        0
        공방일체
        자신의 기본 카드 드로우 2,
        1턴간 발동 시까지 그 카드의
        비용 1 감소
        베로니카
        60/110pt
        0/3
        0
        기동 사격
        [개전 / 소멸]
        모든 적 피해 204%
        드로우 1
        1
        코왈스키 경
        스킬
        핸드의 발리스타 카드 1장
        선택, 발동 시까지 피해량
        +150%
        드로우 2
        0
        숨돌리기
        스킬
        다른 전투원의 카드
        드로우 2
    """.trimIndent()

    private val removalScreen = """
        제거할 카드를 1장 선택하세요.
        메이린
        20/110pt
        1
        일격
        기본 공격
        피해 100%
        1
        화룡호신
        방어
        실드 100%
        0
        공방일체
        스킬
        자신의 기본 카드 드로우 2
        1
        승룡각
        공격
        피해 100%
        1
        울브즈 베인
        공격
        모든 적 피해 120%, 약화 2, 손상 2
        2
        화룡경천
        공격
        피해 300%
    """.trimIndent()

    // 2026-12-30 실제 화면: DB에 없는 `성서의 감시자` 이벤트
    private val unknownEventText = """
        성서의 감시자가 금단의 성서에 다가오라 명한다.
        명령을 따른다
        체력 10% 감소,
        이벤트 [감시자의 명령] 발생
        가르침을 받는다
        선택 카드 1장 번뜩임
    """.trimIndent()

    @Test
    fun screenHeadersAreDetected() {
        assertTrue(RemovalCopy.isRemovalScreen("제거할 카드를 1장 선택하세요."))
        assertTrue(RemovalCopy.isRemovalScreen("삭제할 카드를 1장 선택하세요."))
        assertTrue(RemovalCopy.isRemovalScreen("카드 제거"))
        assertTrue(RemovalCopy.isRemovalScreen("정화를 요구한다\n선택 카드 1장 제거"))
        assertTrue(RemovalCopy.isCopyScreen("복제할 카드를 1장 선택하세요."))
        assertTrue(RemovalCopy.isCopyScreen("선택 카드 1장 복제"))
        assertFalse(RemovalCopy.isRemovalScreen("복제할 카드를 1장 선택하세요."))
        assertFalse(RemovalCopy.isCopyScreen("제거할 카드를 1장 선택하세요."))
        // 번뜩임 3선택 화면은 제거 화면이 아니다
        assertFalse(RemovalCopy.isRemovalScreen("번뜩임 효과를 결정하세요.\n선택 카드 1장 제거"))
    }

    @Test
    fun removalScreenRanksBloatThenStarterAndProtectsCoreCards() {
        val adv = Advisor.advise(removalScreen, data, party)
        assertEquals("removal", adv.primary)
        val removal = adv.removal!!
        assertFalse(removal.fallback)
        assertEquals("울브즈 베인", removal.pick!!.name)
        val names = removal.candidates.map { it.name }
        assertTrue(names.indexOf("울브즈 베인") < names.indexOf("화룡호신"))
        val starter = removal.candidates.first { it.name == "화룡호신" }
        assertEquals("1순위", starter.tier)
        assertTrue(starter.reasons.any { it.contains("메이린") })
        val protectedNames = removal.protectedCards.map { it.name }
        assertTrue(protectedNames.containsAll(listOf("일격", "공방일체", "승룡각")))
        // 화룡경천은 여유 있을 때(3순위)
        val optional = removal.candidates.first { it.name == "화룡경천" }
        assertEquals("3순위", optional.tier)
        val joined = removal.lines.joinToString("\n")
        assertTrue(joined.contains("유지! 제거 금지: "))
        assertTrue(joined.contains("일격"))
        assertTrue(adv.headline.contains("울브즈 베인"))
    }

    @Test
    fun removalWithoutBloatPicksStarter() {
        val screen = removalScreen.replace("울브즈 베인", "강철의 맹세")
            .replace("모든 적 피해 120%, 약화 2, 손상 2", "방어 2")
        val adv = Advisor.advise(screen, data, party)
        assertEquals("removal", adv.primary)
        assertEquals("화룡호신", adv.removal!!.pick!!.name)
        assertTrue(adv.removal!!.protectedCards.any { it.name == "일격" })
    }

    @Test
    fun removalFallbackShowsPartyPriorityWhenOnlyHeaderRecognized() {
        val adv = Advisor.advise("제거할 카드를 1장 선택하세요.", data, party)
        assertEquals("removal", adv.primary)
        val removal = adv.removal!!
        assertTrue(removal.fallback)
        assertNull(removal.pick)
        assertTrue(removal.headline.contains("우선순위"))
        val joined = removal.lines.joinToString("\n")
        assertTrue(joined.contains("화룡호신(기본 방어) 1순위 제거"))
        assertTrue(joined.contains("속사탄"))
        assertTrue(joined.contains("간식 시간"))
        assertTrue(joined.contains("제거 공통 순서"))
    }

    @Test
    fun removalFallbackWithoutPartyUsesRoleGuide() {
        val adv = Advisor.advise("제거할 카드를 1장 선택하세요.", data, emptyList())
        val removal = adv.removal!!
        val joined = removal.lines.joinToString("\n")
        assertTrue(joined.contains("딜러"))
        assertTrue(joined.contains("서포터"))
        assertTrue(joined.contains("탱커"))
        assertTrue(joined.contains(ChaosGuide.EMPTY_PARTY_HINT.take(10)))
    }

    @Test
    fun copyScreenRealScreenshotPicksHandMoveOverDrawTwo() {
        assertEquals(2, RemovalCopy.extractCardBlocks(copyScreen, data).count { it.name == "공방일체" })
        val adv = Advisor.advise(copyScreen, data, party)
        assertEquals("copy", adv.primary)
        val copy = adv.copy!!
        assertFalse(copy.fallback)
        val pick = copy.pick!!
        assertEquals("공방일체", pick.name)
        assertEquals("번뜩임 2 (II)", pick.variant)
        assertTrue(pick.reasons.any { it.contains("핸드로 이동") })
        assertTrue(adv.headline.contains("공방일체 II"))
        val base = copy.candidates.first { it.name == "공방일체" && it.variant == "기본형" }
        assertTrue(base.score < pick.score)
        assertTrue(base.reasons.any { it.contains("드로우 2") })
        // 1순위는 공방일체 II — 숨돌리기(베로니카 복제 우선 1순위)보다 위
        val second = copy.candidates[1]
        assertEquals("숨돌리기", second.name)
        assertTrue(pick.score > second.score)
    }

    @Test
    fun copyFallbackShowsPartyCopyPriority() {
        val adv = Advisor.advise("복제할 카드를 1장 선택하세요.", data, party)
        assertEquals("copy", adv.primary)
        val copy = adv.copy!!
        assertTrue(copy.fallback)
        assertNull(copy.pick)
        assertTrue(copy.headline.contains("복제 우선순위"))
        val joined = copy.lines.joinToString("\n")
        assertTrue(joined.contains("메이린: 공방일체 II(핸드로 이동)"))
        assertTrue(joined.contains("베로니카: 숨돌리기"))
        assertTrue(joined.contains("레이: 간식 시간"))
    }

    @Test
    fun copyPenalizesRemoveRecommendedCard() {
        val screen = """
            복제할 카드를 1장 선택하세요.
            1
            속사탄
            기본 공격
            피해 100%
            0
            숨돌리기
            스킬
            다른 전투원의 카드 드로우 2
        """.trimIndent()
        val adv = Advisor.advise(screen, data, party)
        assertEquals("copy", adv.primary)
        assertEquals("숨돌리기", adv.copy!!.pick!!.name)
        val soksatan = adv.copy!!.candidates.first { it.name == "속사탄" }
        assertTrue(soksatan.score < 0)
        assertTrue(soksatan.reasons.any { it.contains("복제 비추천") })
    }

    @Test
    fun eventChoiceScreenWithRemovalPhraseStaysEventOrGear() {
        val text = listOf(
            "카오스 교단을 색출 중인 성전심사회를 만났다.\n금빛 가면 너머의 건조한 눈빛이 일행을 살핀다.\n정화를 요구한다\n선택 카드 1장 제거",
            "지원을 요청한다\n장비 [결사의 권갑] 획득",
            "기도를 받는다\n무작위 전투원 1회 번뜩임"
        ).joinToString(sep)
        val adv = Advisor.advise(text, data, party)
        assertTrue(adv.primary != "removal" && adv.primary != "copy")
        assertEquals("gear", adv.primary)
        assertEquals("removal_weak", RemovalCopy.screenDetection(text))
    }

    @Test
    fun epiphanyThreeChoiceIsNotHijacked() {
        val text = listOf(
            "1\n승룡각\n공격\n피해 100%\n다음 발동하는 1*장의\n자신의 기본 공격 카드 타격\n2회 추가",
            "2\n승룡각\n공격\n피해 200%\n다음 발동하는 1*장의 열정\n카드 타격 1회 추가",
            "1\n승룡각\n공격\n피해 100%\n잔불 2\n연속: 타격 2회 추가"
        ).joinToString(sep)
        val adv = Advisor.advise(text, data, party)
        assertEquals("epiphany", adv.primary)
        assertNotNull(adv.epiphany)
        assertNull(adv.removal)
    }

    @Test
    fun unknownEventDoesNotMatchBogusDbEvent() {
        // 회귀: '성서의 감시자' → DB '금서의 감시자' 퍼지 오매칭이 사라져야 한다.
        val adv = Advisor.advise(unknownEventText, data, party)
        assertEquals("event_unknown", adv.primary)
        assertNull(adv.event)
        val unk = adv.eventUnknown!!
        assertNotNull(unk.pick)
        assertEquals("가르침을 받는다", unk.pick!!.title)
        assertEquals(25.0, unk.pick!!.score, 0.01)
        val left = unk.options.first { it.title == "명령을 따른다" }
        assertTrue("체력 10% 감소는 비용이라 점수가 음수여야 한다: ${left.score}", left.score < 0)
        assertTrue(left.reasons.any { it.contains("체력") })
        assertTrue(adv.headline.contains("이벤트 DB에 없는 이벤트"))
        val joined = adv.lines.joinToString("\n")
        assertFalse("DB에 없는 이벤트가 엉뚱한 이벤트로 나오면 안 된다", joined.contains("금서의 감시자"))
        assertTrue(joined.contains("이벤트 DB에 없는 이벤트"))
    }

    @Test
    fun unknownEventAdviceWorksWithColumnSeparatorToo() {
        val text = listOf(
            "성서의 감시자가 금단의 성서에 다가오라 명한다.\n명령을 따른다\n체력 10% 감소,\n이벤트 [감시자의 명령] 발생",
            "가르침을 받는다\n선택 카드 1장 번뜩임"
        ).joinToString(sep)
        val adv = Advisor.advise(text, data, party)
        assertEquals("event_unknown", adv.primary)
        assertNull(adv.event)
        assertEquals("가르침을 받는다", adv.eventUnknown!!.pick!!.title)
    }

    @Test
    fun knownEventStillMatchesExactly() {
        val text = "숲이 묻는다\n[죽음이라고 답한다] 주사위 성공, 혹은 주사위 실패 후 전투\n[생명이라고 답한다] 주사위 성공"
        val names = Advisor.findEvents(text, data).map { it.first.name }
        assertEquals(listOf("숲이 묻는다"), names)
        val adv = Advisor.advise(text, data, party)
        assertEquals("event", adv.primary)
    }

    @Test
    fun chaosGuideMeilinRemoveNoteMentionsHwaryongHoshin() {
        val note = ChaosGuide.forMember("메이린", data)
        assertEquals("화룡호신(기본 방어) 1순위 제거 · 화룡경천(여유 시) · 일격 2장 유지", note.remove)
        assertEquals("공방일체 II·승룡각 V·화룡의 보석·향족의 정신 우선", note.pick)
        // 복제 우선순위 규칙도 같은 카드 이름을 쓴다
        assertEquals("울브즈 베인", ChaosGuide.BLOAT_CARDS.first())
        assertTrue(ChaosGuide.KEEP_CARDS["메이린"]!!.contains("일격"))
    }
}
