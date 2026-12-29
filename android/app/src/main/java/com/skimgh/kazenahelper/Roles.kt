package com.skimgh.kazenahelper

/**
 * 역할(딜러/서포터/실더) 가중치와 효과 키워드 분류 (v1.1.0).
 * PC `kazena_helper/roles.py` 와 같은 규칙이다.
 *
 * CZN 길잡이 사이트에 번뜩임 BEST 순위가 없어서, 실제 효과 문구 + 내 파티 역할로
 * 어느 선택지·장비가 더 맞는지 상대 비교하는 용도다.
 */
object Roles {

    data class Rule(
        val regex: Regex,
        val base: Double,
        val per: Double,
        val cap: Int,
        val label: String
    )

    private fun r(pattern: String, base: Double, per: Double = 0.0, cap: Int = 1, label: String) =
        Rule(Regex(pattern), base, per, cap, label)

    val ROLE_RULES: Map<String, List<Rule>> = linkedMapOf(
        "offense" to listOf(
            r("피해량\\s*\\+?\\s*(\\d+)\\s*%", 0.0, 0.35, 150, "피해량 {v}%"),
            r("(?<!받는 )피해\\s*(\\d+)\\s*%", 0.0, 0.25, 300, "피해 {v}%"),
            r("치명타|치명\\s*확률|치명\\s*피해", 7.0, label = "치명타"),
            r("공격력", 6.0, label = "공격력"),
            r("약점\\s*공격|약점|관통|피해\\s*증폭|추가\\s*피해|받는\\s*피해\\s*증가", 6.0, label = "약점·관통"),
            r("타격|연속\\s*:|연속\\s*공격|추가\\s*공격|협공|공격\\s*카드", 5.0, label = "타격·공격 카드"),
            r("개전", 6.0, label = "개전"),
            r("처치\\s*시|처형|격파", 4.0, label = "처치·격파"),
            r("반격", 4.0, label = "반격"),
            r("행동\\s*포인트|AP", 5.0, label = "행동 포인트(AP)"),
            r("비용[이가은는]?\\s*\\d*\\s*감소|비용이?\\s*0(?:이|가)?\\s*(?:됩니다|됨)?", 5.0, label = "비용 감소"),
            r("잔불|화상|출혈|중독|지속\\s*피해", 4.0, label = "지속 피해")
        ),
        "support" to listOf(
            r("드로우|뽑을|핸드로", 8.0, label = "드로우"),
            r("행동\\s*포인트|AP", 9.0, label = "행동 포인트(AP)"),
            r("치유|회복", 6.0, label = "치유·회복"),
            r("실드", 5.0, label = "실드"),
            r("스트레스\\s*\\d*\\s*감소", 8.0, label = "스트레스 감소"),
            r("스트레스\\s*\\d+\\s*(?:증가|획득)", -8.0, label = "스트레스 증가"),
            r("사기\\s*\\+?\\s*\\d+", 7.0, label = "사기"),
            r("결의\\s*\\+?\\s*\\d+", 5.0, label = "결의"),
            r("축복", 5.0, label = "축복"),
            r("비용[이가은는]?\\s*\\d*\\s*감소|비용이?\\s*0(?:이|가)?\\s*(?:됩니다|됨)?", 7.0, label = "비용 감소"),
            r("비용[이가은는]?\\s*\\d+\\s*증가|비용\\s*증가", -7.0, label = "비용 증가"),
            r("생성", 5.0, label = "카드 생성"),
            r("소멸\\s*2|선택\\s*카드\\s*제거|카드[를을]?\\s*\\d*\\s*장?\\s*제거", 5.0, label = "카드 소멸·제거"),
            r("에고", 5.0, label = "에고")
        ),
        "tank" to listOf(
            r("방어력", 6.0, label = "방어력"),
            r("체력", 5.0, label = "체력"),
            r("피해\\s*감소", 7.0, label = "피해 감소"),
            r("실드", 5.0, label = "실드"),
            r("불굴|도발|회피|면역", 5.0, label = "생존기"),
            r("반격", 3.0, label = "반격")
        )
    )

    data class CategoryResult(val score: Double, val labels: List<String>)

    fun guideOf(data: GameData, name: String): GuideInfo? = data.combatantCards[name]?.guide

    fun roleText(data: GameData, name: String): String {
        val role = guideOf(data, name)?.role?.trim().orEmpty()
        if (role.isNotEmpty()) return role
        val job = data.jobOf[name]
        return data.jobRole[job] ?: ""
    }

    /** 전투원의 역할 가중치 {"offense","support","tank"} (0~1). */
    fun roleWeights(data: GameData, name: String): Map<String, Double> {
        val role = roleText(data, name)
        val tokens = role.split(',', '/').map { it.trim() }.filter { it.isNotEmpty() }
        val weights = linkedMapOf("offense" to 0.0, "support" to 0.0, "tank" to 0.0)
        for (token in tokens) {
            if ("서브 딜러" in token || "보조 딜러" in token) {
                weights["offense"] = maxOf(weights.getValue("offense"), 0.7)
            } else if ("딜러" in token) {
                weights["offense"] = 1.0
            }
            if ("서포터" in token || "행포" in token || "드로우" in token) {
                weights["support"] = 1.0
            }
            if ("실더" in token || "탱커" in token) {
                weights["tank"] = maxOf(weights.getValue("tank"), 0.8)
            }
        }
        if (weights.values.all { it == 0.0 }) {
            val jobRole = data.jobRole[data.jobOf[name]]
            when {
                jobRole == "딜러" -> weights["offense"] = 1.0
                jobRole == "서포터" -> weights["support"] = 1.0
                jobRole == "탱커" -> weights["tank"] = 0.8
            }
        }
        return weights
    }

    fun roleLabel(data: GameData, name: String): String {
        val w = roleWeights(data, name)
        val labels = ArrayList<String>()
        if (w.getValue("offense") >= 0.85) labels.add("딜러")
        else if (w.getValue("offense") > 0) labels.add("서브 딜러")
        if (w.getValue("support") > 0) labels.add("서포터")
        if (w.getValue("tank") > 0) labels.add("실더")
        return if (labels.isEmpty()) "역할 미정" else labels.joinToString("·")
    }

    /** 효과 문구를 공격/서포터/탱커 키워드로 분류한다. */
    fun categoryScores(effectText: String): Map<String, CategoryResult> {
        val out = LinkedHashMap<String, CategoryResult>()
        for ((cat, rules) in ROLE_RULES) {
            var score = 0.0
            val labels = ArrayList<String>()
            for (rule in rules) {
                val m = rule.regex.find(effectText) ?: continue
                var value = 1
                if (rule.per != 0.0) {
                    val g = try { m.groupValues.getOrNull(1)?.toIntOrNull() } catch (e: Exception) { null }
                    value = minOf(g ?: 1, rule.cap)
                }
                score += rule.base + rule.per * value
                labels.add(if ("{v}" in rule.label) rule.label.replace("{v}", value.toString()) else rule.label)
            }
            out[cat] = CategoryResult(Math.round(score * 10.0) / 10.0, labels)
        }
        return out
    }

    /** (fit 점수, 이유 목록) — 이 전투원 역할에 이 효과가 얼마나 맞는지. */
    fun fitReasons(data: GameData, name: String, cats: Map<String, CategoryResult>): Pair<Double, List<String>> {
        val weights = roleWeights(data, name)
        val matched = HashMap<String, List<String>>()
        var total = 0.0
        var bestCat: String? = null
        var bestContrib = 0.0
        for ((cat, result) in cats) {
            val w = weights[cat] ?: 0.0
            val contrib = w * result.score
            total += contrib
            if (result.labels.isNotEmpty() && w > 0 && result.score > 0) {
                matched[cat] = result.labels
            }
            if (contrib > bestContrib) {
                bestCat = cat
                bestContrib = contrib
            }
        }
        val reasons = ArrayList<String>()
        if (bestCat != null) {
            val labels = matched[bestCat] ?: cats[bestCat]!!.labels
            reasons.add(roleLabel(data, name) + " — " + labels.take(3).joinToString(", ") + " 효과와 맞음")
        } else if (cats.values.any { it.labels.isNotEmpty() }) {
            val negs = ArrayList<String>()
            for ((cat, result) in cats) {
                val w = weights[cat] ?: 0.0
                if (w > 0 && result.score < 0) negs.add(result.labels.take(2).joinToString(", "))
            }
            if (negs.isNotEmpty()) reasons.add(roleLabel(data, name) + " — " + negs[0] + "은 불리")
        }
        return Pair(Math.round(total * 10.0) / 10.0, reasons)
    }

    /** 내 파티 역할 기준으로 효과 문구에 보너스 점수와 이유를 낸다. */
    fun partyRoleBonus(data: GameData, effectText: String, party: List<String>): Pair<Double, List<String>> {
        if (party.isEmpty()) return Pair(0.0, emptyList())
        val cats = categoryScores(effectText)
        val totals = linkedMapOf("offense" to 0.0, "support" to 0.0, "tank" to 0.0)
        for (member in party) {
            val w = roleWeights(data, member)
            for (cat in totals.keys) totals[cat] = totals.getValue(cat) + (w[cat] ?: 0.0)
        }
        var bonus = 0.0
        val reasons = ArrayList<String>()
        for ((cat, result) in cats) {
            val avg = totals.getValue(cat) / party.size
            if (avg <= 0.0 || result.score == 0.0) continue
            bonus += avg * result.score
            if (result.score > 0 && result.labels.isNotEmpty()) {
                val members = party.filter { (roleWeights(data, it)[cat] ?: 0.0) > 0 }
                val roleName = when (cat) {
                    "offense" -> "딜러"
                    "support" -> "서포터"
                    else -> "실더"
                }
                if (members.isNotEmpty()) {
                    reasons.add(
                        "내 파티 $roleName(${members.take(2).joinToString(", ")}) 우대: " +
                            result.labels.take(2).joinToString(", ")
                    )
                }
            }
        }
        return Pair(Math.round(bonus * 0.5 * 10.0) / 10.0, reasons)
    }
}
