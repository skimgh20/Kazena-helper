package com.skimgh.kazenahelper

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.view.View
import android.view.ViewGroup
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
import org.robolectric.shadows.ShadowAlertDialog

/**
 * v1.1.3: 홈 탭 공략 가이드 모음 UI (카테고리 칩·목록·상세 다이얼로그·원문 열기).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GuideLibraryUiTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        MainActivity.autoSyncEnabled = false
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("kazena_checklist", Context.MODE_PRIVATE).edit().clear().commit()
        DataRepository(context).cacheFile().delete()
    }

    private fun launch(): MainActivity =
        Robolectric.buildActivity(MainActivity::class.java).setup().get()

    private fun allViews(root: View): List<View> {
        val out = ArrayList<View>()
        fun walk(v: View) {
            out.add(v)
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
        return out
    }

    private fun findByTag(root: View, tag: String): View? =
        allViews(root).firstOrNull { it.tag == tag }

    private fun hasText(root: View, part: String): Boolean =
        allViews(root).any { it is TextView && it.text.toString().contains(part) }

    private fun visibleText(root: View): String =
        allViews(root).filterIsInstance<TextView>().joinToString("\n") { it.text.toString() }

    @Test
    fun homeShowsGuideLibraryWithCategoriesAndAllTwelveRows() {
        val activity = launch()
        val root = activity.window.decorView
        assertNotNull(findByTag(root, "home_guide_library_card"))
        assertTrue(hasText(root, "공략 가이드 모음"))
        assertTrue(hasText(root, "총 12편"))
        for (cat in listOf("전체") + GuideLibrary.CATEGORIES) {
            assertNotNull("카테고리 칩 없음: $cat", findByTag(root, "guide_cat_$cat"))
        }
        for (g in GuideLibrary.GUIDES) {
            assertNotNull("가이드 행 없음: ${g.title}", findByTag(root, "guide_row_${g.id}"))
            assertTrue("제목이 보이지 않음: ${g.title}", hasText(root, g.title))
        }

        // 카테고리 칩을 누르면 그 카테고리 행만 남는다
        findByTag(root, "guide_cat_시즌")!!.performClick()
        assertNotNull(findByTag(root, "guide_row_193159802"))
        assertNull(findByTag(root, "guide_row_190991484"))
        assertTrue(hasText(root, "시즌 6 업적 공략"))

        findByTag(root, "guide_cat_입문·유입")!!.performClick()
        assertNotNull(findByTag(root, "guide_row_186782680"))
        assertNotNull(findByTag(root, "guide_row_183166674"))
        assertNull(findByTag(root, "guide_row_188438174"))

        findByTag(root, "guide_cat_전체")!!.performClick()
        assertNotNull(findByTag(root, "guide_row_190991484"))
        assertNotNull(findByTag(root, "guide_row_193159802"))
    }

    @Test
    fun guideLibraryCopyOnHomeHasNoRawUrlsOrPostNumbers() {
        val activity = launch()
        val texts = visibleText(activity.window.decorView)
        assertFalse("홈 탭에 URL 노출", texts.contains("http"))
        assertFalse("홈 탭에 게시글 번호 노출", Regex("\\d{6,}").containsMatchIn(texts))
    }

    @Test
    fun tappingGuideOpensStructuredDialogAndSourceButtonOpensOriginal() {
        val activity = launch()
        findByTag(activity.window.decorView, "guide_row_190991484")!!.performClick()
        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        assertNotNull("가이드 상세 다이얼로그가 열려야 함", dialog)
        val root = dialog!!.window!!.decorView

        assertTrue(hasText(root, "숙제 리스트"))
        assertTrue(hasText(root, "한눈에"))
        assertTrue(hasText(root, "일일 숙제"))
        assertTrue(hasText(root, "카오스 위임 1회"))
        assertTrue(hasText(root, "주간 숙제"))
        assertTrue(hasText(root, "월간 숙제"))
        assertTrue(hasText(root, "작성자 미표시 · 2026-12-02"))

        // 상세 화면에도 URL·게시글 번호를 노출하지 않는다
        val texts = visibleText(root)
        assertFalse("상세에 URL 노출", texts.contains("http"))
        assertFalse("상세에 게시글 번호 노출", Regex("\\d{6,}").containsMatchIn(texts))

        val source = findByTag(root, "btn_guide_source")
        assertNotNull("원문 열기 버튼 없음", source)
        assertEquals("원문 열기", (source as TextView).text.toString())
        source.performClick()
        val started = shadowOf(activity).nextStartedActivity
        assertNotNull("원문 열기가 시작돼야 함", started)
        assertEquals(Intent.ACTION_VIEW, started.action)
        assertEquals(GuideLibrary.find("190991484")!!.url, started.data.toString())
        dialog.dismiss()
    }

    @Test
    fun linkOnlyGuideShowsHonestStatusBadgeAndExplanation() {
        val activity = launch()
        findByTag(activity.window.decorView, "guide_row_169321029")!!.performClick()
        val dialog = ShadowAlertDialog.getLatestAlertDialog()!!
        val root = dialog.window!!.decorView
        assertTrue(hasText(root, "원문 링크만"))
        assertTrue(hasText(root, "본문 텍스트가 비어 있어"))
        assertTrue(hasText(root, "원문 링크만 수록"))
        dialog.dismiss()
    }

    @Test
    fun relatedLinkButtonsOpenTheirOwnSites() {
        val activity = launch()
        findByTag(activity.window.decorView, "guide_row_186782680")!!.performClick()
        val dialog = ShadowAlertDialog.getLatestAlertDialog()!!
        val root = dialog.window!!.decorView
        assertTrue(hasText(root, "CZN 메타덱스 열기"))
        assertTrue(hasText(root, "전투원 조합가이드 열기"))
        assertFalse(visibleText(root).contains("http"))
        val btn = allViews(root).filterIsInstance<TextView>()
            .firstOrNull { it.text.toString() == "CZN 메타덱스 열기" }
        assertNotNull(btn)
        btn!!.performClick()
        val started = shadowOf(activity).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, started.action)
        assertEquals("https://cznmetadecks.com/ko/meta", started.data.toString())
        dialog.dismiss()
    }

    @Test
    fun indexButtonOpensIntegratedPostLink() {
        val activity = launch()
        val indexBtn = findByTag(activity.window.decorView, "btn_guide_index")
        assertNotNull(indexBtn)
        assertEquals("CZN 통합 정보글 열기", (indexBtn as TextView).text.toString())
        indexBtn.performClick()
        val started = shadowOf(activity).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, started.action)
        assertEquals(GuideLibrary.INDEX_URL, started.data.toString())
    }

    @Test
    fun categoryFilterSurvivesTabSwitch() {
        val activity = launch()
        findByTag(activity.window.decorView, "guide_cat_공략 사이트")!!.performClick()
        val tab2 = findByTag(activity.window.decorView, "tab_2")
        assertNotNull(tab2)
        tab2!!.performClick()
        val tab0 = findByTag(activity.window.decorView, "tab_0")
        tab0!!.performClick()
        assertNotNull(findByTag(activity.window.decorView, "guide_row_187296420"))
        assertNull(findByTag(activity.window.decorView, "guide_row_190991484"))
    }
}
