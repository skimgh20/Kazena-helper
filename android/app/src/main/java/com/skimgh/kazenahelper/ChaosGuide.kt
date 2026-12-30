package com.skimgh.kazenahelper

/**
 * 카오스 제거·선택 빠른 공략.
 *
 * 출처는 앱과 PC가 같이 쓰는 `game_data.json`이다.
 * - `cards.combatant_cards[이름].save_data` 의 "시작 카드 제거 / 복제 N회 / 그 밖의 제거"
 * - `cards.copy_cards` · `cards.remove_cards` 태그
 * - `job_role` (딜러 / 서포터 / 탱커)
 * 위 데이터에 구체적인 카드가 없으면 역할별 기본 가이드로 채운다(지어내지 않는다).
 * 메이린·베로니카·레이·미카 네 명만은 실제 카드 목록(`combatant_cards[이름].cards`)과
 * 대조해 확인한 특수 메모를 우선한다.
 */
object ChaosGuide {

    data class MemberNote(
        val name: String,
        val role: String,
        val remove: String,
        val pick: String,
        /** "special" = 직접 대조한 메모 · "data" = game_data 제거·복제 정보 · "role" = 역할 기본 */
        val source: String
    )

    data class Guide(
        val partyBased: Boolean,
        val notes: List<MemberNote>,
        val route: String
    )

    const val ROUTE_LINE = "1층 엘리트·상점 제거 → 2층 물음표 → 붕괴 시 심리 상담"
    const val ROUTE_ORDER = "물음표(사건) → 상점(노랑) → 엘리트(보라) → 일반 전투(빨강)"
    const val EMPTY_PARTY_HINT = "즐겨찾기 파티가 아직 없어. 체크 탭에서 파티를 고르면 내 파티 기준으로 바뀌어."
    const val MAX_OVERLAY_MEMBERS = 4

    /** 특수 메모: 카드 이름은 전부 combatant_cards[이름].cards 안에서 확인한 것만 쓴다. */
    private val SPECIAL: Map<String, Pair<String, String>> = mapOf(
        "메이린" to Pair(
            "화룡호신(기본 방어) 1순위 제거 · 화룡경천(여유 시) · 일격 2장 유지",
            "공방일체 II·승룡각 V·화룡의 보석·향족의 정신 우선"
        ),
        "베로니카" to Pair(
            "기본 공격(속사탄)·금선화의 환상·결심의 펜던트·폭격 준비 제거",
            "숨돌리기·발사 준비·코왈스키 경 우선 (복제: 숨돌리기)"
        ),
        "레이" to Pair(
            "기본 방어·불필요 카드 제거 · 공격 카드 1장은 유지 (2돌 회복 트리거)",
            "공명하는 어둠·암흑 응집 우선 (공격 카드 1장 유지)"
        ),
        "미카" to Pair(
            "기본 공격(물의 화살)·물의 보호막·파도의 가호·소용돌이 제거",
            "물의 근원 우선 (복제 2회)"
        )
    )

    private class SaveDataParts(val remove: String?, val pick: String?)

    private val SAVE_RE = Regex(
        "시작 카드 제거:\\s*(.+?)\\s*/\\s*복제\\s*(\\d+)회:\\s*(.+?)(?:\\s*/\\s*그 밖의 제거:\\s*(.+))?$"
    )
    private val CARD_COUNT_RE = Regex("([가-힣A-Za-z]+(?: [가-힣A-Za-z]+)?)\\s*\\d+장")

    private fun cleanList(raw: String): String =
        raw.replace(" ×", "×").replace(Regex("\\s+"), " ").trim().trim('.', ' ', '/')

    private fun parseSaveData(saveData: String?): SaveDataParts {
        val sd = saveData?.trim().orEmpty()
        if (sd.isEmpty()) return SaveDataParts(null, null)
        SAVE_RE.find(sd)?.let { m ->
            val startRemove = cleanList(m.groupValues[1])
            val count = m.groupValues[2]
            val copies = cleanList(m.groupValues[3])
            val otherRemove = m.groupValues[4].takeIf { it.isNotBlank() }?.let { cleanList(it) }
            val joined = listOfNotNull(startRemove.takeIf { it.isNotEmpty() }, otherRemove)
                .joinToString(" · ")
            val remove = when {
                joined.isEmpty() -> null
                joined.endsWith("제거") -> joined
                else -> "$joined 제거"
            }
            val pick = if (copies.isNotEmpty()) "$copies 복제 우선 (복제 ${count}회)" else null
            return SaveDataParts(remove, pick)
        }
        // "자동 사격 1장과 임시 수리 2장은 모두 제거" 같은 문장
        if (sd.contains("모두 제거")) {
            val segment = sd.substringBefore(" · ").substringAfterLast(". ").trim()
            val names = CARD_COUNT_RE.findAll(segment).map { it.groupValues[1].trim() }.toList()
            if (names.isNotEmpty()) {
                return SaveDataParts(names.joinToString("·") + " 제거", null)
            }
        }
        return SaveDataParts(null, null)
    }

    fun roleOf(name: String, data: GameData): String {
        val job = data.jobOf[name] ?: data.combatantCards[name]?.job
        return data.jobRole[job] ?: job ?: "역할 미확인"
    }

    private fun roleFallback(role: String): Pair<String, String> = when {
        role.contains("서포터") || role.contains("힐") ->
            Pair("기본 공격 카드 제거 우선", "고유 지원 카드·복제 추천 우선")
        role.contains("탱커") ->
            Pair("기본 공격·불필요 카드 제거 우선 (방어는 유지)", "방어·실드 카드 우선")
        role.contains("딜러") ->
            Pair("기본 방어·실드 카드 제거 우선", "고유 공격 카드·복제 추천 우선")
        else -> Pair("안 쓰는 기본 카드부터 제거", "고유 카드 먼저 강화")
    }

    fun forMember(name: String, data: GameData): MemberNote {
        val role = roleOf(name, data)
        SPECIAL[name]?.let { (remove, pick) ->
            return MemberNote(name, role, remove, pick, "special")
        }
        val info = data.combatantCards[name]
        val parsed = parseSaveData(info?.saveData)
        val cards = info?.cards.orEmpty()
        val copyHits = cards.filter { it in data.copyCards }
        val removeHits = cards.filter { it in data.removeCards }
        val (roleRemove, rolePick) = roleFallback(role)
        val remove = parsed.remove
            ?: if (removeHits.isNotEmpty()) removeHits.joinToString("·") + " 제거" else roleRemove
        val pick = parsed.pick
            ?: when {
                copyHits.isNotEmpty() -> copyHits.joinToString("·") + " 복제 우선"
                cards.isNotEmpty() -> "고유 카드 먼저 — " + cards.take(2).joinToString("·")
                else -> rolePick
            }
        val fromData = parsed.remove != null || parsed.pick != null ||
            removeHits.isNotEmpty() || copyHits.isNotEmpty()
        return MemberNote(name, role, remove, pick, if (fromData) "data" else "role")
    }

    /** 즐겨찾기 파티가 비어 있으면 역할별 기본 가이드(딜러·서포터·탱커)를 돌려준다. */
    fun roleGeneral(): List<MemberNote> = listOf("딜러", "서포터", "탱커").map { role ->
        val (remove, pick) = roleFallback(role)
        MemberNote(role, role, remove, pick, "role")
    }

    fun forFavorites(favorites: List<String>, data: GameData): Guide {
        val members = favorites.filter { it in data.allCombatants || data.combatantCards.containsKey(it) }
        if (members.isEmpty()) {
            return Guide(partyBased = false, notes = roleGeneral(), route = ROUTE_LINE)
        }
        return Guide(partyBased = true, notes = members.map { forMember(it, data) }, route = ROUTE_LINE)
    }

    // ---------- v1.1.2: 제거·복제 화면 조언(RemovalCopy.kt)이 함께 쓰는 규칙 ----------

    /** 1순위로 지워야 하는 저주·몬스터·덱 막는 카드 (2026-12-30 카오스 제거 우선 확인). */
    val BLOAT_CARDS: List<String> = listOf("울브즈 베인")

    /** game_data 카드 목록에 없는 스타터/기본 방어 — 소유 전투원만 확인된 것. */
    val EXTRA_STARTER: Map<String, String> = mapOf("화룡호신" to "메이린")

    /** 내 파티 제거 우선순위: 전투원 -> (카드, 단계). 1=1순위, 2=그 밖의 제거, 3=포인트 여유 시. */
    val REMOVE_PRIORITY: Map<String, List<Pair<String, Int>>> = mapOf(
        "메이린" to listOf("화룡호신" to 1, "화룡경천" to 3),
        "베로니카" to listOf(
            "속사탄" to 1, "금선화의 환상" to 1,
            "결심의 펜던트" to 2, "폭격 준비" to 2
        ),
        "레이" to emptyList(),
        "미카" to listOf(
            "물의 화살" to 1, "물의 보호막" to 1,
            "파도의 가호" to 2, "소용돌이" to 2
        )
    )

    /** 절대 유지(제거 금지) — 핵심 키트. */
    val KEEP_CARDS: Map<String, List<String>> = mapOf(
        "메이린" to listOf("일격", "공방일체", "승룡각", "화룡의 보석", "향족의 정신"),
        "베로니카" to listOf("숨돌리기", "코왈스키 경", "발사 준비"),
        "레이" to listOf("간식 시간", "공명하는 어둠", "암흑 응집", "어둠의 참격"),
        "미카" to listOf("물의 근원", "범람", "작전 분석")
    )

    /** 내 파티 복제 우선순위: 전투원 -> [카드, ...] (앞이 우선). */
    val COPY_PRIORITY: Map<String, List<String>> = mapOf(
        "메이린" to listOf("공방일체", "승룡각", "화룡의 보석", "향족의 정신"),
        "베로니카" to listOf("숨돌리기", "코왈스키 경"),
        "레이" to listOf("간식 시간"),
        "미카" to listOf("물의 근원")
    )
    val COPY_PRIORITY_WEIGHTS: List<Double> = listOf(90.0, 76.0, 66.0, 60.0)

    /** 화면에서 카드 이름으로 인식해야 하는 추가 이름(카드 목록에 없는 것들). */
    val EXTRA_CARD_NAMES: List<String> = listOf("울브즈 베인", "화룡호신")

    /** 번뜩임 번호 1~5 → 로마숫자(I~V). 게임 표기(공방일체 II 등)와 맞춘다. */
    fun roman(n: Int): String = when (n) {
        1 -> "I"
        2 -> "II"
        3 -> "III"
        4 -> "IV"
        5 -> "V"
        else -> n.toString()
    }
}
