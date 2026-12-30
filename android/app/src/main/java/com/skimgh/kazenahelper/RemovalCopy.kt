package com.skimgh.kazenahelper

/**
 * v1.1.2: 카오스 `카드 제거` · `카드 복제` 화면 자동 인식 + 추천 (Android).
 * PC `kazena_helper/removal_copy.py` 와 같은 규칙이다.
 *
 * - 화면 감지
 *   - 제거: `제거할 카드` / `삭제할 카드` (강한 헤더), `카드 제거` / `정화를 요구` / `1장 제거` (약한 표현)
 *   - 복제: `복제할 카드` (강한 헤더), `1장 복제` / `복제할 카드를` (약한 표현)
 *   - 약한 표현은 이벤트·장비 화면(예: 사건 선택지 `선택 카드 1장 제거`)에도 나오므로
 *     이벤트·장비·번뜩임이 잡히지 않았을 때만 제거·복제 화면으로 본다.
 * - 카드 추출: 카드 제목 줄(비용 숫자·`[복제됨]` 같은 태그가 붙어도) 기준으로 카드 블록을 나눠
 *   같은 이름이 두 번(공방일체 II·I) 나와도 각각 구분한다.
 * - 제거 추천: 저주·몬스터(`울브즈 베인`) → 내 파티 스타터(`화룡호신`·`속사탄`·`물의 화살`…) →
 *   그 밖의 제거 추천 → 여유 시(`화룡경천`). 핵심 카드는 `유지!` 경고.
 * - 복제 추천: 내 파티 복제 우선(메이린 `공방일체 II` > `승룡각` …)을 최우선으로 하되
 *   같은 이름이라도 효과 문구로 변형을 구분한다 — `공방일체`는 `핸드로 이동`(II)이 `드로우 2`(I)보다 위.
 * - 화면에서 카드 이름을 못 읽으면 파티 기준 우선순위 목록으로 폴백한다.
 */
object RemovalCopy {

    private val REMOVAL_STRONG_RE = Regex("제거할\\s*카드|삭제할\\s*카드")
    private val REMOVAL_WEAK_RE = Regex("카드\\s*제거|정화를\\s*요구|1장\\s*제거")
    private val COPY_STRONG_RE = Regex("복제할\\s*카드")
    private val COPY_WEAK_RE = Regex("1장\\s*복제|복제할\\s*카드를")
    private val EPIPHANY_RE = Regex("번뜩임\\s*효과를\\s*결정")

    /** 화면 종류: "copy" | "removal" | "copy_weak" | "removal_weak" | null. */
    fun screenDetection(text: String?): String? {
        val t = text ?: return null
        if (EPIPHANY_RE.containsMatchIn(t) &&
            !REMOVAL_STRONG_RE.containsMatchIn(t) && !COPY_STRONG_RE.containsMatchIn(t)
        ) return null
        if (COPY_STRONG_RE.containsMatchIn(t)) return "copy"
        if (REMOVAL_STRONG_RE.containsMatchIn(t)) return "removal"
        if (COPY_WEAK_RE.containsMatchIn(t)) return "copy_weak"
        if (REMOVAL_WEAK_RE.containsMatchIn(t)) return "removal_weak"
        return null
    }

    fun isCopyScreen(text: String?): Boolean =
        screenDetection(text) == "copy" || screenDetection(text) == "copy_weak"

    fun isRemovalScreen(text: String?): Boolean =
        screenDetection(text) == "removal" || screenDetection(text) == "removal_weak"

    data class Block(val name: String, val text: String, val line: Int)

    data class CardCandidate(
        val name: String,
        val owner: String?,
        val variant: String?,
        val variantN: Int?,
        val effect: String,
        val score: Double,
        val tier: String,
        val isProtected: Boolean,
        val reasons: List<String>,
        val order: Int,
        val label: String
    )

    data class RemovalAdvice(
        val party: List<String>,
        val candidates: List<CardCandidate>,
        val pick: CardCandidate?,
        val protectedCards: List<CardCandidate>,
        val fallback: Boolean,
        val headline: String,
        val summary: String,
        val lines: List<String>
    )

    data class CopyAdvice(
        val party: List<String>,
        val candidates: List<CardCandidate>,
        val pick: CardCandidate?,
        val fallback: Boolean,
        val headline: String,
        val summary: String,
        val lines: List<String>
    )

    // ------------------------------------------------------------ 카드 이름·블록

    private val TAG_WORDS = setOf(
        "복제됨", "고유", "기본", "개전", "소멸", "보존", "유일", "주도",
        "파종", "요리", "번뜩임"
    )
    private val TYPE_WORDS = setOf("스킬", "공격", "강화", "방어", "치유")

    /** (정식 이름, 정규화 이름) 목록 — 긴 이름 먼저. */
    private fun candidateNames(data: GameData): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        val seen = HashSet<String>()
        val allNames = ArrayList<String>()
        allNames.addAll(data.cardInfo.keys)
        allNames.addAll(ChaosGuide.EXTRA_CARD_NAMES)
        for (name in allNames) {
            val nn = Matching.normalize(name)
            if (nn.isNotEmpty() && seen.add(name + "|" + nn)) out.add(Pair(name, nn))
        }
        for ((alias, canon) in data.cardAliases) {
            val nn = Matching.normalize(alias)
            if (nn.isNotEmpty() && data.cardInfo.containsKey(canon)) out.add(Pair(canon, nn))
        }
        out.sortByDescending { it.second.length }
        return out
    }

    /** 한 줄이 카드 제목 줄이면 정식 카드 이름, 아니면 null. */
    internal fun titleName(line: String, cands: List<Pair<String, String>>): String? {
        val normLine = Matching.normalize(line)
        if (normLine.isEmpty()) return null
        val forms = ArrayList<String>(2)
        forms.add(normLine)
        if (normLine.length > 1 && (normLine[0].isDigit() || normLine[0] == 'X' || normLine[0] == 'x')) {
            forms.add(normLine.substring(1)) // "0공방일체" → "공방일체"
        }
        for ((name, nn) in cands) {
            if (nn.isEmpty()) continue
            for (cand in forms) {
                if (cand == nn) return name
                if (cand.length > nn.length && cand.startsWith(nn) &&
                    cand.substring(nn.length) in TAG_WORDS
                ) return name
                if (cand.length > nn.length && cand.endsWith(nn) &&
                    cand.substring(0, cand.length - nn.length) in TAG_WORDS
                ) return name
            }
        }
        // 1글자 오인식 허용 (정규화 4글자 이상)
        for ((name, nn) in cands) {
            if (nn.length < 4) continue
            for (cand in forms) {
                if (Math.abs(cand.length - nn.length) <= 1 &&
                    Matching.editDistance(cand, nn, 1) <= 1
                ) return name
            }
        }
        return null
    }

    /** OCR 텍스트 → 카드 블록. 카드 제목 줄마다 새 블록. */
    fun extractCardBlocks(text: String?, data: GameData): List<Block> {
        val cands = candidateNames(data)
        val lines = (text ?: "").split("\n")
        val blocks = ArrayList<Block>()
        var currentName: String? = null
        var currentLines = ArrayList<String>()
        var currentLine = -1
        fun flush() {
            val name = currentName
            if (name != null) {
                blocks.add(Block(name, currentLines.joinToString("\n"), currentLine))
            }
            currentName = null
            currentLines = ArrayList()
        }
        for ((idx, raw) in lines.withIndex()) {
            val line = raw.trim()
            if (line == Matching.CHOICE_SEPARATOR) {
                flush()
                continue
            }
            if (line.isEmpty()) continue
            val name = titleName(line, cands)
            if (name != null) {
                flush()
                currentName = name
                currentLines = ArrayList()
                currentLines.add(line)
                currentLine = idx
            } else if (currentName != null) {
                currentLines.add(line)
            }
        }
        flush()
        if (blocks.isEmpty() && !(text ?: "").isBlank()) {
            // 줄 제목 매칭 실패 → 전체 텍스트에서 이름만이라도 찾는다(효과 문구는 전체 텍스트).
            val names = cands.map { it.first }
            for (m in Matching.matchNames(text!!, names)) {
                blocks.add(Block(m.name, text, -1))
            }
        }
        return blocks
    }

    private fun ownerOf(name: String, data: GameData): String? {
        ChaosGuide.EXTRA_STARTER[name]?.let { return it }
        return data.cardInfo[name]?.owner
    }

    private fun cleanParty(party: List<String>?, data: GameData): List<String> {
        val out = ArrayList<String>()
        for (p in party.orEmpty()) {
            if (p in data.jobOf && p !in out) out.add(p)
            if (out.size == 3) break
        }
        return out
    }

    private fun blockEffectLines(block: Block, data: GameData): List<String> {
        val combatantNorms = data.allCombatants.map { Matching.normalize(it) }.toSet()
        val out = ArrayList<String>()
        for (raw in block.text.split("\n")) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (Regex("[0-9Xx]+").matches(line)) continue // 비용 숫자 줄
            val norm = Matching.normalize(line)
            if (norm.isEmpty()) continue
            if (titleName(line, candidateNames(data)) != null) continue
            if (norm in TYPE_WORDS || norm in combatantNorms) continue
            if (Regex("\\[[^\\]]*\\]").matches(line) && norm.length <= 8) continue
            out.add(line)
        }
        return out
    }

    // ------------------------------------------------------------ 번뜩임 변형

    private data class Variant(
        val n: Int,
        val cost: String,
        val type: String,
        val tags: List<String>,
        val effect: String
    )

    private fun variants(card: GuideCard): List<Variant> {
        val out = ArrayList<Variant>()
        out.add(Variant(0, card.cost, card.type, card.tags, card.effect))
        for (ep in card.epiphanies) {
            out.add(Variant(ep.n, ep.cost, ep.type, ep.tags, ep.effect))
        }
        return out
    }

    private fun guideIndex(data: GameData): Map<String, Pair<String, GuideCard>> {
        val index = LinkedHashMap<String, Pair<String, GuideCard>>()
        for ((owner, cards) in data.guideCards) {
            for (c in cards) {
                if (c.name.isNotEmpty() && !index.containsKey(c.name)) {
                    index[c.name] = Pair(owner, c)
                }
            }
        }
        return index
    }

    private fun variantLabel(v: Variant?): String? {
        if (v == null) return null
        if (v.n <= 0) return "기본형"
        return "번뜩임 ${v.n} (${ChaosGuide.roman(v.n)})"
    }

    private fun guessVariant(blockText: String, card: GuideCard): Pair<Variant?, Double> {
        val textNorm = Matching.normalize(blockText)
        if (textNorm.isEmpty()) return Pair(null, 0.0)
        var best: Variant? = null
        var bestSim = 0.0
        for (v in variants(card)) {
            val effNorm = Matching.normalize(v.effect)
            if (effNorm.isEmpty()) continue
            val sim = Advisor.textSimilarity(textNorm, effNorm)
            if (sim > bestSim) {
                best = v
                bestSim = sim
            }
        }
        if (best == null || bestSim < 0.42) return Pair(null, bestSim)
        return Pair(best, bestSim)
    }

    private fun variantText(name: String, v: Variant): String {
        val parts = ArrayList<String>()
        if (v.cost.isNotEmpty()) parts.add(v.cost)
        parts.add(name)
        if (v.type.isNotEmpty()) parts.add(v.type)
        if (v.tags.isNotEmpty()) parts.add(v.tags.joinToString(" / "))
        if (v.effect.isNotEmpty()) parts.add(v.effect)
        return parts.joinToString("\n")
    }

    // ------------------------------------------------------------ 제거 추천

    val REMOVE_COMMON_ORDER = listOf(
        "1순위: 잘못 집은 저주·몬스터 카드 (울브즈 베인)",
        "2순위: 역할 없는 기본 카드 (화룡호신·속사탄·물의 화살 등)",
        "3순위: 안 쓰는 고유 카드 (포인트 여유 시, 예: 화룡경천)",
        "※ 강화·소멸 카드는 한 번 쓰면 덱에서 빠져서 굳이 안 지워도 돼."
    )

    private data class RemovalClass(
        val protected: Boolean, val score: Double, val tier: String, val reasons: List<String>
    )

    private fun classifyRemoval(name: String, owner: String?, data: GameData): RemovalClass {
        if (name in data.copyCards) {
            return RemovalClass(true, -60.0, "유지",
                listOf("세이브 데이터 복제 추천 카드 — 제거 금지"))
        }
        val keep = owner?.let { ChaosGuide.KEEP_CARDS[it] }
        if (keep != null && name in keep) {
            return RemovalClass(true, -60.0, "유지",
                listOf("$owner 핵심 카드 — 유지! (제거 금지)"))
        }
        if (name in ChaosGuide.BLOAT_CARDS) {
            return RemovalClass(false, 100.0, "1순위",
                listOf("저주·몬스터·덱 막는 카드 — 무조건 1순위 제거"))
        }
        if (owner != null) {
            val list = ChaosGuide.REMOVE_PRIORITY[owner]
            if (list != null) {
                for ((cardName, tier) in list) {
                    if (cardName != name) continue
                    return when (tier) {
                        1 -> RemovalClass(false, 90.0, "1순위",
                            listOf("$owner 시작/기본 카드 — 1순위 제거"))
                        2 -> RemovalClass(false, 72.0, "2순위",
                            listOf("$owner 그 밖의 제거 추천"))
                        else -> RemovalClass(false, 45.0, "3순위",
                            listOf("$owner 포인트 여유 시 제거 (3순위)"))
                    }
                }
            }
        }
        val info = data.cardInfo[name]
        if (info?.tag == "제거 추천") {
            if (owner != null) {
                return RemovalClass(false, 84.0, "2순위",
                    listOf("세이브 데이터 제거 추천 · $owner 카드"))
            }
            return RemovalClass(false, 70.0, "2순위", listOf("세이브 데이터 제거 추천 카드"))
        }
        ChaosGuide.EXTRA_STARTER[name]?.let { owner2 ->
            return RemovalClass(false, 90.0, "1순위", listOf("$owner2 기본 방어 — 1순위 제거"))
        }
        return RemovalClass(false, 10.0, "낮음", listOf("제거 추천 데이터 없음 — 다른 카드 먼저"))
    }

    private fun partyRemoveLines(party: List<String>, data: GameData): List<String> {
        val guide = ChaosGuide.forFavorites(party, data)
        val lines = ArrayList<String>()
        if (!guide.partyBased) lines.add(ChaosGuide.EMPTY_PARTY_HINT)
        for (note in guide.notes.take(ChaosGuide.MAX_OVERLAY_MEMBERS)) {
            if (guide.partyBased) {
                lines.add("· ${note.name} (${note.role}): ${note.remove}")
                val keep = ChaosGuide.KEEP_CARDS[note.name]
                if (keep != null) lines.add("   유지! " + keep.joinToString(" · "))
            } else {
                lines.add("· ${note.name}: ${note.remove}")
            }
        }
        return lines
    }

    fun removalAdvice(text: String?, party: List<String> = emptyList(), data: GameData): RemovalAdvice? {
        val kind = screenDetection(text) ?: return null
        if (kind != "removal" && kind != "removal_weak") return null
        val p = cleanParty(party, data)
        val blocks = extractCardBlocks(text, data)
        val seen = HashSet<String>()
        val items = ArrayList<Block>()
        for (b in blocks) if (seen.add(b.name)) items.add(b)

        val candidates = ArrayList<CardCandidate>()
        for ((order, b) in items.withIndex()) {
            val name = b.name
            val owner = ownerOf(name, data)
            val cls = classifyRemoval(name, owner, data)
            val reasons = ArrayList(cls.reasons)
            if (owner != null && owner in p) reasons.add("내 파티 $owner 카드")
            candidates.add(
                CardCandidate(
                    name = name, owner = owner, variant = null, variantN = null,
                    effect = blockEffectLines(b, data).joinToString(" / ").take(80),
                    score = cls.score, tier = cls.tier, isProtected = cls.protected,
                    reasons = reasons, order = order, label = name
                )
            )
        }
        candidates.sortWith(compareByDescending<CardCandidate> { it.score }.thenBy { it.order })
        val removable = candidates.filter { !it.isProtected && it.score >= 45.0 }
        val protectedList = candidates.filter { it.isProtected }
        val pick = removable.firstOrNull()
        val fallback = pick == null

        val headline: String
        val summary: String
        if (pick != null) {
            headline = "제거 1순위 · ${pick.name}"
            var s = pick.reasons.take(2).joinToString(" · ")
            if (protectedList.isNotEmpty()) {
                s += " / 유지(제거 금지): " + protectedList.take(4).joinToString("·") { it.name }
            }
            summary = s
        } else if (p.isNotEmpty()) {
            headline = "카드 제거 — 내 파티 제거 우선순위"
            val first = ChaosGuide.forMember(p[0], data)
            summary = "화면에서 지울 카드 이름을 못 읽어서 파티 기준으로 보여줘. ${p[0]}: ${first.remove}"
        } else {
            headline = "카드 제거 — 역할별 제거 우선순위"
            summary = "화면에서 지울 카드 이름을 못 읽었어. 체크 탭에서 파티를 고르면 내 파티 기준으로 바뀌어."
        }

        val lines = ArrayList<String>()
        if (candidates.isNotEmpty()) {
            lines.add("[카드 제거] 화면에서 읽은 카드")
            for ((i, c) in candidates.withIndex()) {
                if (c.isProtected) {
                    lines.add("${i + 1}. ${c.name} — 유지! 제거 금지 (${c.reasons[0]})")
                } else {
                    val mark = if (pick === c) "★ 1순위 " else "${i + 1}. "
                    lines.add("$mark${c.name} (${c.tier}) — ${c.reasons[0]}")
                }
            }
            lines.add("")
        } else {
            lines.add("[카드 제거] 화면에서 카드 이름을 못 읽었어 — 파티 기준 우선순위로 안내해.")
            lines.add("")
        }
        if (protectedList.isNotEmpty()) {
            lines.add("유지! 제거 금지: " + protectedList.joinToString(" · ") { it.name })
            lines.add("")
        }
        lines.add(if (p.isNotEmpty()) "[내 파티 제거 우선순위]" else "[역할별 제거 우선순위]")
        lines.addAll(partyRemoveLines(p, data))
        lines.add("")
        lines.add("[제거 공통 순서]")
        lines.addAll(REMOVE_COMMON_ORDER)

        return RemovalAdvice(
            party = p, candidates = candidates, pick = pick, protectedCards = protectedList,
            fallback = fallback, headline = headline, summary = summary, lines = lines
        )
    }

    // ------------------------------------------------------------ 복제 추천

    private val COPY_FALLBACK_LABELS = mapOf(
        "메이린" to "공방일체 II(핸드로 이동) → 승룡각 → 화룡의 보석 → 향족의 정신",
        "베로니카" to "숨돌리기 → 코왈스키 경",
        "레이" to "간식 시간",
        "미카" to "물의 근원"
    )

    private fun copyPriorityLine(member: String, data: GameData): String =
        COPY_FALLBACK_LABELS[member] ?: ChaosGuide.forMember(member, data).pick

    private fun copyPartyLines(party: List<String>, data: GameData): List<String> {
        val lines = ArrayList<String>()
        val members = if (party.isNotEmpty()) party else listOf("메이린", "베로니카", "레이", "미카")
        if (party.isEmpty()) {
            lines.add("체크 탭에서 파티를 고르면 내 파티 기준으로 바뀌어. 대표 복제 우선:")
        }
        for (member in members.take(ChaosGuide.MAX_OVERLAY_MEMBERS)) {
            lines.add("· $member: ${copyPriorityLine(member, data)}")
        }
        lines.add("▲ 메이린 공방일체는 꼭 '핸드로 이동'(II) 쪽을 골라 — '드로우 2'(I)보다 훨씬 좋아.")
        return lines
    }

    private data class CopyClass(val score: Double, val tier: String, val reasons: List<String>)

    private fun classifyCopy(
        name: String, owner: String?, blockText: String, variant: Variant?,
        party: List<String>, data: GameData
    ): CopyClass {
        var score = 0.0
        val reasons = ArrayList<String>()
        val blockNorm = Matching.normalize(blockText)

        if (owner == "메이린" && name == "공방일체") {
            score += 95.0
            reasons.add("메이린 1순위 복제 카드")
        } else {
            val prio = owner?.let { ChaosGuide.COPY_PRIORITY[it] }
            val idx = if (prio != null) prio.indexOf(name) else -1
            if (idx >= 0) {
                score += ChaosGuide.COPY_PRIORITY_WEIGHTS[minOf(idx, ChaosGuide.COPY_PRIORITY_WEIGHTS.size - 1)]
                reasons.add("$owner 복제 우선 ${idx + 1}순위 카드")
            } else if (name in data.copyCards) {
                score += 55.0
                reasons.add("세이브 데이터 복제 추천 카드")
            } else {
                reasons.add("복제 우선 목록에는 없는 카드")
            }
        }
        if (owner != null && owner in party) reasons.add("내 파티 $owner 카드")

        if (owner == "메이린" && name == "공방일체") {
            if ("핸드로이동" in blockNorm || (variant != null && variant.n == 2)) {
                score += 15.0
                reasons.add("번뜩임 2(II) '핸드로 이동' — 덱·무덤의 기본 카드를 꺼내 재사용 (드로우 2보다 우선)")
            } else if ("드로우" in blockNorm || (variant != null && (variant.n == 0 || variant.n == 1))) {
                score -= 30.0
                reasons.add("기본형 '드로우 2' — II(핸드로 이동)보다 약해")
            }
        } else if (variant != null && variant.n > 0) {
            val scored = Matching.scoreEffectText(variantText(name, variant))
            if (scored != null) {
                score += Math.round(minOf(maxOf(scored.first, 0.0) * 0.1, 10.0) * 10.0) / 10.0
            }
            reasons.add("번뜩임 ${variant.n} (${ChaosGuide.roman(variant.n)}) 효과")
        } else if (variant != null) {
            reasons.add("기본형")
        }

        if (name in data.removeCards) {
            score -= 40.0
            reasons.add("세이브 데이터 제거 추천 카드 — 복제 비추천")
        }
        val tier = when {
            score >= 80.0 -> "1순위"
            score >= 55.0 -> "2순위"
            score > 0.0 -> "3순위"
            else -> "낮음"
        }
        val rounded = Math.round(score * 10.0) / 10.0
        return CopyClass(rounded, tier, reasons)
    }

    fun copyAdvice(text: String?, party: List<String> = emptyList(), data: GameData): CopyAdvice? {
        val kind = screenDetection(text) ?: return null
        if (kind != "copy" && kind != "copy_weak") return null
        val p = cleanParty(party, data)
        val blocks = extractCardBlocks(text, data)
        val index = guideIndex(data)

        val candidates = ArrayList<CardCandidate>()
        val seenKeys = HashSet<String>()
        for ((order, b) in blocks.withIndex()) {
            val name = b.name
            val owner = ownerOf(name, data)
            val guide = index[name]
            val variant: Variant? = if (guide != null) guessVariant(b.text, guide.second).first else null
            val key = name + "|" + (variant?.n?.toString() ?: "-")
            if (!seenKeys.add(key)) continue
            val cls = classifyCopy(name, owner, b.text, variant, p, data)
            var label = name
            if (variant != null) {
                label = if (variant.n > 0) "$name ${ChaosGuide.roman(variant.n)}" else "$name · 기본형"
            }
            var effectShort = blockEffectLines(b, data).joinToString(" / ").take(90)
            if (variant != null && variant.effect.isNotEmpty()) {
                effectShort = variant.effect.replace("\n", " / ").take(90)
            }
            candidates.add(
                CardCandidate(
                    name = name, owner = owner, variant = variantLabel(variant), variantN = variant?.n,
                    effect = effectShort, score = cls.score, tier = cls.tier, isProtected = false,
                    reasons = cls.reasons, order = order, label = label
                )
            )
        }
        candidates.sortWith(compareByDescending<CardCandidate> { it.score }.thenBy { it.order })
        val positive = candidates.filter { it.score > 0.0 }
        val pick = positive.firstOrNull()
        val fallback = pick == null

        val headline: String
        val summary: String
        if (pick != null) {
            val who = if (pick.owner != null) "${pick.owner} " else ""
            headline = "복제 1순위 · $who${pick.label}"
            var s = pick.reasons.take(2).joinToString(" · ")
            val tied = positive.filter { it.score == pick.score }
            if (tied.size > 1) {
                s += " / 동점: " + tied.drop(1).take(2).joinToString(" · ") { it.label }
            }
            summary = s
        } else if (p.isNotEmpty()) {
            headline = "카드 복제 — 내 파티 복제 우선순위"
            summary = "화면에서 복제할 카드 이름을 못 읽어서 파티 기준 복제 우선순위를 보여줘."
        } else {
            headline = "카드 복제 — 대표 복제 우선순위"
            summary = "화면에서 복제할 카드 이름을 못 읽었어. 체크 탭 파티를 고르면 내 파티 기준으로 바뀌어."
        }

        val lines = ArrayList<String>()
        if (candidates.isNotEmpty()) {
            lines.add("[카드 복제] 화면에서 읽은 카드 (효과 문구로 변형 구분)")
            for ((i, c) in candidates.withIndex()) {
                val mark = if (pick === c) "★ 1순위 " else "${i + 1}. "
                lines.add("$mark${c.label} (점수 ${fmt(c.score)}) — ${c.reasons[0]}")
                for (extra in c.reasons.drop(1).take(2)) lines.add("     · $extra")
                if (c.effect.isNotEmpty()) lines.add("     효과: ${c.effect}")
            }
            lines.add("")
        } else {
            lines.add("[카드 복제] 화면에서 카드 이름을 못 읽었어 — 파티 기준 우선순위로 안내해.")
            lines.add("")
        }
        lines.add(if (p.isNotEmpty()) "[내 파티 복제 우선순위]" else "[대표 복제 우선순위]")
        lines.addAll(copyPartyLines(p, data))

        return CopyAdvice(
            party = p, candidates = candidates, pick = pick, fallback = fallback,
            headline = headline, summary = summary, lines = lines
        )
    }

    private fun fmt(v: Double): String =
        if (v == Math.floor(v) && !v.isInfinite()) v.toLong().toString() else v.toString()
}
