package com.skimgh.kazenahelper

/**
 * 3칸 분할 인식 기하 + 전체 화면 자동 폴백.
 * PC `kazena_helper/ocr.py` 의 `three_slot_regions`·`ocr_with_split` 과 같은 규칙이다.
 * 화면을 왼쪽/가운데/오른쪽 3칸(세로 조각)으로 나눠 읽고,
 * 선택지 이름을 하나도 못 찾으면(probe=false) 전체 화면을 다시 읽는다.
 */
object SlotOcr {

    data class Region(val x0: Int, val y0: Int, val x1: Int, val y1: Int) {
        val width: Int get() = x1 - x0
        val height: Int get() = y1 - y0
    }

    /** OCR용 캡처 비트맵 긴 변 상한. 전체 해상도를 그대로 들고 있지 않기 위한 값. */
    const val MAX_OCR_DIMENSION = 2048

    /**
     * 긴 변이 [maxDimension] 을 넘으면 비율을 유지해 줄인 크기를, 아니면 원래 크기를 돌려준다.
     * 비트맵 없이 테스트할 수 있게 치수 계산만 분리했다.
     */
    fun scaledDimensions(width: Int, height: Int, maxDimension: Int = MAX_OCR_DIMENSION): Pair<Int, Int> {
        if (width <= 0 || height <= 0 || maxDimension <= 0) return Pair(maxOf(1, width), maxOf(1, height))
        val longest = maxOf(width, height)
        if (longest <= maxDimension) return Pair(width, height)
        val ratio = maxDimension.toDouble() / longest.toDouble()
        return Pair(
            maxOf(1, (width * ratio).toInt()),
            maxOf(1, (height * ratio).toInt())
        )
    }

    /** 선택지 화면을 왼쪽/가운데/오른쪽 3칸 영역으로 나눈다(너무 좁으면 이미지 전체 1개). */
    fun threeSlotRegions(width: Int, height: Int, overlap: Int = 0): List<Region> {
        if (width < 3 || height < 1) {
            return listOf(Region(0, 0, maxOf(1, width), maxOf(1, height)))
        }
        val third = width / 3
        val bounds = intArrayOf(0, third, third * 2, width)
        val ov = maxOf(0, overlap)
        val out = ArrayList<Region>(3)
        for (index in 0..2) {
            val x0 = if (index > 0) maxOf(0, bounds[index] - ov) else 0
            val x1 = if (index < 2) minOf(width, bounds[index + 1] + ov) else width
            out.add(Region(x0, 0, x1, height))
        }
        return out
    }

    data class SplitResult(val text: String, val usedSplit: Boolean)

    /**
     * 3칸 분할 인식 후 필요하면 전체 화면으로 자동 폴백.
     * 분할 결과를 probe(text) 가 false 로 판단하거나 분할 인식이 실패하면 전체 이미지를 다시 읽는다.
     */
    fun ocrWithSplit(
        width: Int,
        height: Int,
        overlap: Int = 0,
        ocrRegion: (Region) -> String,
        probe: (String) -> Boolean
    ): SplitResult {
        val splitText: String? = try {
            val texts = ArrayList<String>()
            for (region in threeSlotRegions(width, height, overlap)) {
                texts.add(ocrRegion(region))
            }
            // 칸 경계를 구분자로 남겨 선택지별 효과 비교가 가능하게 한다 (PC ocr.py 와 동일).
            texts.joinToString("\n" + Matching.CHOICE_SEPARATOR + "\n")
        } catch (e: Exception) {
            null // 분할 인식 실패 → 전체 화면으로 재시도
        }
        if (splitText != null && probe(splitText)) {
            return SplitResult(splitText, true)
        }
        val full = Region(0, 0, maxOf(1, width), maxOf(1, height))
        return SplitResult(ocrRegion(full), false)
    }
}

/** 화면(비트맵) → OCR → 순위 판정 오케스트레이션. ML Kit 없이도 테스트할 수 있게 분리. */
object Analyzer {

    data class Outcome(
        val text: String,
        val usedSplit: Boolean,
        val result: Matching.RankResult,
        val advice: Advisor.Advice? = null
    )

    fun analyze(
        width: Int,
        height: Int,
        ocrRegion: (SlotOcr.Region) -> String,
        data: GameData,
        owned: Set<String> = emptySet(),
        targets: Set<String> = emptySet(),
        party: List<String> = emptyList()
    ): Outcome {
        val split = SlotOcr.ocrWithSplit(width, height, 0, ocrRegion) { text ->
            Matching.rankChoices(text, data, owned, targets, party).choices.isNotEmpty() ||
                Advisor.epiphanyAdvice(text, party, data) != null ||
                Advisor.eventAdviceFromText(text, party, data) != null ||
                // v1.1.2: 카드 제거·복제 화면 헤더, DB에 없는 이벤트 화면 선택지 문구
                RemovalCopy.isRemovalScreen(text) || RemovalCopy.isCopyScreen(text) ||
                Advisor.looksLikeEventScreen(text)
        }
        // v1.1.0: 번뜩임·이벤트·장비 즉답 조언까지 함께 만든다.
        val advice = Advisor.advise(split.text, data, party, owned, targets)
        return Outcome(split.text, split.usedSplit, advice.rank, advice)
    }
}
