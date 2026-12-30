package com.skimgh.kazenahelper

/**
 * v1.1.0: 화면을 읽었을 때 '지금 뭘 골라야 하지' 3가지 질문에 즉답한다.
 * PC `kazena_helper/advisor.py` 의 규칙을 그대로 옮겼다.
 *
 * 1. 번뜩임 3선택 — OCR 조각을 CZN 길잡이(loadczn.pages.dev)의 고유 카드·번뜩임 1~5
 *    실제 효과 문구와 퍼지 매칭해 보정하고, 기존 효과 점수 + 내 파티 역할 보정으로 1순위.
 * 2. 카오스 '?' 이벤트 — 이벤트 이름/선택지/보상 장비가 잡히면 단계별 선택지 →
 *    보상 장비(등급·부위·효과) → 내 파티 3명 중 누구에게 추천인지 연결.
 * 3. 장비 누구 줄지 — guide.gear(길잡이 추천 장비)·역할·효과 키워드로 1순위와 이유.
 *
 * 원칙: 사이트에 없는 BEST 순위는 지어내지 않는다. 직접 추천 목록에 있으면 그 근거를,
 * 없으면 효과 키워드 기반 추정임을 분명히 표시한다.
 */
object Advisor {

    val RARITY_SCORE = mapOf("신화" to 30.0, "전설" to 20.0, "희귀" to 10.0, "일반" to 0.0)

    data class PartnerRef(val name: String, val cls: String, val rarity: Int)

    data class GearRank(
        val name: String,
        val role: String,
        val roleLabel: String,
        val guideRecommended: Boolean,
        val score: Double,
        val fit: Double,
        val reasons: List<String>,
        val partners: List<PartnerRef>
    )

    data class GearAdvice(
        val found: String?,
        val gear: EquipInfo?,
        val party: List<String>,
        val ranking: List<GearRank>,
        val pick: GearRank?,
        val guideUsers: List<String>,
        val headline: String,
        val summary: String,
        val lines: List<String>,
        val others: List<String> = emptyList()
    )

    data class EventOption(
        val stage: String,
        val choice: String,
        val shortChoice: String,
        val item: String,
        val rarity: String,
        val slot: String,
        val effect: String,
        val gearAdvice: GearAdvice,
        val partyNote: String,
        val direct: Boolean,
        val fit: Double,
        val score: Double
    )

    data class EventStage(
        val stage: String,
        val label: String,
        val options: List<EventOption>,
        val pick: EventOption?
    )

    data class EventAdvice(
        val id: String,
        val name: String,
        val area: String,
        val stages: List<EventStage>,
        val headline: String,
        val lines: List<String>,
        val party: List<String>,
        val matchedBy: String = "",
        val events: List<EventAdvice> = emptyList()
    )

    data class EpiphanyChoice(
        val index: Int,
        val position: String,
        val name: String,
        val card: String?,
        val owner: String?,
        val variant: String?,
        val similarity: Double,
        val corrected: Boolean,
        val correctedEffect: String,
        val ocrEffect: String,
        val score: Double,
        val baseScore: Double,
        val partyBonus: Double,
        val reasons: List<String>,
        val exact: Boolean,
        val known: Boolean
    )

    data class EpiphanyAdvice(
        val choices: List<EpiphanyChoice>,
        val ranked: List<EpiphanyChoice>,
        val pick: EpiphanyChoice?,
        val headline: String,
        val summary: String,
        val lines: List<String>,
        val party: List<String>
    )

    /** v1.1.2: 이벤트 DB에 없는 화면에서 화면 선택지 문구만으로 비교한 선택지. */
    data class UnknownEventOption(
        val index: Int,
        val title: String,
        val position: String,
        val name: String,
        val shortChoice: String,
        val effect: String,
        val score: Double,
        val baseScore: Double,
        val partyBonus: Double,
        val reasons: List<String>
    )

    data class UnknownEventAdvice(
        val options: List<UnknownEventOption>,
        val pick: UnknownEventOption?,
        val headline: String,
        val summary: String,
        val lines: List<String>,
        val party: List<String>
    )

    data class Advice(
        val primary: String,
        val headline: String,
        val summary: String,
        val lines: List<String>,
        val rank: Matching.RankResult,
        val epiphany: EpiphanyAdvice?,
        val event: EventAdvice?,
        val gear: GearAdvice?,
        val party: List<String>,
        val removal: RemovalCopy.RemovalAdvice? = null,
        val copy: RemovalCopy.CopyAdvice? = null,
        val eventUnknown: UnknownEventAdvice? = null,
        val screen: String? = null
    )

    data class SearchCard(val name: String, val owner: String, val lines: List<String>)

    data class SearchResult(
        val lines: List<String>,
        val events: List<EventAdvice>,
        val gears: List<GearAdvice>,
        val cards: List<SearchCard>
    )

    private fun round1(v: Double): Double = Math.round(v * 10.0) / 10.0
    private fun round3(v: Double): Double = Math.round(v * 1000.0) / 1000.0

    // ------------------------------------------------------------ 공통

    /** 체크리스트의 즐겨찾기 전투원(내 파티) 앞 3명. */
    fun partyOf(favorites: List<String>, data: GameData): List<String> {
        val out = ArrayList<String>()
        for (n in favorites) {
            if (n in data.jobOf && n !in out) out.add(n)
            if (out.size == 3) break
        }
        return out
    }

    /** guide.gear에 적힌 장비 이름을 guide_equipment 키로 맞춘다 (줄임 별칭 2종). */
    fun resolveGearName(name: String?, data: GameData): String? {
        val n = name?.trim() ?: return null
        if (data.guideEquipment.containsKey(n)) return n
        val alias = data.guideGearAliases[n]
        if (alias != null && data.guideEquipment.containsKey(alias)) return alias
        return null
    }

    /** 장비 이름 → 그 장비를 guide.gear에 추천받은 전투원 목록. */
    fun gearUsers(data: GameData): Map<String, List<String>> {
        val users = LinkedHashMap<String, ArrayList<String>>()
        for ((name, info) in data.combatantCards) {
            val guide = info.guide ?: continue
            for ((_slot, names) in guide.gear) {
                for (raw in names) {
                    val resolved = resolveGearName(raw, data) ?: continue
                    val list = users.getOrPut(resolved) { ArrayList() }
                    if (name !in list) list.add(name)
                }
            }
        }
        return users
    }

    fun guidePartnersOf(name: String, data: GameData): List<PartnerRef> {
        val guide = data.combatantCards[name]?.guide ?: return emptyList()
        val out = ArrayList<PartnerRef>()
        for (p in guide.partners) {
            val meta = data.guidePartners[p]
                ?: data.guidePartners[data.guidePartnerAliases[p] ?: ""]
            out.add(PartnerRef(p, meta?.cls ?: "", meta?.rarity ?: 0))
        }
        return out
    }

    // ------------------------------------------------------------ 텍스트 유사도

    private fun bigrams(norm: String): Set<String> {
        if (norm.isEmpty()) return emptySet()
        if (norm.length < 2) return setOf(norm)
        val out = HashSet<String>()
        for (i in 0 until norm.length - 1) out.add(norm.substring(i, i + 2))
        return out
    }

    /** OCR 조각과 실제 문구의 유사도(0~1). a=읽힌 글자, b=실제 문구. */
    fun textSimilarity(aNorm: String, bNorm: String): Double {
        if (aNorm.isEmpty() || bNorm.isEmpty()) return 0.0
        val ab = bigrams(aNorm)
        val bb = bigrams(bNorm)
        if (ab.isEmpty() || bb.isEmpty()) return 0.0
        var inter = 0
        for (g in ab) if (g in bb) inter++
        val recall = inter.toDouble() / bb.size
        val precision = inter.toDouble() / ab.size
        return round3(0.65 * recall + 0.35 * precision)
    }

    // ------------------------------------------------------------ 장비 찾기

    fun findGearNames(text: String, data: GameData, fuzzy: Boolean = true): List<String> {
        if (text.isEmpty()) return emptyList()
        val found = ArrayList<Pair<Int, String>>()
        val gearNames = data.guideEquipment.keys.toList()
        for (m in Matching.matchNames(text, gearNames)) {
            if (found.none { it.second == m.name }) found.add(Pair(m.pos, m.name))
        }
        val hay = Matching.normalize(text)
        for ((gname, _info) in data.guideEquipment) {
            val key = Matching.normalize(gname)
            if (key.length < 3) continue
            val pos = hay.indexOf(key)
            if (pos >= 0 && found.none { it.second == gname }) found.add(Pair(pos, gname))
        }
        found.sortWith(compareBy<Pair<Int, String>> { it.first }.thenByDescending { it.second.length })
        val out = ArrayList<String>()
        for (p in found) if (p.second !in out) out.add(p.second)
        if (out.isEmpty() && fuzzy) {
            val q = Matching.normalize(text)
            if (q.length >= 6) {
                var best: String? = null
                var bestScore = 0.0
                for ((gname, info) in data.guideEquipment) {
                    val sim = textSimilarity(q, Matching.normalize(info.effect))
                    if (sim > bestScore) {
                        best = gname
                        bestScore = sim
                    }
                }
                if (best != null && bestScore >= 0.55) out.add(best)
            }
        }
        return out
    }

    // ------------------------------------------------------------ 장비 → 누구에게

    fun gearAdvice(gearName: String, party: List<String>, data: GameData): GearAdvice {
        val resolved = resolveGearName(gearName, data)
        if (resolved == null) {
            return GearAdvice(
                found = null, gear = null, party = party, ranking = emptyList(), pick = null,
                guideUsers = emptyList(),
                headline = "'$gearName' 장비를 데이터에서 찾지 못했어 (이름 확인 필요)",
                summary = "장비 512종 DB에 없는 이름이야. OCR이 깨졌으면 다시 읽거나 검색 탭에서 이름으로 찾아줘.",
                lines = emptyList()
            )
        }
        val gear = data.guideEquipment[resolved]!!
        val cats = Roles.categoryScores(gear.effect)
        val userNames = gearUsers(data)[resolved] ?: emptyList()
        val ranking = ArrayList<GearRank>()
        for (member in party) {
            val direct = member in userNames
            val (fit, fitReasons) = Roles.fitReasons(data, member, cats)
            val specificity = if (direct) maxOf(0, 30 - userNames.size).toDouble() else 0.0
            val score = if (direct) 100 + specificity + fit else fit
            val reasons = ArrayList<String>()
            if (direct) {
                val guide = data.combatantCards[member]?.guide
                var slot = gear.slot
                if (guide != null) for ((s, items) in guide.gear) {
                    if (items.any { resolveGearName(it, data) == resolved }) { slot = s; break }
                }
                reasons.add("CZN 길잡이 추천 장비 ($slot) — 길잡이 추천 ${userNames.size}명 중 내 파티")
                reasons.addAll(fitReasons)
            } else {
                if (fitReasons.isEmpty()) reasons.add("역할·효과 키워드 뚜렷한 일치 없음")
                else reasons.addAll(fitReasons)
                if (userNames.isNotEmpty()) reasons.add("길잡이 추천은 다른 캐릭터 ${userNames.size}명에게 있음")
            }
            ranking.add(
                GearRank(
                    name = member,
                    role = Roles.roleText(data, member),
                    roleLabel = Roles.roleLabel(data, member),
                    guideRecommended = direct,
                    score = round1(score),
                    fit = fit,
                    reasons = reasons,
                    partners = guidePartnersOf(member, data)
                )
            )
        }
        val partyOrder = party
        ranking.sortWith(compareByDescending<GearRank> { it.score }
            .thenBy { r -> partyOrder.indexOf(r.name).let { if (it < 0) 99 else it } })
        val directHits = ranking.filter { it.guideRecommended }
        var pick: GearRank? = null
        if (directHits.isNotEmpty()) pick = directHits[0]
        else if (ranking.isNotEmpty() && ranking[0].fit > 0 &&
            (ranking.size == 1 || ranking[0].fit > ranking[1].fit)
        ) pick = ranking[0]

        val lines = ArrayList<String>()
        lines.add("[${resolved}] ${gear.rarity} · ${gear.slot}")
        lines.add("효과: " + gear.effect.replace("\n", " / "))
        if (gear.how.isNotEmpty()) lines.add("획득처: " + gear.how)
        if (userNames.isNotEmpty()) {
            val shown = userNames.take(8).joinToString(", ")
            val more = if (userNames.size > 8) " 외 ${userNames.size - 8}명" else ""
            lines.add("길잡이 추천 캐릭터(${userNames.size}명): $shown$more")
        }
        if (party.isNotEmpty()) {
            lines.add("")
            lines.add("[내 파티 누구에게?] " + party.joinToString(" · "))
            for ((i, r) in ranking.withIndex()) {
                val star = if (pick != null && r.name == pick!!.name) "★ 추천 1순위 " else "${i + 1}. "
                val badge = if (r.guideRecommended) " [추천 장비]" else ""
                lines.add("$star${r.name} (${Roles.roleLabel(data, r.name)})$badge")
                for (reason in r.reasons) lines.add("   - $reason")
                if (r.partners.isNotEmpty()) {
                    lines.add("   - 추천 파트너: " + r.partners.take(3).joinToString(", ") { it.name })
                }
            }
        } else {
            lines.add("")
            lines.add("체크 탭에서 내 파티(즐겨찾기 전투원)를 골라 두면 누구에게 줄지 바로 판정해줘.")
        }

        val headline: String
        val summary: String
        if (pick != null) {
            val direct = pick.guideRecommended
            val why = pick.reasons.firstOrNull() ?: ""
            headline = if (direct) "$resolved (${gear.rarity} ${gear.slot}) → ${pick.name} 추천!"
            else "$resolved (${gear.rarity} ${gear.slot}) → ${pick.name} (효과 키워드 기준)"
            summary = why + if (direct) " · 길잡이 추천 목록에 있어" else " · 길잡이 추천 목록엔 없는 추정"
        } else if (ranking.isNotEmpty() && ranking[0].fit > 0 && party.isNotEmpty()) {
            val bestFit = ranking[0].fit
            val tied = ranking.filter { it.fit == bestFit }.map { it.name }
            headline = "$resolved (${gear.rarity} ${gear.slot}) → ${tied.joinToString(" · ")} (효과 키워드 기준 동률)"
            summary = "역할·효과 키워드상 ${tied.joinToString(" · ")}에게 맞지만 우열은 없어. 빈 슬롯·부족한 역할을 보고 골라줘."
        } else {
            headline = "$resolved (${gear.rarity} ${gear.slot}) → 누구에게 줄지 판정 보류"
            summary = if (party.isEmpty()) "파티를 먼저 골라줘 (체크 탭)."
            else "내 파티 역할·효과 키워드로 뚜렷한 우위가 없어 (미확인). 길잡이 추천: " +
                (if (userNames.isEmpty()) "없음" else userNames.take(5).joinToString(", "))
        }
        return GearAdvice(
            found = resolved, gear = gear, party = party, ranking = ranking, pick = pick,
            guideUsers = userNames, headline = headline, summary = summary, lines = lines
        )
    }

    // ------------------------------------------------------------ 이벤트 DB

    private fun eventId(ev: GuideEvent) = "${ev.area}|${ev.name}"

    private fun shortChoice(choice: String): String {
        val m = Regex("\\[([^\\]]+)\\]").find(choice)
        if (m != null) return "[" + m.groupValues[1].trim() + "]"
        val trimmed = choice.trim()
        return if (trimmed.isEmpty()) "선택" else trimmed.take(20)
    }

    private fun choiceBrackets(choice: String): List<String> =
        Regex("\\[([^\\]]+)\\]").findAll(choice).map { it.groupValues[1].trim() }
            .filter { it.isNotEmpty() }.toList()

    private fun optionAdvice(step: GuideStep, party: List<String>, data: GameData): EventOption {
        val adv = gearAdvice(step.item, party, data)
        val gear = adv.gear
        val pick = adv.pick
        val direct = pick != null && pick.guideRecommended
        var fit = pick?.fit ?: 0.0
        val effectScore = if (gear != null) {
            Matching.scoreEffectText(gear.effect)?.first ?: 0.0
        } else 0.0
        var score = if (direct) 60.0 + 20.0 * minOf(adv.guideUsers.size, 3) else 0.0
        score += maxOf(0.0, fit) * 0.6 + (RARITY_SCORE[step.rarity] ?: 0.0) + effectScore * 0.25
        val note: String
        if (pick != null) {
            note = if (direct) "${pick.name} 추천!"
            else if (fit > 0) "${pick.name}에게 맞는 효과 (키워드 기준)"
            else "파티 추천 근거 없음"
        } else if (party.isEmpty()) {
            note = "파티를 먼저 골라줘"
        } else if (adv.ranking.isNotEmpty() && adv.ranking[0].fit > 0) {
            val bestFit = adv.ranking[0].fit
            val tied = adv.ranking.filter { it.fit == bestFit }.map { it.name }
            fit = bestFit
            note = "${tied.joinToString(" · ")}에게 맞는 효과 (키워드 기준 동률)"
        } else {
            note = "추천 근거 없음"
        }
        return EventOption(
            stage = step.stage, choice = step.choice, shortChoice = shortChoice(step.choice),
            item = step.item, rarity = step.rarity, slot = step.slot, effect = step.effect,
            gearAdvice = adv, partyNote = note, direct = direct, fit = fit, score = round1(score)
        )
    }

    private fun stageNumber(stage: String): Int =
        Regex("(\\d+)").find(stage)?.groupValues?.get(1)?.toIntOrNull() ?: 999

    fun eventAdvice(event: GuideEvent, party: List<String>, data: GameData): EventAdvice {
        val byStage = LinkedHashMap<String, ArrayList<EventOption>>()
        val order = ArrayList<String>()
        for (step in event.steps) {
            val key = step.stage.ifEmpty { "?" }
            if (key !in byStage) { byStage[key] = ArrayList(); order.add(key) }
            byStage[key]!!.add(optionAdvice(step, party, data))
        }
        order.sortWith(compareBy<String> { if (it == "?") 999 else stageNumber(it) }.thenBy { it })

        val stages = ArrayList<EventStage>()
        val headParts = ArrayList<String>()
        for (key in order) {
            val options = byStage[key]!!
            options.sortWith(compareByDescending<EventOption> { it.score }.thenBy { it.choice })
            val top = options[0]
            val tied = options.size > 1 && options[1].score == top.score
            val pick = if (tied || top.score <= 0.0) null else top
            val stageLabel = if (key != "?") "${key}단계" else "단계 정보 없음"
            stages.add(EventStage(stage = key, label = stageLabel, options = options, pick = pick))
            for (opt in options) {
                if (opt.direct && opt.partyNote.isNotEmpty()) {
                    headParts.add("$stageLabel ${opt.shortChoice} → ${opt.item}(${opt.rarity}) → ${opt.partyNote}")
                }
            }
            if (pick != null && !pick.direct && pick.partyNote.isNotEmpty()) {
                headParts.add("$stageLabel ${pick.shortChoice} → ${pick.item}(${pick.rarity}) → ${pick.partyNote}")
            }
        }
        val title = "${event.name} (${event.area})"
        val headline = if (headParts.isNotEmpty()) {
            var h = "${event.name} ${headParts[0]}"
            if (headParts.size > 1) h += " 외 ${headParts.size - 1}개 보상"
            h
        } else {
            "$title — 이벤트 보상 " + stages.sumOf { it.options.size } + "개"
        }
        val lines = ArrayList<String>()
        lines.add("[${event.name}] ${event.area} · CZN 길잡이 이벤트 보상 DB")
        if (event.name == "이벤트 정보 없음") {
            lines.add("이 이벤트는 획득 방법·선택지 정보가 아직 사이트에 없어.")
        }
        for (st in stages) {
            lines.add("")
            lines.add("· ${st.label}")
            for (opt in st.options) {
                val pickMark = if (st.pick === opt) "★ " else "  "
                lines.add("$pickMark${opt.shortChoice} → ${opt.item} (${opt.rarity} ${opt.slot}) → ${opt.partyNote}")
                lines.add("     선택지: " + opt.choice.ifEmpty { "선택지 정보 없음" })
                lines.add("     효과: " + opt.effect.replace("\n", " / "))
                val us = opt.gearAdvice.guideUsers
                if (us.isNotEmpty()) {
                    val more = if (us.size > 5) " 외 ${us.size - 5}명" else ""
                    lines.add("     길잡이 추천 캐릭터: ${us.take(5).joinToString(", ")}$more")
                }
            }
            if (st.pick == null && st.options.size > 1) {
                val topScore = st.options[0].score
                val tied = st.options.filter { it.score == topScore }
                if (tied.size > 1 && topScore > 0.0) {
                    lines.add("  → ${tied.joinToString(" / ") { it.shortChoice }} 점수가 같아 동률이야. 위 추천 보상 중 빈 슬롯·부족한 역할을 보고 골라줘.")
                } else {
                    lines.add("  → 1순위 판정 보류 (효과 점수가 전부 낮음)")
                }
            }
        }
        return EventAdvice(
            id = eventId(event), name = event.name, area = event.area, stages = stages,
            headline = headline, lines = lines, party = party
        )
    }

    fun findEvents(text: String, data: GameData): List<Pair<GuideEvent, String>> {
        if (text.trim().isEmpty()) return emptyList()
        val hits = ArrayList<Pair<GuideEvent, String>>()
        val seen = HashSet<String>()
        fun add(ev: GuideEvent, how: String) {
            val id = eventId(ev)
            if (seen.add(id)) hits.add(Pair(ev, how))
        }
        // v1.1.2: 이벤트 이름은 대부분 8자 이하라 1글자만 달라도 다른 이벤트로 오인된다
        // (실제 화면 `성서의 감시자` → DB `금서의 감시자` 오매칭). 오인식 매칭은
        // 8자 이상 이름에서 1글자 차이·유사도 0.9 이상일 때만 받고, 화면이
        // `이벤트 [다른 이름]`으로 DB에 없는 다른 이벤트를 가리키면 퍼지 매칭을 버린다.
        val names = data.guideEvents.map { it.name }.filter { it.isNotEmpty() }
        val eventRefs = EVENT_REF_RE.findAll(text).map { Matching.normalize(it.groupValues[1]) }.toSet()
        for (m in Matching.matchNames(text, names)) {
            val nn = Matching.normalize(m.name)
            if (!m.exact) {
                val dist = Matching.editDistance(m.matched, nn, 2)
                if (nn.length < 8 || dist > 1 || (1.0 - dist.toDouble() / nn.length) < 0.9) continue
                if (eventRefs.isNotEmpty() && nn !in eventRefs) continue
            }
            for (ev in data.guideEvents) if (ev.name == m.name) add(ev, "이벤트 이름 '${m.name}'")
        }
        for (gear in findGearNames(text, data, fuzzy = false)) {
            for (ev in data.guideEvents) {
                if (ev.steps.any { it.item == gear }) add(ev, "보상 장비 '$gear'")
            }
        }
        val normText = Matching.normalize(text)
        for (ev in data.guideEvents) {
            var foundHit = false
            for (step in ev.steps) {
                for (ph in choiceBrackets(step.choice)) {
                    val key = Matching.normalize(ph)
                    if (key.length >= 4 && normText.contains(key)) { foundHit = true; break }
                }
                if (foundHit) {
                    add(ev, "선택지 '${shortChoice(step.choice)}'")
                    break
                }
            }
        }
        if (hits.isEmpty()) {
            for (ev in data.guideEvents) {
                if (ev.area.isNotEmpty() && normText.contains(Matching.normalize(ev.area))) {
                    add(ev, "지역 '${ev.area}'")
                }
            }
        }
        return hits
    }

    fun eventAdviceFromText(text: String, party: List<String>, data: GameData): EventAdvice? {
        val hits = findEvents(text, data)
        if (hits.isEmpty()) return null
        var advices = hits.map { eventAdvice(it.first, party, data) }
        val reasons = hits.map { it.second }
        if (advices.size == 1) return advices[0].copy(matchedBy = reasons[0])
        val nameHits = hits.filter { it.second.startsWith("이벤트 이름") }
        if (nameHits.isNotEmpty()) advices = nameHits.map { eventAdvice(it.first, party, data) }
        val lines = ArrayList<String>()
        for ((i, adv) in advices.withIndex()) {
            if (i > 0) { lines.add(""); lines.add("―".repeat(18)) }
            lines.addAll(adv.lines)
        }
        val first = advices[0]
        val headline = first.headline + if (advices.size > 1) " 외 ${advices.size - 1}개 이벤트" else ""
        return first.copy(
            headline = headline, lines = lines, events = advices, matchedBy = reasons[0]
        )
    }

    // ------------------------------------------------------------ 이벤트 DB에 없는 이벤트 (v1.1.2)

    private val EVENT_REF_RE = Regex("이벤트\\s*\\[([^\\]]+)\\]")

    // 이벤트 선택지 화면임을 알려 주는 문구. DB에 없는 이벤트도 화면 문구만으로 비교한다.
    private val EVENT_SCREEN_RE = Regex(
        "이벤트\\s*\\[|이벤트\\s*발생|선택\\s*카드\\s*1장\\s*(?:번뜩임|복제|제거)|" +
            "무작위\\s*전투원\\s*1회\\s*번뜩임|장비\\s*\\[[^\\]]+\\]\\s*획득|체력\\s*\\d+\\s*%\\s*감소"
    )
    private val CHOICE_TITLE_EFFECT_WORDS = listOf(
        "획득", "증가", "감소", "피해", "치유", "실드", "드로우", "비용", "발동",
        "대상", "아군", "자신의", "선택", "무작위", "장비", "이벤트", "체력",
        "번뜩임", "카드", "스트레스", "크레딧", "소멸", "부여", "회복", "생성", "발생"
    )

    private fun isEffectLine(line: String): Boolean =
        Matching.scoreEffectText(line) != null

    /** 이벤트 선택지 제목 줄인가 — 짧은 한글 구, 효과·비용 문구가 아닌 줄. */
    private fun isChoiceTitle(line: String): Boolean {
        val stripped = line.trim()
        val norm = Matching.normalize(stripped)
        if (norm.length < 2 || norm.length > 12) return false
        if (!Regex("[가-힣][가-힣\\s]+").matches(stripped)) return false
        if (stripped.endsWith(".") || stripped.endsWith("。")) return false
        if (CHOICE_TITLE_EFFECT_WORDS.any { it in stripped }) return false
        if (isEffectLine(stripped)) return false
        return true
    }

    private data class ChoiceBlock(val title: String, val effectLines: List<String>)

    /** 이벤트 화면의 선택지 블록 — 줄 순서 기준. */
    private fun choiceBlocks(text: String): List<ChoiceBlock> {
        val cleaned = text.split("\n").map { it.trim() }
            .filter { it.isNotEmpty() && it != Matching.CHOICE_SEPARATOR }
        val blocks = ArrayList<ChoiceBlock>()
        var currentTitle: String? = null
        var currentEffects = ArrayList<String>()
        fun flush() {
            if (currentTitle != null && currentEffects.isNotEmpty()) {
                blocks.add(ChoiceBlock(currentTitle!!, currentEffects))
            }
            currentTitle = null
            currentEffects = ArrayList()
        }
        for ((i, line) in cleaned.withIndex()) {
            if (isChoiceTitle(line)) {
                val nxt = if (i + 1 < cleaned.size) cleaned[i + 1] else ""
                if (nxt.isNotEmpty() && isEffectLine(nxt)) {
                    flush()
                    currentTitle = line
                    currentEffects = ArrayList()
                    continue
                }
            }
            if (currentTitle != null) currentEffects.add(line)
        }
        flush()
        return blocks
    }

    fun looksLikeEventScreen(text: String): Boolean = EVENT_SCREEN_RE.containsMatchIn(text)

    /** 이벤트 DB에 없는 이벤트 화면이면 화면 선택지 문구만으로 비교한 조언. */
    fun unknownEventAdvice(text: String, party: List<String>, data: GameData): UnknownEventAdvice? {
        if (!EVENT_SCREEN_RE.containsMatchIn(text)) return null
        val blocks = choiceBlocks(text)
        if (blocks.size < 2) return null
        val p = party.filter { it in data.jobOf }.distinct().take(3)
        val options = ArrayList<UnknownEventOption>()
        val total = blocks.size
        for ((i, b) in blocks.withIndex()) {
            val effectText = b.effectLines.joinToString("\n")
            val body = b.title + "\n" + effectText
            val scored = Matching.scoreEffectText(body)
            val base = scored?.first ?: 0.0
            val reasons = ArrayList<String>()
            scored?.second?.let { reasons.addAll(it) }
            val (bonus, partyReasons) = Roles.partyRoleBonus(data, body, p)
            reasons.addAll(partyReasons)
            val pos = Matching.positionLabel(i, total, body)
            options.add(
                UnknownEventOption(
                    index = i, title = b.title, position = pos,
                    name = "$pos · ${b.title}",
                    shortChoice = pos.split(" ")[0] + " " + b.title,
                    effect = effectText.replace("\n", " / "),
                    score = round1(base + bonus), baseScore = round1(base), partyBonus = bonus,
                    reasons = reasons
                )
            )
        }
        val ranked = options.sortedWith(compareByDescending<UnknownEventOption> { it.score }.thenBy { it.index })
        val top = ranked[0]
        val tied = ranked.size > 1 && ranked[1].score == top.score
        val pick = if (tied || top.score <= 0.0) null else top
        val lines = ArrayList<String>()
        lines.add("[이벤트 DB에 없는 이벤트] 이 화면은 CZN 길잡이 이벤트 DB에 없어. 이벤트 보상·이름은 지어내지 않고, 화면에 적힌 선택지 문구만으로 비교했어.")
        lines.add("")
        for ((rankI, c) in ranked.withIndex()) {
            val mark = if (pick === c) "★ 1순위 " else "${rankI + 1}. "
            lines.add("$mark${c.name} (점수 ${fmt(c.score)})")
            lines.add("     선택지 문구: ${c.effect}")
            for (r in c.reasons) lines.add("     - $r")
        }
        lines.add("")
        lines.add("※ 등급·이벤트 데이터가 없는 화면이라 효과 문구 기준 비교야. 절대값이 아니야.")
        val headline: String
        val summary: String
        if (pick != null) {
            headline = "이벤트 DB에 없는 이벤트 · ${pick.shortChoice} 추천"
            summary = if (pick.reasons.isNotEmpty()) pick.reasons.take(2).joinToString(" · ") else "효과 문구 기준 비교"
        } else if (tied) {
            val names = ranked.filter { it.score == top.score }.joinToString(", ") { it.name }
            headline = "이벤트 DB에 없는 이벤트 — 1순위 동률"
            summary = "$names 점수가 같아 파티·체력 상황을 보고 골라줘."
        } else {
            headline = "이벤트 DB에 없는 이벤트 — 1순위 판정 보류 (미확인)"
            summary = "선택지 문구 점수가 전부 낮거나 비용이라 권할 수 없어."
        }
        return UnknownEventAdvice(
            options = ranked, pick = pick, headline = headline, summary = summary,
            lines = lines, party = p
        )
    }

    // ------------------------------------------------------------ 번뜩임 매칭

    data class CardEntry(val owner: String, val card: GuideCard)

    private fun cardIndex(data: GameData): Map<String, CardEntry> {
        val out = LinkedHashMap<String, CardEntry>()
        for ((owner, cards) in data.guideCards) for (c in cards) {
            if (c.name.isNotEmpty()) out[c.name] = CardEntry(owner, c)
        }
        return out
    }

    private fun compatMap(data: GameData, index: Map<String, CardEntry>): Map<String, String> {
        val compat = HashMap<String, String>()
        for (t in index.keys) compat[Matching.normalize(t)] = t
        for ((alias, canon) in data.cardAliases) {
            if (index.containsKey(canon)) compat.putIfAbsent(Matching.normalize(alias), canon)
            if (index.containsKey(alias)) compat.putIfAbsent(Matching.normalize(canon), alias)
        }
        return compat
    }

    private fun allCardTitles(data: GameData, index: Map<String, CardEntry>): List<String> {
        val titles = ArrayList<String>()
        titles.addAll(index.keys)
        for (old in data.cardInfo.keys) if (old !in index) titles.add(old)
        for (alias in data.cardAliases.keys) if (alias !in titles) titles.add(alias)
        return titles
    }

    private fun canonicalCardTitle(name: String, index: Map<String, CardEntry>, compat: Map<String, String>): String =
        if (index.containsKey(name)) name else compat[Matching.normalize(name)] ?: name

    data class Variant(
        val n: Int,
        val label: String,
        val cost: String,
        val type: String,
        val tags: List<String>,
        val effect: String
    )

    private fun cardVariants(card: GuideCard): List<Variant> {
        val out = ArrayList<Variant>()
        out.add(Variant(0, "기본형", card.cost, card.type, card.tags, card.effect))
        for (ep in card.epiphanies) {
            out.add(Variant(ep.n, "번뜩임 ${ep.n}", ep.cost, ep.type, ep.tags, ep.effect))
        }
        return out
    }

    private fun canonicalSegment(name: String, v: Variant): String {
        val parts = ArrayList<String>()
        parts.add(v.cost)
        parts.add(name)
        parts.add(v.type)
        if (v.tags.isNotEmpty()) parts.add(v.tags.joinToString(" / "))
        parts.add(v.effect)
        return parts.filter { it.isNotEmpty() }.joinToString("\n")
    }

    private fun variantText(v: Variant): String =
        "${v.type} ${v.tags.joinToString(" ")} ${v.effect}"

    private fun lineSkeleton(line: String): String =
        Regex("\\d+").replace(Matching.normalize(line), "#")

    /** 실제 번뜩임 문구로 보정하되, OCR이 읽은 비용/추가 문구는 남긴다. */
    private fun mergeCanonical(name: String, v: Variant, segment: String): Pair<String, List<String>> {
        var canonical = canonicalSegment(name, v)
        val lines = segment.split("\n").map { it.trim() }.filter { it.isNotEmpty() }
        val ocrCost = lines.firstOrNull { Regex("[0-9Xx]+").matches(it) }
        if (ocrCost != null) {
            val parts = canonical.split("\n", limit = 2)
            canonical = ocrCost + if (parts.size > 1) "\n" + parts[1] else ""
        }
        val canonNorm = Matching.normalize(canonical)
        val canonBigrams = bigrams(canonical)
        val canonSkeletons = canonical.split("\n").map { lineSkeleton(it) }.toSet()
        val extras = ArrayList<String>()
        for (ln in lines) {
            val lnNorm = Matching.normalize(ln)
            if (lnNorm.length < 3) continue
            if (canonNorm.contains(lnNorm)) continue
            if (lineSkeleton(ln) in canonSkeletons) continue
            val lb = bigrams(ln)
            if (lb.isNotEmpty() && lb.count { it in canonBigrams }.toDouble() / lb.size >= 0.55) continue
            extras.add(ln)
        }
        if (extras.isNotEmpty()) canonical = canonical + "\n" + extras.joinToString("\n")
        return Pair(canonical, extras)
    }

    data class VariantMatch(
        val guideTitle: String,
        val owner: String,
        val variant: Variant,
        val similarity: Double,
        val matchedByName: Boolean
    )

    /** 선택지 한 칸(OCR)에 가장 맞는 고유 카드 번뜩임 변형을 찾는다. */
    fun matchEpiphanyVariant(segment: String, data: GameData, cardTitle: String? = null): VariantMatch? {
        val segNorm = Matching.normalize(segment)
        if (segNorm.isEmpty()) return null
        val index = cardIndex(data)
        val compat = compatMap(data, index)
        val candidates = ArrayList<String>()
        if (cardTitle != null && index.containsKey(cardTitle)) {
            candidates.add(cardTitle)
        } else {
            for (m in Matching.matchNames(segment, allCardTitles(data, index))) {
                val t = canonicalCardTitle(m.name, index, compat)
                if (index.containsKey(t) && t !in candidates) candidates.add(t)
            }
            if (candidates.isEmpty()) {
                var bestTitle: String? = null
                var bestSim = 0.0
                for ((title, entry) in index) {
                    for (v in cardVariants(entry.card)) {
                        val sim = textSimilarity(segNorm, Matching.normalize(variantText(v)))
                        if (sim > bestSim) { bestTitle = title; bestSim = sim }
                    }
                }
                if (bestTitle != null && bestSim >= 0.62) candidates.add(bestTitle)
            }
        }
        var best: VariantMatch? = null
        for (title in candidates) {
            val entry = index[title] ?: continue
            for (v in cardVariants(entry.card)) {
                var sim = textSimilarity(segNorm, Matching.normalize(variantText(v)))
                if (segNorm.contains(Matching.normalize(title))) sim = minOf(1.0, sim + 0.08)
                if (best == null || sim > best!!.similarity) {
                    best = VariantMatch(
                        title, entry.owner, v, sim, segNorm.contains(Matching.normalize(title))
                    )
                }
            }
        }
        if (best == null || best!!.similarity < 0.42) return null
        return best
    }

    private fun epiphanyChoice(
        segment: String, index: Int, total: Int, party: List<String>, data: GameData
    ): EpiphanyChoice {
        val match = matchEpiphanyVariant(segment, data)
        var corrected: String? = null
        var cardTitle: String? = null
        var owner: String? = null
        var variantLabel: String? = null
        var sim = 0.0
        var textForScore = segment
        if (match != null) {
            cardTitle = match.guideTitle
            owner = match.owner
            variantLabel = match.variant.label
            sim = match.similarity
            if (sim >= 0.5) {
                val merged = mergeCanonical(match.guideTitle, match.variant, segment)
                textForScore = merged.first
                corrected = match.variant.effect
                if (merged.second.isNotEmpty()) corrected += "\n" + merged.second.joinToString("\n")
            }
        }
        val scored = Matching.scoreEffectText(textForScore)
        val baseScore = scored?.first ?: 0.0
        val baseReasons = scored?.second ?: emptyList()
        val (bonus, partyReasons) = Roles.partyRoleBonus(data, textForScore, party)
        val pos = Matching.positionLabel(index, total, segment)
        var name = if (cardTitle != null) {
            var n = "$pos · $cardTitle"
            if (variantLabel != null && sim >= 0.5) n += " ($variantLabel)"
            n
        } else Matching.segmentName(segment, index, total)
        val reasons = ArrayList<String>()
        if (match != null) {
            if (sim >= 0.5) {
                reasons.add("실제 문구 매칭 ${Math.round(sim * 100)}% ($owner·$cardTitle $variantLabel)")
            } else {
                reasons.add("비슷한 카드 추정 ${Math.round(sim * 100)}% ($cardTitle $variantLabel) — 문구 보정 보류")
            }
        }
        reasons.addAll(baseReasons)
        reasons.addAll(partyReasons)
        if (corrected != null) reasons.add("OCR 문구를 실제 효과 문구로 보정")
        return EpiphanyChoice(
            index = index, position = pos, name = name, card = cardTitle, owner = owner,
            variant = variantLabel, similarity = sim, corrected = corrected != null,
            correctedEffect = corrected ?: "", ocrEffect = segment,
            score = round1(baseScore + bonus), baseScore = round1(baseScore), partyBonus = bonus,
            reasons = reasons, exact = sim >= 0.5, known = match != null
        )
    }

    fun epiphanyAdvice(text: String, party: List<String>, data: GameData): EpiphanyAdvice? {
        val segments = Matching.splitChoiceSegments(text)
        if (segments.size < 2) return null
        val choices = ArrayList<EpiphanyChoice>()
        for ((i, seg) in segments.withIndex()) {
            val ch = epiphanyChoice(seg, i, segments.size, party, data)
            if (ch.known) choices.add(ch)
        }
        val strong = choices.filter { it.similarity >= 0.5 }
        if (strong.size < 2) return null
        if (choices.size < segments.size) {
            for ((i, seg) in segments.withIndex()) {
                if (choices.any { it.index == i }) continue
                choices.add(epiphanyChoice(seg, i, segments.size, party, data))
            }
        }
        choices.sortBy { it.index }
        val ranked = choices.sortedWith(compareByDescending<EpiphanyChoice> { it.score }.thenBy { it.index })
        val top = ranked[0]
        val tied = ranked.size > 1 && ranked[1].score == top.score
        val pick = if (tied || top.score <= 0.0) null else top
        val lines = ArrayList<String>()
        var header = "[번뜩임 3선택] CZN 길잡이 실제 효과 문구와 비교해 보정했어."
        if (party.isNotEmpty()) header += " 내 파티: ${party.joinToString(" · ")}"
        lines.add(header)
        lines.add("")
        for (c in ranked) {
            val mark = if (pick === c) "★ 1순위 " else "- "
            var detail = " (점수 ${fmt(c.score)}"
            if (party.isNotEmpty()) detail += ", 기본 ${fmt(c.baseScore)} + 파티 ${fmt(c.partyBonus)}"
            detail += ")"
            lines.add("$mark${c.name}$detail")
            for (r in c.reasons) lines.add("    · $r")
            if (c.corrected) lines.add("    실제 효과: " + c.correctedEffect.replace("\n", " / "))
        }
        lines.add("")
        val headline: String
        val summary: String
        if (pick != null) {
            headline = "1순위 · ${pick.name}"
            summary = pick.reasons.take(2).joinToString(" · ")
        } else if (tied) {
            headline = "1순위 동률 — " + ranked.filter { it.score == top.score }.joinToString(", ") { it.name }
            summary = "점수가 같아 파티·빈 슬롯과 AP를 보고 골라줘."
        } else {
            headline = "1순위 판정 불가 (미확인)"
            summary = "효과 문구로 비교했지만 전부 페널티·조건부라 권할 수 없어."
        }
        lines.add("※ 길잡이 사이트에 번뜩임 BEST 순위는 없어. 실제 효과 문구 + 기본 점수 규칙 + 내 파티 역할 보정으로 계산한 추천이야.")
        return EpiphanyAdvice(
            choices = choices, ranked = ranked, pick = pick, headline = headline,
            summary = summary, lines = lines, party = party
        )
    }

    private fun fmt(v: Double): String =
        if (v == Math.floor(v) && !v.isInfinite()) v.toLong().toString() else v.toString()

    // ------------------------------------------------------------ 통합 조언

    fun advise(
        text: String,
        data: GameData,
        party: List<String> = emptyList(),
        owned: Set<String> = emptySet(),
        targets: Set<String> = emptySet()
    ): Advice {
        val p = party.filter { it in data.jobOf }.distinct().take(3)
        val rank = Matching.rankChoices(text, data, owned, targets, p)
        // v1.1.2: 카드 제거·복제 화면 자동 인식.
        //  - 헤더가 분명한 화면(`제거할 카드` / `복제할 카드`)은 번뜩임·이벤트·장비보다 우선한다.
        //    (카드 그리드 화면은 ` / ` 같은 글자 때문에 번뜩임 3선택으로 오인되기 쉽다.)
        //  - 사건 선택지에도 나오는 약한 표현(`1장 제거`·`정화를 요구`·`1장 복제`)은
        //    번뜩임·이벤트·장비·DB밖 이벤트 화면이 하나도 없을 때만 제거·복제 화면으로 본다.
        val screen = RemovalCopy.screenDetection(text)
        val strongScreen = screen == "copy" || screen == "removal"
        val epiphany = if (strongScreen) null else epiphanyAdvice(text, p, data)
        val event = eventAdviceFromText(text, p, data)
        val gearNames = findGearNames(text, data)
        var gear: GearAdvice? = null
        if (gearNames.isNotEmpty()) {
            val main = gearNames.maxByOrNull { it.length }!!
            gear = gearAdvice(main, p, data).copy(others = gearNames.filter { it != main })
        }

        var removal: RemovalCopy.RemovalAdvice? = null
        var copy: RemovalCopy.CopyAdvice? = null
        var eventUnknown: UnknownEventAdvice? = null
        // 이벤트 이름 퍼지 매칭을 막았으므로, DB에 없는 이벤트 화면은 선택지 문구로 비교한다.
        if (epiphany == null && event == null && screen != "copy" && screen != "removal") {
            eventUnknown = unknownEventAdvice(text, p, data)
        }
        if (epiphany == null) {
            val eventOrGear = event != null || gear != null || eventUnknown != null
            if (screen == "copy" || (screen == "copy_weak" && !eventOrGear)) {
                copy = RemovalCopy.copyAdvice(text, p, data)
            }
            if (screen == "removal" || (screen == "removal_weak" && !eventOrGear)) {
                removal = RemovalCopy.removalAdvice(text, p, data)
            }
        }

        val lines = ArrayList<String>()
        val primary: String
        val headline: String
        val summary: String
        // 이벤트 이름·선택지 없이 보상 '장비 이름'만 잡힌 경우엔 장비(누구 줄지)가 우선이다.
        val eventPrimary = event != null && !(gear != null && event.matchedBy.startsWith("보상 장비"))
        when {
            copy != null -> {
                primary = "copy"
                headline = copy.headline
                summary = copy.summary
            }
            removal != null -> {
                primary = "removal"
                headline = removal.headline
                summary = removal.summary
            }
            epiphany != null -> {
                primary = "epiphany"
                headline = epiphany.headline
                summary = epiphany.summary
            }
            eventPrimary -> {
                primary = "event"
                val ev = event!!
                headline = ev.headline
                val st = ev.stages.firstOrNull()
                summary = if (st != null && st.options.isNotEmpty()) {
                    val top = st.pick ?: st.options[0]
                    "${top.shortChoice} → ${top.item}(${top.rarity}) → ${top.partyNote}"
                } else "이벤트 보상 정보"
            }
            gear != null -> {
                primary = "gear"
                headline = gear.headline
                summary = gear.summary
            }
            event != null -> {
                primary = "event"
                headline = event.headline
                summary = "이벤트 보상 정보"
            }
            eventUnknown != null -> {
                primary = "event_unknown"
                headline = eventUnknown.headline
                summary = eventUnknown.summary
            }
            rank.pick != null -> {
                primary = "rank"
                headline = "1순위: ${rank.pick!!.name} (${rank.pick!!.kind})"
                summary = rank.pick!!.reasons.firstOrNull() ?: rank.note
            }
            else -> {
                primary = "none"
                headline = "1순위 판정 불가 (미확인)"
                summary = rank.note
            }
        }

        when (primary) {
            "copy" -> lines.addAll(copy!!.lines)
            "removal" -> lines.addAll(removal!!.lines)
            "epiphany" -> lines.addAll(epiphany!!.lines)
            "event" -> lines.addAll(event!!.lines)
            "gear" -> lines.addAll(gear!!.lines)
            "event_unknown" -> lines.addAll(eventUnknown!!.lines)
        }
        if (primary in listOf("copy", "removal", "epiphany", "event", "gear", "event_unknown")) lines.add("")
        if (copy != null && primary != "copy") { lines.addAll(copy.lines); lines.add("") }
        if (removal != null && primary != "removal") { lines.addAll(removal.lines); lines.add("") }
        if (epiphany != null && primary != "epiphany") { lines.addAll(epiphany.lines); lines.add("") }
        if (event != null && primary != "event") { lines.addAll(event.lines); lines.add("") }
        if (gear != null && primary != "gear") { lines.addAll(gear.lines); lines.add("") }
        if (eventUnknown != null && primary != "event_unknown") { lines.addAll(eventUnknown.lines); lines.add("") }

        if (primary == "rank" || primary == "none") {
            lines.add("[선택지 순위]")
            lines.add(rank.note)
            for ((i, choice) in rank.choices.withIndex()) {
                val mark = if (rank.pick === choice) "★ " else "${i + 1}. "
                lines.add("$mark${choice.name} (${choice.kind}, 점수 ${choice.score})")
                for (reason in choice.reasons) lines.add("   - $reason")
            }
        } else if (rank.choices.isNotEmpty() && primary != "event_unknown") {
            lines.add("[선택지 문구 기본 비교 (참고)]")
            for ((i, choice) in rank.choices.withIndex()) {
                lines.add("${i + 1}. ${choice.name} (${choice.kind}, 점수 ${choice.score})")
            }
        }
        return Advice(primary, headline, summary, lines, rank, epiphany, event, gear, p,
            removal = removal, copy = copy, eventUnknown = eventUnknown, screen = screen)
    }

    // ------------------------------------------------------------ 빠른 검색

    fun searchEvents(query: String, party: List<String>, data: GameData, limit: Int = 8): List<EventAdvice> {
        val q = query.trim()
        val qn = Matching.normalize(q)
        if (qn.isEmpty()) return emptyList()
        val nameHits = ArrayList<GuideEvent>()
        val otherHits = ArrayList<GuideEvent>()
        for (ev in data.guideEvents) {
            if (qn in Matching.normalize(ev.name)) { nameHits.add(ev); continue }
            val areaHit = qn in Matching.normalize(ev.area)
            val stepHit = ev.steps.any {
                qn in Matching.normalize(it.choice) || qn in Matching.normalize(it.item) ||
                    qn in Matching.normalize(it.effect)
            }
            if (areaHit || stepHit) otherHits.add(ev)
        }
        if (nameHits.isEmpty()) {
            for (m in Matching.matchNames(q, data.guideEvents.map { it.name }.filter { it.isNotEmpty() })) {
                for (ev in data.guideEvents) if (ev.name == m.name && ev !in nameHits) nameHits.add(ev)
            }
        }
        val ordered = ArrayList<GuideEvent>()
        ordered.addAll(nameHits)
        for (e in otherHits) if (e !in ordered) ordered.add(e)
        return ordered.take(limit).map { eventAdvice(it, party, data) }
    }

    fun searchGears(query: String, party: List<String>, data: GameData, limit: Int = 8): List<GearAdvice> {
        val q = query.trim()
        val qn = Matching.normalize(q)
        if (qn.isEmpty()) return emptyList()
        val exact = ArrayList<String>()
        val partial = ArrayList<String>()
        val effectHits = ArrayList<String>()
        for ((gname, info) in data.guideEquipment) {
            val gn = Matching.normalize(gname)
            when {
                gn == qn -> exact.add(gname)
                qn in gn -> partial.add(gname)
                qn in Matching.normalize(info.effect) -> effectHits.add(gname)
            }
        }
        if (exact.isEmpty() && partial.isEmpty()) {
            for (m in Matching.matchNames(q, data.guideEquipment.keys.toList())) {
                if (m.name !in partial) partial.add(m.name)
            }
        }
        partial.sortBy { it.length }
        val ordered = ArrayList<String>()
        ordered.addAll(exact); ordered.addAll(partial); ordered.addAll(effectHits)
        return ordered.take(limit).map { gearAdvice(it, party, data) }
    }

    fun searchEpiphanies(query: String, party: List<String>, data: GameData, limit: Int = 6): List<SearchCard> {
        val q = query.trim()
        val qn = Matching.normalize(q)
        if (qn.isEmpty()) return emptyList()
        val index = cardIndex(data)
        val compat = compatMap(data, index)
        val titleHits = ArrayList<String>()
        for (t in index.keys) if (qn in Matching.normalize(t)) titleHits.add(t)
        if (titleHits.isEmpty()) {
            for (m in Matching.matchNames(q, allCardTitles(data, index))) {
                val t = canonicalCardTitle(m.name, index, compat)
                if (index.containsKey(t) && t !in titleHits) titleHits.add(t)
            }
        }
        val effectHits = ArrayList<String>()
        if (titleHits.size < limit) {
            for ((title, entry) in index) {
                if (title in titleHits) continue
                if (cardVariants(entry.card).any { qn in Matching.normalize(it.effect) }) effectHits.add(title)
            }
        }
        val ordered = ArrayList<String>()
        ordered.addAll(titleHits); ordered.addAll(effectHits)
        val out = ArrayList<SearchCard>()
        for (title in ordered.take(limit)) {
            val entry = index[title] ?: continue
            val card = entry.card
            val lines = ArrayList<String>()
            var head = "[$title] ${entry.owner} · ${card.type} · ${card.cost}코스트"
            if (card.mythic) head += " · 신화 전용"
            lines.add(head)
            lines.add("기본형: " + card.effect.replace("\n", " / "))
            for (ep in card.epiphanies) {
                val v = Variant(ep.n, "번뜩임 ${ep.n}", ep.cost, ep.type, ep.tags, ep.effect)
                val seg = canonicalSegment(title, v)
                val scored = Matching.scoreEffectText(seg)
                var scoreTxt = if (scored != null) " (기본 점수 ${fmt(scored.first)})" else ""
                val (bonus, partyReasons) = Roles.partyRoleBonus(data, seg, party)
                if (bonus != 0.0) scoreTxt += " · 파티 보정 +${fmt(bonus)}"
                var detail = "번뜩임 ${ep.n} (${ep.cost}코스트, ${ep.type}"
                if (ep.tags.isNotEmpty()) detail += ", ${ep.tags.joinToString(" / ")}"
                detail += "): " + ep.effect.replace("\n", " / ") + scoreTxt
                lines.add(detail)
                partyReasons.firstOrNull()?.let { lines.add("    · $it") }
            }
            out.add(SearchCard(title, entry.owner, lines))
        }
        return out
    }

    fun searchAll(query: String, party: List<String>, data: GameData): SearchResult {
        val q = query.trim()
        val p = party.filter { it in data.jobOf }.distinct().take(3)
        val lines = ArrayList<String>()
        lines.add("검색어: $q" + (if (p.isNotEmpty()) " · 내 파티: ${p.joinToString(" · ")}" else " · 내 파티 없음 (체크 탭에서 선택)"))
        lines.add("")
        val events = searchEvents(q, p, data)
        val gears = searchGears(q, p, data)
        val cards = searchEpiphanies(q, p, data)
        if (events.isEmpty() && gears.isEmpty() && cards.isEmpty()) {
            lines.add("이벤트·장비·번뜩임 어디에서도 찾지 못했어. 이름을 조금만 줄여서 다시 검색해줘.")
            return SearchResult(lines, events, gears, cards)
        }
        if (events.isNotEmpty()) {
            lines.add("=== 이벤트 ${events.size}개 ===")
            for (adv in events) { lines.addAll(adv.lines); lines.add("") }
        }
        if (gears.isNotEmpty()) {
            lines.add("=== 장비 ${gears.size}개 ===")
            for (adv in gears) { lines.addAll(adv.lines); lines.add("") }
        }
        if (cards.isNotEmpty()) {
            lines.add("=== 고유 카드·번뜩임 ${cards.size}개 ===")
            for (c in cards) { lines.addAll(c.lines); lines.add("") }
        }
        return SearchResult(lines, events, gears, cards)
    }

    fun eventsOverview(data: GameData): List<String> {
        val byArea = LinkedHashMap<String, ArrayList<String>>()
        for (ev in data.guideEvents) byArea.getOrPut(ev.area) { ArrayList() }.add(ev.name)
        val lines = ArrayList<String>()
        lines.add("CZN 길잡이 미확인 구역 이벤트 보상 DB — 이벤트 ${data.guideEvents.size}개 · ${byArea.size}개 지역")
        lines.add("이벤트 이름·보상 장비·선택지·효과로 검색할 수 있어.")
        lines.add("")
        for ((area, names) in byArea) {
            lines.add("[$area] ${names.size}개")
            lines.add("  " + names.joinToString(", "))
        }
        return lines
    }
}
