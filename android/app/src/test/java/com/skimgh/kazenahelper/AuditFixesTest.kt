package com.skimgh.kazenahelper

import android.content.Context
import android.content.pm.ApplicationInfo
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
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
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.time.LocalDate

/**
 * 2026-12-27 점검 중간 A1~A7 + 낮음 수정 회귀 테스트.
 * 캡처·회전·전경 서비스 실제 동작은 실기기 확인이 필요하고, 여기서는
 * 순수 판정 함수·동기화 규칙·UI 문구/상태 보존을 고정한다.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AuditFixesTest {

    private lateinit var context: Context
    private lateinit var repository: DataRepository
    private lateinit var dataBytes: ByteArray
    private val today: LocalDate = LocalDate.of(2026, 12, 27)

    @Before
    fun setUp() {
        MainActivity.autoSyncEnabled = false
        context = ApplicationProvider.getApplicationContext()
        repository = DataRepository(context)
        repository.cacheFile().delete()
        context.getSharedPreferences("kazena_checklist", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences(MainActivity.PREFS_AUTO_SYNC, Context.MODE_PRIVATE).edit().clear().commit()
        dataBytes = context.assets.open(DataRepository.ASSET_DATA).use { it.readBytes() }
    }

    private fun manifestFor(body: ByteArray): ByteArray {
        return JSONObject().apply {
            put("schema_version", 1)
            put("file", "game_data.json")
            put("size", body.size)
            put("sha256", DataRepository.sha256Hex(body))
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

    private fun payloadWithDate(date: String): ByteArray {
        val payload = JSONObject(String(dataBytes, Charsets.UTF_8))
        payload.put("data_date", date)
        return payload.toString().toByteArray(Charsets.UTF_8)
    }

    // ---------------- A4: 리다이렉트·주소 검사 ----------------

    @Test
    fun redirectToOtherHostIsRejected() {
        assertNull(DataRepository.resolveRedirect(DataRepository.DATA_URL, "https://evil.example.com/x.json"))
        assertNull(DataRepository.resolveRedirect(DataRepository.DATA_URL, "http://raw.githubusercontent.com/skimgh20/Kazena-helper/main/x.json"))
        assertNull(DataRepository.resolveRedirect(DataRepository.DATA_URL, "https://raw.githubusercontent.com/other/repo/main/x.json"))
        assertEquals(
            DataRepository.DATA_URL,
            DataRepository.resolveRedirect(DataRepository.MANIFEST_URL, "game_data.json")
        )
    }

    @Test
    fun allowedUrlRejectsUserInfoAndOddPort() {
        assertFalse(DataRepository.isAllowedUrl("https://user@raw.githubusercontent.com/skimgh20/Kazena-helper/main/kazena_helper/data/game_data.json"))
        assertFalse(DataRepository.isAllowedUrl("https://raw.githubusercontent.com:8443/skimgh20/Kazena-helper/main/kazena_helper/data/game_data.json"))
        assertTrue(DataRepository.isAllowedUrl(DataRepository.DATA_URL))
    }

    // ---------------- A4: 기준일 단조성 ----------------

    @Test
    fun acceptableRemoteDateRules() {
        val bundled = LocalDate.of(2026, 12, 27)
        // 같은 날짜·다음 날(시간대 차이)은 허용
        assertTrue(DataRepository.isAcceptableRemoteDate(bundled, bundled, null, today))
        assertTrue(DataRepository.isAcceptableRemoteDate(bundled.plusDays(1), bundled, null, today))
        // 다운그레이드 거절
        assertFalse(DataRepository.isAcceptableRemoteDate(bundled.minusDays(1), bundled, null, today))
        // 먼 미래 거절
        assertFalse(DataRepository.isAcceptableRemoteDate(LocalDate.of(2099, 1, 1), bundled, null, today))
        // 가진 캐시보다 오래된 것 거절, 먼 미래 캐시는 없는 것으로 취급
        val cache = LocalDate.of(2026, 12, 28)
        assertFalse(DataRepository.isAcceptableRemoteDate(bundled, bundled, cache, today))
        assertTrue(
            DataRepository.isAcceptableRemoteDate(
                bundled, bundled, LocalDate.of(2099, 1, 1), today
            )
        )
    }

    @Test
    fun syncRejectsDowngrade() {
        val body = payloadWithDate("2026-12-26")
        val result = repository.syncWith(fakeFetch(manifestFor(body), body), today)
        assertEquals("error", result.status)
        assertFalse(repository.cacheFile().exists())
    }

    @Test
    fun syncRejectsFarFutureDate() {
        val body = payloadWithDate("2099-01-01")
        val result = repository.syncWith(fakeFetch(manifestFor(body), body), today)
        assertEquals("error", result.status)
        assertTrue(result.message.contains("미래"))
        assertFalse(repository.cacheFile().exists())
    }

    @Test
    fun futureCacheIsIgnoredAndCanBeOverwritten() {
        repository.cacheFile().writeBytes(payloadWithDate("2099-01-01"))
        assertFalse("먼 미래 캐시는 번들을 덮으면 안 됨", repository.load(today).fromCache)
        val result = repository.syncWith(fakeFetch(manifestFor(dataBytes), dataBytes), today)
        assertEquals("updated", result.status)
        assertTrue(repository.load(today).fromCache)
    }

    // ---------------- 낮음: LF 정규화 동기화·캐시 상한 ----------------

    @Test
    fun syncAcceptsCrlfBodyAgainstLfManifest() {
        val crlf = String(dataBytes, Charsets.UTF_8).replace("\n", "\r\n").toByteArray(Charsets.UTF_8)
        val result = repository.syncWith(fakeFetch(manifestFor(dataBytes), crlf), today)
        assertEquals("updated", result.status)
        assertEquals(dataBytes.size, result.size)
        assertTrue(repository.cacheFile().readBytes().contentEquals(dataBytes))
    }

    @Test
    fun oversizedCacheIsIgnored() {
        repository.cacheFile().writeBytes(ByteArray(DataRepository.MAX_BYTES + 1))
        assertNull(repository.readCache())
        assertFalse(repository.load(today).fromCache)
    }

    // ---------------- 낮음: 검증기 상한 ----------------

    @Test
    fun validatorRejectsOversizedListsAndStrings() {
        val payload = JSONObject(String(dataBytes, Charsets.UTF_8))
        payload.put("special_rules", JSONArray(List(DataValidator.MAX_ITEMS + 1) { "규칙$it" }))
        val errors = DataValidator.validate(payload)
        assertTrue(errors.any { it.contains("special_rules") && it.contains("너무 많음") })

        val payload2 = JSONObject(String(dataBytes, Charsets.UTF_8))
        val notes = payload2.getJSONObject("notes")
        val firstName = notes.keys().next()
        notes.put(firstName, "가".repeat(DataValidator.MAX_STRING_LENGTH + 1))
        assertTrue(DataValidator.validate(payload2).any { it.contains("notes") })

        // 현재 번들 데이터는 상한에 걸리지 않는다
        assertEquals(
            emptyList<String>(),
            DataValidator.validate(JSONObject(String(dataBytes, Charsets.UTF_8)))
        )
    }

    // ---------------- A5: 축소 치수 ----------------

    @Test
    fun scaledDimensionsCapsLongestSide() {
        assertEquals(Pair(1080, 2400), SlotOcr.scaledDimensions(1080, 2400, 2400))
        val (w, h) = SlotOcr.scaledDimensions(1440, 3120)
        assertEquals(SlotOcr.MAX_OCR_DIMENSION, h)
        assertTrue(w in 900..1000)
        val (w2, h2) = SlotOcr.scaledDimensions(3120, 1440)
        assertEquals(SlotOcr.MAX_OCR_DIMENSION, w2)
        assertTrue(h2 in 900..1000)
        assertEquals(Pair(800, 600), SlotOcr.scaledDimensions(800, 600))
    }

    // ---------------- A1/A2/A3: 프레임 신선도·방향·버블 범위 ----------------

    @Test
    fun frameFreshnessRejectsPreHideFrameOnly() {
        val hide = 1_000_000_000L
        assertTrue(OverlayService.isFrameFresh(hide, hide))
        assertTrue(OverlayService.isFrameFresh(hide + 16_000_000L, hide))
        assertFalse(OverlayService.isFrameFresh(hide - 16_000_000L, hide))
        // 타임스탬프 없음·기준이 다른 기기는 받아들인다(캡처 자체가 막히지 않게)
        assertTrue(OverlayService.isFrameFresh(0L, hide))
        assertTrue(OverlayService.isFrameFresh(hide - 60_000_000_000L, hide))
    }

    @Test
    fun orientSizeAndBubbleClampFollowDisplay() {
        assertEquals(Pair(2400, 1080), OverlayService.orientSize(1080, 2400, true))
        assertEquals(Pair(1080, 2400), OverlayService.orientSize(2400, 1080, false))
        assertEquals(Pair(1080, 2400), OverlayService.orientSize(1080, 2400, false))
        assertEquals(Pair(1080, 2400), OverlayService.orientSize(1080, 2400, null))
        assertEquals(Pair(0, 500), OverlayService.clampBubblePosition(-50, 500, 1080, 2400, 160))
        assertEquals(Pair(920, 2240), OverlayService.clampBubblePosition(5000, 5000, 1080, 2400, 160))
    }

    // ---------------- 낮음: prefs 타입 방어 ----------------

    @Test
    fun checklistPrefsTypeMismatchDoesNotCrash() {
        context.getSharedPreferences("kazena_checklist", Context.MODE_PRIVATE).edit()
            .putInt(ChecklistStore.KEY_FAVORITES, 42)
            .putBoolean(ChecklistStore.KEY_TARGETS, true)
            .commit()
        val loaded = ChecklistStore(context).load()
        assertEquals(emptyList<String>(), loaded.favorites)
        assertEquals(emptyList<String>(), loaded.targets)
    }

    // ---------------- A7: 백업 제외 ----------------

    @Test
    fun backupIsDisabledInManifest() {
        val flags = context.applicationInfo.flags
        assertEquals(0, flags and ApplicationInfo.FLAG_ALLOW_BACKUP)
    }

    // ---------------- 낮음: 홈 문구·수동 입력 보존·자동 동기화 토글 ----------------

    private fun allViews(root: View): List<View> {
        val out = ArrayList<View>()
        fun walk(v: View) {
            out.add(v)
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
        return out
    }

    private fun findByTag(activity: MainActivity, tag: String): View? =
        allViews(activity.window.decorView).firstOrNull { it.tag == tag }

    private fun hasTextContaining(activity: MainActivity, part: String): Boolean =
        allViews(activity.window.decorView).any { it is TextView && it.text.toString().contains(part) }

    @Test
    fun homeCopyDoesNotClaimOfflineOnly() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        assertFalse(hasTextContaining(activity, "인터넷 없이"))
        assertTrue(hasTextContaining(activity, "캡처·인식 결과는 폰 밖으로 보내지 않아"))
        assertTrue(hasTextContaining(activity, "v1.0.5"))
    }

    @Test
    fun manualInputSurvivesResumeRebuild() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        (findByTag(activity, "edit_manual") as EditText).setText("베로니카 휴고")
        controller.pause().resume()
        val edit = findByTag(activity, "edit_manual") as EditText
        assertEquals("베로니카 휴고", edit.text.toString())
    }

    @Test
    fun autoSyncTogglePersistsChoice() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        findByTag(activity, "tab_3")!!.performClick()
        val toggle = findByTag(activity, "btn_auto_sync_toggle") as TextView
        assertNotNull(toggle)
        assertTrue(toggle.text.toString().contains("켜짐"))
        toggle.performClick()
        val prefs = context.getSharedPreferences(MainActivity.PREFS_AUTO_SYNC, Context.MODE_PRIVATE)
        assertFalse(prefs.getBoolean(MainActivity.KEY_AUTO_SYNC_ENABLED, true))
        val after = findByTag(activity, "btn_auto_sync_toggle") as TextView
        assertTrue(after.text.toString().contains("꺼짐"))
    }
}
