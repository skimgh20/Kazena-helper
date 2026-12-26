package com.skimgh.kazenahelper

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView

/** 다크 게이밍 테마 색. 이모지 없이 색·모양 배지로만 표현한다. */
object Palette {
    val BG = 0xFF0B0E14.toInt()
    val SURFACE = 0xFF141A24.toInt()
    val SURFACE2 = 0xFF1C2431.toInt()
    val BORDER = 0xFF273143.toInt()
    val ACCENT = 0xFF7C5CFF.toInt()
    val ACCENT_DIM = 0xFF2A2350.toInt()
    val TEAL = 0xFF35D0BA.toInt()
    val TEAL_DIM = 0xFF123530.toInt()
    val WARN = 0xFFFF5D6C.toInt()
    val WARN_DIM = 0xFF3A1A22.toInt()
    val GOLD = 0xFFF5C451.toInt()
    val GOLD_DIM = 0xFF3A3020.toInt()
    val TEXT = 0xFFE9EDF6.toInt()
    val MUTED = 0xFF8E99AE.toInt()
    val OVERLAY_CARD = 0xEE10151F.toInt()
}

fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()
fun Context.dpF(value: Float): Float = value * resources.displayMetrics.density

fun Context.roundedBg(color: Int, radiusDp: Float, strokeDp: Float = 0f, strokeColor: Int = 0): GradientDrawable {
    val d = GradientDrawable()
    d.shape = GradientDrawable.RECTANGLE
    d.cornerRadius = dpF(radiusDp)
    d.setColor(color)
    if (strokeDp > 0f) d.setStroke(dpF(strokeDp).toInt().coerceAtLeast(1), strokeColor)
    return d
}

fun Context.ovalBg(color: Int): GradientDrawable {
    val d = GradientDrawable()
    d.shape = GradientDrawable.OVAL
    d.setColor(color)
    return d
}

fun Context.textView(
    text: String,
    sizeSp: Float = 14f,
    color: Int = Palette.TEXT,
    bold: Boolean = false
): TextView {
    val tv = TextView(this)
    tv.text = text
    tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
    tv.setTextColor(color)
    tv.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    tv.includeFontPadding = false
    return tv
}

fun Context.badgeView(text: String, fg: Int, bg: Int, sizeSp: Float = 11f): TextView {
    val tv = textView(text, sizeSp, fg, bold = true)
    tv.setBackground(roundedBg(bg, 6f))
    tv.setPadding(dp(7), dp(3), dp(7), dp(3))
    return tv
}

/** 둥근 사각 버튼(TextView 기반 — 테마 대소문자 변형 없이 다크 톤 유지). */
fun Context.pillButton(
    text: String,
    bg: Int,
    fg: Int = Palette.TEXT,
    strokeColor: Int? = null,
    sizeSp: Float = 14f,
    onClick: () -> Unit
): TextView {
    val tv = textView(text, sizeSp, fg, bold = true)
    tv.gravity = Gravity.CENTER
    tv.setBackground(roundedBg(bg, 12f, if (strokeColor != null) 1f else 0f, strokeColor ?: 0))
    tv.setPadding(dp(14), dp(11), dp(14), dp(11))
    tv.isClickable = true
    tv.isFocusable = true
    tv.setOnClickListener { onClick() }
    return tv
}

/** 카드 컨테이너 (세로 LinearLayout). */
fun Context.cardView(): LinearLayout {
    val ll = LinearLayout(this)
    ll.orientation = LinearLayout.VERTICAL
    ll.setBackground(roundedBg(Palette.SURFACE, 16f, 1f, Palette.BORDER))
    ll.setPadding(dp(14), dp(14), dp(14), dp(14))
    return ll
}

fun Context.space(heightDp: Int): View {
    val v = View(this)
    v.layoutParams = LinearLayout.LayoutParams(1, dp(heightDp))
    return v
}

/** 가로 간격(폭 w dp). */
fun Context.hspace(widthDp: Int): View {
    val v = View(this)
    v.layoutParams = LinearLayout.LayoutParams(dp(widthDp), 1)
    return v
}

/** 목록 구분선. */
fun Context.divider(topMargin: Int = 0): View {
    val v = View(this)
    v.setBackgroundColor(Palette.BORDER)
    val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1).coerceAtLeast(1))
    lp.topMargin = dp(topMargin)
    v.layoutParams = lp
    return v
}

fun Context.marginParams(w: Int = LinearLayout.LayoutParams.MATCH_PARENT, h: Int = LinearLayout.LayoutParams.WRAP_CONTENT, top: Int = 0): LinearLayout.LayoutParams {
    val lp = LinearLayout.LayoutParams(w, h)
    lp.topMargin = dp(top)
    return lp
}

/** 줄바꿈되는 칩 배치(FlowLayout). 체크리스트 칩 목록에 쓴다. */
class ChipFlow(context: Context) : ViewGroup(context) {
    private val hGap = context.dp(6)
    private val vGap = context.dp(6)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val widthSize = MeasureSpec.getSize(widthMeasureSpec)
        val widthMode = MeasureSpec.getMode(widthMeasureSpec)
        val maxWidth = if (widthMode == MeasureSpec.UNSPECIFIED) Int.MAX_VALUE else widthSize
        var rowWidth = 0
        var totalHeight = 0
        var rowHeight = 0
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == GONE) continue
            child.measure(
                MeasureSpec.makeMeasureSpec(maxWidth, MeasureSpec.AT_MOST),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            )
            val cw = child.measuredWidth
            val ch = child.measuredHeight
            if (rowWidth > 0 && rowWidth + hGap + cw > maxWidth) {
                totalHeight += rowHeight + vGap
                rowWidth = 0
                rowHeight = 0
            }
            rowWidth += (if (rowWidth > 0) hGap else 0) + cw
            rowHeight = maxOf(rowHeight, ch)
        }
        totalHeight += rowHeight
        val measuredWidth = if (widthMode == MeasureSpec.UNSPECIFIED) rowWidth else widthSize
        setMeasuredDimension(measuredWidth + paddingLeft + paddingRight, totalHeight + paddingTop + paddingBottom)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val maxWidth = r - l - paddingLeft - paddingRight
        var x = 0
        var y = paddingTop
        var rowHeight = 0
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == GONE) continue
            val cw = child.measuredWidth
            val ch = child.measuredHeight
            if (x > 0 && x + hGap + cw > maxWidth) {
                x = 0
                y += rowHeight + vGap
                rowHeight = 0
            }
            val left = paddingLeft + if (x > 0) x + hGap else x
            child.layout(left, y, left + cw, y + ch)
            x = (if (x > 0) x + hGap else x) + cw
            rowHeight = maxOf(rowHeight, ch)
        }
    }
}
