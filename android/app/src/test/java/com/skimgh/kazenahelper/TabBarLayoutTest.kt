package com.skimgh.kazenahelper

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs

/**
 * 하단 탭바 기하 검증 + 홈 가이드 카드 레이아웃·시스템 바 인셋 검증 (Robolectric).
 * 화면 폭 320dp / 360dp / 412dp에서 실제 measure/layout 좌표를 재서 확인한다.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TabBarLayoutTest {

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

    private fun dp(activity: MainActivity, value: Int): Int =
        (value * activity.resources.displayMetrics.density + 0.5f).toInt()

    private fun layoutAt(activity: MainActivity, widthDp: Int, heightDp: Int = 800) {
        val density = activity.resources.displayMetrics.density
        val w = (widthDp * density + 0.5f).toInt()
        val h = (heightDp * density + 0.5f).toInt()
        val decor = activity.window.decorView
        decor.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
        )
        decor.layout(0, 0, w, h)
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

    private fun find(activity: MainActivity, tag: String): View? =
        allViews(activity.window.decorView).firstOrNull { it.tag == tag }

    /** root 기준 왼쪽 좌표. */
    private fun leftIn(root: View, v: View): Int {
        var x = 0
        var cur: View? = v
        while (cur != null && cur !== root) {
            x += cur.left
            cur = cur.parent as? View
        }
        return x
    }

    private fun topIn(root: View, v: View): Int {
        var y = 0
        var cur: View? = v
        while (cur != null && cur !== root) {
            y += cur.top
            cur = cur.parent as? View
        }
        return y
    }

    private fun colorOf(v: View): Int? =
        (v.background as? GradientDrawable)?.color?.defaultColor

    @Test
    fun bottomNavTabsAreEqualWidthWithCenteredIndicatorAndNeverClip() {
        for (widthDp in listOf(320, 360, 412)) {
            val activity = launch()
            layoutAt(activity, widthDp)
            val density = activity.resources.displayMetrics.density
            val screenW = (widthDp * density + 0.5f).toInt()
            val decor = activity.window.decorView
            val edge = dp(activity, 8)

            for (active in 0..4) {
                // 탭을 하나씩 눌러 활성 표시선이 그 탭 안에서만 움직이는지 확인
                find(activity, "tab_$active")!!.performClick()
                layoutAt(activity, widthDp)

                val tabs = (0..4).map { find(activity, "tab_$it") ?: error("tab_$it 없음") }
                val dots = (0..4).map { find(activity, "tab_indicator_$it") ?: error("tab_indicator_$it 없음") }
                val labels = (0..4).map { find(activity, "tab_label_$it") as? TextView ?: error("tab_label_$it 없음") }
                val ctx = "@${widthDp}dp tab$active"

                // 0) 모든 탭 요소가 0폭·0높이 아님 + 터치 영역 48dp 이상
                for (i in 0..4) {
                    assertTrue("$ctx 탭$i 폭 0", tabs[i].width > 0)
                    assertTrue("$ctx 탭$i 높이 ${tabs[i].height}px < 48dp", tabs[i].height >= dp(activity, 48) - 1)
                    assertTrue("$ctx 탭$i 폭 < 48dp", tabs[i].width >= dp(activity, 48))
                    assertTrue("$ctx 표시선$i 폭 0", dots[i].width > 0 && dots[i].height > 0)
                    assertTrue("$ctx 라벨$i 폭 0", labels[i].width > 0 && labels[i].height > 0)
                    assertTrue("$ctx 탭$i 클릭 불가", tabs[i].isClickable)
                }

                // 1) 5칸 폭 완전 동일
                val widths = tabs.map { it.width }
                assertTrue("$ctx 탭 폭 불균일: $widths", widths.max() - widths.min() <= 1)

                // 2) 화면 가장자리 여백 >= 8dp, 칸 사이 겹침 없음
                val firstLeft = leftIn(decor, tabs[0])
                val lastRight = leftIn(decor, tabs[4]) + tabs[4].width
                assertTrue("$ctx 왼쪽 여백 ${firstLeft}px < 8dp", firstLeft >= edge - 1)
                assertTrue("$ctx 오른쪽 여백 ${screenW - lastRight}px < 8dp", screenW - lastRight >= edge - 1)
                for (i in 0..3) {
                    val tabRight = leftIn(decor, tabs[i]) + tabs[i].width
                    val nextLeft = leftIn(decor, tabs[i + 1])
                    assertTrue("$ctx 탭$i/$i+1 겹침", tabRight <= nextLeft)
                    assertTrue("$ctx 탭$i/$i+1 사이 빈칸 ${nextLeft - tabRight}", abs(tabRight - nextLeft) <= 1)
                }

                // 3) 표시선·라벨이 같은 탭 칸 가운데에 정확히 정렬(±1px)
                for (i in 0..4) {
                    val tabL = leftIn(decor, tabs[i])
                    val tabR = tabL + tabs[i].width
                    val tabCenter = tabL + tabs[i].width / 2f
                    val dotL = leftIn(decor, dots[i])
                    val dotCenter = dotL + dots[i].width / 2f
                    val lblL = leftIn(decor, labels[i])
                    val lblR = lblL + labels[i].width
                    val lblCenter = lblL + labels[i].width / 2f

                    assertTrue(
                        "$ctx 탭$i 표시선-라벨 중심 차이 ${abs(dotCenter - lblCenter)}px",
                        abs(dotCenter - lblCenter) <= 1f
                    )
                    assertTrue(
                        "$ctx 탭$i 표시선-칸 중심 차이 ${abs(dotCenter - tabCenter)}px",
                        abs(dotCenter - tabCenter) <= 1f
                    )
                    assertTrue(
                        "$ctx 탭$i 라벨-칸 중심 차이 ${abs(lblCenter - tabCenter)}px",
                        abs(lblCenter - tabCenter) <= 1f
                    )
                    assertTrue("$ctx 탭$i 라벨이 칸을 벗어남", lblL >= tabL && lblR <= tabR)
                    assertTrue("$ctx 탭$i 표시선이 칸을 벗어남", dotL >= tabL && dotL + dots[i].width <= tabR)

                    // 표시선은 라벨 위
                    val dotTopInTab = dots[i].top
                    val lblTopInTab = labels[i].top
                    assertTrue("$ctx 탭$i 표시선이 라벨 위가 아님", dots[i].bottom <= lblTopInTab)
                    assertTrue("$ctx 탭$i 표시선이 탭 위로 이탈", dotTopInTab >= 0)

                    // 한 줄, 말줄임 없음, 글자가 라벨 폭을 넘지 않음
                    assertEquals("$ctx 탭$i 줄바꿈 발생", 1, labels[i].lineCount)
                    val layout = labels[i].layout
                    assertNotNull("$ctx 탭$i layout 없음", layout)
                    assertEquals("$ctx 탭$i 말줄임 발생", 0, layout!!.getEllipsisCount(0))
                    assertTrue(
                        "$ctx 탭$i 글자 넘침 ${layout.getLineWidth(0)} > ${labels[i].width}",
                        layout.getLineWidth(0) <= labels[i].width + 1f
                    )
                }

                // 4) 라벨끼리 겹치지 않음
                for (i in 0..3) {
                    val r = leftIn(decor, labels[i]) + labels[i].width
                    val lNext = leftIn(decor, labels[i + 1])
                    assertTrue("$ctx 라벨$i/$i+1 겹침", r <= lNext)
                }

                // 5) 활성 탭에만 민트 표시선 + 밝은 굵은 글씨, 나머지는 어두운 글씨
                val activeIndices = (0..4).filter { colorOf(dots[it]) == Palette.TEAL }
                assertEquals("$ctx 활성 표시선이 하나가 아님: $activeIndices", listOf(active), activeIndices)
                for (i in 0..4) {
                    val selected = i == active
                    if (selected) {
                        assertEquals("$ctx 탭$i 라벨 색", Palette.TEXT, labels[i].currentTextColor)
                        assertTrue("$ctx 탭$i 라벨 굵기", labels[i].typeface.style and Typeface.BOLD != 0)
                    } else {
                        assertEquals("$ctx 탭$i 라벨 색", Palette.MUTED, labels[i].currentTextColor)
                        assertTrue("$ctx 탭$i 라벨 굵기", labels[i].typeface.style and Typeface.BOLD == 0)
                    }
                }
            }
            activity.finish()
        }
    }

    @Test
    fun tabLabelsAreShortKoreanTitlesAndVersionBadgeReadsBuildVersion() {
        val activity = launch()
        layoutAt(activity, 360)
        val titles = (0..4).map { (find(activity, "tab_label_$it") as TextView).text.toString() }
        assertEquals(listOf("홈·오버레이", "검색", "캐릭·카드", "체크", "일정·쿠폰"), titles)
        val texts = allViews(activity.window.decorView).filterIsInstance<TextView>().map { it.text.toString() }
        assertTrue("헤더 버전 배지가 v1.1.1이 아님", texts.contains("v1.1.2"))
    }

    @Test
    fun rootAppliesSystemBarAndImeInsetsSoTabBarSitsAboveNavigationBar() {
        val activity = launch()
        val decor = activity.window.decorView
        val content = activity.findViewById<ViewGroup>(android.R.id.content)
        val root = content.getChildAt(0)
        val density = activity.resources.displayMetrics.density

        val bars = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.systemBars(), Insets.of(0, 63, 0, 126))
            .build()
        ViewCompat.dispatchApplyWindowInsets(root, bars)
        assertEquals((63 * density).toInt(), root.paddingTop)
        assertEquals((126 * density).toInt(), root.paddingBottom)

        layoutAt(activity, 360)
        val tabBar = find(activity, "tab_0")!!.parent as View
        val tabBarBottom = topIn(decor, tabBar) + tabBar.height
        assertEquals(
            "탭바 하단이 내비게이션 바 인셋(${(126 * density).toInt()}px) 위에 있어야 함",
            root.height - (126 * density).toInt(),
            tabBarBottom
        )

        // 키보드가 내비게이션 바보다 더 높이 올라오면 그만큼 더 띄운다
        val withIme = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.systemBars(), Insets.of(0, 63, 0, 126))
            .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, 300))
            .build()
        ViewCompat.dispatchApplyWindowInsets(root, withIme)
        assertEquals((300 * density).toInt(), root.paddingBottom)
        activity.finish()
    }

    @Test
    fun homeGuideCardsFitScreenAt360dpWithNoOverflowOrEmoji() {
        val activity = launch()
        layoutAt(activity, 360)
        val decor = activity.window.decorView
        val density = activity.resources.displayMetrics.density
        val screenW = (360 * density + 0.5f).toInt()

        val cardTags = listOf(
            "home_usage_card",
            "home_party_guide_card",
            "home_chaos_route_card",
            "check_preset_card",
            "check_fav_card",
            "check_target_card"
        )
        // 홈 탭 카드 3개
        for (tag in cardTags.take(3)) {
            val card = find(activity, tag)
            assertNotNull("$tag 카드 없음", card)
            val cardL = leftIn(decor, card!!)
            val cardR = cardL + card.width
            assertTrue("$tag 폭 0", card.width > 0)
            assertTrue("$tag 화면 넘침", cardL >= dp(activity, 10) && cardR <= screenW - dp(activity, 10))
            val texts = allViews(card).filterIsInstance<TextView>()
            assertTrue("$tag 텍스트 없음", texts.isNotEmpty())
            for (tv in texts) {
                val l = leftIn(decor, tv)
                val r = l + tv.width
                assertTrue("$tag '${tv.text}' 폭 0", tv.width > 0 && tv.height > 0)
                assertTrue("$tag '${tv.text}' 카드 밖으로 넘침 ($l..$r vs $cardL..$cardR)", l >= cardL && r <= cardR + 1)
                assertNoEmoji(tv.text.toString())
            }
        }

        // 체크 탭 카드 3개
        find(activity, "tab_3")!!.performClick()
        layoutAt(activity, 360)
        for (tag in cardTags.drop(3)) {
            val card = find(activity, tag)
            assertNotNull("$tag 카드 없음", card)
            val cardL = leftIn(decor, card!!)
            val cardR = cardL + card.width
            assertTrue("$tag 폭 0", card.width > 0)
            assertTrue("$tag 화면 넘침", cardL >= dp(activity, 10) && cardR <= screenW - dp(activity, 10))
            for (tv in allViews(card).filterIsInstance<TextView>()) {
                assertTrue("$tag '${tv.text}' 폭 0", tv.width > 0 && tv.height > 0)
                assertTrue(
                    "$tag '${tv.text}' 카드 밖으로 넘침",
                    leftIn(decor, tv) >= cardL && leftIn(decor, tv) + tv.width <= cardR + 1
                )
                assertNoEmoji(tv.text.toString())
            }
        }

        // 다섯 탭 전체 문구에 유니코드 이모지 없음
        for (tab in 0..4) {
            find(activity, "tab_$tab")!!.performClick()
            layoutAt(activity, 360)
            for (tv in allViews(decor).filterIsInstance<TextView>()) {
                assertNoEmoji(tv.text.toString())
            }
        }
        activity.finish()
    }

    private fun assertNoEmoji(text: String) {
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val emoji = Character.isSupplementaryCodePoint(cp) ||
                cp == 0xFE0F || cp == 0x200D ||
                (cp in 0x1F000..0x1FAFF) || (cp in 0xE0020..0xE007F)
            assertTrue("이모지 문자 U+%04X in '%s'".format(cp, text), !emoji)
            i += Character.charCount(cp)
        }
    }
}
