package com.skimgh.kazenahelper

/**
 * 인식 텍스트에서 전투원·카드 이름 매칭 + 선택지 순위 매기기.
 * PC `kazena_helper/matching.py` 의 규칙을 그대로 옮겼다 (v0.4.3·v0.4.4 포함).
 * 원칙: 근거가 없으면 미확인이라고 표시한다. 이름 데이터가 없는 선택지는
 * 효과 문구로 비교하되 등급 데이터 미확인이라고 표시한다.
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
        val kind: String, // "전투원" | "카드" | "효과 비교"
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
                val shown = newCombos.take(3).joinToString(", ") +
                    if (newCombos.size > 3) " 외 ${newCombos.size - 3}개" else ""
                reasons.add("얻으면 조합 완성: " + shown)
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


    const val CHOICE_SEPARATOR = "---선택지---"

    // ---------- v1.1.4: 저주·상태이상 카드 페널티, 장비 보상 문구 보강 ----------
    // 2026-12-30 카오스 '운명 선택' 실제 화면(탐구/도벽/공전)을 기존 규칙이 오판했다.
    //  - '저주 카드 빈혈을 1장\n획득합니다.'는 줄바꿈 때문에 저주 페널티(−40)가 빠졌다.
    //  - '상태이상 카드\n과부하를 1장 생성합니다.'는 페널티 규칙이 없어 오히려 생성 +8 이득으로 봤다.
    //  - '무작위 희귀 장비를 2개\n획득합니다.'는 점수 규칙이 아예 없었고,
    //    '기본 카드를 1장까지\n선택하여 제거합니다.'도 제거 +16을 못 받았다.
    private const val CREATE_RULE_PATTERN = "생성"
    // 일반 장비 획득 문구: '장비 획득', '장비 [이름] 획득', '장비를 2개\n획득'처럼
    // 조사·개수가 끼는 형태까지 받는다.
    private const val GEAR_ACQUIRE_PATTERN =
        "희귀\\s*[~\\-–]\\s*전설[^.\\n]{0,10}장비|장비[를을]?\\s*\\d*\\s*개?\\s*획득|장비\\s*\\["
    private const val STATUS_CARD_PATTERN = "상태이상\\s*카드[^.]{0,24}?(?:생성|획득|추가|받)"
    private const val CURSE_CARD_PATTERN =
        "저주\\s*카드[^.]{0,30}?(?:획득|추가|강제|생성|받)|저주\\s*카드[^\\n]{0,12}?\\d+\\s*장"
    private val STATUS_CARD_RE = Regex(STATUS_CARD_PATTERN)
    private val RARE_GEAR_RE = Regex("(?<![-~–])희귀\\s*장비")
    private val LEGENDARY_GEAR_RE = Regex("(?<![-~–])전설\\s*장비")
    private val RARE_GEAR_COUNT_RE = Regex("희귀\\s*장비[를을]?\\s*(\\d+)\\s*개")
    private const val RARE_GEAR_POINTS = 12
    private const val RARE_GEAR_CAP = 3

    // 운명·장비·이벤트처럼 이름 데이터가 없는 선택지는 효과 문구로 비교한다.
    // 점수는 문구에 적힌 효과의 상대 비교용이며, 카드 자체 등급 데이터가 아니다.
    private data class EffectRule(val pattern: Regex, val points: Int, val reason: String)

    private val EFFECT_RULES = listOf(
        EffectRule(Regex("비용[이가은는]?\\s*0|코스트\\s*0|비용\\s*0[이가]"), 40, "비용 0 효과"),
        EffectRule(Regex("비용[이가은는]?\\s*(줄|감소|낮아)"), 25, "비용 감소 효과"),
        EffectRule(Regex("비용[이가은는]?\\s*\\d+\\s*(증가|늘어|올라)|비용\\s*증가|페널티"), -35, "비용 증가 페널티"),
        EffectRule(Regex("(운명|카드|갈래)\\s*\\d+\\s*(개|장|갈래)?\\s*중\\s*1\\s*(개|장|갈래)?\\s*(선택|획득)?"), 30, "여러 개 중 1개 고르는 선택권"),
        EffectRule(Regex("희귀\\s*운명"), 25, "희귀 운명 획득"),
        EffectRule(Regex("전설\\s*(장비|카드|운명)"), 25, "전설 등급 보상"),
        EffectRule(Regex(GEAR_ACQUIRE_PATTERN), 30, "장비 획득"),
        EffectRule(Regex("신\\s*번뜩임"), 65, "신 번뜩임 부여 (희귀)"),
        EffectRule(Regex("세이크리드\\s*번뜩임"), 55, "세이크리드 번뜩임 부여 (희귀)"),
        EffectRule(Regex("(?<!신\\s)(?<!세이크리드\\s)번뜩임\\s*(부여|획득)?"), 25, "번뜩임 부여"),
        EffectRule(Regex("스트레스\\s*\\d*\\s*감소"), 8, "스트레스 감소"),
        EffectRule(Regex("열정\\s*약점|약점\\s*\\d+"), 6, "약점 부여"),
        EffectRule(Regex("잔불"), 4, "잔불 부여"),
        EffectRule(Regex("강인도\\s*피해"), 3, "강인도 피해"),
        EffectRule(Regex("취약\\s*\\d+"), 6, "취약 부여"),
        EffectRule(Regex("약화\\s*\\d+"), 6, "약화 부여"),
        EffectRule(Regex("회피\\s*\\d+"), 6, "회피 이득"),
        EffectRule(Regex("불굴\\s*\\d+"), 10, "불굴 이득"),
        EffectRule(Regex("개전"), 30, "개전 (전투 시작부터 발동)"),
        EffectRule(Regex("유일"), 12, "유일 카드"),
        EffectRule(Regex("소멸\\s*2"), 15, "소멸 2 (두 번 사용 가능)"),
        EffectRule(Regex("소멸(?!\\s*2)"), -25, "소멸 (한 번 쓰고 사라짐)"),
        // 무작위 보상 자체(장비·운명 선택)는 페널티가 아니다. 버프가
        // 무작위 카드에 붙어 원하는 카드에 안 갈 때만 깎는다.
        EffectRule(Regex("무작위[^.\\n]{0,14}카드[^.\\n]{0,24}(피해|증가|강화)"), -20, "무작위 카드에 붙어 원하는 곳에 안 감"),
        EffectRule(Regex(CURSE_CARD_PATTERN), -40, "저주 카드 강제 획득"),
        EffectRule(Regex(STATUS_CARD_PATTERN), -25, "상태이상 카드 생성 페널티"),
        EffectRule(Regex("카드\\s*\\d*\\s*장\\s*복제|선택\\s*카드\\s*복제"), 10, "카드 복제 (덱이 불어남)"),
        EffectRule(Regex("선택\\s*카드\\s*제거|카드\\s*제거"), 16, "카드 제거 (덱 압축)"),
        EffectRule(Regex(CREATE_RULE_PATTERN), 8, "카드 생성 효과"),
        EffectRule(Regex("드로우|카드[를을]?\\s*\\d*\\s*장\\s*(뽑|드로우)"), 20, "드로우 효과"),
        EffectRule(Regex("(AP|행동력)[이가은는]?\\s*\\d*\\s*(획득|회복|증가|얻)"), 25, "행동력(AP) 이득"),
        EffectRule(Regex("에고\\s*포인트"), 15, "에고 포인트 이득"),
        EffectRule(Regex("이벤트\\s*\\[?.*\\]?\\s*발생"), 5, "이벤트 발생 (결과 미확인)")
    )

    // 숫자 크기가 곧 가치인 효과는 수치에 비례해 점수를 준다.
    private data class NumericRule(
        val pattern: Regex, val perPoint: Int, val cap: Int, val reason: String
    )

    private val NUMERIC_RULES = listOf(
        NumericRule(Regex("사기\\s*(\\d+)(?!\\s*감소)"), 13, 4, "사기 %s 이득"),
        NumericRule(Regex("결의\\s*(\\d+)(?!\\s*감소)"), 9, 4, "결의 %s 이득"),
        // v1.1.4: '카드를 1장까지\n선택하여 제거'처럼 조사·'까지'·'선택하여'가 끼는 형태도 잡는다.
        NumericRule(Regex("카드[를을]?\\s*(\\d+)\\s*장(?:까지)?\\s*(?:선택하여\\s*|선택\\s*)?제거"), 16, 3, "카드 %s장 제거 (덱 압축)"),
        NumericRule(Regex("피해\\s*감소\\s*(\\d+)"), 4, 4, "피해 감소 %s"),
        NumericRule(Regex("스트레스\\s*(\\d+)\\s*증가"), -6, 10, "스트레스 %s 증가"),
        // v1.1.2: 체력 감소는 실제 비용이다(예: `체력 10% 감소, 이벤트 발생` 선택지).
        NumericRule(Regex("체력\\s*(\\d+)\\s*%?\\s*감소"), -2, 10, "체력 %s%% 감소 비용")
    )

    // ---------- v1.1.1: 추가 타격·코스트 효율 규칙 (PC v0.5.2와 같은 규칙) ----------
    // 2026-12-30 메이린 '승룡각' 번뜩임 3선택(실제 화면)을 기존 규칙이 오판했다.
    //  - '연속: 타격 2회 추가'(1코)를 '피해 200%'(2코)보다 낮게 봐서 피해 %만 큰
    //    가운데를 권했다. '타격 N회 추가'는 타격 횟수 자체를 늘린다.
    //  - 같은 피해라도 코스트가 높으면 AP 대비 효율이 떨어지므로 나눠 보정한다.
    // '타격 N회 추가' / 'N회 추가 타격' 모두 잡고, OCR이 줄바꿈·콜론을 흘려도
    // ('연속 타격\n2회 추가') 같은 규칙으로 읽는다.
    private val EXTRA_HIT_RE = Regex(
        "(?:타\\s*격|타각)\\s*(\\d+)\\s*회\\s*추\\s*가" +
            "|(\\d+)\\s*회\\s*추\\s*가\\s*(?:타\\s*격|타각)"
    )
    private val EXTRA_HIT_CAP_RE = Regex("최대\\s*(\\d+)\\s*회")
    private val CHAIN_RE = Regex("연\\s*[속숙]")
    private const val W_CHAIN = 10.0          // 연속: 타격 N회 추가 — 타격 (N+1)회
    private const val W_NEXT = 6.0            // 다음 발동하는 카드 타격 N회 추가
    private const val W_NEXT_BASIC = 5.0      // 다음 기본 공격 카드 — 대상이 좁아 낮게
    private const val W_NEXT_PASSION = 7.0    // 다음 열정 카드 — 범위가 넓어 높게
    private const val W_SCALE = 54.0          // ~수만큼 타격 1회 추가 (최대 N회로 비례)
    private const val W_COND = 7.0            // 상태·조건 충족 시 타격 N회 추가
    private const val W_CHANCE = 3.0          // 확률로 타격 N회 추가
    private const val COST_AP_SLOPE = 0.35    // 코스트 1 초과분 1당 AP 효율 나눗셈

    /** 첫 줄의 카드 비용 표기('0'~'9', 'X'). 없으면 null.
     *  OCR이 '2 승룡각'처럼 비용과 이름을 한 줄로 읽어도 비용만 꺼낸다.
     *  '1턴간 ...'처럼 숫자 뒤에 글자가 바로 오면 비용으로 보지 않는다. */
    internal fun cardCost(text: String?): String? {
        for (raw in (text ?: "").lines()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            val m = Regex("^([0-9Xx])(?:\\s|$)").find(line) ?: return null
            return m.groupValues[1]
        }
        return null
    }

    /** '타격 N회 추가' 효과의 점수와 이유. 없으면 (0.0, 빈 목록). */
    internal fun extraHitBonus(text: String): Pair<Double, List<String>> {
        var score = 0.0
        val reasons = ArrayList<String>()
        val flat = text.replace('\n', ' ')
        for (m in EXTRA_HIT_RE.findAll(text)) {
            val nStr = m.groupValues[1].ifEmpty { m.groupValues[2] }
            val n = nStr.toIntOrNull() ?: continue
            val from = maxOf(0, m.range.first - 44)
            val before = flat.substring(from, m.range.first)
            val afterEnd = minOf(flat.length, m.range.last + 1 + 18)
            val after = flat.substring(m.range.last + 1, afterEnd)
            val cap = EXTRA_HIT_CAP_RE.find(after)?.groupValues?.get(1)?.toIntOrNull()
            val idxNext = before.lastIndexOf("다음")
            if (idxNext >= 0 && before.length - idxNext <= 40) {
                val span = before.substring(idxNext) + " " + after
                when {
                    "기본" in span -> {
                        score += n * W_NEXT_BASIC
                        reasons.add("다음 기본 공격 카드에 타격 ${n}회 추가 (대상이 좁음)")
                    }
                    "열정" in span -> {
                        score += n * W_NEXT_PASSION
                        reasons.add("다음 열정 카드에 타격 ${n}회 추가")
                    }
                    else -> {
                        score += n * W_NEXT
                        reasons.add("다음 카드에 타격 ${n}회 추가")
                    }
                }
                continue
            }
            val idxScale = before.lastIndexOf("수만큼")
            if (idxScale >= 0 && before.length - idxScale <= 30) {
                score += W_SCALE * (if (cap != null) minOf(cap, 5) / 5.0 else 1.0)
                reasons.add(
                    "조건 수만큼 타격 ${n}회 추가" + if (cap != null) " (최대 ${cap}회)" else ""
                )
                continue
            }
            val chains = CHAIN_RE.findAll(before).toList()
            if (chains.isNotEmpty() && before.length - chains.last().range.first <= 12) {
                score += n * W_CHAIN
                reasons.add("연속: 타격 ${n}회 추가 (총 타격 ${n + 1}회)")
                continue
            }
            if ("확률" in before.takeLast(20)) {
                score += n * W_CHANCE
                reasons.add("확률로 타격 ${n}회 추가")
                continue
            }
            score += n * W_COND
            reasons.add("조건 충족 시 타격 ${n}회 추가")
        }
        return Pair(score, reasons)
    }

    /** OCR 텍스트를 선택지 단위로 나눈다. 3칸 분할 OCR은 CHOICE_SEPARATOR 로 칸을 구분한다. */
    fun splitChoiceSegments(text: String): List<String> {
        val parts = when {
            text.contains(CHOICE_SEPARATOR) -> text.split(CHOICE_SEPARATOR)
            text.contains("\n\n") -> text.split("\n\n")
            text.contains(" / ") -> text.split(" / ")
            else -> listOf(text)
        }
        return parts.map { it.trim() }.filter { it.isNotEmpty() }
    }

    // 카드 종류 표기. 이름이 아니라 분류라서 표시 이름으로 쓰면 안 된다.
    private val TYPE_WORDS = setOf(
        "스킬", "공격", "강화", "기본공격", "기본 공격", "방어", "치유",
        "소멸", "개전", "보관", "주도", "파종", "요리", "카드", "운명",
        "장비", "이벤트", "번뜩임"
    )
    // 효과 설명 문장에 흔한 말. 이런 말이 든 줄은 이름이 아니라 설명이다.
    private val EFFECT_WORDS = listOf(
        "획득", "증가", "감소", "피해", "치유량", "실드", "드로우", "비용",
        "발동", "대상에게", "아군", "자신의", "매 턴", "전투 시작", "선택 획득"
    )

    /** OCR 첫 줄이 이름으로 확실할 때만 돌려준다. 아니면 null (위치로 표시). */
    private fun confidentName(segment: String): String? {
        for (line in segment.lines()) {
            val name = line.trim(' ', '[', ']', '(', ')', '·', '-', '」', '\'', '"')
            if (name.isEmpty() || Regex("[0-9Xx]+").matches(name)) continue
            // 첫 의미 있는 줄만 본다. 그 줄이 이름이 아니면 위치로 표시한다.
            if (name in TYPE_WORDS || normalize(name) in TYPE_WORDS.map { normalize(it) }) return null
            if (EFFECT_WORDS.any { it in name }) return null
            // 한글·공백·콜론·중점·하이픈만 허용. 라틴/숫자/쉼표가 섞이면 깨진 조각.
            if (!Regex("[가-힣][가-힣\\s:·\\-]*").matches(name)) return null
            if (normalize(name).length < 3) return null
            return name.take(24)
        }
        return null
    }

    internal fun positionLabel(index: Int, total: Int, segment: String): String {
        val pos = when (total) {
            3 -> listOf("왼쪽", "가운데", "오른쪽")[index]
            2 -> listOf("왼쪽", "오른쪽")[index]
            else -> "${index + 1}번째"
        }
        // 카드 화면(코스트 숫자나 종류 표기가 있는 칸)은 '카드'로 부른다.
        val isCard = Regex("^\\s*[0-9Xx]\\s*$|스킬|공격|강화|기본공격", RegexOption.MULTILINE)
            .containsMatchIn(segment)
        return "$pos ${if (isCard) "카드" else "선택지"}"
    }

    internal fun segmentName(segment: String, index: Int, total: Int): String {
        val label = positionLabel(index, total, segment)
        val name = confidentName(segment)
        return if (name != null) "$label · $name" else label
    }

    /** 효과 문구 기본 점수(소수 포함)와 이유. 근거 키워드가 하나도 없으면 null. */
    internal fun effectScore(segment: String): Pair<Double, List<String>>? {
        var score = 0.0
        val reasons = ArrayList<String>()
        var matched = false
        val statusCard = STATUS_CARD_RE.containsMatchIn(segment)
        val rareGear = RARE_GEAR_RE.containsMatchIn(segment)
        val legendaryGear = LEGENDARY_GEAR_RE.containsMatchIn(segment)
        for (rule in EFFECT_RULES) {
            // 상태이상 카드 생성은 페널티 규칙이 따로 맡는다. 일반 '생성' +8을 겹쳐 주지 않는다.
            if (statusCard && rule.pattern.pattern == CREATE_RULE_PATTERN) continue
            // 희귀·전설 장비는 등급별 규칙이 맡는다. 일반 '장비 획득' +30을 겹쳐 주지 않는다.
            if ((rareGear || legendaryGear) && rule.pattern.pattern == GEAR_ACQUIRE_PATTERN) continue
            if (rule.pattern.containsMatchIn(segment)) {
                score += rule.points
                reasons.add(rule.reason)
                matched = true
            }
        }
        // 희귀 장비 N개 획득 — 개수에 비례(상한 3개). '희귀-전설 장비' 범위 표기는 여기 해당 안 함.
        if (rareGear) {
            val count = RARE_GEAR_COUNT_RE.find(segment)?.groupValues?.get(1)?.toIntOrNull()
                ?.let { minOf(it, RARE_GEAR_CAP) } ?: 1
            score += RARE_GEAR_POINTS * count
            reasons.add("희귀 장비 ${count}개 획득")
            matched = true
        }
        for (rule in NUMERIC_RULES) {
            val m = rule.pattern.find(segment)
            if (m != null) {
                val value = minOf(m.groupValues[1].toInt(), rule.cap)
                score += rule.perPoint * value
                reasons.add(rule.reason.format(m.groupValues[1]))
                matched = true
            }
        }
        // 확률: 추가 생성이 붙으면 이득이고, 주사위·성공/실패 조건은 실패하면 날아간다.
        when {
            Regex("확률[^.\\n]{0,16}(추가|생성)").containsMatchIn(segment) -> {
                score += 25
                reasons.add("확률 추가 생성")
                matched = true
            }
            Regex("주사위|성공\\s*시|실패\\s*시").containsMatchIn(segment) -> {
                score -= 40
                reasons.add("주사위·조건부라 실패하면 날아감")
                matched = true
            }
            "확률" in segment -> {
                score -= 15
                reasons.add("확률에 맡기는 효과")
                matched = true
            }
        }
        // % 수치: 피해·치유·실드 증가는 수치에 비례한다. 60%를 넘으면
        // 기울기를 낮추되, 212%와 159%처럼 큰 수치끼리도 차이가 나게 한다.
        for (m in Regex("(피해|치유|실드|보호막|회복)[^%\\n]{0,20}?(\\d+)\\s*%").findAll(segment)) {
            val value = m.groupValues[2].toInt()
            score += minOf(value, 60) * 0.6 + maxOf(0, minOf(value, 300) - 60) * 0.15
            reasons.add("${m.groupValues[1]} ${value}% 효과")
            matched = true
        }
        // % 없이 피해 수치만 있는 공격 카드(예: 피해 266%).
        if (reasons.none { "피해" in it && "%" in it }) {
            val m = Regex("피해\\s*(\\d+)\\s*%").find(segment)
            if (m != null) {
                val value = m.groupValues[1].toInt()
                score += minOf(value, 300) * 0.08
                reasons.add("피해 ${value}% 카드")
                matched = true
            }
        }
        // 크레딧은 보조 재화라 낮게 본다. 조건부(모을 시)는 더 낮게.
        val credit = Regex("(\\d+)\\s*크레딧|크레딧\\s*(\\d+)").find(segment)
        if (credit != null) {
            val value = (credit.groupValues[1].ifEmpty { credit.groupValues[2] }).toInt()
            val conditional = "모을" in segment || "모으면" in segment
            val spent = Regex("크레딧\\s*\\d+\\s*(감소|소모|지불)").containsMatchIn(segment)
            val gain = minOf(value / 25.0, 8.0) * (if (conditional) 0.3 else 1.0)
            score += if (spent) -gain else gain
            reasons.add(
                "크레딧 $value " + when {
                    spent -> "지불"
                    conditional -> "조건부 획득"
                    else -> "획득"
                }
            )
            matched = true
        }
        // 추가 타격: 타격 횟수가 곧 피해 배수라 크게 반영한다 (v1.1.1).
        val (extraScore, extraReasons) = extraHitBonus(segment)
        if (extraReasons.isNotEmpty()) {
            score += extraScore
            reasons.addAll(extraReasons)
            matched = true
        }
        // 카드 비용 표기: 0코스트는 가볍게 +, 1코스트 초과분은 AP 효율만큼 나눠 보정.
        // (2코 피해 200%가 1코 피해 100%와 비슷한 효율이 되게 — 코스트만으로 앞서지 않게)
        val cost = cardCost(segment)
        if (cost == "0") {
            score += 18
            reasons.add("0코스트 카드")
            matched = true
        } else if (cost != null && cost.all { it.isDigit() } && cost.toInt() >= 2 && matched) {
            val c = cost.toInt()
            val factor = 1 + COST_AP_SLOPE * (c - 1)
            score /= factor
            val factorText = if (factor == Math.floor(factor)) factor.toLong().toString()
                else factor.toString()
            reasons.add("${c}코스트 카드 — AP 효율 보정 (÷$factorText)")
        }
        if (!matched) return null
        reasons.add("효과 문구 기준 비교 (등급 데이터 미확인)")
        return Pair(score, reasons)
    }

    /** 효과 문구 점수 Choice (v1.1.0: 내 파티 역할 보정 포함). */
    private fun effectChoice(
        segment: String, index: Int, total: Int, data: GameData, party: List<String>
    ): Choice? {
        val raw = effectScore(segment) ?: return null
        var score = raw.first
        val reasons = ArrayList(raw.second)
        if (party.isNotEmpty()) {
            val (bonus, partyReasons) = Roles.partyRoleBonus(data, segment, party)
            if (bonus != 0.0) {
                score += bonus
                reasons.addAll(partyReasons)
            }
        }
        return Choice(
            kind = "효과 비교",
            name = segmentName(segment, index, total),
            score = Math.round(score).toInt(),
            reasons = reasons,
            exact = true,
            known = true
        )
    }

    /** 효과 문구 하나의 기본 점수·이유 (Advisor 가 번뜩임 보정 문구 채점에 쓴다). */
    fun scoreEffectText(text: String): Pair<Double, List<String>>? = effectScore(text)

    private fun rankEffectChoices(text: String, data: GameData, party: List<String>): RankResult? {
        val segments = splitChoiceSegments(text)
        val choices = ArrayList<Choice>()
        for ((i, segment) in segments.withIndex()) {
            val choice = effectChoice(segment, i, segments.size, data, party)
            if (choice != null) choices.add(choice)
        }
        if (choices.isEmpty()) return null
        choices.sortByDescending { it.score }
        val top = choices[0]
        if (top.score <= 0) {
            return RankResult(
                choices, null,
                "효과 문구로 비교했지만 전부 페널티·조건부라 1순위를 권할 수 없어 (미확인)."
            )
        }
        val tied = choices.filter { it.score == top.score }
        if (tied.size > 1) {
            val names = tied.joinToString(", ") { it.name }
            return RankResult(
                choices, null,
                "$names 효과 점수가 같아 하나로 못 정했어. 파티·AP 상황을 보고 골라줘."
            )
        }
        return RankResult(
            choices, top,
            "이름 데이터가 없는 선택지라 효과 문구로 비교했어. 등급 데이터는 미확인이라 절대값이 아니야."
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
        targets: Set<String> = emptySet(),
        party: List<String> = emptyList()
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

        if (choices.isEmpty() || choices.none { it.known }) {
            // 이름 데이터가 없는 운명·장비·이벤트 선택지는 효과 문구로 비교한다.
            // 번뜩임처럼 같은 카드 이름만 있고 추천 근거가 없을 때도 마찬가지다.
            if (splitChoiceSegments(text).size >= 2 || choices.isEmpty()) {
                val effectResult = rankEffectChoices(text, data, party)
                if (effectResult != null && effectResult.pick != null) return effectResult
                if (choices.isEmpty() && effectResult != null) return effectResult
            }
        }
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
