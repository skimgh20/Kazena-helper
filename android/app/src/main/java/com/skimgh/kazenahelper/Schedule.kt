package com.skimgh.kazenahelper

import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/**
 * 쿠폰·픽업·이벤트 D-Day 계산 (PC `kazena_helper/schedule.py` 와 같은 규칙).
 * 시간대는 항상 KST(Asia/Seoul) 기준이다.
 * - 마감 전: "D-N" (당일이면 "오늘 마감")
 * - 마감 후: "마감"
 * - 남은 날이 3일 이하(오늘 포함)면 urgent=true → 화면에서 강조한다.
 */
object Schedule {
    val KST: ZoneId = ZoneId.of("Asia/Seoul")
    const val URGENT_DAYS = 3

    private val PERIOD_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

    data class DayStatus(
        val label: String,
        val days: Int?,
        val closed: Boolean,
        val today: Boolean,
        val urgent: Boolean,
        val phase: String // "active" | "upcoming" | "today" | "closed"
    )

    fun nowKst(): ZonedDateTime = ZonedDateTime.now(KST)

    /** YYYY-MM-DD 또는 시간대가 있는 ISO 8601 일시를 KST ZonedDateTime 으로. */
    fun parsePoint(value: String, endOfDay: Boolean = false): ZonedDateTime {
        val text = value.trim()
        if (text.length == 10 && text[4] == '-' && text[7] == '-') {
            val day = LocalDate.parse(text)
            val time = if (endOfDay) LocalTime.of(23, 59, 59) else LocalTime.MIDNIGHT
            return ZonedDateTime.of(day, time, KST)
        }
        return OffsetDateTime.parse(text).atZoneSameInstant(KST)
    }

    /** 마감 일시까지 D-Day (쿠폰). */
    fun dDay(deadline: String, now: ZonedDateTime): DayStatus {
        val limit = parsePoint(deadline, endOfDay = true)
        if (now.isAfter(limit)) {
            return DayStatus("마감", 0, closed = true, today = false, urgent = false, phase = "closed")
        }
        val days = ChronoUnit.DAYS.between(now.toLocalDate(), limit.toLocalDate()).toInt()
        if (days <= 0) {
            return DayStatus("오늘 마감", 0, closed = false, today = true, urgent = true, phase = "today")
        }
        return DayStatus("D-$days", days, closed = false, today = false, urgent = days <= URGENT_DAYS, phase = "active")
    }

    /**
     * 기간 이벤트(픽업·이벤트)의 D-Day.
     * - 아직 시작 전: 시작일까지 D-N, phase="upcoming"
     * - 진행 중 + 마감 있음: 마감일까지 D-N/오늘 마감, phase="active"
     * - 진행 중 + 마감 없음: "진행 중", phase="active"
     * - 마감 지남: "마감", closed=true
     */
    fun eventStatus(start: String?, end: String?, now: ZonedDateTime): DayStatus {
        val startDt = if (!start.isNullOrBlank()) parsePoint(start, endOfDay = false) else null
        val endDt = if (!end.isNullOrBlank()) parsePoint(end, endOfDay = true) else null
        if (endDt != null && now.isAfter(endDt)) {
            return DayStatus("마감", 0, closed = true, today = false, urgent = false, phase = "closed")
        }
        if (startDt != null && now.isBefore(startDt)) {
            val days = ChronoUnit.DAYS.between(now.toLocalDate(), startDt.toLocalDate()).toInt()
            return DayStatus("D-$days", days, closed = false, today = false, urgent = days <= URGENT_DAYS, phase = "upcoming")
        }
        if (endDt == null) {
            return DayStatus("진행 중", null, closed = false, today = false, urgent = false, phase = "active")
        }
        val days = ChronoUnit.DAYS.between(now.toLocalDate(), endDt.toLocalDate()).toInt()
        if (days <= 0) {
            return DayStatus("오늘 마감", 0, closed = false, today = true, urgent = true, phase = "active")
        }
        return DayStatus("D-$days", days, closed = false, today = false, urgent = days <= URGENT_DAYS, phase = "active")
    }

    /** 일정 한 줄에 붙일 배지 문구. */
    fun badgeText(status: DayStatus): String {
        if (status.closed) return "[마감]"
        if (status.phase == "upcoming") return "[${status.label} 시작]"
        return "[${status.label}]"
    }

    /** "urgent"(3일 이하 강조) | "closed"(마감) | ""(보통) */
    fun styleFor(status: DayStatus): String = when {
        status.closed -> "closed"
        status.urgent -> "urgent"
        else -> ""
    }

    /** 이벤트 기간 표기. */
    fun formatPeriod(start: String?, end: String?): String {
        fun fmt(value: String?, endOfDay: Boolean): String {
            if (value.isNullOrBlank()) return ""
            val v = value.trim()
            return if (v.length >= 19 && v.contains("T")) {
                parsePoint(v, endOfDay).format(PERIOD_FMT)
            } else v
        }
        val left = fmt(start, false)
        val right = fmt(end, true)
        return when {
            left.isNotEmpty() && right.isNotEmpty() -> "$left ~ $right"
            left.isNotEmpty() -> "$left ~"
            right.isNotEmpty() -> "~ $right"
            else -> ""
        }
    }
}
