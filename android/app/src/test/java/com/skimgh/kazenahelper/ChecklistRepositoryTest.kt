package com.skimgh.kazenahelper

import android.content.Context
import androidx.test.core.app.ApplicationProvider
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
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * 체크리스트 저장(SharedPreferences) · 공용 데이터 원격 동기화(SHA-256 검증·원자적 캐시) 테스트.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChecklistRepositoryTest {

    private lateinit var context: Context
    private lateinit var repository: DataRepository
    private lateinit var data: GameData
    private lateinit var dataBytes: ByteArray

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        repository = DataRepository(context)
        repository.cacheFile().delete()
        data = repository.loadBundled()
        dataBytes = context.assets.open(DataRepository.ASSET_DATA).use { it.readBytes() }
    }

    // ---------------- 체크리스트 ----------------

    @Test
    fun normalizeFiltersAndDedupes() {
        val clean = ChecklistRules.normalize(
            favorites = listOf("레이", "레이", "없는사람", "", 3, "미카"),
            targets = listOf("검의 비", "없는카드", "검의 비", null),
            validCombatants = data.allCombatants.toSet(),
            validCards = data.cardInfo.keys.toSet()
        )
        assertEquals(listOf("레이", "미카"), clean.favorites)
        assertEquals(listOf("검의 비"), clean.targets)
        val empty = ChecklistRules.normalize(emptyList(), emptyList())
        assertEquals(emptyList<String>(), empty.favorites)
        assertEquals(emptyList<String>(), empty.targets)
    }

    @Test
    fun storedChecklistRoundTripAndToggle() {
        val store = ChecklistStore(context)
        val validC = data.allCombatants.toSet()
        val validCards = data.cardInfo.keys.toSet()

        // 처음에는 비어 있다
        assertEquals(ChecklistRules.Checklist(), store.load(validC, validCards))

        var cl = store.load(validC, validCards)
        cl = store.toggleFavorite(cl, "베로니카")
        cl = store.toggleFavorite(cl, "레이")
        cl = store.toggleTarget(cl, "검의 비")
        assertEquals(listOf("베로니카", "레이"), cl.favorites)
        assertEquals(listOf("검의 비"), cl.targets)

        // 새 store 인스턴스로 다시 읽어도 유지
        val again = ChecklistStore(context).load(validC, validCards)
        assertEquals(listOf("베로니카", "레이"), again.favorites)
        assertEquals(listOf("검의 비"), again.targets)

        // 토글 해제
        cl = store.toggleFavorite(again, "베로니카")
        assertEquals(listOf("레이"), cl.favorites)

        // 전체 해제
        cl = store.clear()
        assertEquals(ChecklistRules.Checklist(), cl)
        assertEquals(ChecklistRules.Checklist(), ChecklistStore(context).load(validC, validCards))
    }

    @Test
    fun storedGarbageIsIgnoredSafely() {
        context.getSharedPreferences("kazena_checklist", Context.MODE_PRIVATE).edit()
            .putString(ChecklistStore.KEY_FAVORITES, "{broken")
            .putString(ChecklistStore.KEY_TARGETS, "[\"검의 비\", 12, null]")
            .apply()
        val loaded = ChecklistStore(context).load(data.allCombatants.toSet(), data.cardInfo.keys.toSet())
        assertEquals(emptyList<String>(), loaded.favorites)
        assertEquals(listOf("검의 비"), loaded.targets)
    }

    @Test
    fun presetMembersAreValidCombatants() {
        for (preset in data.partyPresets) {
            for (name in preset.members) assertTrue(name, data.jobOf.containsKey(name))
        }
    }

    // ---------------- 데이터 로드 ----------------

    @Test
    fun loadUsesBundledWhenNoCache() {
        val loaded = repository.load()
        assertFalse(loaded.fromCache)
        assertEquals(data.dataDate, loaded.data.dataDate)
    }

    @Test
    fun tamperedCacheIgnored() {
        repository.cacheFile().writeText("{\"schema_version\":1,\"data_date\":\"2099-01-01\"}")
        assertNull(repository.readCache())
        assertFalse(repository.load().fromCache)
    }

    // ---------------- 원격 동기화 ----------------

    private fun manifestFor(body: ByteArray, sha: String? = null, size: Int? = null): ByteArray {
        return JSONObject().apply {
            put("schema_version", 1)
            put("file", "game_data.json")
            put("size", size ?: body.size)
            put("sha256", sha ?: DataRepository.sha256Hex(body))
            put("updated", "2026-12-27")
        }.toString().toByteArray(Charsets.UTF_8)
    }

    private fun fakeFetch(manifest: ByteArray, body: ByteArray): (String, Int) -> ByteArray = { url, maxBytes ->
        val bytes = when (url) {
            DataRepository.MANIFEST_URL -> manifest
            DataRepository.DATA_URL -> body
            else -> throw IOException("허용되지 않은 주소")
        }
        if (bytes.size > maxBytes) throw IOException("응답이 너무 큼")
        bytes
    }

    @Test
    fun syncVerifiesSha256AndCaches() {
        val manifest = manifestFor(dataBytes)
        val result = repository.syncWith(fakeFetch(manifest, dataBytes))
        assertEquals("updated", result.status)
        assertEquals(DataRepository.sha256Hex(dataBytes), result.sha256)
        assertEquals(dataBytes.size, result.size)
        assertTrue(repository.cacheFile().isFile)
        val cached = repository.readCache()
        assertNotNull(cached)
        assertEquals(data.dataDate, cached!!.dataDate)
        // 캐시가 번들과 같거나 더 새로우면 캐시를 쓴다
        assertTrue(repository.load().fromCache)
    }

    @Test
    fun syncRejectsBadSha256() {
        val manifest = manifestFor(dataBytes, sha = "0".repeat(64))
        val result = repository.syncWith(fakeFetch(manifest, dataBytes))
        assertEquals("error", result.status)
        assertFalse(repository.cacheFile().exists())
    }

    @Test
    fun syncRejectsSizeMismatch() {
        val manifest = manifestFor(dataBytes, size = dataBytes.size + 5)
        val result = repository.syncWith(fakeFetch(manifest, dataBytes))
        assertEquals("error", result.status)
        assertFalse(repository.cacheFile().exists())
    }

    @Test
    fun syncRejectsInvalidPayload() {
        val payload = JSONObject(String(dataBytes, Charsets.UTF_8))
        payload.getJSONArray("coupons").getJSONObject(0).put("until", "not-a-date")
        val body = payload.toString().toByteArray(Charsets.UTF_8)
        val manifest = manifestFor(body)
        val result = repository.syncWith(fakeFetch(manifest, body))
        assertEquals("invalid", result.status)
        assertTrue(result.message.contains("스키마"))
        assertFalse(repository.cacheFile().exists())
    }

    @Test
    fun syncRejectsBadJsonAndBadManifest() {
        val badJson = "not json".toByteArray(Charsets.UTF_8)
        val r1 = repository.syncWith(fakeFetch(manifestFor(badJson), badJson))
        assertEquals("invalid", r1.status)

        val badManifest = JSONObject().apply {
            put("schema_version", 2)
            put("file", "game_data.json")
            put("size", dataBytes.size)
            put("sha256", DataRepository.sha256Hex(dataBytes))
        }.toString().toByteArray(Charsets.UTF_8)
        val r2 = repository.syncWith(fakeFetch(badManifest, dataBytes))
        assertEquals("error", r2.status)
    }

    @Test
    fun syncOfflineFallsBackWithoutException() {
        val result = repository.syncWith(fetch = { _, _ -> throw IOException("offline") })
        assertEquals("error", result.status)
        assertTrue(result.message.contains("번들 데이터"))
        // 오프라인이어도 번들 데이터로 정상 동작
        assertEquals(data.dataDate, repository.load().data.dataDate)
    }

    @Test
    fun newerVerifiedCacheIsUsedByLoader() {
        val payload = JSONObject(String(dataBytes, Charsets.UTF_8))
        payload.put("data_date", "2026-12-30")
        val errors = DataValidator.validate(payload)
        assertEquals(emptyList<String>(), errors)
        val body = payload.toString().toByteArray(Charsets.UTF_8)
        val result = repository.syncWith(fakeFetch(manifestFor(body), body))
        assertEquals("updated", result.status)
        val loaded = repository.load()
        assertTrue(loaded.fromCache)
        assertEquals("2026-12-30", loaded.data.dataDate)
    }

    @Test
    fun nonAllowlistedUrlsRejected() {
        assertFalse(DataRepository.isAllowedUrl("https://evil.example.com/data.json"))
        assertFalse(DataRepository.isAllowedUrl("https://raw.githubusercontent.com/other/repo/main/data.json"))
        assertFalse(DataRepository.isAllowedUrl("http://raw.githubusercontent.com/skimgh20/Kazena-helper/main/kazena_helper/data/game_data.json"))
        assertTrue(DataRepository.isAllowedUrl(DataRepository.DATA_URL))
        assertTrue(DataRepository.isAllowedUrl(DataRepository.MANIFEST_URL))
    }

    @Test
    fun lfNormalizationMatchesManifestHash() {
        val crlf = String(dataBytes, Charsets.UTF_8).replace("\n", "\r\n").toByteArray(Charsets.UTF_8)
        assertEquals(DataRepository.sha256Hex(dataBytes), DataRepository.sha256Hex(DataRepository.lfBytes(crlf)))
        assertEquals(dataBytes.size, DataRepository.lfBytes(crlf).size)
    }
}
