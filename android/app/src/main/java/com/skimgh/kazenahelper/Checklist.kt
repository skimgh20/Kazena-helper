package com.skimgh.kazenahelper

import android.content.Context
import org.json.JSONArray

/** 체크리스트(즐겨찾기 전투원 + 목표 카드) 정리 규칙. PC `storage.normalize_checklist` 와 같다. */
object ChecklistRules {
    data class Checklist(
        val favorites: List<String> = emptyList(),
        val targets: List<String> = emptyList()
    )

    /** 모르는 이름·중복·빈 값은 버리고 순서를 유지한다. */
    fun normalize(
        favorites: List<Any?>,
        targets: List<Any?>,
        validCombatants: Set<String>? = null,
        validCards: Set<String>? = null
    ): Checklist {
        fun clean(values: List<Any?>, valid: Set<String>?): List<String> {
            val out = ArrayList<String>()
            val seen = HashSet<String>()
            for (v in values) {
                if (v !is String) continue
                val name = v.trim()
                if (name.isEmpty() || name in seen) continue
                if (valid != null && name !in valid) continue
                seen.add(name)
                out.add(name)
            }
            return out
        }
        return Checklist(clean(favorites, validCombatants), clean(targets, validCards))
    }

    fun parseStored(raw: String?): List<Any?> {
        if (raw.isNullOrEmpty()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            val out = ArrayList<Any?>()
            for (i in 0 until arr.length()) {
                val v = arr.opt(i)
                out.add(if (v == null || v == org.json.JSONObject.NULL) null else v)
            }
            out
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun encode(values: List<String>): String = JSONArray(values).toString()
}

/** SharedPreferences 에 체크리스트를 저장·불러오기. */
class ChecklistStore(context: Context) {
    private val prefs = context.getSharedPreferences("kazena_checklist", Context.MODE_PRIVATE)

    /** 저장값 타입이 어긋나 있으면(다른 버전·손상) ClassCastException 대신 빈 값으로 본다. */
    private fun safeString(key: String): String? = try {
        prefs.getString(key, null)
    } catch (e: Exception) {
        null
    }

    fun load(validCombatants: Set<String>? = null, validCards: Set<String>? = null): ChecklistRules.Checklist {
        val raw = ChecklistRules.normalize(
            ChecklistRules.parseStored(safeString(KEY_FAVORITES)),
            ChecklistRules.parseStored(safeString(KEY_TARGETS)),
            validCombatants,
            validCards
        )
        return raw
    }

    fun save(checklist: ChecklistRules.Checklist) {
        prefs.edit()
            .putString(KEY_FAVORITES, ChecklistRules.encode(checklist.favorites))
            .putString(KEY_TARGETS, ChecklistRules.encode(checklist.targets))
            .apply()
    }

    fun toggleFavorite(checklist: ChecklistRules.Checklist, name: String): ChecklistRules.Checklist {
        val next = if (name in checklist.favorites) checklist.favorites - name else checklist.favorites + name
        return checklist.copy(favorites = next).also { save(it) }
    }

    fun toggleTarget(checklist: ChecklistRules.Checklist, card: String): ChecklistRules.Checklist {
        val next = if (card in checklist.targets) checklist.targets - card else checklist.targets + card
        return checklist.copy(targets = next).also { save(it) }
    }

    fun clear(): ChecklistRules.Checklist = ChecklistRules.Checklist().also { save(it) }

    companion object {
        const val KEY_FAVORITES = "favorite_combatants"
        const val KEY_TARGETS = "target_cards"
    }
}
