package com.skimgh.kazenahelper

/**
 * 추천·리세 판정 로직 (PC `kazena_helper/logic.py` 와 같은 규칙).
 */
object Logic {

    data class ComboStatus(
        val status: String, // "완성" | "한 명 부족" | "멀음"
        val missing: List<String>,
        val filledAlt: String?
    )

    /** 조합 상태: 완성 / 한 명 부족 / 멀음. */
    fun comboStatus(combo: Combo, owned: Set<String>): ComboStatus {
        var missing = combo.members.filter { it !in owned }
        var filledAlt: String? = null
        if (combo.alternatives.isNotEmpty()) {
            filledAlt = combo.alternatives.firstOrNull { it in owned }
            if (filledAlt == null) {
                missing = missing + ("마지막 1자리 (" + combo.alternatives.joinToString("/") + " 중 1명)")
            }
        }
        if (missing.isEmpty()) return ComboStatus("완성", emptyList(), filledAlt)
        if (missing.size == 1) return ComboStatus("한 명 부족", missing, filledAlt)
        return ComboStatus("멀음", missing, filledAlt)
    }

    data class Recommendation(
        val complete: List<Combo>,
        val near: List<Pair<Combo, List<String>>>,
        val missingRoles: List<String>,
        val trainFirst: List<String>
    )

    /** 보유(여기서는 즐겨찾기) 목록으로 추천 결과를 만든다. */
    fun recommend(owned: Collection<String>, data: GameData): Recommendation {
        val own = owned.filter { data.jobOf.containsKey(it) }
        val ownSet = own.toSet()
        val complete = ArrayList<Combo>()
        val near = ArrayList<Pair<Combo, List<String>>>()
        for (combo in data.combos + data.guideTeams) {
            val st = comboStatus(combo, ownSet)
            if (st.status == "완성") complete.add(combo)
            else if (st.status == "한 명 부족") near.add(Pair(combo, st.missing))
        }
        val rolesHave = own.mapNotNull { data.jobOf[it]?.let { job -> data.jobRole[job] } }.toSet()
        val missingRoles = listOf("딜러", "탱커", "서포터").filter { it !in rolesHave }
        // 육성 우선순위: 티어 확인된 보유 전투원을 티어 순으로. 티어 미확인은 뒤에 이름순.
        val trainFirst = own.sortedWith(
            compareBy<String> { name ->
                val grade = data.tier[name]
                if (grade != null) data.tierOrder[grade] ?: 9 else 9
            }.thenBy { it }
        )
        return Recommendation(complete, near, missingRoles, trainFirst)
    }

    /** 특별 구조 요청 5성 판정. (판정, 이유), 풀에 없으면 null. */
    fun rerollVerdict(name: String, data: GameData): Pair<String, String>? = data.rerollVerdict[name]
}
