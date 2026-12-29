package com.skimgh.kazenahelper

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 공용 game_data.json 파서·검증·매칭 규칙 (PC tests/test_v040.py 의 F-1·R-3·R-4·L-2·N-5 케이스 포함).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GameDataTest {

    private lateinit var context: Context
    private lateinit var repository: DataRepository
    private lateinit var data: GameData
    private lateinit var payload: JSONObject
    private lateinit var rawText: String

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        repository = DataRepository(context)
        rawText = context.assets.open(DataRepository.ASSET_DATA).use { String(it.readBytes(), Charsets.UTF_8) }
        payload = JSONObject(rawText)
        data = repository.loadBundled()
    }

    private fun mutate(block: (JSONObject) -> Unit): List<String> {
        val copy = JSONObject(rawText)
        block(copy)
        return DataValidator.validate(copy)
    }

    private fun names(result: Matching.RankResult): List<String> = result.choices.map { it.name }

    // ---------------- 번들·매니페스트·검증 ----------------

    @Test
    fun bundledAssetMatchesSyncManifest() {
        val bytes = context.assets.open(DataRepository.ASSET_DATA).use { it.readBytes() }
        val manifestRaw = context.assets.open(DataRepository.ASSET_MANIFEST).use { String(it.readBytes(), Charsets.UTF_8) }
        val manifest = DataRepository.parseManifest(manifestRaw)
        assertNotNull(manifest)
        val lf = DataRepository.lfBytes(bytes)
        assertEquals(manifest!!.second, lf.size)
        assertEquals(manifest.first, DataRepository.sha256Hex(lf))
    }

    @Test
    fun bundledDataPassesValidation() {
        assertEquals(emptyList<String>(), DataValidator.validate(payload))
        assertEquals(1, data.schemaVersion)
        assertEquals("2026-12-29", data.dataDate)
    }

    @Test
    fun validatorRejectsMissingRequiredKey() {
        val errors = mutate { it.remove("coupons") }
        assertTrue(errors.any { it.contains("coupons") })
    }

    @Test
    fun validatorRejectsDuplicateAndEmptyCard() {
        val dup = mutate { p ->
            p.getJSONObject("cards").getJSONObject("combatant_cards").getJSONObject("레이")
                .getJSONArray("cards").put("어둠의 참격")
        }
        assertTrue(dup.any { it.contains("중복") })
        val empty = mutate { p ->
            p.getJSONObject("cards").getJSONObject("combatant_cards").getJSONObject("레이")
                .getJSONArray("cards").put("  ")
        }
        assertTrue(empty.any { it.contains("빈 문자열") })
    }

    @Test
    fun validatorRejectsBadCouponDatesAndDeadline() {
        val bad = mutate { p ->
            p.getJSONArray("coupons").getJSONObject(0).put("until", "2026-12-31 23:59")
        }
        assertTrue(bad.any { it.contains("until") })
        val wrongDeadline = mutate { p ->
            p.getJSONArray("coupons").getJSONObject(0).put("until", "2026-12-30T23:59:59+09:00")
        }
        assertTrue(wrongDeadline.any { it.contains("ROAD2027MAP") })
    }

    @Test
    fun validatorRejectsBrokenPickupEventAndTags() {
        val badPickup = mutate { p ->
            p.getJSONArray("pickups").getJSONObject(0).put("end", "2026-12-01")
        }
        assertTrue(badPickup.any { it.contains("앞섬") })

        val badEvent = mutate { p ->
            p.getJSONArray("events").getJSONObject(0).put("start", "12/19 11:00")
        }
        assertTrue(badEvent.any { it.contains("events[0].start") })

        val badTag = mutate { p ->
            p.getJSONObject("cards").getJSONArray("copy_cards").put("속사탄")
        }
        assertTrue(badTag.any { it.contains("동시에") })

        val missingTag = mutate { p ->
            val arr = p.getJSONObject("cards").getJSONArray("copy_cards")
            for (i in 0 until arr.length()) {
                if (arr.optString(i) == "검의 비") {
                    arr.remove(i)
                    break
                }
            }
        }
        assertTrue(missingTag.any { it.contains("검의 비") })

        val unknownAlias = mutate { p ->
            p.getJSONObject("card_aliases").put("없는별칭", "없는카드")
        }
        assertTrue(unknownAlias.any { it.contains("정식 카드") })
    }

    @Test
    fun dataBasicsInvariants() {
        assertEquals(data.allCombatants.size, data.allCombatants.toSet().size)
        assertEquals(10, data.specialPool.size)
        for (name in data.specialPool) assertNotNull("리세 판정 누락: $name", data.rerollVerdict[name])
        for ((cardName, info) in data.cardInfo) {
            assertTrue("소유 전투원 없음: $cardName", data.combatantCards[info.owner]?.cards?.contains(cardName) == true)
            assertTrue(info.tag in listOf(null, "복제 추천", "제거 추천", "핵심"))
        }
        for (combo in data.combos) {
            for (m in combo.members + combo.alternatives) assertTrue("조합 ${combo.name} 멤버 $m", data.jobOf.containsKey(m))
        }
        assertEquals(2, data.partyPresets.size)
        assertEquals(listOf("메이린", "베로니카", "레이"), data.partyPresets[0].members)
        assertEquals(listOf("베릴", "블레이즈벨", "미카"), data.partyPresets[1].members)
    }

    @Test
    fun cardInfoKeepsJsonInsertionOrder() {
        // PC(dict 순서)와 판정이 같으려면 카드 등록 순서(JSON 순)가 유지돼야 한다.
        val firstOwner = data.combatantCards.keys.first()
        assertEquals("베로니카", firstOwner)
        val firstCards = data.combatantCards[firstOwner]!!.cards
        assertEquals(firstCards, data.cardInfo.keys.toList().take(firstCards.size))
    }

    // ---------------- F-1: 오를레아 고유 카드 ----------------

    @Test
    fun f1OrleaUniqueCards() {
        assertEquals(
            listOf("성스러운 향로", "성장 촉진", "귀찮아", "성장하는 피조물", "빛의 의지"),
            data.combatantCards["오를레아"]!!.cards
        )
        for (old in listOf("공격해, 얘들아", "빛의 치유", "구원")) {
            assertFalse(old in data.combatantCards["오를레아"]!!.cards)
        }
        val result = Matching.rankChoices("성스러운 향로 성장 촉진", data)
        assertEquals(setOf("성스러운 향로", "성장 촉진"), names(result).toSet())
        assertEquals("오를레아", data.cardInfo["성스러운 향로"]!!.owner)
    }

    // ---------------- R-3: 누락 카드 보강 + 태그 ----------------

    @Test
    fun r3MissingUniqueCardsPresent() {
        val expected = mapOf(
            "칼리페" to listOf("대검 아퀼라", "위압", "재집결"),
            "티페라" to listOf("형상 결집", "창조와 파괴", "쌍생성"),
            "루크" to listOf("은밀한 장전"),
            "하이데마리" to listOf("한 줄기 빛")
        )
        for ((owner, cards) in expected) {
            for (card in cards) {
                assertTrue("$owner 카드 $card", data.combatantCards[owner]!!.cards.contains(card))
                assertTrue(data.cardInfo.containsKey(card))
                assertEquals(owner, data.cardInfo[card]!!.owner)
            }
        }
    }

    @Test
    fun r3CopyAndRemoveTags() {
        for (name in listOf("검의 비", "극광 전개", "비명을 질러 봐", "공허한 선고")) {
            assertEquals(name, "복제 추천", data.cardInfo[name]!!.tag)
        }
        for (name in listOf("형상 결집", "창조와 파괴", "파도의 가호", "소용돌이", "콜 & 리스폰스", "포토 타임")) {
            assertEquals(name, "제거 추천", data.cardInfo[name]!!.tag)
        }
        // 추천 태그가 실제 순위에 반영되는지
        for ((text, winner) in listOf(
            "검의 비 검막" to "검의 비",
            "비명을 질러 봐 해체의 미학" to "비명을 질러 봐",
            "숨돌리기 속사탄" to "숨돌리기"
        )) {
            val result = Matching.rankChoices(text, data)
            assertNotNull(text, result.pick)
            assertEquals(text, winner, result.pick!!.name)
        }
        // 둘 다 제거 추천인 선택지는 both 인식되고 pick 없음(미확인 처리)
        for ((text, expected) in listOf(
            "파도의 가호 물의 화살" to setOf("파도의 가호", "물의 화살"),
            "콜 & 리스폰스 팬 서비스" to setOf("콜 & 리스폰스", "팬 서비스"),
            "형상 결집 물질 분해" to setOf("형상 결집", "물질 분해")
        )) {
            val result = Matching.rankChoices(text, data)
            assertNull(text, result.pick)
            assertEquals(text, expected, names(result).toSet())
            assertTrue(text, result.choices.all { it.score == -20 })
            assertTrue(text, result.note.contains("제거 추천"))
        }
        // 새로 인식된 카드 + 제거 추천 카드가 섞이면 경고가 남는다
        val mixed = Matching.rankChoices("한 줄기 빛 검광", data)
        assertNull(mixed.pick)
        assertTrue(names(mixed).contains("한 줄기 빛"))
        assertTrue(mixed.note.contains("검광"))
        assertTrue(mixed.note.contains("제거 추천"))
    }

    // ---------------- R-4: 활성 전투원 8명 ----------------

    @Test
    fun r4ActiveEightCombatants() {
        data class Expected(val cards: List<String>, val element: String, val rarity: String, val job: String)
        val expected = mapOf(
            "레이" to Expected(listOf("어둠의 참격", "공명하는 어둠", "간식 시간", "암흑 응집", "포식자의 칼날"), "공허", "4★", "컨트롤러"),
            "블레이즈벨" to Expected(listOf("흩날리는 불꽃", "화염의 손길", "프레이야의 축복", "공명하는 불꽃", "불꽃의 잔영"), "정의", "5★", "컨트롤러"),
            "베릴" to Expected(listOf("빈틈 발견", "충전탄", "숨겨온 초코바", "무제한 화력", "중화기 전문가"), "정의", "4★", "레인저"),
            "카시우스" to Expected(listOf("팝 아이드 파퍼", "데블 다이스", "카드 섞기", "다이스 트릭", "조커"), "본능", "4★", "컨트롤러"),
            "트리사" to Expected(listOf("단검 꺼내기", "저주 부여", "그림자 장전", "급소 공격", "저주 도려내기"), "공허", "4★", "사이오닉"),
            "아니카" to Expected(listOf("이그니션 슬래시", "쇼크 건", "리로딩", "워밍 업", "램페이지 트리거"), "본능", "4★", "스트라이커"),
            "아미르" to Expected(listOf("호버링 메탈", "메탈 피어스", "금속 추출", "풀 메탈 허리케인", "아이언 스킨"), "질서", "4★", "뱅가드"),
            "에테아" to Expected(listOf("채집 시간이야", "검수 프로토콜", "충전 타임", "오늘의 당번은"), "공허", "5★", "컨트롤러")
        )
        for ((name, e) in expected) {
            val info = data.combatantCards[name]
            assertNotNull(name, info)
            assertEquals(name, e.cards, info!!.cards)
            assertEquals(name, e.element, info.element)
            assertEquals(name, e.rarity, info.rarity)
            assertEquals(name, e.job, info.job)
            assertEquals(name, e.job, data.jobOf[name])
            assertTrue(info.source.startsWith("https://kazena.co.kr/"))
            val result = Matching.rankChoices(e.cards.joinToString(" "), data)
            assertEquals(name, e.cards.toSet(), names(result).toSet())
        }
    }

    // ---------------- L-2: 혼합 경고 ----------------

    @Test
    fun l2MixedGuidance() {
        val combat = Matching.rankChoices("린 오웬", data)
        assertNull(combat.pick)
        assertTrue(combat.note.contains("린"))
        assertTrue(combat.note.contains("리세 고민"))
        assertTrue(names(combat).contains("오웬"))

        val card = Matching.rankChoices("속사탄 오웬", data)
        assertNull(card.pick)
        assertTrue(card.note.contains("속사탄"))
        assertTrue(card.note.contains("제거 추천"))

        val unknownOnly = Matching.rankChoices("오웬 루카스", data)
        assertFalse(unknownOnly.note.contains("참고:"))
    }

    @Test
    fun l2NegativeCombatantsListedTogether() {
        val r = Matching.rankChoices("루크 카일론 린 칼리페 마그나", data)
        assertNull(r.pick)
        assertFalse(r.note.contains("세이브 데이터 제거 추천"))
        assertTrue(r.note.contains("리세 고민"))
        for (name in listOf("루크", "카일론", "린", "칼리페", "마그나")) assertTrue(name, r.note.contains(name))

        val removal = data.cardInfo.entries.first { it.value.tag == "제거 추천" }.key
        val rr = Matching.rankChoices(removal, data)
        assertNull(rr.pick)
        assertTrue(rr.note.contains("제거 추천"))
    }

    // ---------------- N-5: 2글자 이하 이름 조사 경계 ----------------

    @Test
    fun n5ShortNameBeforeParticleNotMatched() {
        assertEquals(emptyList<String>(), Matching.matchNames("구원\n의 빛", listOf("구원")).map { it.name })
        assertEquals(listOf("구원"), Matching.matchNames("구원", listOf("구원")).map { it.name })
    }

    @Test
    fun noSubstringFalsePositivesForShortNames() {
        for (text in listOf("플레이", "디스플레이", "릴레이", "그린", "페이지", "구원의 빛")) {
            val result = Matching.rankChoices(text, data)
            assertEquals(text, emptyList<Matching.Choice>(), result.choices)
        }
        val short = Matching.rankChoices("레이 린 페이", data)
        assertEquals(setOf("레이", "린", "페이"), names(short).toSet())
    }

    // ---------------- 별칭·동점·긴 이름 ----------------

    @Test
    fun oldSpellingAliasMapsToCanonicalCard() {
        val result = Matching.rankChoices("숨 고르기", data)
        assertEquals(listOf("숨돌리기"), names(result))
    }

    @Test
    fun tieNoteHasRoleHint() {
        val result = Matching.rankChoices("휴고 메이린", data)
        assertNull(result.pick)
        assertTrue(result.note.contains("차선 기준"))
        assertTrue(result.note.contains("휴고=딜러"))
    }

    @Test
    fun longestCardNameWins() {
        val result = Matching.rankChoices("진혼의 탄환 : 종언", data)
        assertEquals(listOf("진혼의 탄환 : 종언"), names(result))
        assertTrue(result.choices[0].reasons.any { it.contains("레노아 카드") })
    }

    @Test
    fun fuzzyMatchAllowsOneTypoForLongNames() {
        // 4글자 이상 이름은 1글자 오인식까지 허용(오인식 추정 표시)
        val exact = Matching.matchNames("오를레아", listOf("오를레아"))
        assertTrue(exact[0].exact)
        val fuzzy = Matching.matchNames("오를레이", listOf("오를레아"))
        assertEquals(listOf("오를레아"), fuzzy.map { it.name })
        assertFalse(fuzzy[0].exact)
        // 2글자 이하 이름은 오인식 허용 안 함
        assertEquals(emptyList<String>(), Matching.matchNames("레인", listOf("레이")).map { it.name })
    }

    // ---------------- 체크리스트 표시는 점수를 바꾸지 않는다 ----------------

    @Test
    fun targetsAnnotateWithoutChangingScore() {
        val plain = Matching.rankChoices("숨돌리기 속사탄", data)
        val marked = Matching.rankChoices("숨돌리기 속사탄", data, targets = setOf("숨돌리기"))
        assertEquals(plain.pick!!.score, marked.pick!!.score)
        assertEquals(plain.pick!!.name, marked.pick!!.name)
        assertTrue(marked.pick!!.reasons.joinToString(" ").contains("체크리스트 목표 카드"))

        val combat = Matching.rankChoices("베로니카 린", data, targets = setOf("베로니카"))
        assertTrue(combat.pick!!.reasons.joinToString(" ").contains("체크리스트 즐겨찾기 전투원"))
    }

    @Test
    fun ownedAffectsScoreLikePc() {
        val without = Matching.rankChoices("가나다라마바사", data)
        assertTrue(without.choices.isEmpty())
        val ownedResult = Matching.rankChoices("베로니카 힐데", data, owned = setOf("베로니카"))
        val beronica = ownedResult.choices.first { it.name == "베로니카" }
        assertTrue(beronica.reasons.contains("이미 보유 중"))
    }

    // ---------------- 개인정보 금지 문자열 ----------------

    @Test
    fun bundledDataHasNoPersonalStrings() {
        val forbidden = listOf("달래", "까망이", "뮤즈")
        for (word in forbidden) {
            assertFalse("금지 문자열: $word", rawText.contains(word))
        }
        assertNull("금지 문자열(개인정보): 게임 데이터", PrivacyCheck.findForbidden(rawText))
        val manifestRaw = context.assets.open(DataRepository.ASSET_MANIFEST).use { String(it.readBytes(), Charsets.UTF_8) }
        for (word in forbidden) assertFalse("금지 문자열: $word", manifestRaw.contains(word))
        assertNull("금지 문자열(개인정보): 매니페스트", PrivacyCheck.findForbidden(manifestRaw))
    }
}
