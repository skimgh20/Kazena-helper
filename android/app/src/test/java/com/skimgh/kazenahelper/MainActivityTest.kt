package com.skimgh.kazenahelper

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 메인 화면 UI · 권한 흐름 · 탭별 기능 · 체크리스트 저장 테스트 (Robolectric).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MainActivityTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        MainActivity.autoSyncEnabled = false
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("kazena_checklist", Context.MODE_PRIVATE).edit().clear().commit()
        DataRepository(context).cacheFile().delete()
    }

    private fun launch(): MainActivity {
        return Robolectric.buildActivity(MainActivity::class.java).setup().get()
    }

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

    private fun findByText(activity: MainActivity, text: String): View? =
        allViews(activity.window.decorView).firstOrNull { it is TextView && it.text.toString() == text }

    private fun hasTextContaining(activity: MainActivity, part: String): Boolean =
        allViews(activity.window.decorView).any { it is TextView && it.text.toString().contains(part) }

    private fun clickTab(activity: MainActivity, index: Int) {
        val tab = findByTag(activity, "tab_$index")
        assertNotNull("탭 $index 없음", tab)
        tab!!.performClick()
    }

    // ---------------- 매니페스트 ----------------

    @Test
    fun manifestDeclaresPermissionsAndMediaProjectionService() {
        val info = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS or PackageManager.GET_SERVICES
        )
        val perms = (info.requestedPermissions ?: emptyArray()).toSet()
        for (p in listOf(
            Manifest.permission.INTERNET,
            Manifest.permission.ACCESS_NETWORK_STATE,
            Manifest.permission.SYSTEM_ALERT_WINDOW,
            Manifest.permission.FOREGROUND_SERVICE,
            Manifest.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION,
            Manifest.permission.POST_NOTIFICATIONS
        )) {
            assertTrue("권한 누락: $p", perms.contains(p))
        }
        // 접근성 서비스(터치 주입)는 선언하지 않는다 — 읽기 전용 원칙
        assertFalse(perms.contains("android.permission.BIND_ACCESSIBILITY_SERVICE"))
        assertFalse(perms.contains(Manifest.permission.RECORD_AUDIO))

        val service = (info.services ?: emptyArray()).firstOrNull { it.name.endsWith("OverlayService") }
        assertNotNull("OverlayService 선언 없음", service)
        assertFalse(service!!.exported)
        assertTrue(
            "mediaProjection 전경 서비스 타입이 아님",
            service.foregroundServiceType and ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION != 0
        )
    }

    @Test
    fun appStringResourcesStayNeutral() {
        val forbidden = listOf("달래", "까망이", "뮤즈")
        val ids = listOf(
            R.string.app_name, R.string.overlay_channel_name, R.string.overlay_notification_title,
            R.string.overlay_notification_text, R.string.overlay_notification_stop
        )
        for (id in ids) {
            val value = context.getString(id)
            for (word in forbidden) assertFalse("금지 문자열 '$word' in $value", value.contains(word))
            assertNull("금지 문자열(개인정보) in $value", PrivacyCheck.findForbidden(value))
        }
        assertEquals("카제나 헬퍼 모바일", context.getString(R.string.app_name))
    }

    // ---------------- 홈 탭 ----------------

    @Test
    fun homeTabShowsOverlayControlsAndPermissionChecklist() {
        val activity = launch()
        assertTrue(hasTextContaining(activity, "카제나 헬퍼 모바일"))
        assertTrue(hasTextContaining(activity, "플로팅 버블"))
        assertTrue(hasTextContaining(activity, "다른 앱 위에 표시"))
        assertTrue(hasTextContaining(activity, "화면 캡처"))
        assertTrue(hasTextContaining(activity, "알림"))
        assertTrue(hasTextContaining(activity, "읽기 전용"))
        val toggle = findByTag(activity, "btn_overlay_toggle")
        assertNotNull(toggle)
        assertEquals("오버레이 시작", (toggle as TextView).text.toString())
        assertTrue(hasTextContaining(activity, "권한 상태"))
        // 5개 탭 (v1.1.0에서 검색 탭 추가)
        for (i in 0..4) assertNotNull("탭 $i", findByTag(activity, "tab_$i"))
    }

    @Test
    fun overlayToggleWithoutPermissionGuidesToSettings() {
        val activity = launch()
        assertFalse("Robolectric 기본 상태는 오버레이 권한 없음", Settings.canDrawOverlays(activity))
        findByTag(activity, "btn_overlay_toggle")!!.performClick()
        val started = shadowOf(activity).nextStartedActivity
        assertNotNull("설정 안내가 열려야 함", started)
        assertEquals(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, started.action)
        assertTrue(started.data.toString().contains(activity.packageName))
    }

    @Test
    fun manualJudgeShowsPickAndRanking() {
        val activity = launch()
        val edit = findByTag(activity, "edit_manual") as EditText
        edit.setText("베로니카 휴고")
        findByTag(activity, "btn_manual_judge")!!.performClick()
        assertTrue(hasTextContaining(activity, "1순위: 베로니카 (전투원)"))
        assertTrue(hasTextContaining(activity, "선택지 순위"))
        assertTrue(hasTextContaining(activity, "휴고"))
        assertTrue(hasTextContaining(activity, "점수"))
    }

    @Test
    fun manualJudgeEmptyTextShowsError() {
        val activity = launch()
        findByTag(activity, "btn_manual_judge")!!.performClick()
        assertTrue(hasTextContaining(activity, "선택지 이름을 먼저 적어줘"))
    }

    @Test
    fun manualJudgeUsesChecklistTargetsAnnotation() {
        val store = ChecklistStore(context)
        store.save(ChecklistRules.Checklist(favorites = listOf("베로니카"), targets = listOf("숨돌리기")))
        val activity = launch()
        val edit = findByTag(activity, "edit_manual") as EditText
        edit.setText("숨돌리기 속사탄")
        findByTag(activity, "btn_manual_judge")!!.performClick()
        assertTrue(hasTextContaining(activity, "체크리스트 목표 카드"))
    }

    // ---------------- 캐릭·카드 탭 ----------------

    @Test
    fun characterTabSearchFilterAndExpand() {
        val activity = launch()
        clickTab(activity, 2)
        val edit = findByTag(activity, "edit_combat_search") as EditText
        edit.setText("베로니카")
        assertNotNull(findByTag(activity, "combat_row_베로니카"))
        assertNull("검색으로 걸러져야 함", findByTag(activity, "combat_row_휴고"))

        // 행을 누르면 카드·운영 메모가 펼쳐진다
        findByTag(activity, "combat_row_베로니카")!!.performClick()
        assertTrue(hasTextContaining(activity, "숨돌리기"))
        assertTrue(hasTextContaining(activity, "복제 추천"))
        assertTrue(hasTextContaining(activity, "제거 추천"))
        assertTrue(hasTextContaining(activity, "운영"))

        // 다시 누르면 접힌다
        findByTag(activity, "combat_row_베로니카")!!.performClick()
        assertFalse(hasTextContaining(activity, "확인된 카드 9장"))
    }

    @Test
    fun characterTabJobFilterAndSpecialPool() {
        val activity = launch()
        clickTab(activity, 2)
        // 직업 필터: 뱅가드
        findByTag(activity, "filter_chip_뱅가드")!!.performClick()
        assertNotNull(findByTag(activity, "combat_row_칼리페"))
        assertNull(findByTag(activity, "combat_row_베로니카"))
        // 특별 구조 요청 풀 카드
        assertTrue(hasTextContaining(activity, "특별 구조 요청 풀"))
        assertTrue(hasTextContaining(activity, "오를레아"))
        assertTrue(hasTextContaining(activity, "진행 규칙"))
        // 필터 초기화
        findByTag(activity, "filter_chip_전체")!!.performClick()
        assertNotNull(findByTag(activity, "combat_row_베로니카"))
    }

    // ---------------- 체크 탭 ----------------

    @Test
    fun checkTabPresetTogglesFavoritesAndTargets() {
        val activity = launch()
        clickTab(activity, 3)
        // 프리셋: 메이린·베로니카·레이
        val preset = findByText(activity, "메이린·베로니카·레이")
        assertNotNull(preset)
        preset!!.performClick()
        val validC = DataRepository(activity).loadBundled().allCombatants.toSet()
        var loaded = ChecklistStore(activity).load(validC, null)
        assertEquals(listOf("메이린", "베로니카", "레이"), loaded.favorites)
        assertTrue(hasTextContaining(activity, "즐겨찾기 3명"))

        // 칩으로 즐겨찾기 추가/해제
        findByTag(activity, "fav_chip_미카")!!.performClick()
        loaded = ChecklistStore(activity).load(validC, null)
        assertEquals(listOf("메이린", "베로니카", "레이", "미카"), loaded.favorites)

        // 목표 카드 검색 후 선택
        val cardEdit = findByTag(activity, "edit_card_search") as EditText
        cardEdit.setText("검의 비")
        val chip = findByTag(activity, "card_chip_검의 비")
        assertNotNull(chip)
        chip!!.performClick()
        loaded = ChecklistStore(activity).load(validC, null)
        assertEquals(listOf("검의 비"), loaded.targets)
        assertTrue(hasTextContaining(activity, "목표 1장"))

        // 조합 현황(즐겨찾기 기준) 표시
        assertTrue(hasTextContaining(activity, "조합 현황"))
        assertTrue(hasTextContaining(activity, "아르페지오 테네브리아"))

        // 전체 해제
        findByText(activity, "전체 해제")!!.performClick()
        loaded = ChecklistStore(activity).load(validC, null)
        assertEquals(emptyList<String>(), loaded.favorites)
        assertEquals(emptyList<String>(), loaded.targets)
    }

    // ---------------- 일정·쿠폰 탭 ----------------

    @Test
    fun scheduleTabShowsCouponDDayAndSyncButton() {
        val activity = launch()
        clickTab(activity, 4)
        assertTrue(hasTextContaining(activity, "ROAD2027MAP"))
        assertTrue(hasTextContaining(activity, "크리스탈 1,000개"))
        assertTrue(hasTextContaining(activity, "시즌6 픽업 일정"))
        assertTrue(hasTextContaining(activity, "이벤트"))
        assertTrue(hasTextContaining(activity, "데이터 동기화"))
        // D-Day 배지(현재 시각 기준 어떤 형태든)가 붙는다
        val badgeRegex = Regex("^(D-\\d+|오늘 마감|마감|진행 중|D-\\d+ 시작)$")
        val badges = allViews(activity.window.decorView).filterIsInstance<TextView>()
            .map { it.text.toString() }.filter { badgeRegex.matches(it) }
        assertTrue("D-Day 배지가 없음", badges.isNotEmpty())

        // 쿠폰 코드 복사
        findByText(activity, "코드 복사")!!.performClick()
        val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals("ROAD2027MAP", cm.primaryClip!!.getItemAt(0).text.toString())
    }

    @Test
    fun tabSwitchingKeepsDataConsistent() {
        val activity = launch()
        clickTab(activity, 4)
        assertTrue(hasTextContaining(activity, "기준일 2026-12-29"))
        clickTab(activity, 2)
        assertTrue(hasTextContaining(activity, "카드 데이터 기준일 2026-12-29"))
        clickTab(activity, 0)
        assertTrue(hasTextContaining(activity, "플로팅 버블"))
    }

    @Test
    fun homeTabShowsUsageGuidePartyGuideAndChaosRoute() {
        val activity = launch()
        // 3초 사용법
        assertTrue(hasTextContaining(activity, "이 앱 뭐 하는 앱이야?"))
        assertTrue(hasTextContaining(activity, "3초 사용법"))
        assertTrue(hasTextContaining(activity, "게임 중 버블 톡"))
        assertTrue(hasTextContaining(activity, "캐릭·카드 탭"))
        assertTrue(hasTextContaining(activity, "체크·일정 탭"))
        assertTrue(hasTextContaining(activity, "1순위와 이유"))
        assertTrue(hasTextContaining(activity, "누구에게 줄지"))
        assertTrue(hasTextContaining(activity, "검색 탭"))
        // 내 파티 제거·선택 한눈에 (파티 없음 → 역할별 기본)
        assertTrue(hasTextContaining(activity, "내 파티 제거·선택 한눈에"))
        assertTrue(hasTextContaining(activity, "역할별 기본 가이드"))
        assertTrue(hasTextContaining(activity, "기본 방어·실드 카드 제거 우선"))
        assertTrue(hasTextContaining(activity, "기본 공격 카드 제거 우선"))
        assertTrue(hasTextContaining(activity, "1층 엘리트·상점 제거 → 2층 물음표 → 붕괴 시 심리 상담"))
        // 카오스 길 선택(동선 가이드)
        assertTrue(hasTextContaining(activity, "카오스 길 선택 (동선 가이드)"))
        assertTrue(hasTextContaining(activity, "물음표(사건) → 상점(노랑) → 엘리트(보라) → 일반 전투(빨강)"))
        assertTrue(hasTextContaining(activity, "외곽 — 여유 있으면 엘리트로 장비·크레딧을 챙기고"))
        assertTrue(hasTextContaining(activity, "중심부 — 물음표(사건) 위주로 복제·신 번뜩임을 노려"))
        assertTrue(hasTextContaining(activity, "'기억 소거' 대신 '심리 상담' 선택"))
        // 헤더 버전
        assertTrue(hasTextContaining(activity, "v1.1.4"))
    }

    @Test
    fun homePartyGuideShowsFavoritePartyRemoveAndPickNotes() {
        val store = ChecklistStore(context)
        store.save(
            ChecklistRules.Checklist(
                favorites = listOf("메이린", "베로니카", "레이", "미카"),
                targets = emptyList()
            )
        )
        val activity = launch()
        assertTrue(hasTextContaining(activity, "즐겨찾기 파티 기준"))
        // 메이린
        assertTrue(hasTextContaining(activity, "화룡호신(기본 방어) 1순위 제거 · 화룡경천(여유 시) · 일격 2장 유지"))
        assertTrue(hasTextContaining(activity, "공방일체 II·승룡각 V·화룡의 보석·향족의 정신 우선"))
        // 베로니카
        assertTrue(hasTextContaining(activity, "기본 공격(속사탄)·금선화의 환상·결심의 펜던트·폭격 준비 제거"))
        assertTrue(hasTextContaining(activity, "숨돌리기·발사 준비·코왈스키 경 우선 (복제: 숨돌리기)"))
        // 레이
        assertTrue(hasTextContaining(activity, "공격 카드 1장은 유지 (2돌 회복 트리거)"))
        assertTrue(hasTextContaining(activity, "공명하는 어둠·암흑 응집 우선 (공격 카드 1장 유지)"))
        // 미카
        assertTrue(hasTextContaining(activity, "기본 공격(물의 화살)·물의 보호막·파도의 가호·소용돌이 제거"))
        assertTrue(hasTextContaining(activity, "물의 근원 우선 (복제 2회)"))
        // 역할 배지
        assertTrue(hasTextContaining(activity, "서포터"))
    }

    @Test
    fun checkTabSubtitlesArePlainAndConcise() {
        val activity = launch()
        clickTab(activity, 3)
        assertTrue(hasTextContaining(activity, "즐겨찾기 0명 · 내 파티를 골라 두면 인식 결과에 표시돼."))
        assertTrue(hasTextContaining(activity, "목표 0장 · 목표 카드를 골라 두면 인식 결과에 표시돼."))
        assertFalse("옛 기술적 문구가 남아 있음", hasTextContaining(activity, "표시가 붙어. 점수는 바뀌지 않아"))
    }

    @Test
    fun privacyCopyInUiHasNoPersonalNames() {
        val activity = launch()
        for (tab in 0..4) {
            clickTab(activity, tab)
            val texts = allViews(activity.window.decorView).filterIsInstance<TextView>().joinToString("\n") { it.text.toString() }
            for (word in listOf("달래", "까망이", "뮤즈")) {
                assertFalse("탭 $tab 에 금지 문자열 '$word'", texts.contains(word))
            }
            assertNull("탭 $tab 에 금지 문자열(개인정보)", PrivacyCheck.findForbidden(texts))
        }
    }
}
