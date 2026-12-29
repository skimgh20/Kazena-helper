package com.skimgh.kazenahelper

import org.json.JSONArray
import org.json.JSONObject

/** 추천 조합 한 줄. */
data class Combo(
    val name: String,
    val members: List<String>,
    val alternatives: List<String>,
    val note: String
)

/** 체크리스트 즐겨찾기 프리셋. */
data class PartyPreset(val name: String, val members: List<String>)

/** 쿠폰. until 은 시간대가 있는 ISO 8601. */
data class Coupon(
    val code: String,
    val reward: String,
    val until: String,
    val untilLabel: String,
    val how: String,
    val warn: String
)

/** 픽업 일정. end 는 YYYY-MM-DD 또는 null. */
data class Pickup(
    val id: String,
    val title: String,
    val start: String,
    val end: String?
)

/** 기간 이벤트. */
data class EventInfo(
    val id: String,
    val title: String,
    val reward: String,
    val how: String,
    val start: String?,
    val end: String?,
    val note: String,
    val optional: Boolean
)

/** 카드 이름 → 소유 전투원·추천 태그·메모. */
data class CardInfo(
    val owner: String,
    val tag: String?,
    val note: String
)

/** 전투원별 카드·운영 메모. */
data class CombatantCards(
    val name: String,
    val cards: List<String>,
    val play: String?,
    val best: String?,
    val saveData: String?,
    val source: String,
    val updated: String,
    val element: String?,
    val rarity: String?,
    val job: String?
)

/**
 * game_data.json 한 파일에서 읽는 공용 데이터 (PC `kazena_helper/data.py`·`cards.py`와 같은 규칙).
 * 데이터 순서(카드 등록 순, 로스터 순)를 유지해야 PC와 판정이 같아진다.
 */
class GameData(payload: JSONObject) {
    val schemaVersion: Int = payload.optInt("schema_version", -1)
    val dataDate: String = payload.optString("data_date", "")
    val cardDataDate: String = payload.optString("card_data_date", "")
    val dataSource: String = payload.optString("data_source", "")
    val cardSource: String = payload.optString("card_source", "")

    val jobRole: Map<String, String> = LinkedHashMap<String, String>().also { map ->
        payload.optJSONObject("job_role")?.let { obj ->
            for (job in obj.keys()) map[job] = obj.optString(job, "")
        }
    }

    val combatantsByJob: Map<String, List<String>> = LinkedHashMap<String, List<String>>().also { map ->
        payload.optJSONObject("combatants_by_job")?.let { obj ->
            for (job in obj.keys()) map[job] = obj.optJSONArray(job).toStringList()
        }
    }

    val allCombatants: List<String> = combatantsByJob.values.flatten()

    val jobOf: Map<String, String> = LinkedHashMap<String, String>().also { map ->
        for ((job, names) in combatantsByJob) for (name in names) map[name] = job
    }

    val unreleased: List<String> = payload.optJSONArray("unreleased").toStringList()

    val tier: Map<String, String> = LinkedHashMap<String, String>().also { map ->
        payload.optJSONObject("tier")?.let { obj ->
            for (name in obj.keys()) map[name] = obj.optString(name, "")
        }
    }

    val tierOrder: Map<String, Int> = LinkedHashMap<String, Int>().also { map ->
        payload.optJSONObject("tier_order")?.let { obj ->
            for (grade in obj.keys()) map[grade] = obj.optInt(grade, 9)
        }
    }

    val notes: Map<String, String> = LinkedHashMap<String, String>().also { map ->
        payload.optJSONObject("notes")?.let { obj ->
            for (name in obj.keys()) map[name] = obj.optString(name, "")
        }
    }

    val combos: List<Combo> = payload.optJSONArray("combos").let { arr ->
        val out = ArrayList<Combo>()
        if (arr != null) for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(
                Combo(
                    name = o.optString("name", ""),
                    members = o.optJSONArray("members").toStringList(),
                    alternatives = o.optJSONArray("alternatives").toStringList(),
                    note = o.optString("note", "")
                )
            )
        }
        out
    }

    /** CZN 길잡이(loadczn.pages.dev) 조합. 완성 판정에만 쓰고 목록 표시는 combos만. */
    val guideTeams: List<Combo> = payload.optJSONArray("guide_teams").let { arr ->
        val out = ArrayList<Combo>()
        if (arr != null) for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(
                Combo(
                    name = o.optString("name", ""),
                    members = o.optJSONArray("members").toStringList(),
                    alternatives = o.optJSONArray("alternatives").toStringList(),
                    note = o.optString("note", "")
                )
            )
        }
        out
    }

    val partyPresets: List<PartyPreset> = payload.optJSONArray("party_presets").let { arr ->
        val out = ArrayList<PartyPreset>()
        if (arr != null) for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(PartyPreset(o.optString("name", ""), o.optJSONArray("members").toStringList()))
        }
        out
    }

    val specialPool: List<String> = payload.optJSONArray("special_pool").toStringList()
    val specialRules: List<String> = payload.optJSONArray("special_rules").toStringList()

    /** 이름 → (판정, 이유). 판정은 정착 / 정착 가능 / 리세 고민 중 하나. */
    val rerollVerdict: Map<String, Pair<String, String>> = LinkedHashMap<String, Pair<String, String>>().also { map ->
        payload.optJSONObject("reroll_verdict")?.let { obj ->
            for (name in obj.keys()) {
                val pair = obj.optJSONArray(name)
                if (pair != null && pair.length() >= 2) {
                    map[name] = Pair(pair.optString(0, ""), pair.optString(1, ""))
                }
            }
        }
    }

    val coupons: List<Coupon> = payload.optJSONArray("coupons").let { arr ->
        val out = ArrayList<Coupon>()
        if (arr != null) for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(
                Coupon(
                    code = o.optString("code", ""),
                    reward = o.optString("reward", ""),
                    until = o.optString("until", ""),
                    untilLabel = o.optString("until_label", ""),
                    how = o.optString("how", ""),
                    warn = o.optString("warn", "")
                )
            )
        }
        out
    }

    val pickups: List<Pickup> = payload.optJSONArray("pickups").let { arr ->
        val out = ArrayList<Pickup>()
        if (arr != null) for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(
                Pickup(
                    id = o.optString("id", ""),
                    title = o.optString("title", ""),
                    start = o.optString("start", ""),
                    end = strOrNull(o, "end")
                )
            )
        }
        out
    }

    val events: List<EventInfo> = payload.optJSONArray("events").let { arr ->
        val out = ArrayList<EventInfo>()
        if (arr != null) for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(
                EventInfo(
                    id = o.optString("id", ""),
                    title = o.optString("title", ""),
                    reward = o.optString("reward", ""),
                    how = o.optString("how", ""),
                    start = strOrNull(o, "start"),
                    end = strOrNull(o, "end"),
                    note = o.optString("note", ""),
                    optional = o.optBoolean("optional", false)
                )
            )
        }
        out
    }

    val cardAliases: Map<String, String> = LinkedHashMap<String, String>().also { map ->
        payload.optJSONObject("card_aliases")?.let { obj ->
            for (alias in obj.keys()) map[alias] = obj.optString(alias, "")
        }
    }

    val combatantCards: Map<String, CombatantCards> = LinkedHashMap<String, CombatantCards>().also { map ->
        payload.optJSONObject("cards")?.optJSONObject("combatant_cards")?.let { obj ->
            for (name in obj.keys()) {
                val o = obj.optJSONObject(name) ?: continue
                map[name] = CombatantCards(
                    name = name,
                    cards = o.optJSONArray("cards").toStringList(),
                    play = nonEmptyOrNull(o, "play"),
                    best = nonEmptyOrNull(o, "best"),
                    saveData = nonEmptyOrNull(o, "save_data"),
                    source = o.optString("source", ""),
                    updated = o.optString("updated", ""),
                    element = nonEmptyOrNull(o, "element"),
                    rarity = nonEmptyOrNull(o, "rarity"),
                    job = nonEmptyOrNull(o, "job")
                )
            }
        }
    }

    val copyCards: List<String> = payload.optJSONObject("cards")?.optJSONArray("copy_cards").toStringList()
    val removeCards: List<String> = payload.optJSONObject("cards")?.optJSONArray("remove_cards").toStringList()

    /** 카드 이름 → 소유 전투원·태그·메모. PC `cards.build_card_info()` 와 같은 순서·규칙. */
    val cardInfo: Map<String, CardInfo> = LinkedHashMap<String, CardInfo>().also { map ->
        for (info in combatantCards.values) {
            for (cardName in info.cards) {
                if (!map.containsKey(cardName)) map[cardName] = CardInfo(info.name, null, "")
            }
        }
        for (name in copyCards) {
            val cur = map[name] ?: continue
            map[name] = cur.copy(tag = "복제 추천", note = "세이브 데이터에서 복제 추천으로 확인됨")
        }
        for (name in removeCards) {
            val cur = map[name] ?: continue
            map[name] = cur.copy(tag = "제거 추천", note = "세이브 데이터에서 제거 추천으로 확인됨")
        }
    }

    /** 원소(속성) 값 목록 — 카드 데이터가 있는 전투원에게서만 뽑는다. */
    val elements: List<String>
        get() = combatantCards.values.mapNotNull { it.element }.distinct()

    companion object {
        fun strOrNull(o: JSONObject, key: String): String? {
            if (!o.has(key) || o.isNull(key)) return null
            return o.optString(key, "")
        }

        fun nonEmptyOrNull(o: JSONObject, key: String): String? {
            val v = strOrNull(o, key) ?: return null
            return if (v.isEmpty()) null else v
        }

        fun JSONArray?.toStringList(): List<String> {
            if (this == null) return emptyList()
            val out = ArrayList<String>()
            for (i in 0 until length()) {
                val v = opt(i)
                if (v is String) out.add(v)
            }
            return out
        }
    }
}
