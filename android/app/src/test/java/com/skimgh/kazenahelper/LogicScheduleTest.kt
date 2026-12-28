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
import java.time.ZonedDateTime

/**
 * 추천·리세 판정(Logic) · D-Day(Schedule) · 3칸 분할 OCR(SlotOcr·Analyzer) 테스트.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LogicScheduleTest {

    private lateinit var data: GameData

    @Before
    fun setUp() {
        data = DataRepository(ApplicationProvider.getApplicationContext<Context>()).loadBundled()
    }

    // ---------------- Logic ----------------

    @Test
    fun comboCompleteWithAlternative() {
        val combo = data.combos[0] // 로스바이세 기본
        val st = Logic.comboStatus(combo, setOf("로스바이세", "티페라", "미카"))
        assertEquals("완성", st.status)
        assertEquals(emptyList<String>(), st.missing)
        assertEquals("미카", st.filledAlt)
    }

    @Test
    fun comboOneMissing() {
        val combo = data.combos[4] // 광역 3인방
        val st = Logic.comboStatus(combo, setOf("힐데", "아라벨라"))
        assertEquals("한 명 부족", st.status)
        assertEquals(listOf("올가"), st.missing)
    }

    @Test
    fun comboAlternativeMissingCountsAsOne() {
        val combo = data.combos[2] // 아르페지오 테네브리아
        val st = Logic.comboStatus(combo, setOf("테네브리아", "레이"))
        assertEquals("한 명 부족", st.status)
        assertEquals(1, st.missing.size)
        assertTrue(st.missing[0].startsWith("마지막 1자리"))
    }

    @Test
    fun comboFar() {
        val combo = data.combos[3] // 안식 하이데마리
        val st = Logic.comboStatus(combo, emptySet())
        assertEquals("멀음", st.status)
        assertEquals(3, st.missing.size)
    }

    @Test
    fun recommendEmpty() {
        val rec = Logic.recommend(emptyList(), data)
        assertEquals(emptyList<Combo>(), rec.complete)
        assertEquals(listOf("딜러", "탱커", "서포터"), rec.missingRoles)
    }

    @Test
    fun recommendRolesAndTrainingOrder() {
        val rec = Logic.recommend(listOf("베로니카", "힐데", "칼리페", "미카"), data)
        assertEquals(emptyList<String>(), rec.missingRoles)
        // S+ 힐데가 A+보다 앞, 티어 미확인 칼리페는 뒤
        assertEquals(listOf("힐데", "미카", "베로니카", "칼리페"), rec.trainFirst)
    }

    @Test
    fun recommendIgnoresUnknownNames() {
        val rec = Logic.recommend(listOf("없는캐릭터", "베로니카"), data)
        assertEquals(listOf("베로니카"), rec.trainFirst)
        assertEquals(listOf("탱커", "서포터"), rec.missingRoles)
    }

    @Test
    fun recommendNearComboReported() {
        val rec = Logic.recommend(listOf("테네브리아", "레이", "베로니카"), data)
        assertTrue(rec.complete.any { it.name == "아르페지오 테네브리아" })
    }

    @Test
    fun rerollVerdicts() {
        for (name in data.specialPool) assertNotNull(name, Logic.rerollVerdict(name, data))
        assertEquals("정착", Logic.rerollVerdict("베로니카", data)!!.first)
        assertEquals("정착 가능", Logic.rerollVerdict("휴고", data)!!.first)
        assertEquals("리세 고민", Logic.rerollVerdict("린", data)!!.first)
        assertEquals("리세 고민", Logic.rerollVerdict("칼리페", data)!!.first)
        assertNull(Logic.rerollVerdict("하이데마리", data))
    }

    // ---------------- Schedule (D-Day) ----------------

    private fun at(y: Int, m: Int, d: Int, h: Int = 10): ZonedDateTime =
        ZonedDateTime.of(y, m, d, h, 0, 0, 0, Schedule.KST)

    @Test
    fun couponDDayLabels() {
        val deadline = "2026-12-31T23:59:59+09:00"
        val d4 = Schedule.dDay(deadline, at(2026, 12, 27))
        assertEquals("D-4", d4.label)
        assertFalse(d4.urgent)
        val d3 = Schedule.dDay(deadline, at(2026, 12, 28))
        assertEquals("D-3", d3.label)
        assertTrue(d3.urgent)
        val today = Schedule.dDay(deadline, at(2026, 12, 31, 23))
        assertEquals("오늘 마감", today.label)
        assertTrue(today.urgent)
        val closed = Schedule.dDay(deadline, at(2027, 1, 1, 0))
        assertEquals("마감", closed.label)
        assertTrue(closed.closed)
        assertFalse(closed.urgent)
    }

    @Test
    fun road2027mapDeadlineExact() {
        val coupon = data.coupons.first { it.code == "ROAD2027MAP" }
        assertEquals("2026-12-31T23:59:59+09:00", coupon.until)
        assertEquals("D-4", Schedule.dDay(coupon.until, at(2026, 12, 27)).label)
    }

    @Test
    fun eventStatusPickupAndEvent() {
        val pickup = data.pickups[0]
        assertEquals("D-17", Schedule.eventStatus(pickup.start, pickup.end, at(2026, 12, 27)).label)
        assertTrue(Schedule.eventStatus(pickup.start, pickup.end, at(2027, 1, 11)).urgent)
        assertEquals("마감", Schedule.eventStatus(pickup.start, pickup.end, at(2027, 1, 14)).label)
        assertEquals("upcoming", Schedule.eventStatus(pickup.start, pickup.end, at(2026, 12, 20)).phase)
        val future = data.pickups[1]
        assertEquals("upcoming", Schedule.eventStatus(future.start, future.end, at(2026, 12, 27)).phase)
        // 종료일 없는 진행 중 일정
        assertEquals("진행 중", Schedule.eventStatus(future.start, future.end, at(2027, 2, 1)).label)
    }

    @Test
    fun dropEventEndsToday() {
        val event = data.events[0]
        assertEquals("2026-12-27T23:59:59+09:00", event.end)
        val st = Schedule.eventStatus(event.start, event.end, at(2026, 12, 27))
        assertEquals("오늘 마감", st.label)
        assertTrue(st.urgent)
    }

    @Test
    fun badgeTextAndStyles() {
        val deadline = "2026-12-31T23:59:59+09:00"
        assertEquals("[D-4]", Schedule.badgeText(Schedule.dDay(deadline, at(2026, 12, 27))))
        assertEquals("", Schedule.styleFor(Schedule.dDay(deadline, at(2026, 12, 27))))
        assertEquals("[D-3]", Schedule.badgeText(Schedule.dDay(deadline, at(2026, 12, 28))))
        assertEquals("urgent", Schedule.styleFor(Schedule.dDay(deadline, at(2026, 12, 28))))
        assertEquals("[마감]", Schedule.badgeText(Schedule.dDay(deadline, at(2027, 1, 1))))
        assertEquals("closed", Schedule.styleFor(Schedule.dDay(deadline, at(2027, 1, 1))))
        val upcoming = Schedule.eventStatus("2027-01-13", null, at(2026, 12, 27))
        assertEquals("[D-17 시작]", Schedule.badgeText(upcoming))
    }

    @Test
    fun formatPeriod() {
        assertEquals("2026-12-23 ~ 2027-01-13", Schedule.formatPeriod("2026-12-23", "2027-01-13"))
        assertEquals("2027-01-13 ~", Schedule.formatPeriod("2027-01-13", null))
        assertEquals("2026-12-19 11:00 ~ 2026-12-27 23:59",
            Schedule.formatPeriod("2026-12-19T11:00:00+09:00", "2026-12-27T23:59:59+09:00"))
    }

    // ---------------- SlotOcr 3칸 분할 기하 ----------------

    @Test
    fun threeSlotGeometryEqualThirds() {
        assertEquals(
            listOf(SlotOcr.Region(0, 0, 100, 100), SlotOcr.Region(100, 0, 200, 100), SlotOcr.Region(200, 0, 300, 100)),
            SlotOcr.threeSlotRegions(300, 100)
        )
    }

    @Test
    fun threeSlotGeometryRemainderGoesToLast() {
        val r = SlotOcr.threeSlotRegions(301, 90)
        assertEquals(listOf(SlotOcr.Region(0, 0, 100, 90), SlotOcr.Region(100, 0, 200, 90), SlotOcr.Region(200, 0, 301, 90)), r)
        assertEquals(r[0].x1, r[1].x0)
        assertEquals(r[1].x1, r[2].x0)
        assertEquals(301, r[2].x1)
    }

    @Test
    fun threeSlotGeometryOverlapClamped() {
        assertEquals(
            listOf(SlotOcr.Region(0, 0, 105, 100), SlotOcr.Region(95, 0, 205, 100), SlotOcr.Region(195, 0, 300, 100)),
            SlotOcr.threeSlotRegions(300, 100, overlap = 5)
        )
    }

    @Test
    fun tinyWidthSingleRegion() {
        assertEquals(listOf(SlotOcr.Region(0, 0, 2, 10)), SlotOcr.threeSlotRegions(2, 10))
    }

    // ---------------- 3칸 분할 → 전체 화면 폴백 ----------------

    @Test
    fun splitUsedWhenProbeFindsChoice() {
        val calls = ArrayList<Int>()
        val result = SlotOcr.ocrWithSplit(6, 2, 0, { region ->
            calls.add(region.width)
            "베로니카"
        }, { it.contains("베로니카") })
        assertTrue(result.usedSplit)
        assertEquals(listOf(2, 2, 2), calls)
        assertEquals(
            "베로니카\n" + Matching.CHOICE_SEPARATOR + "\n베로니카\n" +
                Matching.CHOICE_SEPARATOR + "\n베로니카",
            result.text
        )
    }

    @Test
    fun splitFallsBackToFullWhenNoMatch() {
        val calls = ArrayList<Int>()
        val result = SlotOcr.ocrWithSplit(6, 2, 0, { region ->
            calls.add(region.width)
            "알 수 없는 글자"
        }, { false })
        assertFalse(result.usedSplit)
        assertEquals(listOf(2, 2, 2, 6), calls)
        assertEquals("알 수 없는 글자", result.text)
    }

    @Test
    fun splitFailureFallsBackToFull() {
        val calls = ArrayList<Int>()
        val result = SlotOcr.ocrWithSplit(6, 2, 0, { region ->
            calls.add(region.width)
            if (region.width == 2) throw IllegalStateException("칸 인식 실패")
            "베로니카"
        }, { true })
        assertFalse(result.usedSplit)
        assertEquals(listOf(2, 6), calls)
        assertEquals("베로니카", result.text)
    }

    @Test
    fun analyzerUsesSplitThenFullFallback() {
        val split = Analyzer.analyze(300, 100, { region ->
            when (region.x0) {
                0 -> "베로니카"
                100 -> "휴고"
                else -> "메이린"
            }
        }, data)
        assertTrue(split.usedSplit)
        assertEquals("베로니카", split.result.pick!!.name)

        val fallback = Analyzer.analyze(300, 100, { region ->
            if (region.width == 300) "속사탄 숨돌리기" else "???"
        }, data)
        assertFalse(fallback.usedSplit)
        assertEquals("숨돌리기", fallback.result.pick!!.name)

        // 아무것도 못 읽으면 미확인 안내
        val none = Analyzer.analyze(300, 100, { "" }, data)
        assertNull(none.result.pick)
        assertTrue(none.result.note.contains("미확인"))
    }

    @Test
    fun analyzerAppliesChecklistTargets() {
        val outcome = Analyzer.analyze(300, 100, { "숨돌리기 속사탄" }, data, targets = setOf("숨돌리기"))
        assertEquals("숨돌리기", outcome.result.pick!!.name)
        assertTrue(outcome.result.pick!!.reasons.joinToString(" ").contains("체크리스트 목표 카드"))
    }

    @Test
    fun oneLineReasonIsCompact() {
        val result = Matching.rankChoices("베로니카 휴고", data)
        val reason = Matching.oneLineReason(result.choices[0])
        assertTrue(reason.contains("티어 A+"))
        assertTrue(reason.contains("리세 판정 정착"))
    }
}
