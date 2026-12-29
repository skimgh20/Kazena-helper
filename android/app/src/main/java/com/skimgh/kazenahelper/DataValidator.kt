package com.skimgh.kazenahelper

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.OffsetDateTime

/**
 * game_data.json 스키마 검사 (PC `kazena_helper/validation.py` 의 핵심 규칙을 그대로 옮김).
 * 통과하면 빈 목록, 문제가 있으면 사람이 읽을 수 있는 오류 문자열을 돌려준다.
 * 원격 동기화로 받은 데이터가 캐시에 들어가기 전에 이 검사를 통과해야 한다.
 */
object DataValidator {
    val REQUIRED_TOP = listOf(
        "schema_version", "data_date", "card_data_date", "data_source", "card_source",
        "job_role", "combatants_by_job", "unreleased", "tier", "tier_order", "notes",
        "combos", "party_presets", "special_pool", "special_rules", "reroll_verdict",
        "coupons", "pickups", "events", "card_aliases", "cards"
    )
    private val VERDICTS = setOf("정착", "정착 가능", "리세 고민")
    private const val ROAD2027MAP_UNTIL = "2026-12-31T23:59:59+09:00"
    private val COUNT_SUFFIX = Regex("\\s*[x×*]\\s*\\d+\\s*$")

    // 개수·길이 상한(원격 데이터 DoS 방어). 현재 데이터(전투원 42명, 최대 문자열 157자)보다
    // 훨씬 넉넉하게 잡아 정상 갱신은 막지 않는다.
    const val MAX_ITEMS = 500
    const val MAX_STRING_LENGTH = 2000
    const val MAX_LIST_ITEM_LENGTH = 1000
    const val MAX_ERRORS = 100

    private fun isStr(value: Any?): Boolean =
        value is String && value.isNotBlank() && value.length <= MAX_STRING_LENGTH

    private fun checkObjectSize(errors: MutableList<String>, where: String, value: JSONObject?) {
        if (value != null && value.length() > MAX_ITEMS) {
            errors.add("$where: 항목이 너무 많음 (${value.length()} > $MAX_ITEMS)")
        }
    }

    private fun checkArraySize(errors: MutableList<String>, where: String, value: JSONArray?) {
        if (value != null && value.length() > MAX_ITEMS) {
            errors.add("$where: 항목이 너무 많음 (${value.length()} > $MAX_ITEMS)")
        }
    }

    fun isIsoDate(value: Any?): Boolean {
        if (value !is String || value.length != 10) return false
        if (value[4] != '-' || value[7] != '-') return false
        return try {
            LocalDate.parse(value)
            true
        } catch (e: Exception) {
            false
        }
    }

    fun parseIsoDateTime(value: Any?): OffsetDateTime? {
        if (value !is String || value.isBlank()) return null
        return try {
            OffsetDateTime.parse(value)
        } catch (e: Exception) {
            null
        }
    }

    private fun checkStringList(errors: MutableList<String>, where: String, value: Any?, allowEmpty: Boolean = false): List<String> {
        if (value !is JSONArray) {
            errors.add("$where: 목록이어야 함")
            return emptyList()
        }
        if (!allowEmpty && value.length() == 0) errors.add("$where: 비어 있음")
        checkArraySize(errors, where, value)
        val out = ArrayList<String>()
        val seen = HashSet<String>()
        for (i in 0 until minOf(value.length(), MAX_ITEMS)) {
            val item = value.opt(i)
            if (item !is String || item.isBlank() || item.length > MAX_LIST_ITEM_LENGTH) {
                errors.add("$where: 빈 문자열이거나 문자열이 아니거나 너무 김")
                continue
            }
            if (!seen.add(item)) {
                errors.add("$where: 중복 항목 '$item'")
                continue
            }
            out.add(item)
        }
        return out
    }

    /** save_data 문구에서 복제/제거 추천 카드 이름을 뽑는다 (PC와 같은 해석 규칙). */
    fun parseSaveDataTags(saveData: String?): Pair<List<String>, List<String>> {
        val copy = ArrayList<String>()
        val remove = ArrayList<String>()
        if (saveData.isNullOrBlank()) return Pair(copy, remove)
        for (segment in saveData.split(" / ")) {
            if (!segment.contains(":")) continue
            val head = segment.substringBefore(":").trim()
            val body = segment.substringAfter(":")
            val target = when {
                head.startsWith("복제") -> copy
                head.startsWith("시작 카드 제거") || head.startsWith("그 밖의 제거") -> remove
                else -> continue
            }
            for (token in body.split("·")) {
                val name = COUNT_SUFFIX.replace(token, "").trim()
                if (name.isNotEmpty()) target.add(name)
            }
        }
        return Pair(copy, remove)
    }

    private fun optObject(payload: JSONObject, key: String): JSONObject? {
        val v = payload.opt(key)
        return v as? JSONObject
    }

    private fun optArray(payload: JSONObject, key: String): JSONArray? {
        val v = payload.opt(key)
        return v as? JSONArray
    }

    fun validate(payload: JSONObject): List<String> {
        val errors = ArrayList<String>()
        for (key in REQUIRED_TOP) if (!payload.has(key)) errors.add("필수 키 누락: $key")
        if (payload.opt("schema_version") != 1) errors.add("schema_version 은 1 이어야 함")
        for (key in listOf("data_date", "card_data_date")) {
            if (!isIsoDate(payload.opt(key))) errors.add("$key: YYYY-MM-DD 날짜가 아님 (${payload.opt(key)})")
        }
        for (key in listOf("data_source", "card_source")) {
            if (!isStr(payload.opt(key))) errors.add("$key: 비어 있음")
        }

        val jobRole = optObject(payload, "job_role")?.takeIf { it.length() > 0 } ?: run {
            errors.add("job_role: 비어 있거나 객체가 아님"); null
        }
        val byJob = optObject(payload, "combatants_by_job")?.takeIf { it.length() > 0 } ?: run {
            errors.add("combatants_by_job: 비어 있거나 객체가 아님"); null
        }
        val roster = ArrayList<String>()
        if (jobRole != null) {
            for (job in jobRole.keys()) {
                val role = jobRole.opt(job)
                if (!isStr(job) || !isStr(role)) errors.add("job_role: 빈 값 ($job)")
            }
        }
        if (byJob != null) {
            for (job in byJob.keys()) {
                if (jobRole != null && !jobRole.has(job)) errors.add("combatants_by_job: job_role에 없는 직업 '$job'")
                val names = checkStringList(errors, "combatants_by_job[$job]", byJob.opt(job))
                for (name in names) {
                    if (name in roster) errors.add("전투원 중복: '$name'")
                    roster.add(name)
                }
            }
        }
        if (jobRole != null && byJob != null) {
            for (job in jobRole.keys()) if (!byJob.has(job)) errors.add("combatants_by_job: 직업 '$job' 목록 누락")
        }
        val rosterSet = roster.toSet()
        if (roster.size > MAX_ITEMS) errors.add("전투원이 너무 많음 (${roster.size} > $MAX_ITEMS)")
        checkObjectSize(errors, "job_role", jobRole)
        checkObjectSize(errors, "combatants_by_job", byJob)

        checkStringList(errors, "unreleased", payload.opt("unreleased"), allowEmpty = true)

        val tier = optObject(payload, "tier") ?: run { errors.add("tier: 객체가 아님"); null }
        val tierOrder = optObject(payload, "tier_order")?.takeIf { it.length() > 0 } ?: run {
            errors.add("tier_order: 비어 있거나 객체가 아님"); null
        }
        if (tierOrder != null) {
            for (grade in tierOrder.keys()) {
                val rank = tierOrder.opt(grade)
                if (!isStr(grade) || rank !is Number) errors.add("tier_order: 잘못된 항목 '$grade': $rank")
            }
        }
        checkObjectSize(errors, "tier", tier)
        checkObjectSize(errors, "tier_order", tierOrder)
        if (tier != null) {
            for (name in tier.keys()) {
                val grade = tier.opt(name)
                if (name !in rosterSet) errors.add("tier: 로스터에 없는 전투원 '$name'")
                if (tierOrder != null && (grade !is String || !tierOrder.has(grade))) {
                    errors.add("tier: tier_order에 없는 등급 $name=$grade")
                }
            }
        }

        val notes = optObject(payload, "notes") ?: run { errors.add("notes: 객체가 아님"); null }
        checkObjectSize(errors, "notes", notes)
        if (notes != null) {
            for (name in notes.keys()) {
                if (name !in rosterSet) errors.add("notes: 로스터에 없는 전투원 '$name'")
                if (!isStr(notes.opt(name))) errors.add("notes[$name]: 빈 메모")
            }
        }

        val combos = optArray(payload, "combos")?.takeIf { it.length() > 0 } ?: run {
            errors.add("combos: 비어 있거나 목록이 아님"); null
        }
        val comboNames = HashSet<String>()
        if (combos != null) {
            checkArraySize(errors, "combos", combos)
            for (idx in 0 until minOf(combos.length(), MAX_ITEMS)) {
                val where = "combos[$idx]"
                val combo = combos.opt(idx) as? JSONObject
                if (combo == null) { errors.add("$where: 객체가 아님"); continue }
                val name = combo.opt("name")
                if (!isStr(name)) errors.add("$where: name 비어 있음")
                else if (!comboNames.add(name as String)) errors.add("$where: 조합 이름 중복 '$name'")
                val members = checkStringList(errors, "$where.members", combo.opt("members"))
                val alts = checkStringList(errors, "$where.alternatives", combo.opt("alternatives") ?: JSONArray(), allowEmpty = true)
                for (member in members + alts) if (member !in rosterSet) errors.add("$where: 로스터에 없는 전투원 '$member'")
                if (members.any { it in alts }) errors.add("$where: members와 alternatives가 겹침")
                val note = combo.opt("note")
                if (note != null && note != JSONObject.NULL && note !is String) errors.add("$where.note: 문자열이 아님")
            }
        }

        val presets = optArray(payload, "party_presets") ?: run { errors.add("party_presets: 목록이 아님"); null }
        val presetNames = HashSet<String>()
        if (presets != null) {
            checkArraySize(errors, "presets", presets)
            for (idx in 0 until minOf(presets.length(), MAX_ITEMS)) {
                val where = "party_presets[$idx]"
                val preset = presets.opt(idx) as? JSONObject
                if (preset == null) { errors.add("$where: 객체가 아님"); continue }
                val name = preset.opt("name")
                if (!isStr(name)) errors.add("$where: name 비어 있음")
                else if (!presetNames.add(name as String)) errors.add("$where: 프리셋 이름 중복 '$name'")
                val members = checkStringList(errors, "$where.members", preset.opt("members"))
                for (member in members) if (member !in rosterSet) errors.add("$where: 로스터에 없는 전투원 '$member'")
            }
        }

        val verdict = optObject(payload, "reroll_verdict") ?: run { errors.add("reroll_verdict: 객체가 아님"); null }
        checkObjectSize(errors, "reroll_verdict", verdict)
        if (verdict != null) {
            for (name in verdict.keys()) {
                if (name !in rosterSet) errors.add("reroll_verdict: 로스터에 없는 전투원 '$name'")
                val value = verdict.opt(name)
                val ok = value is JSONArray && value.length() == 2 &&
                    isStr(value.opt(0)) && isStr(value.opt(1))
                if (!ok) errors.add("reroll_verdict[$name]: [판정, 이유] 두 문자열이어야 함")
                else if (value is JSONArray && value.optString(0) !in VERDICTS) {
                    errors.add("reroll_verdict[$name]: 알 수 없는 판정 '${value.opt(0)}'")
                }
            }
        }

        val pool = checkStringList(errors, "special_pool", payload.opt("special_pool"))
        if (verdict != null) {
            for (name in pool) {
                if (name !in rosterSet) errors.add("special_pool: 로스터에 없는 전투원 '$name'")
                if (!verdict.has(name)) errors.add("special_pool: 리세 판정이 없는 전투원 '$name'")
            }
        }
        checkStringList(errors, "special_rules", payload.opt("special_rules"))

        val cards = optObject(payload, "cards") ?: run { errors.add("cards: 객체가 아님"); null }
        val combatantCards = cards?.opt("combatant_cards") as? JSONObject
        if (combatantCards == null || combatantCards.length() == 0) {
            errors.add("cards.combatant_cards: 비어 있거나 객체가 아님")
        }
        val cardOwners = HashMap<String, MutableList<String>>()
        if (combatantCards != null) {
            for (name in combatantCards.keys()) {
                val where = "cards.combatant_cards[$name]"
                if (name !in rosterSet) { errors.add("$where: 로스터에 없는 전투원"); continue }
                val info = combatantCards.opt(name) as? JSONObject
                if (info == null) { errors.add("$where: 객체가 아님"); continue }
                val cardList = checkStringList(errors, "$where.cards", info.opt("cards"))
                for (cardName in cardList) cardOwners.getOrPut(cardName) { ArrayList() }.add(name)
                for (key in listOf("play", "best", "save_data")) {
                    val value = info.opt(key)
                    if (value != null && value != JSONObject.NULL && !isStr(value)) {
                        errors.add("$where.$key: null이거나 비지 않은 문자열이어야 함")
                    }
                }
                val source = info.opt("source")
                if (!isStr(source) || !((source as String).startsWith("https://kazena.co.kr/") ||
                        (source as String).startsWith("https://loadczn.pages.dev/"))) {
                    errors.add("$where.source: 허용된 출처 주소가 아님 ($source)")
                }
                if (!isIsoDate(info.opt("updated"))) errors.add("$where.updated: YYYY-MM-DD 날짜가 아님 (${info.opt("updated")})")
                for (key in listOf("element", "rarity", "job", "slug")) {
                    if (info.has(key) && info.opt(key) != JSONObject.NULL && !isStr(info.opt(key))) errors.add("$where.$key: 빈 문자열")
                }
                if (info.has("job") && info.opt("job") != JSONObject.NULL) {
                    val job = info.opt("job")
                    if (jobRole != null && (job !is String || !jobRole.has(job))) {
                        errors.add("$where.job: 알 수 없는 직업 '$job'")
                    } else if (byJob != null) {
                        val expected = byJob.keys().asSequence().filter { jobName ->
                            (byJob.optJSONArray(jobName)?.let { arr ->
                                (0 until arr.length()).any { arr.opt(it) == name }
                            } ?: false)
                        }.toList()
                        if (expected.isNotEmpty() && job != expected[0]) {
                            errors.add("$where.job: 로스터 직업 '${expected[0]}'과 다름 ('$job')")
                        }
                    }
                }
                if (info.has("rarity") && info.opt("rarity") != JSONObject.NULL) {
                    val rarity = info.opt("rarity")
                    if (rarity !in setOf("3★", "4★", "5★")) errors.add("$where.rarity: 알 수 없는 등급 '$rarity'")
                }
            }
        }

        val copyCards = checkStringList(errors, "cards.copy_cards", cards?.opt("copy_cards") ?: JSONArray(), allowEmpty = true)
        val removeCards = checkStringList(errors, "cards.remove_cards", cards?.opt("remove_cards") ?: JSONArray(), allowEmpty = true)
        for (cardName in copyCards) if (!cardOwners.containsKey(cardName)) errors.add("cards.copy_cards: 어떤 전투원 카드 목록에도 없는 카드 '$cardName'")
        for (cardName in removeCards) if (!cardOwners.containsKey(cardName)) errors.add("cards.remove_cards: 어떤 전투원 카드 목록에도 없는 카드 '$cardName'")
        val both = (copyCards.toSet() intersect removeCards.toSet()).sorted()
        if (both.isNotEmpty()) errors.add("복제·제거 추천에 동시에 있는 카드: ${both.joinToString(", ")}")

        // save_data 문구에 적힌 복제/제거 카드가 실제 카드 목록·태그와 맞는지.
        val copySet = copyCards.toSet()
        val removeSet = removeCards.toSet()
        if (combatantCards != null) {
            for (name in combatantCards.keys()) {
                val info = combatantCards.opt(name) as? JSONObject ?: continue
                val ownedCards = info.optJSONArray("cards").let { arr ->
                    val s = HashSet<String>()
                    if (arr != null) for (i in 0 until arr.length()) arr.opt(i).let { if (it is String) s.add(it) }
                    s
                }
                val saveData = info.opt("save_data") as? String
                val (mentionedCopy, mentionedRemove) = parseSaveDataTags(saveData)
                for (cardName in mentionedCopy) {
                    if (cardName !in ownedCards) errors.add("cards.combatant_cards[$name].save_data: 복제 카드 '$cardName'가 카드 목록에 없음")
                    else if (cardName !in copySet) errors.add("cards.combatant_cards[$name].save_data: 복제 추천 '$cardName'가 copy_cards에 없음")
                }
                for (cardName in mentionedRemove) {
                    if (cardName !in ownedCards) errors.add("cards.combatant_cards[$name].save_data: 제거 카드 '$cardName'가 카드 목록에 없음")
                    else if (cardName !in removeSet) errors.add("cards.combatant_cards[$name].save_data: 제거 추천 '$cardName'가 remove_cards에 없음")
                }
            }
        }

        checkObjectSize(errors, "cards.combatant_cards", combatantCards)
        val aliases = optObject(payload, "card_aliases") ?: run { errors.add("card_aliases: 객체가 아님"); null }
        checkObjectSize(errors, "card_aliases", aliases)
        if (aliases != null) {
            for (alias in aliases.keys()) {
                val canonical = aliases.opt(alias)
                if (!isStr(alias) || !isStr(canonical)) errors.add("card_aliases: 빈 값 ($alias)")
                else if (!cardOwners.containsKey(canonical)) errors.add("card_aliases['$alias']: 정식 카드 '$canonical'가 카드 목록에 없음")
                else if (alias == canonical) errors.add("card_aliases['$alias']: 자기 자신을 가리킴")
            }
        }

        val coupons = optArray(payload, "coupons") ?: run { errors.add("coupons: 목록이 아님"); null }
        val couponCodes = HashSet<String>()
        if (coupons != null) {
            checkArraySize(errors, "coupons", coupons)
            for (idx in 0 until minOf(coupons.length(), MAX_ITEMS)) {
                val where = "coupons[$idx]"
                val coupon = coupons.opt(idx) as? JSONObject
                if (coupon == null) { errors.add("$where: 객체가 아님"); continue }
                val code = coupon.opt("code")
                if (!isStr(code)) errors.add("$where: code 비어 있음")
                else if (!couponCodes.add(code as String)) errors.add("$where: 쿠폰 코드 중복 '$code'")
                for (key in listOf("reward", "until_label", "how", "warn")) {
                    if (!isStr(coupon.opt(key))) errors.add("$where.$key: 비어 있음")
                }
                if (parseIsoDateTime(coupon.opt("until")) == null) {
                    errors.add("$where.until: 시간대가 있는 ISO 8601 일시가 아님 (${coupon.opt("until")})")
                }
                if (code == "ROAD2027MAP" && coupon.opt("until") != ROAD2027MAP_UNTIL) {
                    errors.add("$where.until: ROAD2027MAP 기한은 $ROAD2027MAP_UNTIL 이어야 함")
                }
                if (coupon.has("until_date") && !isIsoDate(coupon.opt("until_date"))) {
                    errors.add("$where.until_date: YYYY-MM-DD 날짜가 아님")
                }
            }
        }

        val pickups = optArray(payload, "pickups") ?: run { errors.add("pickups: 목록이 아님"); null }
        val pickupIds = HashSet<String>()
        if (pickups != null) {
            checkArraySize(errors, "pickups", pickups)
            for (idx in 0 until minOf(pickups.length(), MAX_ITEMS)) {
                val where = "pickups[$idx]"
                val pickup = pickups.opt(idx) as? JSONObject
                if (pickup == null) { errors.add("$where: 객체가 아님"); continue }
                val id = pickup.opt("id")
                if (!isStr(id)) errors.add("$where: id 비어 있음")
                else if (!pickupIds.add(id as String)) errors.add("$where: id 중복 '$id'")
                if (!isStr(pickup.opt("title"))) errors.add("$where.title: 비어 있음")
                val start = pickup.opt("start")
                val end = pickup.opt("end")
                if (!isIsoDate(start)) errors.add("$where.start: YYYY-MM-DD 날짜가 아님 ($start)")
                if (end != null && end != JSONObject.NULL) {
                    if (!isIsoDate(end)) errors.add("$where.end: YYYY-MM-DD 날짜나 null이어야 함 ($end)")
                    else if (isIsoDate(start) && (end as String) < (start as String)) errors.add("$where: end가 start보다 앞섬 ($start ~ $end)")
                }
            }
        }

        val events = optArray(payload, "events") ?: run { errors.add("events: 목록이 아님"); null }
        val eventIds = HashSet<String>()
        if (events != null) {
            checkArraySize(errors, "events", events)
            for (idx in 0 until minOf(events.length(), MAX_ITEMS)) {
                val where = "events[$idx]"
                val event = events.opt(idx) as? JSONObject
                if (event == null) { errors.add("$where: 객체가 아님"); continue }
                val id = event.opt("id")
                if (!isStr(id)) errors.add("$where: id 비어 있음")
                else if (!eventIds.add(id as String)) errors.add("$where: id 중복 '$id'")
                if (!isStr(event.opt("title"))) errors.add("$where.title: 비어 있음")
                val start = parseIsoDateTime(event.opt("start"))
                val endRaw = event.opt("end")
                val end = if (endRaw == null || endRaw == JSONObject.NULL) null else parseIsoDateTime(endRaw)
                if (start == null) errors.add("$where.start: 시간대가 있는 ISO 8601 일시가 아님 (${event.opt("start")})")
                if (endRaw != null && endRaw != JSONObject.NULL && end == null) errors.add("$where.end: 시간대가 있는 ISO 8601 일시가 아님 ($endRaw)")
                if (start != null && end != null && end.isBefore(start)) errors.add("$where: end가 start보다 앞섬")
                if (event.has("optional") && event.opt("optional") !is Boolean) errors.add("$where.optional: true/false 여야 함")
            }
        }
        return errors.take(MAX_ERRORS)
    }
}
