package com.skimgh.kazenahelper

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.time.LocalDate
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

class MainActivity : AppCompatActivity() {

    companion object {
        /** 앱 시작 시 백그라운드 자동 동기화(하루 1회). 단위 테스트에서는 끈다. */
        var autoSyncEnabled: Boolean = true
        const val VERSION_FALLBACK = "1.1.3"
        const val PREFS_AUTO_SYNC = "kazena_auto_sync"
        const val KEY_AUTO_SYNC_ENABLED = "enabled"
        const val KEY_AUTO_SYNC_LAST_DAY = "last_day"
    }

    private lateinit var repository: DataRepository
    private lateinit var checklistStore: ChecklistStore

    private var data: GameData? = null
    private var dataFromCache = false
    private var checklist: ChecklistRules.Checklist = ChecklistRules.Checklist()

    private var currentTab = 0
    private var syncMessage: String? = null
    private var syncOk = true
    private var syncRunning = false
    private var pendingStartAfterNotif = false

    // 탭 안 상태(탭을 다시 그려도 유지)
    private var combatSearch = ""
    private var jobFilter = "전체"
    private var rankFilter = "전체"
    private var elementFilter = "전체"
    private var expandedCombatant: String? = null
    private var cardSearch = ""

    // 수동 판정(홈 탭) — 입력 글자는 onResume 재구성에도 남게 상태로 들고 있는다.
    private var manualInputText = ""
    private var manualResult: Matching.RankResult? = null
    private var manualAdvice: Advisor.Advice? = null
    private var manualOcrText: String? = null
    private var manualError: String? = null
    private var manualLoading = false

    // 빠른 검색 탭 (v1.1.0) — 검색어·결과를 탭 전환에도 유지한다.
    private var searchQuery = ""
    private var searchLines: List<String>? = null
    private var searchLoading = false

    // 공략 가이드 모음 (v1.1.3) — 카테고리 선택·목록 홀더
    private var guideCategory = "전체"
    private var guideChipRow: LinearLayout? = null
    private var guideListHolder: LinearLayout? = null

    // 지금 화면에 붙어 있는 하위 컨테이너(부분 갱신용)
    private var combatListHolder: LinearLayout? = null
    private var checklistCardHolder: LinearLayout? = null
    private var manualResultHolder: LinearLayout? = null
    private var searchResultHolder: LinearLayout? = null

    private lateinit var contentContainer: FrameLayout
    private lateinit var tabBar: LinearLayout

    private val io = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    /** onDestroy의 shutdownNow 뒤에 execute가 불려도 크래시하지 않게 감싼다. */
    private fun ioExecute(onRejected: () -> Unit = {}, task: () -> Unit) {
        try {
            io.execute { task() }
        } catch (e: RejectedExecutionException) {
            onRejected()
        }
    }

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK || result.data == null) {
            toast("화면 캡처를 허용하지 않아 오버레이를 시작하지 않았어.")
            refresh()
            return@registerForActivityResult
        }
        val intent = Intent(this, OverlayService::class.java)
            .setAction(OverlayService.ACTION_START)
            .putExtra(OverlayService.EXTRA_RESULT_CODE, result.resultCode)
            .putExtra(OverlayService.EXTRA_RESULT_DATA, result.data)
        try {
            startForegroundService(intent)
            mainHandler.postDelayed({ refresh() }, 700)
        } catch (e: Exception) {
            toast("오버레이를 시작하지 못했어 (${e.javaClass.simpleName}).")
        }
    }

    private val screenshotLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) analyzeScreenshot(uri)
    }

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (pendingStartAfterNotif) {
            pendingStartAfterNotif = false
            requestProjection()
        }
        if (!granted) toast("알림 권한이 없어도 오버레이는 동작해. 다만 유지 알림은 보이지 않아.")
        refresh()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        repository = DataRepository(this)
        checklistStore = ChecklistStore(this)

        try {
            val loaded = repository.load()
            data = loaded.data
            dataFromCache = loaded.fromCache
        } catch (e: Exception) {
            data = null
        }
        data?.let { d ->
            checklist = checklistStore.load(d.allCombatants.toSet(), d.cardInfo.keys.toSet())
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.BG)
        }
        root.addView(buildHeader())
        contentContainer = FrameLayout(this)
        root.addView(contentContainer, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(divider())
        tabBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Palette.SURFACE)
            setPadding(dp(8), dp(4), dp(8), dp(6))
            isBaselineAligned = false
        }
        root.addView(tabBar)
        setContentView(root)
        applySystemBarInsets(root)

        refresh()
        autoSyncIfNeeded()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onDestroy() {
        io.shutdownNow()
        mainHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    /**
     * Android 15+ edge-to-edge와 갤럭시 3버튼 내비게이션 바 모두에서
     * 하단 탭바가 항상 시스템 바 위에 오도록 인셋을 직접 반영한다.
     */
    private fun applySystemBarInsets(root: View) {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        WindowInsetsControllerCompat(window, root).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            insets
        }
        ViewCompat.requestApplyInsets(root)
    }

    private fun appVersionName(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: VERSION_FALLBACK
    } catch (e: Exception) {
        VERSION_FALLBACK
    }

    // ---------------------------------------------------------------- 기본 UI

    private fun buildHeader(): View {
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(8))
        }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(textView("카제나 헬퍼 모바일", 19f, Palette.TEXT, true))
        col.addView(textView("화면을 읽고 판정만 해 · 조작 없음 · 읽기 전용", 11f, Palette.MUTED).apply { layoutParams = marginParams(top = 3) })
        header.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(badgeView("v${appVersionName()}", Palette.TEXT, Palette.SURFACE2))
        return header
    }

    private fun tabTitles() = listOf("홈·오버레이", "검색", "캐릭·카드", "체크", "일정·쿠폰")

    /**
     * 하단 탭바: 4칸 모두 같은 폭(weight 1)의 탭 컨테이너 안에서
     * 표시선과 라벨을 같은 가운데 정렬로만 배치한다(따로 계산한 오프셋 없음).
     */
    private fun rebuildTabBar() {
        tabBar.removeAllViews()
        for ((i, title) in tabTitles().withIndex()) {
            val selected = i == currentTab
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(2), dp(6), dp(2), dp(6))
                minimumHeight = dp(48)
                isClickable = true
                isFocusable = true
                tag = "tab_$i"
                setOnClickListener {
                    if (currentTab != i) {
                        currentTab = i
                        refresh()
                    }
                }
            }
            val dot = View(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(20), dp(3))
                background = roundedBg(if (selected) Palette.TEAL else Palette.SURFACE, 2f)
                tag = "tab_indicator_$i"
            }
            item.addView(dot)
            val label = textView(title, 11.5f, if (selected) Palette.TEXT else Palette.MUTED, selected).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(6) }
                gravity = Gravity.CENTER
                maxLines = 1
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
                setAutoSizeTextTypeUniformWithConfiguration(9, 12, 1, TypedValue.COMPLEX_UNIT_SP)
                tag = "tab_label_$i"
            }
            item.addView(label)
            tabBar.addView(item, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
    }

    private fun refresh() {
        if (!::tabBar.isInitialized) return
        rebuildTabBar()
        combatListHolder = null
        checklistCardHolder = null
        manualResultHolder = null
        searchResultHolder = null
        guideChipRow = null
        guideListHolder = null
        contentContainer.removeAllViews()
        val view: View = when (currentTab) {
            0 -> buildHomeTab()
            1 -> buildSearchTab()
            2 -> buildCharacterTab()
            3 -> buildCheckTab()
            else -> buildScheduleTab()
        }
        contentContainer.addView(view)
    }

    private fun errorView(): View {
        val tv = textView("번들 데이터를 읽지 못했어. 앱을 다시 설치해줘.", 14f, Palette.WARN)
        tv.setPadding(dp(16), dp(24), dp(16), dp(24))
        return tv
    }

    // ---------------------------------------------------------------- 탭 0: 홈 · 오버레이

    private fun buildHomeTab(): View {
        val d = data ?: return errorView()
        val scroll = ScrollView(this)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(4), dp(14), dp(24))
        }
        scroll.addView(col)

        // 3초 사용법
        col.addView(buildUsageCard())

        // 내 파티 제거·선택 한눈에 (체크 탭 즐겨찾기 기준)
        col.addView(buildPartyGuideCard(d).apply { layoutParams = marginParams(top = 12) })

        val running = OverlayService.isRunning
        val overlay = sectionCard(
            "플로팅 버블",
            "게임 화면 위 버블을 한 번 누르면 지금 화면을 읽어 1순위를, 길게 누르면 내 파티 공략을 띄워."
        )
        overlay.layoutParams = marginParams(top = 12)
        val statusRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = marginParams(top = 10)
        }
        statusRow.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(9), dp(9))
            background = ovalBg(if (running) Palette.TEAL else Palette.MUTED)
        })
        statusRow.addView(hspace(8))
        statusRow.addView(textView(if (running) "실행 중 — 버블을 눌러 인식" else "중지됨", 14f, if (running) Palette.TEAL else Palette.MUTED, true))
        statusRow.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
        statusRow.addView(badgeView("읽기 전용", Palette.TEXT, Palette.SURFACE2))
        overlay.addView(statusRow)

        val toggle = pillButton(
            if (running) "오버레이 끄기" else "오버레이 시작",
            if (running) Palette.WARN_DIM else Palette.ACCENT,
            Palette.TEXT,
            if (running) Palette.WARN else null
        ) { onOverlayToggle() }
        toggle.tag = "btn_overlay_toggle"
        toggle.layoutParams = marginParams(top = 12)
        overlay.addView(toggle)

        overlay.addView(space(14))
        overlay.addView(textView("권한 상태", 12f, Palette.MUTED, true))

        val overlayOk = Settings.canDrawOverlays(this)
        overlay.addView(
            permissionRow(
                "다른 앱 위에 표시",
                if (overlayOk) "허용됨" else "필요 — 설정에서 허용해줘",
                overlayOk,
                if (overlayOk) null else "설정"
            ) { openOverlaySettings() }
        )
        overlay.addView(
            permissionRow(
                "화면 캡처",
                if (running) "허용됨" else "시작할 때 한 번 묻기",
                running,
                null
            ) { }
        )
        val notifOk = Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        overlay.addView(
            permissionRow(
                "알림",
                if (notifOk) "허용됨" else "필요 — 오버레이 유지 알림용",
                notifOk,
                if (!notifOk && Build.VERSION.SDK_INT >= 33) "허용" else null
            ) { requestNotifPermission() }
        )
        overlay.addView(space(10))
        overlay.addView(
            textView(
                "버블을 누를 때만 화면을 읽고, 캡처·인식 결과는 폰 밖으로 보내지 않아. 게임 데이터는 하루 한 번 자동으로 확인할 수 있고 일정 탭에서 끌 수 있어.",
                11f, Palette.MUTED
            )
        )
        col.addView(overlay)

        // 카오스 길 선택(동선 가이드)
        col.addView(buildChaosRouteCard().apply { layoutParams = marginParams(top = 12) })

        // 공략 가이드 모음 (v1.1.3)
        col.addView(buildGuideLibraryCard().apply { layoutParams = marginParams(top = 12) })

        // 수동 판정
        val manual = sectionCard(
            "스크린샷 · 직접 입력으로 확인",
            "오버레이 없이 선택지 이름을 적거나 스크린샷으로 바로 확인해."
        )
        manual.layoutParams = marginParams(top = 12)
        val edit = EditText(this).apply {
            hint = "예: 베로니카 휴고 메이린"
            setText(manualInputText)
            setSelection(text.length)
            addTextChangedListener(afterTextChanged { s -> manualInputText = s.toString() })
            setTextColor(Palette.TEXT)
            setHintTextColor(Palette.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setBackground(roundedBg(Palette.SURFACE2, 12f, 1f, Palette.BORDER))
            setPadding(dp(12), dp(11), dp(12), dp(11))
            isSingleLine = true
            tag = "edit_manual"
        }
        edit.layoutParams = marginParams(top = 10)
        manual.addView(edit)
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = marginParams(top = 10)
        }
        val rankBtn = pillButton("판정", Palette.ACCENT) { manualJudge(edit.text.toString()) }
        rankBtn.tag = "btn_manual_judge"
        btnRow.addView(rankBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        btnRow.addView(hspace(8))
        val shotBtn = pillButton("스크린샷 선택", Palette.SURFACE2, Palette.TEXT, Palette.BORDER) {
            try {
                screenshotLauncher.launch("image/*")
            } catch (e: Exception) {
                toast("스크린샷 선택 창을 열지 못했어.")
            }
        }
        shotBtn.tag = "btn_screenshot"
        btnRow.addView(shotBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        manual.addView(btnRow)

        val holder = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        manualResultHolder = holder
        manual.addView(holder)
        renderManualResult()
        col.addView(manual)

        col.addView(textView("데이터 기준일 ${d.dataDate} · 카드 ${d.cardDataDate}", 11f, Palette.MUTED).apply {
            layoutParams = marginParams(top = 14)
        })
        return scroll
    }

    private fun buildUsageCard(): LinearLayout {
        val card = sectionCard("이 앱 뭐 하는 앱이야?", "3초 사용법 — 이 세 가지만 알면 돼.")
        card.tag = "home_usage_card"
        card.addView(
            guideNumberRow(
                "1", "게임 중 버블 톡",
                "번뜩임 3장, 카오스 '?' 이벤트, 장비가 떴을 때 버블을 누르면 화면을 읽어 1순위와 이유, 누구에게 줄지(이벤트 보상까지) 게임 위에 띄워.",
                Palette.TEAL
            )
        )
        card.addView(
            guideNumberRow(
                "2", "캐릭·카드 탭",
                "캐릭터별 고유 카드, 복제·제거 추천, 세이브 데이터 공략을 바로 찾아봐.",
                Palette.ACCENT
            )
        )
        card.addView(
            guideNumberRow(
                "3", "체크·일정 탭",
                "내 파티와 목표 카드를 체크해 두면 인식 결과에 표시되고, 쿠폰·픽업 마감 D-Day를 모아 봐.",
                Palette.GOLD
            )
        )
        card.addView(
            guideNumberRow(
                "4", "검색 탭",
                "이벤트·장비·번뜩임 이름을 직접 적어 1초 만에 찾고, 내 파티 3명 중 누구에게 추천인지 확인해.",
                Palette.ACCENT
            )
        )
        return card
    }

    private fun guideNumberRow(number: String, title: String, body: String, accent: Int): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = marginParams(top = 10)
        }
        row.addView(textView(number, 11f, Palette.BG, bold = true).apply {
            gravity = Gravity.CENTER
            setBackground(ovalBg(accent))
            layoutParams = LinearLayout.LayoutParams(dp(20), dp(20)).apply { topMargin = dp(1) }
        })
        row.addView(hspace(8))
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(textView(title, 13f, Palette.TEXT, true))
        col.addView(textView(body, 12f, Palette.MUTED).apply { layoutParams = marginParams(top = 2) })
        row.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        return row
    }

    /** 홈 탭: 체크리스트 즐겨찾기 파티의 제거·선택 공략. 파티가 없으면 역할별 기본. */
    private fun buildPartyGuideCard(d: GameData): LinearLayout {
        val guide = ChaosGuide.forFavorites(checklist.favorites, d)
        val subtitle = if (guide.partyBased) {
            "체크 탭에서 고른 즐겨찾기 파티 기준 — 지울 카드와 고를 카드만 모았어."
        } else {
            "아직 고른 파티가 없어서 역할별 기본 가이드야. 체크 탭에서 파티를 고르면 바뀌어."
        }
        val card = sectionCard("내 파티 제거·선택 한눈에", subtitle)
        card.tag = "home_party_guide_card"
        for ((idx, note) in guide.notes.withIndex()) {
            if (idx > 0) card.addView(divider(topMargin = 10))
            card.addView(memberGuideBlock(note, showRoleBadge = guide.partyBased))
        }
        card.addView(divider(topMargin = 10))
        card.addView(guideLabeledRow("동선", guide.route, Palette.TEAL, top = 8))
        return card
    }

    private fun memberGuideBlock(note: ChaosGuide.MemberNote, showRoleBadge: Boolean): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = marginParams(top = 10)
            tag = "guide_member_${note.name}"
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(textView(note.name, 14f, Palette.TEXT, true))
        if (showRoleBadge) {
            head.addView(hspace(6))
            head.addView(badgeView(note.role, Palette.MUTED, Palette.SURFACE2, 10f))
            if (note.source == "role") {
                head.addView(hspace(4))
                head.addView(badgeView("역할 기본", Palette.GOLD, Palette.GOLD_DIM, 10f))
            }
        }
        box.addView(head)
        box.addView(guideLabeledRow("제거", note.remove, Palette.GOLD, top = 5))
        box.addView(guideLabeledRow("선택", note.pick, Palette.TEAL, top = 3))
        return box
    }

    private fun guideLabeledRow(label: String, text: String, labelColor: Int, top: Int): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = marginParams(top = top)
        }
        row.addView(textView(label, 12f, labelColor, true).apply {
            layoutParams = LinearLayout.LayoutParams(dp(32), LinearLayout.LayoutParams.WRAP_CONTENT)
        })
        row.addView(textView(text, 12f, Palette.TEXT).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        return row
    }

    /** 홈 탭: 카오스 길 선택(동선) 4줄 요약. */
    private fun buildChaosRouteCard(): LinearLayout {
        val card = sectionCard("카오스 길 선택 (동선 가이드)", "길 색깔만 알면 순서가 쉬워.")
        card.tag = "home_chaos_route_card"
        card.addView(guideLabeledRow("순서", ChaosGuide.ROUTE_ORDER, Palette.TEAL, top = 10))
        card.addView(
            guideLabeledRow(
                "1층",
                "외곽 — 여유 있으면 엘리트로 장비·크레딧을 챙기고, 상점에서 안 쓰는 기본 카드를 지워 덱을 줄여.",
                Palette.GOLD, top = 6
            )
        )
        card.addView(
            guideLabeledRow(
                "2층",
                "중심부 — 물음표(사건) 위주로 복제·신 번뜩임을 노려. 고난도 중심부 엘리트는 피해.",
                Palette.GOLD, top = 6
            )
        )
        card.addView(
            guideLabeledRow(
                "팁",
                "한 판에 1명 집중 육성 · 전투 끝나기 전 여유 있으면 회복으로 스트레스 낮추기 · 끝나고 붕괴가 뜨면 '기억 소거' 대신 '심리 상담' 선택.",
                Palette.ACCENT, top = 6
            )
        )
        return card
    }

    // ---------------------------------------------------------------- 공략 가이드 모음 (v1.1.3)

    /** 홈 탭: 카테고리 칩 + 가이드 목록. 항목을 누르면 상세 다이얼로그가 열린다. */
    private fun buildGuideLibraryCard(): LinearLayout {
        val card = sectionCard(
            "공략 가이드 모음",
            "카테고리를 고르고 가이드를 누르면 핵심만 골라 읽을 수 있어. 총 ${GuideLibrary.GUIDES.size}편."
        )
        card.tag = "home_guide_library_card"

        val hsv = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = marginParams(top = 10)
        }
        val chipRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        guideChipRow = chipRow
        hsv.addView(chipRow)
        card.addView(hsv)

        val holder = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        guideListHolder = holder
        card.addView(holder)

        val indexBtn = pillButton("CZN 통합 정보글 열기", Palette.SURFACE2, Palette.TEXT, Palette.BORDER, 12f) {
            openUrl(GuideLibrary.INDEX_URL)
        }
        indexBtn.tag = "btn_guide_index"
        indexBtn.layoutParams = marginParams(top = 10)
        card.addView(indexBtn)

        renderGuideLibrary()
        return card
    }

    private fun renderGuideLibrary() {
        val chipRow = guideChipRow ?: return
        chipRow.removeAllViews()
        for (label in listOf("전체") + GuideLibrary.CATEGORIES) {
            val chip = toggleChip(label, label == guideCategory, "guide_cat_$label") {
                if (guideCategory != label) {
                    guideCategory = label
                    renderGuideLibrary()
                }
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.rightMargin = dp(6)
            chipRow.addView(chip, lp)
        }

        val holder = guideListHolder ?: return
        holder.removeAllViews()
        val guides = GuideLibrary.byCategory(guideCategory)
        if (guideCategory == "전체") {
            for (cat in GuideLibrary.CATEGORIES) {
                val list = guides.filter { it.category == cat }
                if (list.isEmpty()) continue
                holder.addView(textView("$cat · ${list.size}편", 11.5f, Palette.MUTED, true).apply {
                    layoutParams = marginParams(top = 12)
                })
                for (g in list) holder.addView(guideRowView(g))
            }
        } else {
            for (g in guides) holder.addView(guideRowView(g))
        }
    }

    private fun guideRowView(guide: GuideLibrary.Guide): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackground(roundedBg(Palette.SURFACE2, 12f, 1f, Palette.BORDER))
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = marginParams(top = 8)
            isClickable = true
            isFocusable = true
            tag = "guide_row_${guide.id}"
            setOnClickListener { showGuideDialog(guide) }
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        head.addView(textView(guide.title, 14f, Palette.TEXT, true).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        if (guide.status != "body") {
            head.addView(hspace(6))
            val (fg, bg) = when (guide.status) {
                "partial" -> Palette.GOLD to Palette.GOLD_DIM
                else -> Palette.WARN to Palette.WARN_DIM
            }
            head.addView(badgeView(GuideLibrary.STATUS_LABELS[guide.status] ?: "", fg, bg, 10f))
        }
        row.addView(head)
        row.addView(textView("${guide.category} · ${guide.summary}", 11.5f, Palette.MUTED).apply {
            layoutParams = marginParams(top = 4)
            setLineSpacing(0f, 1.2f)
        })
        return row
    }

    /** 가이드 상세: 큰 제목 → 배지 → 한눈에 요약 → 섹션 소제목·짧은 불릿 → 원문 열기 버튼. */
    private fun showGuideDialog(guide: GuideLibrary.Guide) {
        val scroll = ScrollView(this).apply { tag = "guide_dialog_scroll" }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(22))
            setBackgroundColor(Palette.SURFACE)
        }
        scroll.addView(content)

        content.addView(textView(guide.title, 18f, Palette.TEXT, true).apply {
            tag = "guide_dialog_title"
            setLineSpacing(0f, 1.15f)
        })

        val badgeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = marginParams(top = 8)
        }
        badgeRow.addView(badgeView(guide.category, Palette.TEAL, Palette.TEAL_DIM, 11f))
        badgeRow.addView(hspace(6))
        val (sfg, sbg) = when (guide.status) {
            "partial" -> Palette.GOLD to Palette.GOLD_DIM
            "link_only" -> Palette.WARN to Palette.WARN_DIM
            else -> Palette.TEAL to Palette.TEAL_DIM
        }
        badgeRow.addView(badgeView(GuideLibrary.STATUS_LABELS[guide.status] ?: "", sfg, sbg, 11f))
        content.addView(badgeRow)
        content.addView(textView("${guide.author} · ${guide.updated}", 11.5f, Palette.MUTED).apply {
            layoutParams = marginParams(top = 6)
        })

        val summaryCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackground(roundedBg(Palette.SURFACE2, 12f, 1f, Palette.BORDER))
            setPadding(dp(12), dp(10), dp(12), dp(12))
            layoutParams = marginParams(top = 12)
        }
        summaryCard.addView(textView("한눈에", 11f, Palette.TEAL, true))
        summaryCard.addView(textView(guide.summary, 13.5f, Palette.TEXT, true).apply {
            layoutParams = marginParams(top = 4)
            setLineSpacing(0f, 1.25f)
        })
        content.addView(summaryCard)

        for (sec in guide.sections) {
            val headingRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = marginParams(top = 16)
            }
            headingRow.addView(View(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(4), dp(18))
                background = roundedBg(Palette.ACCENT, 2f)
            })
            headingRow.addView(hspace(8))
            headingRow.addView(textView(sec.heading, 14.5f, Palette.TEXT, true))
            content.addView(headingRow)
            for (item in sec.items) {
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = marginParams(top = 6)
                }
                row.addView(textView("•", 13f, Palette.ACCENT, true).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        dp(14), LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                })
                row.addView(textView(item, 13f, Palette.TEXT).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
                    )
                    setLineSpacing(0f, 1.3f)
                })
                content.addView(row)
            }
        }

        guide.note?.let { note ->
            val noteCard = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackground(roundedBg(Palette.GOLD_DIM, 12f, 1f, Palette.GOLD))
                setPadding(dp(12), dp(10), dp(12), dp(12))
                layoutParams = marginParams(top = 14)
            }
            noteCard.addView(textView("참고", 11f, Palette.GOLD, true))
            noteCard.addView(textView(note, 12.5f, Palette.TEXT).apply {
                layoutParams = marginParams(top = 4)
                setLineSpacing(0f, 1.25f)
            })
            content.addView(noteCard)
        }

        // 주소는 버튼 동작에만 쓰고 화면에는 표시하지 않는다.
        val sourceBtn = pillButton("원문 열기", Palette.ACCENT) { openUrl(guide.url) }
        sourceBtn.tag = "btn_guide_source"
        sourceBtn.layoutParams = marginParams(top = 18)
        content.addView(sourceBtn)
        for ((label, url) in guide.links) {
            val linkBtn = pillButton(label, Palette.SURFACE2, Palette.TEXT, Palette.BORDER, 13f) {
                openUrl(url)
            }
            linkBtn.layoutParams = marginParams(top = 8)
            content.addView(linkBtn)
        }

        val dialog = AlertDialog.Builder(this)
            .setView(scroll)
            .setPositiveButton("닫기", null)
            .create()
        dialog.setOnShowListener {
            dialog.window?.setBackgroundDrawable(
                roundedBg(Palette.SURFACE, 18f, 1f, Palette.BORDER)
            )
        }
        dialog.show()
        val dm = resources.displayMetrics
        dialog.window?.setLayout(
            (dm.widthPixels * 0.94f).toInt(),
            (dm.heightPixels * 0.86f).toInt()
        )
    }

    private fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            toast("브라우저를 열지 못했어.")
        }
    }

    private fun onOverlayToggle() {
        if (OverlayService.isRunning) {
            stopService(Intent(this, OverlayService::class.java))
            toast("오버레이를 껐어.")
            mainHandler.postDelayed({ refresh() }, 250)
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            toast("'다른 앱 위에 표시' 권한이 필요해. 설정에서 허용해줘.")
            openOverlaySettings()
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingStartAfterNotif = true
            notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        requestProjection()
    }

    private fun requestNotifPermission() {
        if (Build.VERSION.SDK_INT >= 33) {
            notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun requestProjection() {
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as android.media.projection.MediaProjectionManager
        try {
            projectionLauncher.launch(mpm.createScreenCaptureIntent())
        } catch (e: Exception) {
            toast("화면 캡처 창을 열지 못했어 (${e.javaClass.simpleName}).")
        }
    }

    private fun openOverlaySettings() {
        val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
        try {
            startActivity(intent)
        } catch (e: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
            } catch (e2: Exception) {
                toast("설정 화면을 열지 못했어.")
            }
        }
    }

    private fun permissionRow(
        label: String,
        status: String,
        ok: Boolean,
        actionLabel: String?,
        onAction: () -> Unit
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = marginParams(top = 8)
        }
        row.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(7), dp(7))
            background = ovalBg(if (ok) Palette.TEAL else Palette.GOLD)
        })
        row.addView(hspace(8))
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(textView(label, 13f, Palette.TEXT))
        col.addView(textView(status, 11f, if (ok) Palette.TEAL else Palette.GOLD).apply { layoutParams = marginParams(top = 2) })
        row.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        if (actionLabel != null) {
            row.addView(pillButton(actionLabel, Palette.SURFACE2, Palette.TEXT, Palette.BORDER, 12f) { onAction() })
        }
        return row
    }

    private fun manualJudge(text: String) {
        val d = data ?: return
        if (text.isBlank()) {
            manualError = "선택지 이름을 먼저 적어줘."
            manualLoading = false
            renderManualResult()
            return
        }
        // v1.1.0: 이벤트·번뜩임·장비 즉답 조언까지 함께 판정한다.
        val advice = Advisor.advise(
            text, d, Advisor.partyOf(checklist.favorites, d),
            owned = emptySet(), targets = checklistTargets()
        )
        manualAdvice = advice
        manualResult = advice.rank
        manualOcrText = null
        manualError = null
        manualLoading = false
        renderManualResult()
    }

    private fun checklistTargets(): Set<String> = (checklist.favorites + checklist.targets).toSet()

    private fun decodeScreenshot(uri: Uri): android.graphics.Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 2400) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
    }

    private fun analyzeScreenshot(uri: Uri) {
        manualLoading = true
        manualError = null
        manualResult = null
        manualAdvice = null
        manualOcrText = null
        renderManualResult()
        ioExecute(onRejected = {
            manualLoading = false
            manualError = "앱이 종료 중이라 인식하지 않았어."
            renderManualResult()
        }) {
            var bitmap: android.graphics.Bitmap? = null
            try {
                val d = repository.load().data
                val store = ChecklistStore(applicationContext)
                val cl = store.load(d.allCombatants.toSet(), d.cardInfo.keys.toSet())
                val raw = decodeScreenshot(uri)
                    ?: throw IllegalStateException("이미지를 열지 못했어")
                bitmap = raw
                val scaled = MlKitOcr.downscaleForOcr(raw)
                val outcome = try {
                    Analyzer.analyze(
                        scaled.width, scaled.height,
                        { region -> MlKitOcr.cropAndRecognize(scaled, region) },
                        data = d,
                        owned = emptySet(),
                        targets = (cl.favorites + cl.targets).toSet(),
                        party = Advisor.partyOf(cl.favorites, d)
                    )
                } finally {
                    if (scaled !== raw) scaled.recycle()
                }
                mainHandler.post {
                    manualLoading = false
                    manualAdvice = outcome.advice
                    manualResult = outcome.result
                    manualOcrText = outcome.text
                    manualError = null
                    renderManualResult()
                }
            } catch (e: Exception) {
                mainHandler.post {
                    manualLoading = false
                    manualError = "스크린샷 인식 실패: ${e.message ?: e.javaClass.simpleName}"
                    renderManualResult()
                }
            } catch (e: OutOfMemoryError) {
                mainHandler.post {
                    manualLoading = false
                    manualError = "스크린샷이 너무 커서 인식하지 못했어."
                    renderManualResult()
                }
            } finally {
                try {
                    bitmap?.recycle()
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun renderManualResult() {
        val holder = manualResultHolder ?: return
        holder.removeAllViews()
        if (manualLoading) {
            holder.addView(textView("스크린샷 인식 중…", 13f, Palette.MUTED).apply { layoutParams = marginParams(top = 12) })
            return
        }
        manualError?.let {
            holder.addView(textView(it, 13f, Palette.WARN).apply { layoutParams = marginParams(top = 12) })
            return
        }
        val result = manualResult ?: return
        val advice = manualAdvice
        if (advice != null && advice.primary != "rank" && advice.primary != "none") {
            holder.addView(space(12))
            holder.addView(textView(advice.headline, 17f, Palette.TEAL, true))
            if (advice.summary.isNotEmpty()) {
                holder.addView(textView(advice.summary, 13f, Palette.TEXT).apply { layoutParams = marginParams(top = 4) })
            }
            val details = textView(advice.lines.joinToString("\n"), 12f, Palette.MUTED)
            details.setLineSpacing(dpF(2f), 1f)
            holder.addView(details.apply { layoutParams = marginParams(top = 8) })
            val ocrText = manualOcrText
            if (ocrText != null) {
                holder.addView(space(8))
                holder.addView(textView("인식 원문", 12f, Palette.MUTED, true))
                holder.addView(textView(ocrText.ifEmpty { "(아무 글자도 못 읽었어)" }, 12f, Palette.MUTED).apply { layoutParams = marginParams(top = 4) })
            }
            return
        }
        holder.addView(space(12))
        val pick = result.pick
        holder.addView(
            textView(
                advice?.headline ?: (if (pick != null) "1순위: ${pick.name} (${pick.kind})" else "1순위 판정 불가 (미확인)"),
                if (pick != null) 18f else 16f,
                if (pick != null) Palette.TEAL else Palette.GOLD,
                true
            )
        )
        if (pick != null) {
            holder.addView(textView(Matching.oneLineReason(pick), 13f, Palette.TEXT).apply { layoutParams = marginParams(top = 4) })
        }
        holder.addView(textView(result.note, 12f, Palette.MUTED).apply { layoutParams = marginParams(top = 6) })
        if (result.choices.isNotEmpty()) {
            holder.addView(space(8))
            holder.addView(textView("선택지 순위", 12f, Palette.MUTED, true))
            for ((i, c) in result.choices.withIndex()) {
                val isPick = pick != null && c === pick
                val mark = if (isPick) "1순위" else "${i + 1}."
                holder.addView(
                    textView(
                        "$mark ${c.name} (${c.kind} · 점수 ${c.score})",
                        13f,
                        if (isPick) Palette.TEAL else Palette.TEXT,
                        isPick
                    ).apply { layoutParams = marginParams(top = 6) }
                )
                for (reason in c.reasons) {
                    holder.addView(textView("   · $reason", 12f, Palette.MUTED).apply { layoutParams = marginParams(top = 2) })
                }
            }
        }
        val ocr = manualOcrText
        if (ocr != null) {
            holder.addView(space(8))
            holder.addView(textView("인식 원문", 12f, Palette.MUTED, true))
            holder.addView(textView(ocr.ifEmpty { "(아무 글자도 못 읽었어)" }, 12f, Palette.MUTED).apply { layoutParams = marginParams(top = 4) })
        }
    }

    // ---------------------------------------------------------------- 탭 1: 검색 (이벤트 · 장비 · 번뜩임)

    private fun buildSearchTab(): View {
        val d = data ?: return errorView()
        val scroll = ScrollView(this)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(4), dp(14), dp(24))
        }
        scroll.addView(col)

        col.addView(
            textView(
                "이벤트 · 장비 · 번뜩임을 이름으로 1초 만에 찾아. 이름·효과 문구 일부만 적어도 돼.",
                13f, Palette.TEXT, true
            )
        )
        val party = Advisor.partyOf(checklist.favorites, d)
        val partyText = if (party.isNotEmpty()) {
            "내 파티: " + party.joinToString(" · ") + " (체크 탭에서 바꿀 수 있어)"
        } else {
            "내 파티 없음 — 체크 탭에서 즐겨찾기 전투원 3명을 골라줘"
        }
        col.addView(
            textView(partyText, 12f, if (party.isNotEmpty()) Palette.TEAL else Palette.MUTED).apply {
                layoutParams = marginParams(top = 4)
                tag = "search_party_line"
            }
        )

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = marginParams(top = 10)
        }
        val edit = EditText(this).apply {
            hint = "예: 숲이 묻는다, 심록의 밤, 화룡의 보석"
            setText(searchQuery)
            setSelection(text.length)
            setTextColor(Palette.TEXT)
            setHintTextColor(Palette.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setBackground(roundedBg(Palette.SURFACE2, 12f, 1f, Palette.BORDER))
            setPadding(dp(12), dp(11), dp(12), dp(11))
            isSingleLine = true
            tag = "edit_search"
            addTextChangedListener(afterTextChanged { s -> searchQuery = s.toString() })
        }
        row.addView(edit, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(hspace(8))
        row.addView(
            pillButton("검색", Palette.TEAL, Palette.BG, null, 13f) {
                runSearch()
            }.apply { tag = "search_btn" }
        )
        col.addView(row)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = marginParams(top = 8)
        }
        btnRow.addView(
            pillButton("이벤트 목록", Palette.SURFACE2, Palette.TEXT, Palette.BORDER, 12f) {
                runSearch(overview = true)
            }.apply { tag = "search_overview_btn" }
        )
        btnRow.addView(hspace(8))
        btnRow.addView(
            textView("예: 숲이 묻는다 · 심록의 밤 · 치유 · 번뜩임", 11f, Palette.MUTED)
        )
        col.addView(btnRow)

        val holder = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackground(roundedBg(Palette.SURFACE, 14f, 1f, Palette.BORDER))
            setPadding(dp(12), dp(12), dp(12), dp(12))
            layoutParams = marginParams(top = 10)
            tag = "search_result_holder"
        }
        col.addView(holder)
        searchResultHolder = holder
        renderSearchResult(holder)
        return scroll
    }

    private fun runSearch(overview: Boolean = false) {
        val d = data ?: return
        val party = Advisor.partyOf(checklist.favorites, d)
        if (overview || searchQuery.trim().isEmpty()) {
            searchLines = Advisor.eventsOverview(d) +
                listOf("", "위 검색 칸에 이벤트·장비·번뜩임 이름을 적고 검색을 눌러줘.")
            searchResultHolder?.let { renderSearchResult(it) }
            return
        }
        if (searchLoading) return
        val query = searchQuery.trim()
        searchLoading = true
        ioExecute(
            onRejected = { searchLoading = false },
            task = {
                val result = Advisor.searchAll(query, party, d)
                mainHandler.post {
                    searchLoading = false
                    searchLines = result.lines
                    searchResultHolder?.let { renderSearchResult(it) }
                }
            }
        )
    }

    private fun renderSearchResult(holder: LinearLayout) {
        holder.removeAllViews()
        val d = data ?: return
        val lines = searchLines ?: Advisor.eventsOverview(d)
        val tv = textView(lines.joinToString("\n"), 12.5f, Palette.TEXT)
        tv.setLineSpacing(dpF(3f), 1f)
        tv.setTextIsSelectable(true)
        tv.tag = "search_result_text"
        holder.addView(tv)
    }

    // ---------------------------------------------------------------- 탭 2: 캐릭 · 카드

    private fun buildCharacterTab(): View {
        val d = data ?: return errorView()
        val scroll = ScrollView(this)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(4), dp(14), dp(24))
        }
        scroll.addView(col)

        val edit = EditText(this).apply {
            hint = "전투원·카드 이름 검색"
            setText(combatSearch)
            setSelection(text.length)
            setTextColor(Palette.TEXT)
            setHintTextColor(Palette.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setBackground(roundedBg(Palette.SURFACE2, 12f, 1f, Palette.BORDER))
            setPadding(dp(12), dp(11), dp(12), dp(11))
            isSingleLine = true
            tag = "edit_combat_search"
            addTextChangedListener(afterTextChanged { s ->
                combatSearch = s.toString()
                renderCombatList()
            })
        }
        col.addView(edit)

        col.addView(chipRow(listOf("전체") + d.combatantsByJob.keys.toList(), jobFilter) { jobFilter = it; refresh() })
        col.addView(chipRow(listOf("전체", "티어", "5★", "4★"), rankFilter) { rankFilter = it; refresh() })
        val elemLabels = listOf("전체") + d.elements.map { "원소 $it" }
        val currentElemLabel = if (elementFilter == "전체") "전체" else "원소 $elementFilter"
        col.addView(chipRow(elemLabels, currentElemLabel) { label ->
            elementFilter = if (label == "전체") "전체" else label.removePrefix("원소 ")
            refresh()
        })

        val holder = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        combatListHolder = holder
        col.addView(holder)
        renderCombatList()

        col.addView(buildSpecialPoolCard(d))

        if (d.unreleased.isNotEmpty()) {
            col.addView(textView("미출시(보유 목록 제외): " + d.unreleased.joinToString(", "), 11f, Palette.MUTED).apply {
                layoutParams = marginParams(top = 14)
            })
        }
        col.addView(textView("카드 데이터 기준일 ${d.cardDataDate} · ${d.cardSource}", 11f, Palette.MUTED).apply {
            layoutParams = marginParams(top = 6)
        })
        return scroll
    }

    private fun filterCombatants(d: GameData): List<String> {
        val q = Matching.normalize(combatSearch)
        val qRaw = combatSearch.trim()
        return d.allCombatants.filter { name ->
            val job = d.jobOf[name]
            val info = d.combatantCards[name]
            val matchSearch = q.isEmpty() || Matching.normalize(name).contains(q) ||
                (info?.cards?.any { Matching.normalize(it).contains(q) } == true) ||
                (qRaw.isNotEmpty() && info?.cards?.any { it.contains(qRaw) } == true)
            val matchJob = jobFilter == "전체" || job == jobFilter
            val matchRank = when (rankFilter) {
                "전체" -> true
                "티어" -> d.tier.containsKey(name)
                "5★" -> info?.rarity == "5★"
                "4★" -> info?.rarity == "4★"
                else -> true
            }
            val matchElem = elementFilter == "전체" || info?.element == elementFilter
            matchSearch && matchJob && matchRank && matchElem
        }
    }

    private fun renderCombatList() {
        val holder = combatListHolder ?: return
        val d = data ?: return
        holder.removeAllViews()
        val filtered = filterCombatants(d)
        if (filtered.isEmpty()) {
            holder.addView(textView("조건에 맞는 전투원이 없어.", 13f, Palette.MUTED).apply { layoutParams = marginParams(top = 14) })
            return
        }
        holder.addView(textView("전투원 ${filtered.size}명 · 이름을 누르면 카드·운영 메모가 펼쳐져", 11f, Palette.MUTED).apply {
            layoutParams = marginParams(top = 12)
        })
        val card = cardView()
        card.layoutParams = marginParams(top = 8)
        for ((idx, name) in filtered.withIndex()) {
            if (idx > 0) card.addView(divider())
            card.addView(combatRow(d, name))
        }
        holder.addView(card)
    }

    private fun tierColors(tier: String): Pair<Int, Int> = when (tier) {
        "S+" -> Pair(Palette.GOLD, Palette.GOLD_DIM)
        "S" -> Pair(Palette.TEAL, Palette.TEAL_DIM)
        "A+" -> Pair(Palette.TEXT, Palette.ACCENT_DIM)
        else -> Pair(Palette.TEXT, Palette.SURFACE2)
    }

    private fun verdictColors(verdict: String): Pair<Int, Int> = when (verdict) {
        "정착" -> Pair(Palette.TEAL, Palette.TEAL_DIM)
        "정착 가능" -> Pair(Palette.GOLD, Palette.GOLD_DIM)
        "리세 고민" -> Pair(Palette.WARN, Palette.WARN_DIM)
        else -> Pair(Palette.MUTED, Palette.SURFACE2)
    }

    private fun combatRow(d: GameData, name: String): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(11), 0, dp(11))
            isClickable = true
            tag = "combat_row_$name"
            setOnClickListener {
                expandedCombatant = if (expandedCombatant == name) null else name
                renderCombatList()
            }
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(textView(name, 15f, Palette.TEXT, true))
        d.tier[name]?.let { t ->
            head.addView(hspace(8))
            val (fg, bg) = tierColors(t)
            head.addView(badgeView("티어 $t", fg, bg))
        }
        d.rerollVerdict[name]?.let { v ->
            head.addView(hspace(6))
            val (fg, bg) = verdictColors(v.first)
            head.addView(badgeView(v.first, fg, bg))
        }
        if (!d.combatantCards.containsKey(name)) {
            head.addView(hspace(6))
            head.addView(badgeView("카드 미확인", Palette.MUTED, Palette.SURFACE2, 10f))
        }
        row.addView(head)

        val sub = ArrayList<String>()
        d.jobOf[name]?.let { job -> sub.add("$job · ${d.jobRole[job] ?: ""}") }
        d.combatantCards[name]?.let { info ->
            info.element?.let { sub.add("원소 $it") }
            info.rarity?.let { sub.add(it) }
        }
        row.addView(textView(sub.joinToString(" · "), 12f, Palette.MUTED).apply { layoutParams = marginParams(top = 4) })

        if (expandedCombatant == name) row.addView(combatDetail(d, name))
        return row
    }

    private fun combatDetail(d: GameData, name: String): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackground(roundedBg(Palette.SURFACE2, 12f, 1f, Palette.BORDER))
            setPadding(dp(12), dp(10), dp(12), dp(12))
            layoutParams = marginParams(top = 10)
        }
        d.notes[name]?.let { note ->
            box.addView(textView("메모  $note", 12f, Palette.GOLD))
            box.addView(space(8))
        }
        d.rerollVerdict[name]?.let { v ->
            box.addView(textView("리세 판정  ${v.first} — ${v.second}", 12f, Palette.TEXT))
            box.addView(space(8))
        }
        val info = d.combatantCards[name]
        if (info == null) {
            box.addView(textView("카드 데이터 미확인", 13f, Palette.MUTED, true))
            box.addView(textView("이 전투원은 확인된 카드 데이터가 없어. 추측으로 채우지 않아.", 12f, Palette.MUTED).apply {
                layoutParams = marginParams(top = 4)
            })
            return box
        }
        box.addView(textView("확인된 카드 ${info.cards.size}장", 12f, Palette.MUTED, true))
        for (cardName in info.cards) {
            val cardRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = marginParams(top = 6)
            }
            cardRow.addView(View(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(4), dp(4))
                background = ovalBg(Palette.ACCENT)
            })
            cardRow.addView(hspace(8))
            cardRow.addView(textView(cardName, 13f, Palette.TEXT))
            val tag = d.cardInfo[cardName]?.tag
            if (tag == "복제 추천") {
                cardRow.addView(hspace(6))
                cardRow.addView(badgeView("복제 추천", Palette.TEAL, Palette.TEAL_DIM, 10f))
            } else if (tag == "제거 추천") {
                cardRow.addView(hspace(6))
                cardRow.addView(badgeView("제거 추천", Palette.WARN, Palette.WARN_DIM, 10f))
            } else if (tag != null) {
                cardRow.addView(hspace(6))
                cardRow.addView(badgeView(tag, Palette.GOLD, Palette.GOLD_DIM, 10f))
            }
            if (cardName in checklist.targets) {
                cardRow.addView(hspace(6))
                cardRow.addView(badgeView("목표", Palette.TEXT, Palette.ACCENT_DIM, 10f))
            }
            box.addView(cardRow)
        }
        info.element?.let { el ->
            box.addView(space(8))
            box.addView(textView("원소  $el${if (info.rarity != null) " · ${info.rarity}" else ""}", 12f, Palette.TEXT))
        }
        info.play?.let { play ->
            box.addView(space(8))
            box.addView(textView("운영", 12f, Palette.MUTED, true))
            box.addView(textView(play, 12f, Palette.TEXT).apply { layoutParams = marginParams(top = 3) })
        }
        info.saveData?.let { sd ->
            box.addView(space(8))
            box.addView(textView("세이브 데이터 추천", 12f, Palette.MUTED, true))
            box.addView(textView(sd, 12f, Palette.TEXT).apply { layoutParams = marginParams(top = 3) })
        }
        info.best?.let { best ->
            box.addView(space(8))
            box.addView(textView("번뜩임 가이드", 12f, Palette.MUTED, true))
            box.addView(textView(best, 12f, Palette.TEXT).apply { layoutParams = marginParams(top = 3) })
        }
        // v1.1.0: CZN 길잡이 고유 카드·번뜩임 1~5 실제 효과와 추천 장비·파트너
        val guideCards = d.guideCards[name] ?: emptyList()
        if (guideCards.isNotEmpty()) {
            box.addView(space(10))
            box.addView(textView("고유 카드 · 번뜩임 1~5 (CZN 길잡이)", 12f, Palette.MUTED, true))
            for (card in guideCards) {
                var head = card.name + " (" + card.cost + "코스트 " + card.type
                if (card.tags.isNotEmpty()) head += ", " + card.tags.joinToString(" / ")
                head += ")"
                if (card.mythic) head += " · 신화 전용"
                if (card.gen) head += " · 생성 카드"
                box.addView(textView("· " + head, 12.5f, Palette.TEXT, true).apply {
                    layoutParams = marginParams(top = 6)
                })
                box.addView(textView("기본: " + card.effect.replace("\n", " / "), 11.5f, Palette.MUTED).apply {
                    layoutParams = marginParams(top = 1)
                })
                for (ep in card.epiphanies) {
                    box.addView(
                        textView("번뜩임 ${ep.n}: " + ep.effect.replace("\n", " / "), 11.5f, Palette.MUTED).apply {
                            layoutParams = marginParams(top = 1)
                        }
                    )
                }
            }
            box.addView(
                textView("※ 번뜩임 BEST 순위는 사이트에 없어. 인식할 때 3선택을 실제 효과 문구+내 파티 역할로 비교해줘.", 10.5f, Palette.MUTED).apply {
                    layoutParams = marginParams(top = 4)
                }
            )
        }
        val guide = info.guide
        if (guide != null && guide.gear.isNotEmpty()) {
            box.addView(space(10))
            box.addView(textView("추천 장비 (CZN 길잡이)", 12f, Palette.MUTED, true))
            for (slot in listOf("무기", "방어구", "장신구")) {
                val items = guide.gear[slot] ?: continue
                if (items.isEmpty()) continue
                box.addView(textView("· $slot: " + items.joinToString(", "), 11.5f, Palette.TEXT).apply {
                    layoutParams = marginParams(top = 3)
                })
            }
            val partners = Advisor.guidePartnersOf(name, d)
            if (partners.isNotEmpty()) {
                box.addView(space(8))
                box.addView(textView("추천 파트너", 12f, Palette.MUTED, true))
                box.addView(
                    textView(
                        partners.joinToString(", ") { p ->
                            if (p.cls.isEmpty()) p.name else "${p.name}(${p.cls}" + (if (p.rarity > 0) ", ${p.rarity}성" else "") + ")"
                        },
                        11.5f, Palette.TEXT
                    ).apply { layoutParams = marginParams(top = 3) }
                )
            }
        }
        box.addView(space(8))
        box.addView(textView("출처 ${info.source} · ${info.updated}", 10.5f, Palette.MUTED))
        return box
    }

    private fun buildSpecialPoolCard(d: GameData): View {
        val card = sectionCard("특별 구조 요청 풀 (초보자 5성 10명)", "리세 판정은 사용자 평가 종합이야. 공식이 아니야.")
        card.layoutParams = marginParams(top = 14)
        for (name in d.specialPool) {
            val v = d.rerollVerdict[name]
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = marginParams(top = 8)
            }
            row.addView(textView(name, 14f, Palette.TEXT, true))
            if (v != null) {
                row.addView(hspace(8))
                val (fg, bg) = verdictColors(v.first)
                row.addView(badgeView(v.first, fg, bg))
            }
            card.addView(row)
            if (v != null) {
                card.addView(textView(v.second, 12f, Palette.MUTED).apply { layoutParams = marginParams(top = 2) })
            }
        }
        card.addView(divider(topMargin = 12))
        card.addView(textView("진행 규칙", 12f, Palette.MUTED, true).apply { layoutParams = marginParams(top = 10) })
        for (rule in d.specialRules) {
            card.addView(textView("· $rule", 12f, Palette.MUTED).apply { layoutParams = marginParams(top = 6) })
        }
        return card
    }

    // ---------------------------------------------------------------- 탭 2: 체크

    private fun buildCheckTab(): View {
        val d = data ?: return errorView()
        val scroll = ScrollView(this)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(4), dp(14), dp(24))
        }
        scroll.addView(col)

        val presetCard = sectionCard("파티 프리셋", "누르면 즐겨찾기 전투원이 그 파티로 바뀌어. (목표 카드는 그대로)")
        presetCard.tag = "check_preset_card"
        for (p in d.partyPresets) {
            val btn = pillButton(p.name, Palette.SURFACE2, Palette.TEXT, Palette.BORDER) {
                checklist = checklist.copy(favorites = ChecklistRules.normalize(p.members, emptyList(), d.allCombatants.toSet(), null).favorites)
                checklistStore.save(checklist)
                refresh()
            }
            btn.layoutParams = marginParams(top = 8)
            presetCard.addView(btn)
        }
        val clearBtn = pillButton("전체 해제", Palette.WARN_DIM, Palette.TEXT, Palette.WARN) {
            checklist = checklistStore.clear()
            refresh()
        }
        clearBtn.layoutParams = marginParams(top = 8)
        presetCard.addView(clearBtn)
        col.addView(presetCard)

        // 즐겨찾기 전투원
        val favCard = sectionCard(
            "즐겨찾기 전투원",
            "즐겨찾기 ${checklist.favorites.size}명 · 내 파티를 골라 두면 인식 결과에 표시돼."
        )
        favCard.tag = "check_fav_card"
        favCard.layoutParams = marginParams(top = 12)
        val favFlow = ChipFlow(this)
        for (name in d.allCombatants) {
            val selected = name in checklist.favorites
            favFlow.addView(
                toggleChip(name, selected, "fav_chip_$name") {
                    checklist = checklistStore.toggleFavorite(checklist, name)
                    refresh()
                }
            )
        }
        favCard.addView(favFlow)
        col.addView(favCard)

        // 목표 카드
        val cardCard = sectionCard(
            "목표 카드",
            "목표 ${checklist.targets.size}장 · 목표 카드를 골라 두면 인식 결과에 표시돼."
        )
        cardCard.tag = "check_target_card"
        cardCard.layoutParams = marginParams(top = 12)
        val edit = EditText(this).apply {
            hint = "카드 이름 · 전투원 검색"
            setText(cardSearch)
            setSelection(text.length)
            setTextColor(Palette.TEXT)
            setHintTextColor(Palette.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setBackground(roundedBg(Palette.SURFACE2, 12f, 1f, Palette.BORDER))
            setPadding(dp(12), dp(11), dp(12), dp(11))
            isSingleLine = true
            tag = "edit_card_search"
            addTextChangedListener(afterTextChanged { s ->
                cardSearch = s.toString()
                renderChecklistCards()
            })
        }
        edit.layoutParams = marginParams(top = 10)
        cardCard.addView(edit)
        val holder = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        checklistCardHolder = holder
        cardCard.addView(holder)
        renderChecklistCards()
        col.addView(cardCard)

        col.addView(buildComboCard(d))
        return scroll
    }

    private fun toggleChip(text: String, selected: Boolean, tagValue: String? = null, onClick: () -> Unit): TextView {
        val tv = textView(text, 13f, if (selected) Palette.TEXT else Palette.MUTED, selected)
        tv.setBackground(
            roundedBg(
                if (selected) Palette.ACCENT_DIM else Palette.SURFACE2, 15f, 1f,
                if (selected) Palette.ACCENT else Palette.BORDER
            )
        )
        tv.setPadding(dp(11), dp(7), dp(11), dp(7))
        tv.isClickable = true
        if (tagValue != null) tv.tag = tagValue
        tv.setOnClickListener { onClick() }
        return tv
    }

    private fun renderChecklistCards() {
        val holder = checklistCardHolder ?: return
        val d = data ?: return
        holder.removeAllViews()
        val q = Matching.normalize(cardSearch)
        val qRaw = cardSearch.trim()
        val cards = d.cardInfo.keys.filter { cardName ->
            val owner = d.cardInfo[cardName]?.owner ?: ""
            q.isEmpty() || Matching.normalize(cardName).contains(q) ||
                Matching.normalize(owner).contains(q) ||
                (qRaw.isNotEmpty() && (cardName.contains(qRaw) || owner.contains(qRaw)))
        }
        if (cards.isEmpty()) {
            holder.addView(textView("검색 결과가 없는 카드야.", 13f, Palette.MUTED).apply { layoutParams = marginParams(top = 12) })
            return
        }
        val flow = ChipFlow(this)
        flow.layoutParams = marginParams(top = 10)
        for (cardName in cards) {
            val selected = cardName in checklist.targets
            val info = d.cardInfo[cardName]
            val tagBadge = when (info?.tag) {
                "복제 추천" -> " (복제)"
                "제거 추천" -> " (제거)"
                else -> ""
            }
            flow.addView(
                toggleChip("$cardName$tagBadge", selected, "card_chip_$cardName") {
                    checklist = checklistStore.toggleTarget(checklist, cardName)
                    refresh()
                }
            )
        }
        holder.addView(flow)
    }

    private fun buildComboCard(d: GameData): View {
        val favSet = checklist.favorites.toSet()
        val rec = Logic.recommend(checklist.favorites, d)
        val card = sectionCard("조합 현황 (즐겨찾기 기준)", "즐겨찾기로 고른 전투원 기준으로 조합 완성도를 계산했어.")
        card.layoutParams = marginParams(top = 12)
        val rolesText = if (rec.missingRoles.isEmpty()) "딜러·탱커·서포터 모두 있어"
        else "부족한 역할: " + rec.missingRoles.joinToString(", ")
        card.addView(
            textView(rolesText, 13f, if (rec.missingRoles.isEmpty()) Palette.TEAL else Palette.GOLD).apply {
                layoutParams = marginParams(top = 10)
            }
        )
        if (rec.trainFirst.isNotEmpty()) {
            card.addView(textView("육성 우선순위: " + rec.trainFirst.joinToString(" > "), 12f, Palette.MUTED).apply {
                layoutParams = marginParams(top = 4)
            })
        }
        for (combo in d.combos) {
            val st = Logic.comboStatus(combo, favSet)
            card.addView(divider(topMargin = 12))
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = marginParams(top = 10)
            }
            row.addView(textView(combo.name, 14f, Palette.TEXT, true))
            row.addView(hspace(8))
            when (st.status) {
                "완성" -> row.addView(badgeView(st.status, Palette.TEAL, Palette.TEAL_DIM))
                "한 명 부족" -> row.addView(badgeView(st.status, Palette.GOLD, Palette.GOLD_DIM))
                else -> row.addView(badgeView(st.status, Palette.MUTED, Palette.SURFACE2))
            }
            card.addView(row)
            val members = "고정: " + combo.members.joinToString(", ") +
                (if (combo.alternatives.isNotEmpty()) " / 마지막 자리: " + combo.alternatives.joinToString(", ") else "")
            card.addView(textView(members, 12f, Palette.MUTED).apply { layoutParams = marginParams(top = 3) })
            val detail = when (st.status) {
                "완성" -> "완성" + (st.filledAlt?.let { " (대안 $it)" } ?: "")
                else -> "부족: " + st.missing.joinToString(", ")
            }
            card.addView(
                textView(detail, 12f, if (st.status == "완성") Palette.TEAL else Palette.MUTED).apply {
                    layoutParams = marginParams(top = 2)
                }
            )
            if (combo.note.isNotEmpty()) {
                card.addView(textView(combo.note, 11f, Palette.MUTED).apply { layoutParams = marginParams(top = 2) })
            }
        }
        return card
    }

    // ---------------------------------------------------------------- 탭 3: 일정 · 쿠폰

    private fun buildScheduleTab(): View {
        val d = data ?: return errorView()
        val now = Schedule.nowKst()
        val scroll = ScrollView(this)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(4), dp(14), dp(24))
        }
        scroll.addView(col)

        // 데이터 동기화 카드
        val dataCard = sectionCard("데이터", null)
        dataCard.addView(
            textView(
                "기준일 ${d.dataDate} · 카드 ${d.cardDataDate} · " + (if (dataFromCache) "원격 캐시" else "앱 내장(번들)"),
                13f, Palette.TEXT
            ).apply { layoutParams = marginParams(top = 8) }
        )
        dataCard.addView(
            textView(
                "PC 헬퍼와 같은 데이터를 써. 새 데이터는 인터넷에서 받아 검사를 통과하면 반영되고, 실패하면 앱에 들어 있는 데이터를 그대로 써.",
                11f, Palette.MUTED
            ).apply { layoutParams = marginParams(top = 4) }
        )
        val syncBtn = pillButton(
            if (syncRunning) "동기화 중…" else "데이터 동기화",
            if (syncRunning) Palette.SURFACE2 else Palette.ACCENT
        ) { syncNow() }
        syncBtn.tag = "btn_sync"
        syncBtn.layoutParams = marginParams(top = 10)
        dataCard.addView(syncBtn)
        val autoSyncOn = isAutoSyncUserEnabled()
        val autoSyncBtn = pillButton(
            if (autoSyncOn) "자동 동기화 켜짐 (하루 1회)" else "자동 동기화 꺼짐",
            Palette.SURFACE2, Palette.TEXT, Palette.BORDER, 13f
        ) {
            setAutoSyncUserEnabled(!isAutoSyncUserEnabled())
            refresh()
        }
        autoSyncBtn.tag = "btn_auto_sync_toggle"
        autoSyncBtn.layoutParams = marginParams(top = 8)
        dataCard.addView(autoSyncBtn)
        dataCard.addView(
            textView(
                "자동 동기화를 끄면 인터넷 확인 없이 앱 내장 데이터만 써. 위 버튼으로 수동 동기화는 언제든 가능해.",
                11f, Palette.MUTED
            ).apply { layoutParams = marginParams(top = 4) }
        )
        syncMessage?.let { msg ->
            dataCard.addView(textView(msg, 12f, if (syncOk) Palette.TEAL else Palette.GOLD).apply {
                layoutParams = marginParams(top = 8)
            })
        }
        col.addView(dataCard)

        // 쿠폰
        val couponCard = sectionCard("쿠폰", "코드나 버튼을 누르면 복사돼.")
        couponCard.layoutParams = marginParams(top = 12)
        for ((idx, c) in d.coupons.withIndex()) {
            val st = Schedule.dDay(c.until, now)
            if (idx > 0) couponCard.addView(divider(topMargin = 12))
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = marginParams(top = 12)
                isClickable = true
                setOnClickListener { copyText(c.code) }
            }
            row.addView(textView(c.code, 20f, if (st.closed) Palette.MUTED else Palette.TEAL, true).apply {
                typeface = Typeface.MONOSPACE
            })
            row.addView(hspace(10))
            row.addView(dayBadge(st))
            couponCard.addView(row)
            couponCard.addView(textView("${c.reward} · ${c.untilLabel}", 13f, Palette.TEXT).apply {
                layoutParams = marginParams(top = 4)
            })
            couponCard.addView(textView("등록: ${c.how}", 12f, Palette.MUTED).apply { layoutParams = marginParams(top = 4) })
            couponCard.addView(textView("주의: ${c.warn}", 12f, Palette.GOLD).apply { layoutParams = marginParams(top = 4) })
            val copyBtn = pillButton(
                if (st.closed) "마감됨" else "코드 복사",
                Palette.SURFACE2, Palette.TEXT, Palette.BORDER, 13f
            ) { copyText(c.code) }
            copyBtn.layoutParams = marginParams(top = 8)
            couponCard.addView(copyBtn)
        }
        col.addView(couponCard)

        // 픽업 일정
        val pickupCard = sectionCard("시즌6 픽업 일정", null)
        pickupCard.layoutParams = marginParams(top = 12)
        for ((idx, p) in d.pickups.withIndex()) {
            val st = Schedule.eventStatus(p.start, p.end, now)
            if (idx > 0) pickupCard.addView(divider(topMargin = 10))
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = marginParams(top = 12)
            }
            row.addView(dayBadge(st))
            row.addView(hspace(8))
            row.addView(
                textView(p.title, 13f, if (st.closed) Palette.MUTED else Palette.TEXT),
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            )
            pickupCard.addView(row)
            pickupCard.addView(textView("기간 ${p.start} ~ ${p.end ?: "미정"}", 12f, Palette.MUTED).apply {
                layoutParams = marginParams(top = 4)
            })
        }
        col.addView(pickupCard)

        // 이벤트
        if (d.events.isNotEmpty()) {
            val evCard = sectionCard("이벤트", null)
            evCard.layoutParams = marginParams(top = 12)
            for ((idx, e) in d.events.withIndex()) {
                val st = Schedule.eventStatus(e.start, e.end, now)
                if (idx > 0) evCard.addView(divider(topMargin = 10))
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = marginParams(top = 12)
                }
                row.addView(dayBadge(st))
                if (e.optional) {
                    row.addView(hspace(6))
                    row.addView(badgeView("선택", Palette.MUTED, Palette.SURFACE2, 10f))
                }
                row.addView(hspace(8))
                row.addView(
                    textView(e.title, 13f, if (st.closed) Palette.MUTED else Palette.TEXT),
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                )
                evCard.addView(row)
                val meta = ArrayList<String>()
                if (e.reward.isNotEmpty()) meta.add("보상 ${e.reward}")
                val period = Schedule.formatPeriod(e.start, e.end)
                if (period.isNotEmpty()) meta.add(period)
                if (meta.isNotEmpty()) {
                    evCard.addView(textView(meta.joinToString(" · "), 12f, Palette.TEXT).apply {
                        layoutParams = marginParams(top = 4)
                    })
                }
                if (e.how.isNotEmpty()) {
                    evCard.addView(textView("방법: ${e.how}", 12f, Palette.MUTED).apply { layoutParams = marginParams(top = 4) })
                }
                if (e.note.isNotEmpty()) {
                    evCard.addView(textView("비고: ${e.note}", 12f, Palette.GOLD).apply { layoutParams = marginParams(top = 4) })
                }
            }
            col.addView(evCard)
        }

        if (d.dataSource.isNotEmpty()) {
            col.addView(textView(d.dataSource, 11f, Palette.MUTED).apply { layoutParams = marginParams(top = 14) })
        }
        if (d.cardSource.isNotEmpty()) {
            col.addView(textView(d.cardSource, 11f, Palette.MUTED).apply { layoutParams = marginParams(top = 4) })
        }
        return scroll
    }

    private fun dayBadge(st: Schedule.DayStatus): TextView {
        val text = if (st.phase == "upcoming") "${st.label} 시작" else st.label
        return when {
            st.closed -> badgeView(text, Palette.MUTED, Palette.SURFACE2, 12f)
            st.urgent -> badgeView(text, Palette.TEXT, Palette.WARN, 12f)
            st.phase == "upcoming" -> badgeView(text, Palette.TEXT, Palette.ACCENT_DIM, 12f)
            else -> badgeView(text, Palette.TEAL, Palette.TEAL_DIM, 12f)
        }
    }

    private fun copyText(text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("kazena", text))
        toast("$text 복사됨")
    }

    private fun syncNow() {
        if (syncRunning) return
        syncRunning = true
        syncMessage = "원격 데이터 확인 중…"
        syncOk = true
        refresh()
        ioExecute(onRejected = {
            syncRunning = false
            syncOk = false
            syncMessage = "앱이 종료 중이라 동기화하지 않았어."
            refresh()
        }) {
            val outcome = try {
                repository.sync()
            } catch (e: Exception) {
                DataRepository.SyncOutcome(
                    "error",
                    "원격 데이터 확인 실패 — 번들 데이터를 그대로 써. (${e.javaClass.simpleName})"
                )
            }
            mainHandler.post {
                syncRunning = false
                syncOk = outcome.status == "updated"
                syncMessage = outcome.message
                if (outcome.status == "updated" && outcome.data != null) {
                    data = outcome.data
                    dataFromCache = true
                    data?.let { d ->
                        checklist = checklistStore.load(d.allCombatants.toSet(), d.cardInfo.keys.toSet())
                    }
                }
                refresh()
            }
        }
    }

    private fun isAutoSyncUserEnabled(): Boolean = try {
        getSharedPreferences(PREFS_AUTO_SYNC, MODE_PRIVATE)
            .getBoolean(KEY_AUTO_SYNC_ENABLED, true)
    } catch (e: Exception) {
        true
    }

    private fun setAutoSyncUserEnabled(enabled: Boolean) {
        try {
            getSharedPreferences(PREFS_AUTO_SYNC, MODE_PRIVATE)
                .edit().putBoolean(KEY_AUTO_SYNC_ENABLED, enabled).apply()
        } catch (e: Exception) {
            // 저장 실패 시 다음 실행에 기본값(켜짐)으로 돌아간다.
        }
    }

    private fun autoSyncIfNeeded() {
        if (!autoSyncEnabled || !isAutoSyncUserEnabled()) return
        val prefs = getSharedPreferences(PREFS_AUTO_SYNC, MODE_PRIVATE)
        val today = LocalDate.now(Schedule.KST).toString()
        val lastDay = try {
            prefs.getString(KEY_AUTO_SYNC_LAST_DAY, null)
        } catch (e: Exception) {
            null
        }
        if (lastDay == today) return
        ioExecute {
            val outcome = try {
                repository.sync()
            } catch (e: Exception) {
                null
            }
            // 성공했을 때만 그날 완료로 표시한다. 실패하면 다음 실행 때 다시 시도한다.
            if (outcome != null && outcome.status == "updated") {
                try {
                    prefs.edit().putString(KEY_AUTO_SYNC_LAST_DAY, today).apply()
                } catch (e: Exception) {
                }
                if (outcome.data != null) {
                    mainHandler.post {
                        data = outcome.data
                        dataFromCache = true
                        syncMessage = outcome.message
                        syncOk = true
                        data?.let { d ->
                            checklist = checklistStore.load(d.allCombatants.toSet(), d.cardInfo.keys.toSet())
                        }
                        refresh()
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------- 공통

    private fun sectionCard(title: String, subtitle: String?): LinearLayout {
        val card = cardView()
        card.addView(textView(title, 15f, Palette.TEXT, true))
        if (!subtitle.isNullOrEmpty()) {
            card.addView(textView(subtitle, 11.5f, Palette.MUTED).apply { layoutParams = marginParams(top = 4) })
        }
        return card
    }

    private fun chipRow(labels: List<String>, selected: String, onSelect: (String) -> Unit): View {
        val hsv = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = marginParams(top = 8)
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (label in labels) {
            val chip = toggleChip(label, label == selected, "filter_chip_$label") { onSelect(label) }
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.rightMargin = dp(6)
            row.addView(chip, lp)
        }
        hsv.addView(row)
        return hsv
    }

    private fun afterTextChanged(onChange: (CharSequence) -> Unit): TextWatcher {
        return object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                onChange(s ?: "")
            }
        }
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}
