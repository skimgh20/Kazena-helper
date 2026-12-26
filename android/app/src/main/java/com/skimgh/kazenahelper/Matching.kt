package com.skimgh.kazenahelper

/**
 * 인식 텍스트에서 전투원·카드 이름 매칭 + 선택지 순위 매기기.
 * PC `kazena_helper/matching.py` 의 규칙을 그대로 옮겼다.
 * 원칙: 근거가 없으면 미확인이라고 표시한다. 점수는 확인된 데이터
 * (티어/리세 판정/세이브 데이터 추천/보유 맥락)에서만 나온다.
 */
object Matching {

    private val PUNCT = Regex("[\\s·・:：/\\\\|()\\[\\]{}<>\"'`~!@#\$%^&*+=,.;?_-]+")
    private val PARTICLE = Regex("^(의|을|를|이|가|은|는|에|와|과|도|만|로|으로)(?![가-힣])")

    fun normalize(text: String?): String = PUNCT.replace(text ?: "", "")

    /** 레벤슈타인 거리. limit 를 넘으면 limit+1 을 돌려준다(조기 종료). */
    fun editDistance(a: String, b: String, limit: Int = 2): Int {
        if (Math.abs(a.length - b.length) > limit) return limit + 1
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            var best = cur[0]
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
                if (cur[j] < best) best = cur[j]
            }
            if (best > limit) return limit + 1
            prev = cur
        }
        return prev[b.length]
    }

    data class NameMatch(
        var name: String,
        var matched: String,
        var exact: Boolean,
        val pos: Int
    )

    /**
     * 텍스트에서 이름들을 찾는다. 위치순.
     * - 정확히 들어 있으면 exact=true
     * - 4글자 이상 이름은 1글자 오인식까지 허용(exact=false)
     * - 2글자 이하 이름은 오인식 허용 안 함 + 단어 경계(앞뒤 한글 아님)에서만 인정,
     *   뒤에 조사가 이어지면("구원\n의 빛") 건너뛴다 (오탐 방지).
     * 같은 이름이 여러 번 나와도 한 번만 돌려준다.
     */
    fun matchNames(text: String, names: List<String>): List<NameMatch> {
        val haystack = normalize(text)
        if (haystack.isEmpty()) return emptyList()
        val raw = text
        val results = ArrayList<NameMatch>()
        val seen = HashSet<String>()
        val occupied = ArrayList<IntArray>() // [start, end)
        fun overlaps(start: Int, end: Int) = occupied.any { start < it[1] && it[0] < end }

        // 긴 이름 먼저 찾아야 '진혼의 탄환 : 종언' 같은 긴 이름이 짧은 이름에 안 먹힌다.
        val ordered = names.sortedByDescending { it.length }
        // 정확 매칭을 전부 먼저 한다.
        for (passFuzzy in listOf(false, true)) {
            for (name in ordered) {
                val needle = normalize(name)
                if (needle.isEmpty() || name in seen) continue
                var pos = -1
                if (needle.length <= 2) {
                    // '플레이' 속 '레이', '그린' 속 '린' 같은 부분 문자열 오탐 방지:
                    // 앞뒤가 한글이 아닌 자리(단어 경계)에서만 인정한다.
                    val re = Regex("(?<![가-힣])" + Regex.escape(needle) + "(?![가-힣])")
                    for (m in re.findAll(raw)) {
                        // '구원\n의 빛'처럼 줄바꿈 뒤 조사가 이어지면 구의 일부다.
                        val rest = raw.substring(m.range.last + 1).trimStart()
                        if (PARTICLE.containsMatchIn(rest)) continue
                        val cand = normalize(raw.substring(0, m.range.first)).length
                        if (!overlaps(cand, cand + needle.length)) {
                            pos = cand
                            break
                        }
                    }
                } else {
                    var p = haystack.indexOf(needle)
                    while (p >= 0 && overlaps(p, p + needle.length)) p = haystack.indexOf(needle, p + 1)
                    pos = p
                }
                if (pos >= 0) {
                    results.add(NameMatch(name, needle, true, pos))
                    occupied.add(intArrayOf(pos, pos + needle.length))
                    seen.add(name)
                    continue
                }
                if (passFuzzy && needle.length >= 4) {
                    var bestStart = -1
                    var bestWindow = ""
                    val lastStart = haystack.length - needle.length
                    for (start in 0..lastStart) {
                        if (overlaps(start, start + needle.length)) continue
                        val window = haystack.substring(start, start + needle.length)
                        if (editDistance(window, needle, 1) <= 1) {
                            bestStart = start
                            bestWindow = window
                            break
                        }
                    }
                    if (bestStart >= 0) {
                        results.add(NameMatch(name, bestWindow, false, bestStart))
                        occupied.add(intArrayOf(bestStart, bestStart + needle.length))
                        seen.add(name)
                    }
                }
            }
        }
        results.sortWith(compareBy<NameMatch> { it.pos }.thenByDescending { it.name.length })
        return results
    }

    data class Choice(
        val kind: String, // "전투원" | "카드"
        val name: String,
        val score: Int,
        val reasons: List<String>,
        val exact: Boolean,
        val known: Boolean
    )

    data class RankResult(
        val choices: List<Choice>,
        val pick: Choice?,
        val note: String
    )

    private fun combatantChoice(
        match: NameMatch,
        owned: Set<String>,
        targets: Set<String>,
        data: GameData
    ): Choice {
        val name = match.name
        var score = 0
        val reasons = ArrayList<String>()
        val tier = data.tier[name]
        if (tier != null) {
            score += when (tier) {
                "S+" -> 60
                "S" -> 48
                "A+" -> 36
                else -> 24
            }
            reasons.add("티어 $tier (2026-12 갤러리 종합)")
        } else {
            reasons.add("티어 미확인")
        }
        val verdict = data.rerollVerdict[name]
        if (verdict != null) {
            score += when (verdict.first) {
                "정착" -> 15
                "정착 가능" -> 8
                "리세 고민" -> -10
                else -> 0
            }
            reasons.add("리세 판정 ${verdict.first}")
        }
        if (name in owned) {
            score += 5
            reasons.add("이미 보유 중")
        } else {
            // 보유 목록에 이 전투원을 더하면 완성되는 조합이 있는지
            val before = Logic.recommend(owned.sorted(), data).complete.map { it.name }.toSet()
            val after = Logic.recommend((owned + name).sorted(), data).complete.map { it.name }.toSet()
            val newCombos = (after - before).sorted()
            if (newCombos.isNotEmpty()) {
                score += 15
                reasons.add("얻으면 조합 완성: " + newCombos.joinToString(", "))
            }
        }
        if (!match.exact) reasons.add("오인식 추정 매칭 ('${match.matched}')")
        if (name in targets) reasons.add("체크리스트 즐겨찾기 전투원")
        return Choice(
            kind = "전투원",
            name = name,
            score = score,
            reasons = reasons,
            exact = match.exact,
            known = tier != null || verdict != null
        )
    }

    private fun cardChoice(
        match: NameMatch,
        cardInfo: Map<String, CardInfo>,
        targets: Set<String>
    ): Choice {
        val name = match.name
        val info = cardInfo[name]
        var score = 0
        val reasons = ArrayList<String>()
        val owner = info?.owner
        if (owner != null) reasons.add("$owner 카드")
        val tag = info?.tag
        when (tag) {
            "복제 추천" -> {
                score += 30
                reasons.add("세이브 데이터 복제 추천 카드")
            }
            "제거 추천" -> {
                score -= 20
                reasons.add("세이브 데이터 제거 추천 카드")
            }
            "핵심" -> {
                score += 20
                reasons.add("핵심 카드로 확인됨")
            }
            null -> {}
            else -> reasons.add(tag)
        }
        if (!info?.note.isNullOrEmpty()) reasons.add(info!!.note)
        if (reasons.isEmpty()) reasons.add("카드 추천 데이터 미확인")
        if (!match.exact) reasons.add("오인식 추정 매칭 ('${match.matched}')")
        if (name in targets) reasons.add("체크리스트 목표 카드")
        return Choice(
            kind = "카드",
            name = name,
            score = score,
            reasons = reasons,
            exact = match.exact,
            known = tag != null
        )
    }

    /**
     * 인식 텍스트 속 선택지들을 비교해 순위를 매긴다.
     * targets: 체크리스트에 담아 둔 전투원·카드 이름 (있으면 이유에 표시만 하고 점수는 그대로).
     */
    fun rankChoices(
        text: String,
        data: GameData,
        owned: Set<String> = emptySet(),
        targets: Set<String> = emptySet()
    ): RankResult {
        val combatantMatches = matchNames(text, data.allCombatants)
        // 구 표기 별칭(예: 숨 고르기)도 정식 이름으로 판정한다.
        val aliasOf = LinkedHashMap<String, String>()
        for ((alias, canonical) in data.cardAliases) {
            if (data.cardInfo.containsKey(canonical)) aliasOf[alias] = canonical
        }
        val cardMatches = matchNames(text, data.cardInfo.keys.toList() + aliasOf.keys.toList())
        for (m in cardMatches) {
            val mapped = aliasOf[m.name]
            if (mapped != null) m.name = mapped
        }
        // 카드 이름과 전투원 이름이 같은 구간에서 겹치면 긴 쪽만 남긴다(중복 선택지 방지).
        fun span(m: NameMatch): IntArray = intArrayOf(m.pos, m.pos + normalize(m.name).length)
        val keptCards = ArrayList<NameMatch>()
        for (cm in cardMatches) {
            val ce = span(cm)
            if (combatantMatches.any { m -> ce[0] < span(m)[1] && span(m)[0] < ce[1] }) continue
            keptCards.add(cm)
        }
        val seenCards = HashSet<String>()
        val deduped = ArrayList<NameMatch>()
        for (cm in keptCards) if (seenCards.add(cm.name)) deduped.add(cm)

        val choices = ArrayList<Choice>()
        for (m in combatantMatches) choices.add(combatantChoice(m, owned, targets, data))
        for (m in deduped) choices.add(cardChoice(m, data.cardInfo, targets))
        choices.sortWith(compareByDescending<Choice> { it.score }.thenBy { it.name })

        if (choices.isEmpty()) {
            return RankResult(choices, null, "알려진 전투원·카드 이름을 찾지 못했어. 인식 원문을 확인해줘 (미확인).")
        }
        val top = choices[0]
        if (!top.known || top.score <= 0) {
            var note: String
            if (top.known && top.score < 0) {
                val tied = choices.filter { it.score == top.score }
                val names = tied.joinToString(", ") { it.name }
                note = if (top.kind == "카드") {
                    "찾은 선택지 중 근거가 있는 건 ${names}인데 세이브 데이터 제거 추천이라 고르라고 권할 수 없어. 다른 선택지가 있으면 그쪽을 봐줘."
                } else {
                    "${names} 전부 리세 고민 판정이라 정착을 권할 수 없어. 특별 구조 요청이면 서버 초기화 후 다시 뽑는 쪽을 봐줘."
                }
            } else {
                note = "찾은 이름은 있지만 추천 근거 데이터가 없어서 1순위를 정할 수 없어 (미확인)."
            }
            val negative = choices.filter { it.known && it.score < 0 }
            val unknown = choices.filter { !it.known }
            if (negative.isNotEmpty() && unknown.isNotEmpty() && !(top.known && top.score < 0)) {
                // 음수 점수의 알려진 항목과 미확인 항목이 섞였을 때 경고를 짧게 남긴다.
                val parts = ArrayList<String>()
                val badCombatants = negative.filter { it.kind == "전투원" }.map { it.name }
                val badCards = negative.filter { it.kind == "카드" }.map { it.name }
                if (badCombatants.isNotEmpty()) parts.add("전투원 " + badCombatants.joinToString(", ") + " → 리세 고민 판정")
                if (badCards.isNotEmpty()) parts.add("카드 " + badCards.joinToString(", ") + " → 세이브 데이터 제거 추천")
                note += " 참고: " + parts.joinToString(" / ") + "이야."
            }
            return RankResult(choices, null, note)
        }
        val tied = choices.filter { it.score == top.score }
        if (tied.size > 1) {
            val names = tied.joinToString(", ") { it.name }
            val hints = ArrayList<String>()
            for (c in tied) {
                if (c.kind == "전투원") {
                    val job = data.jobOf[c.name]
                    if (job != null) hints.add("${c.name}=${data.jobRole[job]}")
                }
            }
            val hintText = if (hints.isNotEmpty()) {
                " 차선 기준: " + hints.joinToString(", ") + " — 지금 파티에 부족한 역할을 골라줘."
            } else ""
            return RankResult(choices, null, "${names} 점수가 같아 하나로 못 정했어. 파티·AP 상황을 보고 골라줘.$hintText")
        }
        return RankResult(choices, top, "BEST는 파티와 AP에 따라 달라져. 절대값이 아니야.")
    }

    /** 1순위 이유 한 줄 (오버레이 배지용). */
    fun oneLineReason(choice: Choice): String {
        val picked = choice.reasons.filter { !it.startsWith("티어 미확인") }.take(2)
        return if (picked.isEmpty()) choice.reasons.firstOrNull() ?: "" else picked.joinToString(" · ")
    }
}
