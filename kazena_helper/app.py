"""카제나 헬퍼 화면 (tkinter).

판단만 돕는다. 게임 조작·자동 입력 기능은 없다.
scrcpy 실행은 미러링만(--no-control) 켠다.
"""

import datetime
import os
import queue
import subprocess
import sys
import threading
import tkinter as tk
import webbrowser
from tkinter import filedialog, messagebox, ttk

from . import (__version__, advisor, capture, cards, chaos_guide, data, guide_library, imaging,
               logic, matching, ocr, remote_data, schedule, storage, updater)

FONT = ("맑은 고딕", 10)
FONT_BOLD = ("맑은 고딕", 10, "bold")
FONT_BIG = ("맑은 고딕", 16, "bold")


def settings_path():
    if getattr(sys, "frozen", False):
        base = os.path.dirname(sys.executable)
        # EXE 폴더에 쓸 수 없으면(예: Program Files) 앱 데이터 폴더로 폴백한다.
        if not os.access(base, os.W_OK):
            appdata = os.environ.get("APPDATA") or os.path.expanduser("~")
            base = os.path.join(appdata, "KazenaHelper")
            try:
                os.makedirs(base, exist_ok=True)
            except OSError:
                pass
    else:
        base = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    return os.path.join(base, "kazena-helper-settings.json")


class KazenaHelper(tk.Tk):
    def __init__(self):
        super().__init__()
        self.title(f"카제나 헬퍼 v{__version__}")
        self.settings_file = settings_path()
        self.settings = storage.load_json(self.settings_file, {})
        raw_owned = self.settings.get("owned", [])
        if not isinstance(raw_owned, list):
            raw_owned = []
        self.owned = {n for n in raw_owned if isinstance(n, str)} & set(data.ALL_COMBATANTS)
        self.owned_vars = {}
        self.checklist = storage.normalize_checklist(
            self.settings.get("checklist"),
            set(data.ALL_COMBATANTS), set(cards.CARD_INFO),
        )
        self.mini_mode = False
        self._last_result = None
        self._normal_geometry = None
        self.split_three_var = tk.BooleanVar(
            value=bool(self.settings.get("split_three", False)))
        self.remote_sync_var = tk.BooleanVar(
            value=self.settings.get("remote_sync") is True)
        self.update_check_var = tk.BooleanVar(
            value=self.settings.get("update_check", True) is not False)
        self.adb_capture_var = tk.BooleanVar(
            value=self.settings.get("adb_capture", True) is not False)
        self._settings_save_failed = False

        # 미니 모드 크기가 저장돼 있어도 다음 실행은 정상 크기로 시작한다.
        geometry = storage.sanitize_geometry(self.settings.get("geometry"))
        try:
            self.geometry(geometry)
        except tk.TclError:
            self.geometry("560x720")
        self.minsize(440, 520)
        self.topmost_var = tk.BooleanVar(value=bool(self.settings.get("topmost", True)))
        self.attributes("-topmost", self.topmost_var.get())

        self.main_frame = ttk.Frame(self)
        self.main_frame.pack(fill="both", expand=True)
        self._build_top_bar()
        notebook = ttk.Notebook(self.main_frame)
        notebook.pack(fill="both", expand=True, padx=6, pady=6)
        self.notebook = notebook
        self._build_guide_tab(notebook)
        self._build_owned_tab(notebook)
        self._build_recommend_tab(notebook)
        self._build_reroll_tab(notebook)
        self._build_capture_tab(notebook)
        self._build_cards_tab(notebook)
        self._build_search_tab(notebook)
        self._build_checklist_tab(notebook)
        self._build_schedule_tab(notebook)
        self._build_mini_bar()
        try:
            notebook.select(int(self.settings.get("tab", 0)))
        except (tk.TclError, ValueError, TypeError):
            pass
        notebook.bind("<<NotebookTabChanged>>", self._on_tab_changed)

        self.protocol("WM_DELETE_WINDOW", self._on_close)
        self.refresh_recommend()
        # 업데이트 찌꺼기 정리와 새 버전 확인은 시작을 막지 않게 뒤에서 한다.
        updater.cleanup_leftovers_async()
        if self.update_check_var.get():
            self.after(1500, lambda: self._check_update(manual=False))
        if self.remote_sync_var.get():
            # 선택 기능: 원격 데이터는 시작을 막지 않게 뒤에서 조용히 확인한다.
            self.after(2500, self._sync_remote_data_async)

    # ---------- 공통 ----------
    def _build_top_bar(self):
        bar = ttk.Frame(self.main_frame)
        bar.pack(fill="x", padx=6, pady=(6, 0))
        ttk.Label(bar, text=f"카제나 헬퍼 v{__version__}", font=FONT_BOLD).pack(side="left")
        self.update_release = None
        self.update_button = ttk.Button(
            bar, text="업데이트 확인", command=self._on_update_click
        )
        self.update_button.pack(side="right", padx=(4, 0))
        ttk.Checkbutton(
            bar, text="항상 위", variable=self.topmost_var, command=self._apply_topmost
        ).pack(side="right")
        ttk.Button(
            bar, text="미니 모드", command=self._enter_mini
        ).pack(side="right", padx=(0, 4))
        self.update_status = ttk.Label(self.main_frame, text="", font=("맑은 고딕", 8),
                                       foreground="#1a7f37", wraplength=540)
        self.update_status.pack(fill="x", padx=6)
        ttk.Label(
            self.main_frame,
            text=f"데이터 기준일 {data.DATA_DATE} · 판단만 돕는 보조 프로그램 (매크로 없음)",
            font=("맑은 고딕", 8),
            foreground="#666666",
        ).pack(fill="x", padx=6)

    def _apply_topmost(self):
        self.attributes("-topmost", self.topmost_var.get())
        self.save_settings()

    def save_settings(self):
        """설정 저장. 실패하면 조용히 넘기지 않고 상태줄에 알린다."""
        self.settings.update(
            {
                "owned": sorted(self.owned),
                "topmost": self.topmost_var.get(),
                # 미니 모드 크기는 저장하지 않는다(다음 실행이 작게 시작 방지).
                "geometry": storage.geometry_for_save(
                    self.geometry(), mini_mode=self.mini_mode,
                    normal_geometry=self._normal_geometry,
                    previous=self.settings.get("geometry")),
                "scrcpy_path": self.scrcpy_var.get() if hasattr(self, "scrcpy_var") else "",
                "tab": self.notebook.index("current") if hasattr(self, "notebook") else 0,
                "split_three": bool(self.split_three_var.get()),
                "adb_capture": bool(self.adb_capture_var.get()),
                "remote_sync": bool(self.remote_sync_var.get()),
                "update_check": bool(self.update_check_var.get()),
                "checklist": self.checklist,
            }
        )
        try:
            storage.save_json(self.settings_file, self.settings)
        except OSError as exc:
            self._settings_save_failed = True
            if hasattr(self, "update_status"):
                self.update_status.configure(
                    text=f"설정 저장 실패: {exc} (폴더 쓰기 권한을 확인해줘)",
                    foreground="#cf222e")
            return False
        if self._settings_save_failed and hasattr(self, "update_status"):
            self._settings_save_failed = False
            self.update_status.configure(text="", foreground="#1a7f37")
        return True

    def _on_tab_changed(self, _event=None):
        self.save_settings()
        try:
            if (hasattr(self, "schedule_tab")
                    and self.notebook.index("current") == self.notebook.index(self.schedule_tab)):
                self._refresh_schedule_text()
            if (hasattr(self, "search_tab")
                    and self.notebook.index("current") == self.notebook.index(self.search_tab)):
                self._refresh_search_party()
        except Exception:
            pass

    def _on_close(self):
        self.save_settings()
        self.destroy()

    # ---------- 자동 업데이트 ----------
    def _on_update_click(self):
        if self.update_release is not None:
            self._apply_update()
        else:
            self._check_update(manual=True)

    def _check_update(self, manual):
        self.update_button.configure(state="disabled")
        if manual:
            self.update_status.configure(text="업데이트 확인 중…", foreground="#666666")
        result_queue = queue.Queue()

        def work():
            result_queue.put(updater.check_for_update())

        def poll():
            try:
                result = result_queue.get_nowait()
            except queue.Empty:
                self.after(100, poll)
                return
            self.update_button.configure(state="normal")
            self._on_update_checked(result, manual)

        threading.Thread(target=work, daemon=True).start()
        self.after(100, poll)

    def _on_update_checked(self, result, manual):
        if result.status == "update" and result.release is not None:
            self.update_release = result.release
            self.update_button.configure(text=f"{result.release.tag} 업데이트")
            self.update_status.configure(text=result.message, foreground="#1a7f37")
        elif manual:
            # 자동 확인 실패는 조용히 넘어가고, 직접 눌렀을 때만 알린다.
            self.update_status.configure(text=result.message, foreground="#666666")

    def _apply_update(self):
        release = self.update_release
        if release is None:
            return
        if not updater.is_frozen():
            self.update_status.configure(
                text="파이썬으로 실행 중이라 자동 교체는 안 돼. "
                     f"릴리스 페이지에서 받아줘: {release.html_url or updater.RELEASES_URL}",
                foreground="#9a6700",
            )
            return
        if not messagebox.askyesno(
                "카제나 헬퍼",
                f"{release.tag} 업데이트를 받아 지금 파일을 교체하고 재시작할까?\n"
                "실패하면 기존 파일을 유지해."):
            return
        self.update_button.configure(state="disabled")
        self.update_status.configure(text="새 버전 받는 중…", foreground="#666666")
        result_queue = queue.Queue()

        def work():
            try:
                updater.apply_update(release)
                result_queue.put((True, ""))
            except updater.UpdateError as exc:
                result_queue.put((False, str(exc)))
            except Exception as exc:
                result_queue.put((False, f"업데이트 실패: {exc}"))

        def poll():
            try:
                ok, message = result_queue.get_nowait()
            except queue.Empty:
                self.after(100, poll)
                return
            if ok:
                # 새 버전이 이미 떴다. 설정 저장하고 옛 앱은 종료한다.
                self.save_settings()
                self.destroy()
            else:
                self.update_button.configure(state="normal")
                self.update_status.configure(text=message, foreground="#cf222e")

        threading.Thread(target=work, daemon=True).start()
        self.after(100, poll)

    def _text_tab(self, notebook, title):
        frame = ttk.Frame(notebook)
        notebook.add(frame, text=title)
        text = tk.Text(frame, font=FONT, wrap="word", padx=8, pady=8)
        scroll = ttk.Scrollbar(frame, orient="vertical", command=text.yview)
        text.configure(yscrollcommand=scroll.set)
        text.pack(side="left", fill="both", expand=True)
        scroll.pack(side="right", fill="y")
        return text

    @staticmethod
    def _fill_text(widget, lines):
        widget.configure(state="normal")
        widget.delete("1.0", "end")
        widget.insert("1.0", "\n".join(lines))
        widget.configure(state="disabled")

    # ---------- 가이드 (v0.5.4: 카테고리 목록 + 카드형 상세 패널) ----------
    def _build_guide_tab(self, notebook):
        frame = ttk.Frame(notebook)
        notebook.add(frame, text="📖 가이드")
        self.guide_tab = frame
        paned = ttk.Panedwindow(frame, orient="horizontal")
        paned.pack(fill="both", expand=True)

        # 왼쪽: 카테고리·가이드 목록 (게시글 번호 없이 한글 제목만)
        left = ttk.Frame(paned, width=220)
        paned.add(left, weight=0)
        ttk.Label(left, text="공략 가이드", font=("맑은 고딕", 12, "bold")
                  ).pack(anchor="w", padx=10, pady=(10, 2))
        ttk.Label(
            left, text="카테고리에서 가이드를 고르면\n오른쪽에 핵심만 정리해 보여줘.",
            font=("맑은 고딕", 9), foreground="#666666", justify="left"
        ).pack(anchor="w", padx=10, pady=(0, 6))
        ttk.Button(
            left, text="CZN 통합 정보글 열기",
            command=lambda: self._open_url(guide_library.INDEX_URL),
        ).pack(fill="x", padx=10, pady=(0, 8))

        tree_wrap = ttk.Frame(left)
        tree_wrap.pack(fill="both", expand=True, padx=(8, 4), pady=(0, 8))
        style = ttk.Style(self)
        style.configure("Guide.Treeview", font=("맑은 고딕", 10), rowheight=30)
        tree = ttk.Treeview(
            tree_wrap, show="tree", selectmode="browse", style="Guide.Treeview"
        )
        tree_scroll = ttk.Scrollbar(tree_wrap, orient="vertical", command=tree.yview)
        tree.configure(yscrollcommand=tree_scroll.set)
        tree.pack(side="left", fill="both", expand=True)
        tree_scroll.pack(side="right", fill="y")
        self.guide_tree = tree

        tree.insert("", "end", iid="cat:basic", text="기본 가이드", open=True)
        tree.insert("cat:basic", "end", iid="item:basic", text="티어·조합·내 파티 제거")
        for cat in guide_library.CATEGORIES:
            cat_iid = f"cat:{cat}"
            tree.insert("", "end", iid=cat_iid, text=cat, open=True)
            for guide in guide_library.by_category(cat):
                tree.insert(cat_iid, "end", iid=f"item:{guide['id']}", text=guide["title"])

        # 오른쪽: 카드형 상세 패널 (스크롤)
        right = ttk.Frame(paned)
        paned.add(right, weight=1)
        canvas = tk.Canvas(right, highlightthickness=0, background="#ffffff")
        vscroll = ttk.Scrollbar(right, orient="vertical", command=canvas.yview)
        inner = tk.Frame(canvas, background="#ffffff")
        window_id = canvas.create_window((0, 0), window=inner, anchor="nw")
        canvas.configure(yscrollcommand=vscroll.set)
        canvas.pack(side="left", fill="both", expand=True)
        vscroll.pack(side="right", fill="y")
        self.guide_detail_canvas = canvas
        self.guide_detail_inner = inner
        self._guide_wrap_labels = []

        inner.bind("<Configure>", lambda _e: canvas.configure(scrollregion=canvas.bbox("all")))

        def _resize(event):
            canvas.itemconfigure(window_id, width=event.width)
            for lbl, margin in list(self._guide_wrap_labels):
                try:
                    lbl.configure(wraplength=max(220, event.width - margin))
                except tk.TclError:
                    pass

        canvas.bind("<Configure>", _resize)

        def _on_wheel(event):
            if not event.delta:
                return
            try:
                if self.notebook.index("current") != self.notebook.index(self.guide_tab):
                    return
            except Exception:
                return
            canvas.yview_scroll(int(-event.delta / 120), "units")

        self._guide_on_wheel = _on_wheel

        # 기본 선택: 실전압축 올인원 가이드 (이벤트 바인딩 전에 바로 그려 둔다)
        tree.selection_set("item:188438174")
        tree.see("item:188438174")
        self._show_guide_item("188438174")
        tree.bind("<<TreeviewSelect>>", self._on_guide_select)

    def _open_url(self, url):
        """기본 브라우저로 링크 열기. 주소는 버튼 동작에만 쓰고 화면에는 적지 않는다."""
        try:
            webbrowser.open(url, new=2)
        except Exception:
            pass

    def _guide_bind_wheel(self, widget):
        """상세 패널 위에서 마우스 휠로 스크롤되게 모든 자식 위젯에 바인딩한다."""
        canvas = self.guide_detail_canvas
        widget.bind("<MouseWheel>", self._guide_on_wheel, add="+")
        widget.bind(
            "<Button-4>",
            lambda _e: canvas.yview_scroll(-3, "units"), add="+")
        widget.bind(
            "<Button-5>",
            lambda _e: canvas.yview_scroll(3, "units"), add="+")
        for child in widget.winfo_children():
            self._guide_bind_wheel(child)

    def _guide_clear_detail(self):
        for child in self.guide_detail_inner.winfo_children():
            child.destroy()
        self._guide_wrap_labels = []

    def _guide_wrap_label(self, parent, text, margin=64, **kwargs):
        width = max(220, self.guide_detail_canvas.winfo_width() - margin)
        label = tk.Label(parent, text=text, anchor="w", justify="left",
                         wraplength=width, **kwargs)
        self._guide_wrap_labels.append((label, margin))
        return label

    def _render_guide_header(self, title, category, status_label, status_kind,
                             meta, summary):
        inner = self.guide_detail_inner
        self._guide_wrap_label(
            inner, title, font=("맑은 고딕", 14, "bold"),
            bg="#ffffff", fg="#111827"
        ).pack(fill="x", padx=20, pady=(18, 6))

        badge_row = tk.Frame(inner, bg="#ffffff")
        badge_row.pack(fill="x", padx=20, pady=(0, 4))
        tk.Label(badge_row, text=category, font=("맑은 고딕", 9, "bold"),
                 fg="#1f5fbf", bg="#e8f0fe", padx=8, pady=3).pack(side="left")
        if status_label:
            fg, bg = {
                "body": ("#1a7f37", "#e6f4ea"),
                "partial": ("#9a6700", "#fff4e5"),
                "link_only": ("#b42318", "#fdecec"),
            }.get(status_kind, ("#374151", "#eef0f3"))
            tk.Label(badge_row, text=status_label, font=("맑은 고딕", 9, "bold"),
                     fg=fg, bg=bg, padx=8, pady=3).pack(side="left", padx=(6, 0))

        if meta:
            self._guide_wrap_label(
                inner, meta, font=("맑은 고딕", 9), bg="#ffffff", fg="#6b7280"
            ).pack(fill="x", padx=20, pady=(4, 0))

        if summary:
            card = tk.Frame(inner, bg="#f3f6fb", highlightbackground="#d7e0ee",
                            highlightthickness=1)
            card.pack(fill="x", padx=20, pady=(12, 4))
            tk.Label(card, text="한눈에", font=("맑은 고딕", 9, "bold"),
                     bg="#f3f6fb", fg="#1f5fbf", anchor="w"
                     ).pack(fill="x", padx=12, pady=(8, 2))
            self._guide_wrap_label(
                card, summary, margin=88, font=("맑은 고딕", 11, "bold"),
                bg="#f3f6fb", fg="#172033"
            ).pack(fill="x", padx=12, pady=(0, 10))

    def _render_guide_sections(self, sections):
        inner = self.guide_detail_inner
        for sec in sections:
            head = tk.Frame(inner, bg="#ffffff")
            head.pack(fill="x", padx=20, pady=(16, 4))
            tk.Frame(head, bg="#1f6feb", width=4, height=18).pack(side="left", padx=(0, 8))
            self._guide_wrap_label(
                head, sec["heading"], margin=96, font=("맑은 고딕", 12, "bold"),
                bg="#ffffff", fg="#1f3f7a"
            ).pack(side="left", fill="x", expand=True)
            for item in sec.get("items", []):
                row = tk.Frame(inner, bg="#ffffff")
                row.pack(fill="x", padx=20, pady=(3, 0))
                tk.Label(row, text="•", font=("맑은 고딕", 10, "bold"),
                         bg="#ffffff", fg="#1f6feb"
                         ).pack(side="left", anchor="n", padx=(4, 6))
                self._guide_wrap_label(
                    row, item, margin=100, font=("맑은 고딕", 10),
                    bg="#ffffff", fg="#1f2937"
                ).pack(side="left", fill="x", expand=True)

    def _render_guide_note(self, note):
        card = tk.Frame(self.guide_detail_inner, bg="#fff8e6",
                        highlightbackground="#f0d58c", highlightthickness=1)
        card.pack(fill="x", padx=20, pady=(14, 0))
        tk.Label(card, text="참고", font=("맑은 고딕", 9, "bold"),
                 bg="#fff8e6", fg="#9a6700", anchor="w"
                 ).pack(fill="x", padx=12, pady=(8, 2))
        self._guide_wrap_label(
            card, note, margin=88, font=("맑은 고딕", 10),
            bg="#fff8e6", fg="#5c4700"
        ).pack(fill="x", padx=12, pady=(0, 10))

    def _render_guide_footer(self, primary_url=None, extra_links=()):
        foot = tk.Frame(self.guide_detail_inner, bg="#ffffff")
        foot.pack(fill="x", padx=20, pady=(18, 20))
        if primary_url:
            ttk.Button(
                foot, text="원문 열기",
                command=lambda u=primary_url: self._open_url(u),
            ).pack(anchor="w")
        for label, url in extra_links:
            ttk.Button(
                foot, text=label,
                command=lambda u=url: self._open_url(u),
            ).pack(anchor="w", pady=(6, 0))

    def _after_guide_render(self):
        self.guide_detail_canvas.yview_moveto(0)
        self.after_idle(lambda: self._guide_bind_wheel(self.guide_detail_inner))

    def _on_guide_select(self, _event=None):
        selection = self.guide_tree.selection()
        if not selection:
            return
        iid = selection[0]
        if iid == "item:basic":
            self._show_guide_basic()
        elif iid.startswith("item:"):
            self._show_guide_item(iid.split(":", 1)[1])

    def _show_guide_item(self, guide_id):
        guide = guide_library.find(guide_id)
        if guide is None:
            return
        self._current_guide_id = guide_id
        self._guide_clear_detail()
        self._render_guide_header(
            guide["title"], guide["category"],
            guide_library.STATUS_LABELS.get(guide["status"], ""), guide["status"],
            f"{guide['author']} · {guide['updated']}", guide["summary"],
        )
        self._render_guide_sections(guide["sections"])
        if guide.get("note"):
            self._render_guide_note(guide["note"])
        self._render_guide_footer(guide["url"], guide.get("links") or [])
        self._after_guide_render()

    def _show_guide_basic(self):
        """기존 가이드 내용(티어·조합·메모·내 파티 제거/선택)을 같은 카드 형식으로."""
        self._current_guide_id = "basic"
        favorites = self.checklist.get("favorite_combatants", [])
        guide = chaos_guide.for_favorites(favorites)

        tier_items = []
        for tier in ("S+", "S", "A+"):
            names = [n for n, t in data.TIER.items() if t == tier]
            tier_items.append(f"{tier}: " + ", ".join(names))
        tier_items.append("평가 대기: " + (", ".join(
            n for n, note in data.NOTES.items() if "평가 대기" in note) or "없음"))
        tier_items.append("그 외 전투원은 티어 미확인이라 표시 안 함")

        combo_items = []
        for combo in data.COMBOS:
            members = " + ".join(combo.get("members") or [])
            alternatives = combo.get("alternatives") or []
            if alternatives:
                members += " + (" + "/".join(alternatives) + " 중 1명)"
            line = f"{combo.get('name', '')}: {members}"
            if combo.get("note"):
                line += f" — {combo['note']}"
            combo_items.append(line)

        note_items = [f"{name}: {note}" for name, note in data.NOTES.items()]
        unreleased_items = [str(n) for n in data.UNRELEASED] or ["없음"]

        party_items = []
        if not guide["party_based"]:
            party_items.append(chaos_guide.EMPTY_PARTY_HINT)
        for note in guide["notes"][:chaos_guide.MAX_OVERLAY_MEMBERS]:
            if guide["party_based"]:
                party_items.append(
                    f"{note['name']} ({note['role']}) — 제거: {note['remove']} / 선택: {note['pick']}")
            else:
                party_items.append(
                    f"{note['name']} — 제거: {note['remove']} / 선택: {note['pick']}")
        party_items.append(f"동선: {guide['route']}")
        party_items.append(
            "미러링: 일정 탭에서 scrcpy를 실행할 수 있어. 인식 탭에서 미러링 창을 캡처해 "
            "선택지 중 1순위를 정해줄 수 있어.")

        sections = [
            {"heading": "티어 (2026-12 갤러리 종합 · 공식 아님)", "items": tier_items},
            {"heading": "추천 조합", "items": combo_items},
            {"heading": "전투원 메모", "items": note_items},
            {"heading": "미출시", "items": unreleased_items},
            {"heading": "내 파티 제거·선택 공략", "items": party_items},
        ]
        self._guide_clear_detail()
        self._render_guide_header(
            "티어·조합·내 파티 제거", "기본 가이드", None, "basic",
            "체크 탭에서 즐겨찾기 파티를 바꾸면 제거·선택 공략이 바로 반영돼.",
            "티어표·추천 조합·전투원 메모·내 파티 제거/선택·카오스 동선을 한눈에.",
        )
        self._render_guide_sections(sections)
        self._render_guide_footer()
        self._after_guide_render()

    # ---------- 보유 전투원 ----------
    def _build_owned_tab(self, notebook):
        frame = ttk.Frame(notebook)
        notebook.add(frame, text="👥 보유")
        self.owned_tab = frame
        ttk.Label(
            frame, text="가지고 있는 전투원을 체크해. 추천 탭에 바로 반영돼.", font=FONT
        ).pack(anchor="w", padx=8, pady=6)

        canvas = tk.Canvas(frame, highlightthickness=0)
        scroll = ttk.Scrollbar(frame, orient="vertical", command=canvas.yview)
        inner = ttk.Frame(canvas)
        inner.bind("<Configure>", lambda e: canvas.configure(scrollregion=canvas.bbox("all")))
        canvas.create_window((0, 0), window=inner, anchor="nw")
        canvas.configure(yscrollcommand=scroll.set)
        canvas.pack(side="left", fill="both", expand=True)
        scroll.pack(side="right", fill="y")
        def _wheel(event):
            # 다른 탭에서 휠을 굴릴 때 보유 목록이 같이 스크롤되지 않게 한다.
            if not event.delta:
                return
            try:
                if self.notebook.index("current") != self.notebook.index(self.owned_tab):
                    return
            except Exception:
                return
            canvas.yview_scroll(int(-event.delta / 120), "units")

        canvas.bind_all("<MouseWheel>", _wheel)

        for job, names in data.COMBATANTS_BY_JOB.items():
            ttk.Label(
                inner, text=f"{job} ({data.JOB_ROLE[job]})", font=FONT_BOLD
            ).pack(anchor="w", padx=8, pady=(10, 2))
            row = ttk.Frame(inner)
            row.pack(anchor="w", padx=8)
            for i, name in enumerate(names):
                var = tk.BooleanVar(value=name in self.owned)
                self.owned_vars[name] = var
                label = name + (f" [{data.TIER[name]}]" if name in data.TIER else "")
                ttk.Checkbutton(
                    row, text=label, variable=var, command=self._owned_changed
                ).grid(row=i // 3, column=i % 3, sticky="w", padx=4, pady=1)

    def _owned_changed(self):
        self.owned = {n for n, v in self.owned_vars.items() if v.get()}
        self.save_settings()
        self.refresh_recommend()

    # ---------- 추천 ----------
    def _build_recommend_tab(self, notebook):
        self.recommend_text = self._text_tab(notebook, "🎯 추천")

    def refresh_recommend(self):
        if not hasattr(self, "recommend_text"):
            return
        result = logic.recommend(sorted(self.owned))
        lines = [f"보유 전투원 {len(self.owned)}명", ""]
        if not self.owned:
            lines += [
                "아직 체크한 전투원이 없어.",
                "👥 보유 탭에서 가지고 있는 애들을 체크해봐.",
            ]
            self._fill_text(self.recommend_text, lines)
            return

        lines.append("[지금 만들 수 있는 조합]")
        if result["complete"]:
            for combo in result["complete"]:
                lines.append(f"· {combo.get('name', '')}")
                if combo.get("note"):
                    lines.append(f"   {combo['note']}")
        else:
            lines.append("· 아직 완성되는 조합이 없어")
        lines.append("")
        lines.append("[한 명만 더 있으면 되는 조합]")
        if result["near"]:
            for combo, missing in result["near"]:
                lines.append(f"· {combo['name']} — 부족: {', '.join(missing)}")
        else:
            lines.append("· 없음")
        lines.append("")
        lines.append("[부족한 역할]")
        if result["missing_roles"]:
            lines.append("· " + ", ".join(result["missing_roles"]) + " 역할이 비어 있어")
        else:
            lines.append("· 딜러·탱커·서포터 다 있음")
        lines.append("")
        lines.append("[육성 우선순위] 티어 확인된 순서, 미확인은 뒤")
        for name in result["train_first"]:
            tier = data.TIER.get(name, "미확인")
            lines.append(f"· {name} ({data.JOB_OF[name]}, 티어 {tier})")
        self._fill_text(self.recommend_text, lines)

    # ---------- 리세 판정 ----------
    def _build_reroll_tab(self, notebook):
        frame = ttk.Frame(notebook)
        notebook.add(frame, text="🎲 리세")
        ttk.Label(
            frame,
            text="특별 구조 요청에서 나온 5성을 눌러봐. 판정 하나로 딱 정해줄게.",
            font=FONT,
        ).pack(anchor="w", padx=8, pady=6)

        grid = ttk.Frame(frame)
        grid.pack(anchor="w", padx=8)
        for i, name in enumerate(data.SPECIAL_POOL):
            ttk.Button(
                grid, text=name, width=12, command=lambda n=name: self._show_verdict(n)
            ).grid(row=i // 3, column=i % 3, padx=3, pady=3)

        self.verdict_label = ttk.Label(frame, text="", font=FONT_BIG)
        self.verdict_label.pack(anchor="w", padx=8, pady=(14, 2))
        self.verdict_reason = ttk.Label(frame, text="", font=FONT, wraplength=500)
        self.verdict_reason.pack(anchor="w", padx=8)

        rules = tk.Text(frame, font=FONT, wrap="word", height=9, padx=8, pady=8)
        rules.pack(fill="both", expand=True, padx=8, pady=10)
        self._fill_text(rules, ["[특별 구조 요청 규칙]"] + [f"· {r}" for r in data.SPECIAL_RULES])

    def _show_verdict(self, name):
        verdict, reason = logic.reroll_verdict(name)
        color = {"정착": "#1a7f37", "정착 가능": "#9a6700", "리세 고민": "#cf222e"}[verdict]
        self.verdict_label.configure(text=f"{name} → {verdict}", foreground=color)
        self.verdict_reason.configure(text=reason)

    # ---------- 화면 인식 ----------
    def _build_capture_tab(self, notebook):
        frame = ttk.Frame(notebook)
        notebook.add(frame, text="📷 인식")
        self.capture_image = None       # imaging.PixelImage
        self.capture_scale = 1.0        # 미리보기 축소 비율
        self.capture_region = None      # 원본 좌표 (x0, y0, x1, y1)
        self._drag_start = None
        self._preview_photo = None

        ttk.Label(
            frame,
            text="미러링 창을 캡처해서 지금 선택지 중 1순위를 정해줘. 조작은 안 해, 읽기만 해.",
            font=FONT, wraplength=520,
        ).pack(anchor="w", padx=8, pady=(6, 2))
        engines = ocr.available_engines()
        engine_text = (
            "OCR: " + ", ".join(engines)
            if engines
            else "OCR: 쓸 수 있는 엔진 없음 — 수동 입력으로 판정해줘"
        )
        ttk.Label(
            frame,
            text=engine_text + " · 인식 정확도는 실제 게임 캡처로 맞춰야 해 (아직 미검수)",
            font=("맑은 고딕", 8), foreground="#666666", wraplength=520,
        ).pack(anchor="w", padx=8)

        buttons = ttk.Frame(frame)
        buttons.pack(fill="x", padx=8, pady=6)
        ttk.Button(buttons, text="미러링 창 캡처", command=self._capture_mirror).pack(side="left", padx=2)
        ttk.Button(buttons, text="전체 화면 캡처", command=self._capture_full).pack(side="left", padx=2)
        ttk.Button(buttons, text="이미지 열기", command=self._open_image).pack(side="left", padx=2)
        ttk.Button(buttons, text="캡처 저장", command=self._save_capture).pack(side="left", padx=2)

        self.capture_status = ttk.Label(frame, text="아직 캡처한 화면이 없어.", font=FONT, wraplength=520)
        self.capture_status.pack(anchor="w", padx=8)

        self.preview_canvas = tk.Canvas(frame, height=240, bg="#222222", highlightthickness=1)
        self.preview_canvas.pack(fill="x", padx=8, pady=6)
        self.preview_canvas.bind("<ButtonPress-1>", self._drag_begin)
        self.preview_canvas.bind("<B1-Motion>", self._drag_move)
        self.preview_canvas.bind("<ButtonRelease-1>", self._drag_end)
        ttk.Label(
            frame, text="미리보기에서 드래그하면 인식 영역을 좁힐 수 있어. 그냥 두면 전체를 읽어.",
            font=("맑은 고딕", 8), foreground="#666666",
        ).pack(anchor="w", padx=8)

        row = ttk.Frame(frame)
        row.pack(fill="x", padx=8, pady=6)
        self.ocr_button = ttk.Button(row, text="🔍 인식해서 1순위 정하기", command=self._run_ocr)
        self.ocr_button.pack(side="left", padx=2)
        ttk.Button(row, text="영역 초기화", command=self._clear_region).pack(side="left", padx=2)

        opts_row = ttk.Frame(frame)
        opts_row.pack(fill="x", padx=8, pady=(0, 4))
        ttk.Checkbutton(
            opts_row, text="3칸 분할 인식 (번뜩임·선택지)",
            variable=self.split_three_var, command=self.save_settings,
        ).pack(side="left")
        ttk.Label(
            opts_row, text="각 칸을 따로 읽어 글자 섞임을 줄여. 일부만 찾으면 전체로 다시 읽어 합쳐.",
            font=("맑은 고딕", 8), foreground="#666666",
        ).pack(side="left", padx=6)

        # v0.5.1: scrcpy 창이 최소화돼도 adb.exe로 폰 원본 화면을 읽어 OCR에 넘긴다.
        adb_row = ttk.Frame(frame)
        adb_row.pack(fill="x", padx=8, pady=(0, 4))
        ttk.Checkbutton(
            adb_row, text="최소화 시 ADB 직접 캡처",
            variable=self.adb_capture_var, command=self.save_settings,
        ).pack(side="left")
        ttk.Label(
            adb_row, text="scrcpy 창을 최소화해도 adb.exe로 폰 원본을 읽어(읽기 전용, 조작 없음).",
            font=("맑은 고딕", 8), foreground="#666666",
        ).pack(side="left", padx=6)

        manual = ttk.LabelFrame(frame, text="수동 입력 (OCR이 안 될 때)")
        manual.pack(fill="x", padx=8, pady=4)
        ttk.Label(
            manual, text="화면에 뜬 선택지 이름을 적어줘. 예: 베로니카 휴고 / 숨돌리기 속사탄",
            font=("맑은 고딕", 8), foreground="#666666",
        ).pack(anchor="w", padx=6, pady=(4, 0))
        manual_row = ttk.Frame(manual)
        manual_row.pack(fill="x", padx=6, pady=4)
        self.manual_var = tk.StringVar()
        entry = ttk.Entry(manual_row, textvariable=self.manual_var)
        entry.pack(side="left", fill="x", expand=True)
        entry.bind("<Return>", lambda _e: self._manual_rank())
        ttk.Button(manual_row, text="판정", command=self._manual_rank).pack(side="left", padx=4)

        self.pick_label = ttk.Label(frame, text="", font=FONT_BIG, wraplength=520)
        self.pick_label.pack(anchor="w", padx=8, pady=(8, 2))
        self.capture_result = tk.Text(frame, font=FONT, wrap="word", height=10, padx=8, pady=8)
        self.capture_result.pack(fill="both", expand=True, padx=8, pady=(0, 8))
        self._fill_text(self.capture_result, [
            "사용법:",
            "1. scrcpy 미러링 창 띄우기 (직접 켠 것도 모델명 제목으로 찾아)",
            "2. 선택지가 뜬 화면에서 '미러링 창 캡처'",
            "   scrcpy 창을 최소화했으면 '최소화 시 ADB 직접 캡처'로 폰 원본을 그대로 읽어",
            "3. 필요하면 드래그로 영역 좁히고 '인식해서 1순위 정하기'",
            "   작은 창은 OCR 전에 자동으로 부드럽게 확대해서 글자를 더 잘 읽어",
            "   선택지가 3칸으로 나뉜 화면이면 '3칸 분할 인식'을 켜줘",
            "",
            "인식이 틀리면 '캡처 저장'으로 저장한 PNG를 보내줘. 그걸로 맞출게.",
        ])

    def _set_capture_image(self, image, source_label):
        self.capture_image = image
        self.capture_region = None
        preview, scale = image.scaled_to_fit(520, 240)
        self.capture_scale = scale
        self._preview_photo = tk.PhotoImage(data=preview.to_ppm())
        canvas = self.preview_canvas
        canvas.delete("all")
        canvas.configure(height=preview.height)
        canvas.create_image(0, 0, anchor="nw", image=self._preview_photo, tags="preview")
        note = ""
        if not any(image.rgb[::997]):
            note = " 화면이 검게 캡처됐어. 미러링 창이 최소화됐으면 펼치거나 전체 화면 캡처를 써줘."
        if "ADB" in source_label:
            # ADB 라벨은 "폰 원본 직접 캡처 (ADB · 가로×세로)"처럼 크기까지 담고 있다.
            status = f"{source_label} 캡처 완료. 이제 인식 버튼을 눌러줘.{note}"
        else:
            status = (
                f"{source_label} 캡처 완료 ({image.width}×{image.height}). "
                f"이제 인식 버튼을 눌러줘.{note}")
        self.capture_status.configure(text=status)

    def _scrcpy_path(self):
        var = getattr(self, "scrcpy_var", None)
        if var is None:
            return ""
        value = var.get()
        return value.strip() if isinstance(value, str) else ""

    def _capture_mirror(self):
        try:
            image, source_label = capture.capture_mirror_smart(
                self._scrcpy_path(), allow_adb=bool(self.adb_capture_var.get()))
        except (capture.CaptureError, imaging.ImageError, OSError, ValueError) as exc:
            self.capture_status.configure(text=str(exc))
            return
        self._set_capture_image(image, source_label)

    def _capture_full(self):
        try:
            image = capture.capture_full_screen()
        except (capture.CaptureError, imaging.ImageError, OSError, ValueError) as exc:
            self.capture_status.configure(text=str(exc))
            return
        self._set_capture_image(image, "전체 화면")

    def _open_image(self):
        path = filedialog.askopenfilename(
            title="캡처 이미지 열기",
            filetypes=[("이미지", "*.png *.bmp *.ppm"), ("모든 파일", "*.*")],
        )
        if not path:
            return
        try:
            image = imaging.load_image_file(path)
        except (imaging.ImageError, OSError) as exc:
            self.capture_status.configure(text=f"이미지를 못 열었어: {exc}")
            return
        self._set_capture_image(image, os.path.basename(path))

    def _save_capture(self):
        if self.capture_image is None:
            self.capture_status.configure(text="저장할 캡처가 없어. 먼저 캡처해줘.")
            return
        folder = capture.default_capture_dir()
        try:
            os.makedirs(folder, exist_ok=True)
            stamp = datetime.datetime.now().strftime("%Y%m%d-%H%M%S")
            path = os.path.join(folder, f"kazena-capture-{stamp}.png")
            self.capture_image.save_png(path)
        except OSError as exc:
            self.capture_status.configure(text=f"캡처 저장 실패: {exc}")
            return
        self.capture_status.configure(text=f"캡처 저장했어: {path}")

    def _drag_begin(self, event):
        self._drag_start = (event.x, event.y)

    def _drag_move(self, event):
        if not self._drag_start or self.capture_image is None:
            return
        canvas = self.preview_canvas
        canvas.delete("region")
        canvas.create_rectangle(
            self._drag_start[0], self._drag_start[1], event.x, event.y,
            outline="#ffd60a", width=2, tags="region",
        )

    def _drag_end(self, event):
        if not self._drag_start or self.capture_image is None:
            self._drag_start = None
            return
        x0, y0 = self._drag_start
        x1, y1 = event.x, event.y
        self._drag_start = None
        if abs(x1 - x0) < 8 or abs(y1 - y0) < 8:
            return  # 너무 작은 드래그는 클릭으로 본다
        scale = self.capture_scale or 1.0
        region = (
            int(min(x0, x1) / scale), int(min(y0, y1) / scale),
            int(max(x0, x1) / scale), int(max(y0, y1) / scale),
        )
        self.capture_region = region
        self.capture_status.configure(
            text=f"인식 영역 지정했어 ({region[2] - region[0]}×{region[3] - region[1]}). 인식 버튼을 눌러줘."
        )

    def _clear_region(self):
        self.capture_region = None
        self.preview_canvas.delete("region")
        self.capture_status.configure(text="영역을 초기화했어. 전체 화면을 읽을게.")

    def _check_targets(self):
        return set(self.checklist.get("favorite_combatants", [])) | set(
            self.checklist.get("target_cards", []))

    @staticmethod
    def _ocr_with_split(image, split, owned, targets):
        """(텍스트, 엔진, 분할 결과 포함 여부).

        probe는 찾은 선택지 수를 돌려준다. 3칸 중 일부만 찾으면
        ocr.ocr_with_split이 전체 화면으로 재시도해 결과를 합친다.
        """
        def probe(text):
            # v0.5.3: 카드 제거·복제 화면은 헤더만 잡혀도, DB에 없는 이벤트는
            # 선택지 문구가 잡히면 그 화면으로 확정한다.
            if (advisor.is_copy_screen(text) or advisor.is_removal_screen(text)
                    or advisor.looks_like_event_screen(text)):
                return True
            return len(matching.rank_choices(
                text, owned=owned, card_info=cards.CARD_INFO, targets=targets)["choices"])

        return ocr.ocr_with_split(image, split, probe=probe)

    def _run_ocr(self, mini=False):
        status_label = self.mini_status if mini else self.capture_status
        if self.capture_image is None:
            status_label.configure(text="먼저 캡처하거나 이미지를 열어줘.")
            return
        image = self.capture_image
        if self.capture_region:
            image = image.crop(*self.capture_region)
        self.ocr_button.configure(state="disabled")
        status_label.configure(text="인식 중…")

        # 작업 스레드에서 tkinter를 직접 건드리면 윈도우에서 죽을 수 있어
        # 결과는 큐로 넘기고 메인 스레드가 폴링해서 반영한다.
        result_queue = queue.Queue()
        split = bool(self.split_three_var.get())
        owned = set(self.owned)
        targets = self._check_targets()

        def work():
            try:
                # v0.5.1: 작은 캡처는 OCR 전에 부드럽게 확대한다. 미리보기·영역 좌표는
                # 원본 capture_image 그대로라 여기서 만든 확대본은 OCR에만 쓴다.
                ocr_input = imaging.prepare_for_ocr(image)
                extra_note = ""
                if ocr_input is not image and image.width > 0:
                    factor = ocr_input.width / float(image.width)
                    extra_note = (
                        f" · 작은 화면 자동 확대 {factor:.1f}배"
                        f"({ocr_input.width}×{ocr_input.height})")
                text, engine, used_split = self._ocr_with_split(
                    ocr_input, split, owned, targets)
                result_queue.put((True, text, engine, used_split, extra_note))
            except (ocr.OcrUnavailable, ocr.OcrFailed) as exc:
                result_queue.put((False, str(exc), "", False, ""))
            except Exception as exc:  # 예상 못 한 오류도 화면에 알린다
                result_queue.put((False, f"인식 중 오류: {exc}", "", False, ""))

        def poll():
            try:
                ok, payload, engine, used_split, extra_note = result_queue.get_nowait()
            except queue.Empty:
                self.after(100, poll)
                return
            self.ocr_button.configure(state="normal")
            if not ok:
                self.capture_status.configure(text=payload)
                self.mini_status.configure(text=payload)
                self.pick_label.configure(text="인식 불가 (미확인)", foreground="#cf222e")
                self._fill_text(self.capture_result, [
                    payload,
                    "",
                    "수동 입력 칸에 선택지 이름을 적으면 바로 판정해줄게.",
                    "카드 이름이 헷갈리면 🃏 카드 탭에서 전투원별 카드를 확인해줘.",
                ])
                return
            note = " · 3칸 분할(+전체 재확인)" if used_split else ""
            self.capture_status.configure(
                text=f"인식 완료 ({engine}{note}{extra_note}).")
            self.mini_status.configure(
                text=f"인식 완료 ({engine}{note}{extra_note}).")
            self._show_ranking(payload, ocr_text=payload)

        threading.Thread(target=work, daemon=True).start()
        self.after(100, poll)

    def _manual_rank(self):
        text = self.manual_var.get().strip()
        if not text:
            self.capture_status.configure(text="선택지 이름을 먼저 적어줘.")
            return
        self._show_ranking(text, ocr_text=None)

    def _show_ranking(self, text, ocr_text):
        # v0.5.0: 이벤트·번뜩임·장비를 먼저 판정하고, 없으면 기존 선택지 순위로 돌아간다.
        party = advisor.party_of(self.checklist)
        result = advisor.advise(
            text, party=party, owned=self.owned,
            card_info=cards.CARD_INFO, targets=self._check_targets())
        self._last_result = result
        primary = result.get("primary")
        ok = primary != "none" and (
            primary != "rank" or bool(result.get("rank", {}).get("pick")))
        if primary in ("removal", "copy"):
            # 카드 이름을 못 읽어 파티 기준 폴백만 보여줄 때는 1순위 추천으로 표시하지 않는다.
            ok = bool((result.get(primary) or {}).get("pick"))
        elif primary == "event_unknown":
            ok = bool((result.get("event_unknown") or {}).get("pick"))
        if ok:
            self.pick_label.configure(text=result["headline"], foreground="#1a7f37")
        else:
            self.pick_label.configure(
                text=result.get("headline") or "1순위 판정 불가 (미확인)",
                foreground="#cf222e")
        self._update_mini_labels(result)
        lines = [result.get("summary", ""), ""]
        lines.extend(result.get("lines", []))
        if ocr_text is not None:
            lines.append("")
            lines.append("[인식 원문]")
            lines.append(ocr_text if ocr_text else "(아무 글자도 못 읽었어)")
            lines.append("")
            lines.append("원문이 실제 화면과 다르면 영역을 좁혀 다시 인식하거나, 캡처를 저장해서 보내줘.")
        self._fill_text(self.capture_result, lines)

    # ---------- 카드 추천 (수동) ----------
    def _build_cards_tab(self, notebook):
        frame = ttk.Frame(notebook)
        notebook.add(frame, text="🃏 카드")
        ttk.Label(
            frame,
            text="전투원을 고르면 확인된 카드·세이브 데이터 추천을 보여줘. "
                 "BEST는 파티와 AP에 따라 달라져, 절대값이 아니야.",
            font=FONT, wraplength=520,
        ).pack(anchor="w", padx=8, pady=6)
        ttk.Label(
            frame,
            text=f"카드 데이터 기준일 {cards.CARD_DATA_DATE} · {cards.CARD_SOURCE}",
            font=("맑은 고딕", 8), foreground="#666666", wraplength=520,
        ).pack(anchor="w", padx=8)

        body = ttk.Frame(frame)
        body.pack(fill="both", expand=True, padx=8, pady=6)
        self.card_listbox = tk.Listbox(body, font=FONT, width=18, exportselection=False)
        scroll = ttk.Scrollbar(body, orient="vertical", command=self.card_listbox.yview)
        self.card_listbox.configure(yscrollcommand=scroll.set)
        for name in data.ALL_COMBATANTS:
            label = name if name in cards.COMBATANT_CARDS else f"{name} (미확인)"
            self.card_listbox.insert("end", label)
        self.card_listbox.pack(side="left", fill="y")
        scroll.pack(side="left", fill="y")
        self.card_listbox.bind("<<ListboxSelect>>", self._show_card_detail)

        self.card_detail = tk.Text(body, font=FONT, wrap="word", padx=8, pady=8)
        self.card_detail.pack(side="left", fill="both", expand=True, padx=(6, 0))
        covered = ", ".join(cards.COMBATANT_CARDS.keys())
        self._fill_text(self.card_detail, [
            "왼쪽에서 전투원을 골라줘.",
            "",
            f"카드 데이터 확인된 전투원: {covered}",
            "나머지는 미확인이라 표시만 하고 추측으로 채우지 않아.",
            "",
            "화면에 선택지가 떠 있으면 📷 인식 탭에서 바로 1순위를 정할 수 있어.",
        ])

    def _show_card_detail(self, _event=None):
        selection = self.card_listbox.curselection()
        if not selection:
            return
        name = data.ALL_COMBATANTS[selection[0]]
        info = cards.COMBATANT_CARDS.get(name)
        if info is None:
            self._fill_text(self.card_detail, [
                f"{name} — 카드 추천 데이터 미확인",
                "",
                "아직 원본에서 확인한 데이터가 없어. 추측으로 채우지 않을게.",
                "티어·조합은 가이드 탭을 봐줘.",
            ])
            return
        meta = [data.JOB_OF[name]]
        if info.get("element"):
            meta.append(str(info["element"]))
        if info.get("rarity"):
            meta.append(str(info["rarity"]))
        lines = [f"{name} ({' · '.join(meta)})", ""]
        if info.get("play"):
            lines += ["[핵심 운용]", info["play"], ""]
        if info.get("cards"):
            lines.append("[확인된 카드]")
            for card_name in info["cards"]:
                tag = cards.CARD_INFO.get(card_name, {}).get("tag")
                lines.append(f"· {card_name}" + (f" — {tag}" if tag else ""))
            lines.append("※ 전체 카드 전수는 미확인. 확인된 기본·고유 카드와 에고 스킬만 적었어.")
            lines.append("")
        lines.append("[번뜩임 BEST]")
        lines.append(info.get("best") or "슬롯별 BEST는 원본 페이지에서 확인해줘. 앱에는 본문으로 확인된 카드·세이브 데이터 추천만 실었어.")
        lines.append("BEST는 같은 슬롯 카드 중 가장 좋은 선택이라는 뜻이고, 파티와 AP에 따라 달라져.")
        lines.append("")
        lines.append("[세이브 데이터 추천]")
        lines.append(info.get("save_data") or "미확인 (원본 본문에 추천 섹션 없음)")
        # v0.5.0: CZN 길잡이의 고유 카드·번뜩임 1~5 실제 효과와 추천 장비·파트너
        guide_cards = (data.GUIDE_CARDS.get(name) or {}).get("cards") or []
        if guide_cards:
            lines += ["", "[고유 카드 · 번뜩임 1~5] CZN 길잡이 (loadczn.pages.dev, 2026-12-29)"]
            for card in guide_cards:
                head = f"· {card.get('name', '')} ({card.get('cost', '')}코스트 {card.get('type', '')}"
                if card.get("tags"):
                    head += ", " + " / ".join(card["tags"])
                head += ")"
                if card.get("start"):
                    head += " [시작 카드]"
                if card.get("mythic"):
                    head += " [신화 전용]"
                if card.get("gen"):
                    head += " [생성 카드]"
                lines.append(head)
                lines.append("   기본: " + str(card.get("effect", "")).replace("\n", " / "))
                for ep in card.get("epiphanies") or []:
                    lines.append(
                        f"   번뜩임 {ep.get('n')}: " + str(ep.get("effect", "")).replace("\n", " / "))
            lines.append("※ 번뜩임 BEST 순위는 사이트에 없어 지어내지 않아. 인식 탭에서 3선택을 실제 효과 문구+내 파티 역할로 비교해줘.")
        guide = info.get("guide") if isinstance(info.get("guide"), dict) else {}
        if guide:
            gear = guide.get("gear") or {}
            if gear:
                lines += ["", "[추천 장비] CZN 길잡이"]
                for slot in ("무기", "방어구", "장신구"):
                    if gear.get(slot):
                        lines.append(f"· {slot}: " + ", ".join(gear[slot]))
            partners = advisor.guide_partners_of(name)
            if partners:
                shown = []
                for p in partners:
                    if p.get("cls"):
                        shown.append(f"{p['name']}({p['cls']}" + (f", {p['rarity']}성" if p.get("rarity") else "") + ")")
                    else:
                        shown.append(p["name"])
                lines += ["", "[추천 파트너] " + ", ".join(shown)]
        lines += ["", f"출처: {info['source']} (Updated {info['updated']})"]
        self._fill_text(self.card_detail, lines)

    # ---------- 빠른 검색 (이벤트 · 장비 · 번뜩임) ----------
    def _build_search_tab(self, notebook):
        frame = ttk.Frame(notebook)
        notebook.add(frame, text="빠른 검색")
        self.search_tab = frame
        ttk.Label(
            frame,
            text="이벤트 · 장비 · 번뜩임 이름을 1초 만에 찾아. 이름·효과 문구 일부만 적어도 돼. "
                 "내 파티(체크 탭 즐겨찾기 3명) 기준으로 누구에게 추천인지도 같이 알려줘.",
            font=FONT, wraplength=520,
        ).pack(anchor="w", padx=8, pady=(6, 2))
        self.search_party_label = ttk.Label(frame, text="", font=FONT_BOLD)
        self.search_party_label.pack(anchor="w", padx=8, pady=(0, 4))
        row = ttk.Frame(frame)
        row.pack(fill="x", padx=8, pady=4)
        self.search_var = tk.StringVar()
        entry = ttk.Entry(row, textvariable=self.search_var)
        entry.pack(side="left", fill="x", expand=True)
        entry.bind("<Return>", lambda _e: self._run_search())
        ttk.Button(row, text="검색", command=self._run_search).pack(side="left", padx=4)
        ttk.Button(row, text="이벤트 목록", command=self._show_event_overview).pack(side="left", padx=2)
        ttk.Label(
            frame,
            text="예: 숲이 묻는다 · 심록의 밤 · 화룡의 보석 · 치유 · 번뜩임 3 · 도둑들",
            font=("맑은 고딕", 8), foreground="#666666",
        ).pack(anchor="w", padx=8)
        self.search_result = tk.Text(frame, font=FONT, wrap="word", padx=8, pady=8)
        self.search_result.pack(fill="both", expand=True, padx=8, pady=(4, 8))
        self._refresh_search_party()
        self._show_event_overview(initial=True)

    def _refresh_search_party(self):
        if not hasattr(self, "search_party_label"):
            return
        party = advisor.party_of(self.checklist)
        if party:
            text = "내 파티: " + " · ".join(party) + " (체크 탭에서 바꿀 수 있어)"
        else:
            text = "내 파티 없음 — 체크 탭에서 즐겨찾기 전투원 3명을 골라줘"
        self.search_party_label.configure(text=text)

    def _run_search(self):
        query = self.search_var.get().strip()
        if not query:
            self._show_event_overview()
            return
        party = advisor.party_of(self.checklist)
        result = advisor.search_all(query, party=party)
        self._fill_text(self.search_result, result["lines"])

    def _show_event_overview(self, initial=False):
        lines = advisor.events_overview()
        if initial:
            lines += ["", "위 검색 칸에 이벤트·장비·번뜩임 이름을 적고 Enter를 눌러줘."]
        self._fill_text(self.search_result, lines)

    # ---------- 체크리스트 / 즐겨찾기 ----------
    def _build_checklist_tab(self, notebook):
        frame = ttk.Frame(notebook)
        notebook.add(frame, text="✅ 체크")
        ttk.Label(
            frame,
            text="카오스에서 노릴 목표 카드(번뜩임)와 즐겨 쓰는 전투원을 체크해 둬. "
                 "인식 결과에 체크 표시가 붙고 설정에 저장돼.",
            font=FONT, wraplength=520,
        ).pack(anchor="w", padx=8, pady=(6, 2))

        preset = ttk.LabelFrame(frame, text="파티 프리셋 (즐겨찾기 채우기)")
        preset.pack(fill="x", padx=8, pady=4)
        preset_row = ttk.Frame(preset)
        preset_row.pack(fill="x", padx=4, pady=4)
        for item in data.PARTY_PRESETS:
            ttk.Button(
                preset_row, text=item["name"],
                command=lambda members=item["members"]: self._apply_party_preset(members),
            ).pack(side="left", padx=2)
        ttk.Button(
            preset_row, text="체크 비우기", command=self._clear_checklist
        ).pack(side="left", padx=2)

        body = ttk.Frame(frame)
        body.pack(fill="both", expand=True, padx=8, pady=6)

        fav_col = ttk.Frame(body)
        fav_col.pack(side="left", fill="both", expand=True)
        ttk.Label(fav_col, text="즐겨찾기 전투원 (여러 개 선택)", font=FONT_BOLD).pack(anchor="w")
        self.fav_listbox = tk.Listbox(
            fav_col, font=FONT, exportselection=False, selectmode="multiple", height=10
        )
        fav_scroll = ttk.Scrollbar(fav_col, orient="vertical", command=self.fav_listbox.yview)
        self.fav_listbox.configure(yscrollcommand=fav_scroll.set)
        self._fav_names = list(data.ALL_COMBATANTS)
        favorites = set(self.checklist.get("favorite_combatants", []))
        for idx, name in enumerate(self._fav_names):
            label = name + (f" [{data.TIER[name]}]" if name in data.TIER else "")
            self.fav_listbox.insert("end", label)
            if name in favorites:
                self.fav_listbox.selection_set(idx)
        self.fav_listbox.pack(side="left", fill="both", expand=True)
        fav_scroll.pack(side="left", fill="y")
        self.fav_listbox.bind("<<ListboxSelect>>", self._checklist_changed)

        card_col = ttk.Frame(body)
        card_col.pack(side="left", fill="both", expand=True, padx=(8, 0))
        ttk.Label(card_col, text="목표 카드·번뜩임 (여러 개 선택)", font=FONT_BOLD).pack(anchor="w")
        self.target_listbox = tk.Listbox(
            card_col, font=FONT, exportselection=False, selectmode="multiple", height=10
        )
        target_scroll = ttk.Scrollbar(
            card_col, orient="vertical", command=self.target_listbox.yview
        )
        self.target_listbox.configure(yscrollcommand=target_scroll.set)
        self._target_names = sorted(cards.CARD_INFO.keys())
        targets = set(self.checklist.get("target_cards", []))
        for idx, name in enumerate(self._target_names):
            owner = cards.CARD_INFO.get(name, {}).get("owner", "")
            self.target_listbox.insert("end", name + (f" ({owner})" if owner else ""))
            if name in targets:
                self.target_listbox.selection_set(idx)
        self.target_listbox.pack(side="left", fill="both", expand=True)
        target_scroll.pack(side="left", fill="y")
        self.target_listbox.bind("<<ListboxSelect>>", self._checklist_changed)
        ttk.Label(
            frame,
            text="체크는 판정 점수를 바꾸지 않고 이유에 '체크리스트' 표시만 붙여. "
                 "프리셋은 일반적인 조합 예시라 자유롭게 바꿔도 돼.",
            font=("맑은 고딕", 8), foreground="#666666", wraplength=520,
        ).pack(anchor="w", padx=8, pady=(0, 6))

    def _checklist_changed(self, _event=None):
        favorites = [self._fav_names[i] for i in self.fav_listbox.curselection()
                     if i < len(self._fav_names)]
        targets = [self._target_names[i] for i in self.target_listbox.curselection()
                   if i < len(self._target_names)]
        self.checklist = storage.normalize_checklist(
            {"favorite_combatants": favorites, "target_cards": targets},
            set(data.ALL_COMBATANTS), set(cards.CARD_INFO),
        )
        self.save_settings()
        if hasattr(self, "search_party_label"):
            self._refresh_search_party()

    def _apply_party_preset(self, members):
        wanted = set(members)
        self.fav_listbox.selection_clear(0, "end")
        for idx, name in enumerate(self._fav_names):
            if name in wanted:
                self.fav_listbox.selection_set(idx)
        self._checklist_changed()

    def _clear_checklist(self):
        self.fav_listbox.selection_clear(0, "end")
        self.target_listbox.selection_clear(0, "end")
        self._checklist_changed()

    # ---------- 미니 모드 ----------
    def _build_mini_bar(self):
        self.mini_frame = ttk.Frame(self)
        top = ttk.Frame(self.mini_frame)
        top.pack(fill="x", padx=6, pady=(6, 2))
        ttk.Label(top, text="카제나 헬퍼 미니", font=FONT_BOLD).pack(side="left")
        ttk.Button(top, text="펼치기", command=self._exit_mini).pack(side="right")
        ttk.Button(top, text="인식", command=self._mini_recognize).pack(side="right", padx=4)
        self.mini_pick = ttk.Label(
            self.mini_frame, text="1순위: 아직 없음",
            font=("맑은 고딕", 13, "bold"), wraplength=360,
        )
        self.mini_pick.pack(anchor="w", padx=6)
        self.mini_reason = ttk.Label(
            self.mini_frame, text="인식 버튼을 누르면 미러링 창을 읽어줘.",
            font=("맑은 고딕", 9), foreground="#666666", wraplength=360,
        )
        self.mini_reason.pack(anchor="w", padx=6, pady=(0, 2))
        self.mini_status = ttk.Label(
            self.mini_frame, text="", font=("맑은 고딕", 8),
            foreground="#1a7f37", wraplength=360,
        )
        self.mini_status.pack(anchor="w", padx=6, pady=(0, 6))

    def _update_mini_labels(self, result):
        if not hasattr(self, "mini_pick"):
            return
        if isinstance(result, dict) and "headline" in result:
            primary = result.get("primary")
            ok = primary != "none" and (
                primary != "rank" or bool(result.get("rank", {}).get("pick")))
            if primary in ("removal", "copy"):
                ok = bool((result.get(primary) or {}).get("pick"))
            elif primary == "event_unknown":
                ok = bool((result.get("event_unknown") or {}).get("pick"))
            self.mini_pick.configure(
                text=result.get("headline") or "1순위 판정 불가 (미확인)",
                foreground="#1a7f37" if ok else "#cf222e")
            self.mini_reason.configure(text=result.get("summary") or "")
            return
        pick = result.get("pick") if isinstance(result, dict) else None
        if pick:
            self.mini_pick.configure(
                text=f"1순위: {pick['name']} ({pick['kind']})", foreground="#1a7f37")
            reasons = pick.get("reasons") or []
            reason = reasons[0] if reasons else (result.get("note") or "")
            self.mini_reason.configure(text=reason)
        else:
            self.mini_pick.configure(text="1순위 판정 불가 (미확인)", foreground="#cf222e")
            note = result.get("note", "") if isinstance(result, dict) else ""
            self.mini_reason.configure(text=note)

    def _enter_mini(self):
        if self.mini_mode:
            return
        self._normal_geometry = self.geometry()
        self.main_frame.pack_forget()
        self.mini_frame.pack(fill="both", expand=True)
        self.mini_mode = True
        self.attributes("-topmost", True)
        self.minsize(320, 120)
        try:
            self.geometry("400x165")
        except tk.TclError:
            pass
        if self._last_result:
            self._update_mini_labels(self._last_result)

    def _exit_mini(self):
        if not self.mini_mode:
            return
        self.mini_frame.pack_forget()
        self.main_frame.pack(fill="both", expand=True)
        self.mini_mode = False
        self.attributes("-topmost", self.topmost_var.get())
        self.minsize(440, 520)
        if self._normal_geometry:
            try:
                self.geometry(self._normal_geometry)
            except tk.TclError:
                pass

    def _mini_recognize(self):
        try:
            image, source_label = capture.capture_mirror_smart(
                self._scrcpy_path(), allow_adb=bool(self.adb_capture_var.get()))
        except (capture.CaptureError, imaging.ImageError, OSError, ValueError) as exc:
            self.mini_status.configure(text=str(exc))
            return
        self._set_capture_image(image, source_label)
        self._run_ocr(mini=True)

    # ---------- 일정·쿠폰 / scrcpy ----------
    def _build_schedule_tab(self, notebook):
        frame = ttk.Frame(notebook)
        notebook.add(frame, text="📅 일정")
        self.schedule_tab = frame

        text = tk.Text(frame, font=FONT, wrap="word", height=16, padx=8, pady=8)
        text.pack(fill="both", expand=True, padx=8, pady=(8, 4))
        text.tag_configure("head", font=FONT_BOLD)
        text.tag_configure("urgent", foreground="#cf222e", font=FONT_BOLD)
        text.tag_configure("closed", foreground="#8c959f")
        self.schedule_text = text
        self._refresh_schedule_text()

        box = ttk.LabelFrame(frame, text="scrcpy 미러링 (화면만 띄움, 조작 없음)")
        box.pack(fill="x", padx=8, pady=8)
        raw_scrcpy = self.settings.get("scrcpy_path", "")
        self.scrcpy_var = tk.StringVar(value=raw_scrcpy if isinstance(raw_scrcpy, str) else "")
        ttk.Entry(box, textvariable=self.scrcpy_var).pack(
            side="left", fill="x", expand=True, padx=6, pady=6
        )
        ttk.Button(box, text="찾기", command=self._browse_scrcpy).pack(side="left", padx=2)
        ttk.Button(box, text="미러링 실행", command=self._run_scrcpy).pack(side="left", padx=6)

        update_box = ttk.LabelFrame(frame, text=f"자동 업데이트 (지금 v{__version__})")
        update_box.pack(fill="x", padx=8, pady=(0, 8))
        update_row = ttk.Frame(update_box)
        update_row.pack(fill="x")
        ttk.Button(
            update_row, text="지금 확인", command=lambda: self._check_update(manual=True)
        ).pack(side="right", padx=6, pady=6)
        ttk.Label(
            update_row,
            text="시작할 때 새 버전을 확인하고, 있으면 위쪽 버튼으로 교체 후 재시작해. "
                 "EXE로 실행할 때만 교체돼.",
            font=("맑은 고딕", 8), foreground="#666666", wraplength=400,
        ).pack(side="left", padx=6, pady=6)
        ttk.Checkbutton(
            update_box,
            text="시작할 때 새 버전 확인",
            variable=self.update_check_var, command=self.save_settings,
        ).pack(anchor="w", padx=6)
        ttk.Checkbutton(
            update_box,
            text="원격 데이터 확인 (선택 · 켰을 때만 캐시 적용, SHA-256 검증)",
            variable=self.remote_sync_var, command=self.save_settings,
        ).pack(anchor="w", padx=6, pady=(0, 6))

    def _refresh_schedule_text(self):
        text = self.schedule_text
        text.configure(state="normal")
        text.delete("1.0", "end")
        for line, style in schedule.build_schedule_lines(data.GAME_DATA):
            if style:
                text.insert("end", line + "\n", style)
            else:
                text.insert("end", line + "\n")
        text.configure(state="disabled")

    def _sync_remote_data_async(self):
        if not self.remote_sync_var.get():
            return
        result_queue = queue.Queue()

        def work():
            result_queue.put(remote_data.sync(bundled_data_date=data.DATA_DATE))

        def poll():
            try:
                result = result_queue.get_nowait()
            except queue.Empty:
                self.after(200, poll)
                return
            if result.get("status") == "updated":
                self.update_status.configure(
                    text=result.get("message", ""), foreground="#1a7f37")
            elif result.get("status") in ("stale", "invalid"):
                self.update_status.configure(
                    text=result.get("message", ""), foreground="#9a6700")
            # 오프라인 등 실패는 조용히 넘어간다(번들 데이터 유지).

        threading.Thread(target=work, daemon=True).start()
        self.after(200, poll)

    def _browse_scrcpy(self):
        path = filedialog.askopenfilename(
            title="scrcpy.exe 선택",
            filetypes=[("실행 파일", "*.exe"), ("모든 파일", "*.*")],
        )
        if path:
            if not capture.is_scrcpy_path(path):
                messagebox.showwarning(
                    "카제나 헬퍼",
                    "파일명이 scrcpy.exe인 파일만 지정할 수 있어.\n"
                    "공식 깃허브 Genymobile/scrcpy 에서 받은 scrcpy.exe를 골라줘.")
                return
            self.scrcpy_var.set(path)
            self.save_settings()

    def _run_scrcpy(self):
        path = self.scrcpy_var.get().strip()
        if not capture.is_scrcpy_path(path):
            messagebox.showwarning(
                "카제나 헬퍼",
                "파일명이 scrcpy.exe인 경로를 먼저 지정해줘.\n"
                "공식 깃허브 Genymobile/scrcpy 에서 받을 수 있어."
            )
            return
        self.save_settings()
        try:
            # 미러링만 한다. --no-control 로 PC에서 폰 조작을 끈다.
            # 창 제목을 고정해야 화면 인식 탭이 미러링 창을 찾을 수 있다.
            popen_kwargs = {"cwd": os.path.dirname(path)}
            if os.name == "nt":
                popen_kwargs["creationflags"] = getattr(
                    subprocess, "CREATE_NO_WINDOW", 0)
            subprocess.Popen(
                [path, "--no-control", "--window-title", capture.MIRROR_WINDOW_TITLE],
                **popen_kwargs,
            )
        except OSError as exc:
            messagebox.showerror("카제나 헬퍼", f"scrcpy 실행 실패: {exc}")


def main():
    capture.set_dpi_awareness()  # Tk 창 만들기 전에 (배율 좌표 어긋남 방지)
    app = KazenaHelper()
    app.mainloop()


if __name__ == "__main__":
    main()
