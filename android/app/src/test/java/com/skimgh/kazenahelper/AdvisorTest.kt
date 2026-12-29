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
 * v1.1.0: 이벤트·장비·번뜩임 즉답 조언(Advisor) 검증.
 * PC tests/test_v050_advisor.py 와 같은 케이스다.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AdvisorTest {

    private lateinit var data: GameData
    private val party = listOf("메이린", "베로니카", "레이")
    private val sep = "\n" + Matching.CHOICE_SEPARATOR + "\n"

    @Before
    fun setUp() {
        val context: Context = ApplicationProvider.getApplicationContext()
        data = DataRepository(context).loadBundled()
    }

    @Test
    fun guideDbCounts() {
        assertEquals(75, data.guideEvents.size)
        assertEquals(10, data.guideEvents.map { it.area }.toSet().size)
        assertEquals(124, data.guideEvents.sumOf { it.steps.size })
        assertEquals(41, data.guideCards.size)
        assertFalse(data.guideCards.containsKey("에테아"))
        assertEquals(211, data.guideCards.values.sumOf { it.size })
        assertEquals(820, data.guideCards.values.sumOf { cards -> cards.sumOf { it.epiphanies.size } })
        assertEquals(512, data.guideEquipment.size)
        assertEquals(54, data.guidePartners.size)
    }

    @Test
    fun forestEventMapsToMeilin() {
        val ev = data.guideEvents.first { it.name == "숲이 묻는다" }
        assertEquals("심판의 늪", ev.area)
        val adv = Advisor.eventAdvice(ev, party, data)
        assertEquals(2, adv.stages.size)
        val stage1 = adv.stages[0]
        val night = stage1.options.first { it.item == "심록의 밤" }
        assertEquals("전설", night.rarity)
        assertEquals("장신구", night.slot)
        assertEquals("메이린 추천!", night.partyNote)
        assertTrue(night.direct)
        assertTrue(adv.headline.contains("1단계"))
        assertTrue(adv.headline.contains("메이린 추천"))
        assertTrue(adv.lines.any { it.contains("메이린 추천!") })
        val stage2 = adv.stages[1]
        assertEquals("심록의 굴레", stage2.options[0].item)
    }

    @Test
    fun eventOcrTextLinksRewardAndParty() {
        val text = listOf(
            "숲이 묻는다\n[죽음이라고 답한다] 주사위 성공, 혹은 주사위 실패 후 전투",
            "[생명이라고 답한다] 주사위 성공",
            "[어두운 쪽을 살핀다] 선택"
        ).joinToString(sep)
        val adv = Advisor.advise(text, data, party)
        assertEquals("event", adv.primary)
        val joined = adv.lines.joinToString("\n")
        assertTrue(joined.contains("심록의 밤"))
        assertTrue(joined.contains("메이린 추천!"))
        assertTrue(joined.contains("심록의 낮"))
    }

    @Test
    fun shortCardNameDoesNotMatchEvent() {
        val names = Advisor.findEvents("간식 시간\n스킬", data).map { it.first.name }
        assertFalse(names.contains("배식 시간"))
    }

    @Test
    fun gearAdviceSimrokNightGoesToMeilin() {
        val result = Advisor.gearAdvice("심록의 밤", party, data)
        assertEquals("심록의 밤", result.found)
        assertNotNull(result.pick)
        assertEquals("메이린", result.pick!!.name)
        assertTrue(result.pick!!.guideRecommended)
        assertTrue(result.headline.contains("메이린 추천"))
        assertEquals("전설", result.gear!!.rarity)
        assertEquals("장신구", result.gear!!.slot)
        assertEquals(3, result.ranking.size)
        assertTrue(result.pick!!.partners.isNotEmpty())
    }

    @Test
    fun gearAdviceParty2PicksBeryl() {
        val result = Advisor.gearAdvice("심록의 밤", listOf("베릴", "블레이즈벨", "미카"), data)
        assertEquals("베릴", result.pick!!.name)
        assertTrue(result.pick!!.guideRecommended)
    }

    @Test
    fun gearAdviceWithoutPartyAsksParty() {
        val result = Advisor.gearAdvice("심록의 밤", emptyList(), data)
        assertNull(result.pick)
        assertTrue(result.summary.contains("파티"))
    }

    @Test
    fun gearAdviceKeywordTie() {
        val result = Advisor.gearAdvice("신목의 가지", party, data)
        assertNull(result.pick)
        assertTrue(result.headline.contains("동률"))
        assertTrue(result.ranking[0].fit > 0)
        assertTrue(result.ranking[0].reasons.joinToString(" ").contains("치유"))
    }

    @Test
    fun gearAliasResolves() {
        val result = Advisor.gearAdvice("타이탄 강화복", listOf("오를레아"), data)
        assertEquals("타이탄 전투 강화복", result.found)
        assertTrue(result.pick!!.guideRecommended)
    }

    @Test
    fun findGearNamesInOcrText() {
        assertTrue(Advisor.findGearNames("심록의\n밤\n짝수 턴에 공격력 +12%", data).contains("심록의 밤"))
        assertTrue(Advisor.findGearNames("오늘 날씨 좋다", data).isEmpty())
    }

    @Test
    fun epiphanyCorruptedOcrIsCorrected() {
        val text = listOf(
            "1\n화룡의 보석\n강화\n유일 / 개전\n자신의 공격 카드의 피해량 3O% 증가\n" +
                "공격 카드 발동 시 대상에게 열정 약점 1",
            "1\n화룡의 보석\n강화\n유일 / 개전\n자신의 공격 카드의 피해량 20% 증가\n" +
                "공격 카드 발동 시 대상에게 강인도 피해 1",
            "1\n화룡의 보석\n강화\n유일\n자신의 공격 카드의 피해량 20% 증가\n" +
                "공격 카드 발동 시 잔불 1 열정 약점 1"
        ).joinToString(sep)
        val adv = Advisor.epiphanyAdvice(text, party, data)
        assertNotNull(adv)
        assertEquals(3, adv!!.choices.size)
        assertEquals(setOf("번뜩임 1", "번뜩임 2", "번뜩임 3"), adv.choices.map { it.variant }.toSet())
        assertTrue(adv.choices.all { it.corrected })
        assertEquals("번뜩임 1", adv.pick!!.variant)
        assertTrue(adv.pick!!.reasons[0].contains("실제 문구 매칭"))
        assertTrue(adv.pick!!.name.contains("화룡의 보석"))
        assertTrue(adv.pick!!.partyBonus > 0)
    }

    @Test
    fun adviseGearNameShowsGearNotEvent() {
        val adv = Advisor.advise("심록의 밤", data, party)
        assertEquals("gear", adv.primary)
        assertTrue(adv.headline.contains("메이린 추천"))
        assertEquals("메이린", adv.gear!!.pick!!.name)
    }

    @Test
    fun legacyScoreTuningStillSamePicksWithParty() {
        // 카모플라주 vs 철벽 vs 각오 → 가운데
        var adv = Advisor.advise(
            listOf(
                "2\n카모플라주\n스킬\n[소멸]\n회피 1\n다음 턴 드로우 2",
                "1\n철벽\n강화\n[개전]\n결의 1\n불굴 1",
                "2\n각오\n강화\n턴 시작 시 핸드의 무작위 공격 카드 1장 1턴간 피해량 +50%"
            ).joinToString(sep), data, party
        )
        assertTrue(adv.rank.pick!!.name.startsWith("가운데"))
        // 발사 준비 3변형 → 오른쪽 (확률 추가 생성)
        adv = Advisor.advise(
            listOf(
                "1\n발사 준비\n강화\n[유일 / 개전]\n연사 발리스타 1장 생성\n턴 시작 시 연사 발리스타 1장 생성",
                "1\n발사 준비\n강화\n[유일 / 개전]\n대형 발리스타 1장 생성\n턴 시작 시 대형 발리스타 1장 생성",
                "1\n발사 준비\n강화\n[유일 / 개전]\n발리스타 1장 생성\n턴 시작 시 발리스타 1장 생성, 50% 확률로 1장 추가 생성"
            ).joinToString(sep), data, party
        )
        assertEquals("epiphany", adv.primary)
        assertTrue(adv.epiphany!!.pick!!.name.startsWith("오른쪽"))
        // 간식 시간 3변형 → 왼쪽 (번뜩임 1)
        adv = Advisor.advise(
            listOf(
                "0\n간식 시간\n스킬\n[소멸 2]\n핸드의 카드 1장 선택 소멸\n치유 212%\n드로우 1",
                "0\n간식 시간\n스킬\n[소멸]\n치유 159%\n뽑을 더미에서 1장까지 선택 소멸, 그 수만큼 드로우",
                "0\n간식 시간\n스킬\n[소멸]\n치유 159%\n핸드의 카드 2장까지 선택 소멸, 그 수만큼 드로우"
            ).joinToString(sep), data, party
        )
        assertEquals("epiphany", adv.primary)
        assertTrue(adv.epiphany!!.pick!!.name.startsWith("왼쪽"))
    }

    @Test
    fun searchAllAndOverview() {
        val res = Advisor.searchAll("심록", party, data)
        assertTrue(res.events.any { it.name == "숲이 묻는다" })
        assertTrue(res.gears.any { it.found == "심록의 밤" })
        val cards = Advisor.searchAll("화룡의 보석", party, data)
        assertEquals("화룡의 보석", cards.cards[0].name)
        assertTrue(cards.cards[0].lines.any { it.contains("번뜩임 1") })
        assertTrue(Advisor.eventsOverview(data).any { it.contains("이벤트 75개") })
    }

    @Test
    fun partyOfFiltersAndTakesThree() {
        val checklist = listOf("메이린", "없는사람", "베로니카", "레이", "미카")
        assertEquals(listOf("메이린", "베로니카", "레이"), Advisor.partyOf(checklist, data))
    }
}
