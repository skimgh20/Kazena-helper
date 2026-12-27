"""scrcpy 미러링 창 찾기 + 화면 캡처 (Windows 전용, ctypes).

게임 조작은 하지 않는다. 창을 찾아 픽셀을 읽어올 뿐이다.
Windows가 아닌 환경에서는 CaptureError로 솔직히 안내한다.

scrcpy 미러링 창 판별:
- 헬퍼가 실행한 창 제목(``scrcpy - 카제나 미러링``)이 가장 우선
- 그다음은 SDL_app 클래스이면서 제목이 기기 모델명(SM-S942N 형태),
  ``scrcpy``, 또는 ``카제나 미러링``인 창만 미러링 창으로 본다.
  다른 SDL 기반 게임·에뮬레이터는 고르지 않는다.
- 직접 실행한 scrcpy 창도 기본 제목이 기기 모델명이라 위 기준으로 찾는다.
- 최소화된 창은 뒤로 미룬다. 최소화된 창만 있으면 복원하라고 명확히 안내한다.
"""

import os
import re
import struct
import sys

from . import imaging

# 헬퍼가 scrcpy를 실행할 때 붙이는 창 제목.
MIRROR_WINDOW_TITLE = "scrcpy - 카제나 미러링"
# scrcpy 미러링 창 제목에 나타나는 힌트(대소문자 무시).
TITLE_HINTS = ("scrcpy", "카제나 미러링")
# scrcpy 기본 창 제목은 기기의 제품 모델명(예: SM-S942N)이다.
MODEL_RE = re.compile(r"[A-Z]{2}-[A-Z0-9]{4,}")


def is_mirror_title(title):
    """제목이 scrcpy 미러링 창 제목 후보인지."""
    text = (title or "").strip()
    if not text:
        return False
    if MODEL_RE.fullmatch(text):
        return True
    lowered = text.lower()
    return any(hint.lower() in lowered for hint in TITLE_HINTS)


class CaptureError(Exception):
    """캡처 실패. 메시지는 화면에 그대로 보여준다."""


def is_windows():
    return sys.platform.startswith("win")


def is_scrcpy_path(path):
    """지정한 파일이 scrcpy 실행 파일인지 이름으로 검증한다.

    아무 exe나 --no-control 인자로 실행하지 않게, 파일명이
    scrcpy.exe(또는 확장자 없는 scrcpy)인 실제 파일만 허용한다.
    """
    if not path or not isinstance(path, str):
        return False
    if os.path.basename(path.strip()).lower() not in ("scrcpy.exe", "scrcpy"):
        return False
    return os.path.isfile(path.strip())


def _window_info(entry):
    """(hwnd, 제목[, 클래스, 너비, 높이[, 최소화]])를 dict로 정규화한다."""
    hwnd, title = entry[0], entry[1]
    cls = entry[2] if len(entry) > 2 else ""
    width = entry[3] if len(entry) > 3 else 0
    height = entry[4] if len(entry) > 4 else 0
    iconic = bool(entry[5]) if len(entry) > 5 else False
    return {"hwnd": hwnd, "title": title, "cls": cls,
            "area": max(width, 0) * max(height, 0), "iconic": iconic}


def _best_window(candidates):
    """최소화되지 않은 창을 먼저, 그다음 넓은 창을 고른다."""
    best = min(candidates, key=lambda i: (1 if i["iconic"] else 0, -i["area"]))
    return (best["hwnd"], best["title"])


def pick_window(windows):
    """창 목록에서 미러링 창을 고른다. 없으면 None. (hwnd, 제목) 반환.

    순수 함수라 테스트 가능. 우선순위(각 단계에서 최소화된 창은 뒤로):
    1) 헬퍼가 붙인 제목
    2) SDL_app 클래스 + 미러링 제목 힌트(모델명/scrcpy/카제나 미러링)
    3) 기기 모델명 제목(SM-S942N 형태) 중 가장 큰 것
    4) '카제나 미러링'이 들어간 기타 제목
    콘솔 창(ConsoleWindowClass, 제목 'scrcpy - 모델명')과 브라우저·탐색기는 제외한다.
    다른 SDL 기반 게임·에뮬레이터는 2)의 제목 조건을 못 맞혀 채택되지 않는다.
    """
    infos = [_window_info(w) for w in windows]
    # 브라우저 탭/탐색기 폴더 제목에 scrcpy가 들어간 경우 오인 방지
    excluded = ("chrome", "edge", "firefox", "파일 탐색기", "github")
    infos = [
        i for i in infos
        if i["cls"] != "ConsoleWindowClass"
        and not any(word in i["title"].lower() for word in excluded)
    ]
    exact = [i for i in infos if i["title"] == MIRROR_WINDOW_TITLE]
    if exact:
        return _best_window(exact)
    sdl = [i for i in infos
           if i["cls"] == "SDL_app" and is_mirror_title(i["title"])]
    if sdl:
        return _best_window(sdl)
    model = [i for i in infos
             if MODEL_RE.fullmatch(i["title"].strip())]
    if model:
        return _best_window(model)
    hinted = [i for i in infos if "카제나 미러링" in i["title"]]
    if hinted:
        return _best_window(hinted)
    return None


def _user32():
    if not is_windows():
        raise CaptureError(
            "화면 캡처는 윈도우에서만 돼. 지금 환경에서는 이미지 파일을 열어 인식할 수 있어."
        )
    import ctypes
    from ctypes import wintypes

    user32 = ctypes.windll.user32
    gdi32 = ctypes.windll.gdi32
    # 64비트 윈도우에서 핸들이 32비트 int로 잘리거나 부호 확장되지 않게
    # 반환/인자 타입을 포인터 크기로 고정한다.
    user32.GetDC.restype = wintypes.HDC
    user32.GetDC.argtypes = [wintypes.HWND]
    user32.ReleaseDC.restype = ctypes.c_int
    user32.ReleaseDC.argtypes = [wintypes.HWND, wintypes.HDC]
    user32.PrintWindow.restype = wintypes.BOOL
    user32.PrintWindow.argtypes = [wintypes.HWND, wintypes.HDC, wintypes.UINT]
    user32.GetWindowRect.restype = wintypes.BOOL
    user32.GetWindowRect.argtypes = [wintypes.HWND, ctypes.POINTER(wintypes.RECT)]
    user32.IsWindowVisible.restype = wintypes.BOOL
    user32.IsWindowVisible.argtypes = [wintypes.HWND]
    user32.IsIconic.restype = wintypes.BOOL
    user32.IsIconic.argtypes = [wintypes.HWND]
    user32.GetWindowTextLengthW.restype = ctypes.c_int
    user32.GetWindowTextLengthW.argtypes = [wintypes.HWND]
    user32.GetWindowTextW.restype = ctypes.c_int
    user32.GetWindowTextW.argtypes = [wintypes.HWND, wintypes.LPWSTR, ctypes.c_int]
    user32.GetClassNameW.restype = ctypes.c_int
    user32.GetClassNameW.argtypes = [wintypes.HWND, wintypes.LPWSTR, ctypes.c_int]
    user32.GetSystemMetrics.restype = ctypes.c_int
    user32.GetSystemMetrics.argtypes = [ctypes.c_int]
    gdi32.CreateCompatibleDC.restype = wintypes.HDC
    gdi32.CreateCompatibleDC.argtypes = [wintypes.HDC]
    gdi32.CreateCompatibleBitmap.restype = wintypes.HBITMAP
    gdi32.CreateCompatibleBitmap.argtypes = [wintypes.HDC, ctypes.c_int, ctypes.c_int]
    gdi32.SelectObject.restype = wintypes.HGDIOBJ
    gdi32.SelectObject.argtypes = [wintypes.HDC, wintypes.HGDIOBJ]
    gdi32.DeleteObject.restype = wintypes.BOOL
    gdi32.DeleteObject.argtypes = [wintypes.HGDIOBJ]
    gdi32.DeleteDC.restype = wintypes.BOOL
    gdi32.DeleteDC.argtypes = [wintypes.HDC]
    gdi32.BitBlt.restype = wintypes.BOOL
    gdi32.BitBlt.argtypes = [
        wintypes.HDC, ctypes.c_int, ctypes.c_int, ctypes.c_int, ctypes.c_int,
        wintypes.HDC, ctypes.c_int, ctypes.c_int, wintypes.DWORD,
    ]
    gdi32.GetDIBits.restype = ctypes.c_int
    gdi32.GetDIBits.argtypes = [
        wintypes.HDC, wintypes.HBITMAP, wintypes.UINT, wintypes.UINT,
        ctypes.c_void_p, ctypes.c_void_p, wintypes.UINT,
    ]
    return user32


_DPI_SET = False


def set_dpi_awareness():
    """Tk 창을 만들기 전에 불러야 배율(125%/150%)에서 좌표가 안 어긋난다."""
    global _DPI_SET
    if _DPI_SET or not is_windows():
        return
    _DPI_SET = True
    import ctypes

    try:
        ctypes.windll.shcore.SetProcessDpiAwareness(2)  # PROCESS_PER_MONITOR_DPI_AWARE
    except Exception:
        try:
            ctypes.windll.user32.SetProcessDPIAware()
        except Exception:
            pass


def list_windows():
    """보이는 창 목록 [(hwnd, 제목, 클래스, 너비, 높이, 최소화여부)]. Windows 전용."""
    user32 = _user32()
    import ctypes
    from ctypes import wintypes

    found = []

    @ctypes.WINFUNCTYPE(wintypes.BOOL, wintypes.HWND, wintypes.LPARAM)
    def callback(hwnd, _lparam):
        if not user32.IsWindowVisible(hwnd):
            return True
        length = user32.GetWindowTextLengthW(hwnd)
        if length <= 0:
            return True
        buf = ctypes.create_unicode_buffer(length + 1)
        user32.GetWindowTextW(hwnd, buf, length + 1)
        title = buf.value.strip()
        if not title:
            return True
        cls_buf = ctypes.create_unicode_buffer(256)
        user32.GetClassNameW(hwnd, cls_buf, 256)
        rect = wintypes.RECT()
        width = height = 0
        if user32.GetWindowRect(hwnd, ctypes.byref(rect)):
            width = rect.right - rect.left
            height = rect.bottom - rect.top
        iconic = bool(user32.IsIconic(hwnd))
        found.append((int(hwnd), title, cls_buf.value, width, height, iconic))
        return True

    user32.EnumWindows(callback, 0)
    return found


def find_mirror_window():
    """미러링 창 (hwnd, 제목) 또는 None. Windows가 아니면 CaptureError."""
    return pick_window(list_windows())


class _Rect:
    pass


def _window_rect(user32, hwnd):
    import ctypes
    from ctypes import wintypes

    if user32.IsIconic(hwnd):
        raise CaptureError(
            "미러링 창이 최소화돼 있어. 작업 표시줄에서 창을 복원한 뒤 다시 캡처해줘."
        )
    rect = wintypes.RECT()
    if not user32.GetWindowRect(hwnd, ctypes.byref(rect)):
        raise CaptureError("창 위치를 못 읽었어. 미러링 창이 닫혔는지 확인해줘.")
    width = rect.right - rect.left
    height = rect.bottom - rect.top
    if width <= 0 or height <= 0:
        raise CaptureError("창 크기가 0이야. 미러링 창이 최소화돼 있으면 펼쳐줘.")
    return rect.left, rect.top, width, height


def _capture_rect_to_bmp(left, top, width, height, hwnd=None):
    """화면 영역을 BMP 바이트로 캡처한다. hwnd가 있으면 PrintWindow 우선."""
    import ctypes
    from ctypes import wintypes

    user32 = _user32()
    gdi32 = ctypes.windll.gdi32

    screen_dc = user32.GetDC(0)
    if not screen_dc:
        raise CaptureError("화면 DC를 못 얻었어.")
    mem_dc = gdi32.CreateCompatibleDC(screen_dc)
    bitmap = gdi32.CreateCompatibleBitmap(screen_dc, width, height)
    if not mem_dc or not bitmap:
        if bitmap:
            gdi32.DeleteObject(bitmap)
        if mem_dc:
            gdi32.DeleteDC(mem_dc)
        user32.ReleaseDC(0, screen_dc)
        raise CaptureError("캡처용 비트맵을 만들지 못했어.")
    old = gdi32.SelectObject(mem_dc, bitmap)
    try:
        def _blit():
            return bool(
                gdi32.BitBlt(mem_dc, 0, 0, width, height, screen_dc, left, top, 0x00CC0020)
            )

        ok = False
        used_print_window = False
        if hwnd:
            # PW_RENDERFULLCONTENT(2): 가려진 창도 내용까지 그린다.
            ok = bool(user32.PrintWindow(hwnd, mem_dc, 2))
            used_print_window = ok
        if not ok:
            ok = _blit()
        if not ok:
            raise CaptureError("캡처에 실패했어. 미러링 창이 떠 있는지 확인해줘.")

        class BitmapInfoHeader(ctypes.Structure):
            _fields_ = [
                ("biSize", wintypes.DWORD),
                ("biWidth", wintypes.LONG),
                ("biHeight", wintypes.LONG),
                ("biPlanes", wintypes.WORD),
                ("biBitCount", wintypes.WORD),
                ("biCompression", wintypes.DWORD),
                ("biSizeImage", wintypes.DWORD),
                ("biXPelsPerMeter", wintypes.LONG),
                ("biYPelsPerMeter", wintypes.LONG),
                ("biClrUsed", wintypes.DWORD),
                ("biClrImportant", wintypes.DWORD),
            ]

        header = BitmapInfoHeader()
        header.biSize = ctypes.sizeof(BitmapInfoHeader)
        header.biWidth = width
        header.biHeight = -height  # 위에서 아래 순서
        header.biPlanes = 1
        header.biBitCount = 32
        header.biCompression = 0  # BI_RGB
        row_stride = width * 4
        pixels = ctypes.create_string_buffer(row_stride * height)
        def _read_pixels():
            lines = gdi32.GetDIBits(
                mem_dc, bitmap, 0, height, pixels, ctypes.byref(header), 0
            )
            if lines != height:
                raise CaptureError("캡처 픽셀을 전부 읽지 못했어.")
            return pixels.raw

        raw_pixels = _read_pixels()
        if used_print_window and not any(raw_pixels[::997]):
            # PrintWindow가 성공했다고 하면서 검게 나오는 경우(scrcpy SDL2 등)
            # 화면에서 직접 복사하는 BitBlt로 다시 시도한다.
            if _blit():
                raw_pixels = _read_pixels()
            if not any(raw_pixels[::997]):
                raise CaptureError(
                    "미러링 창이 검게 캡처돼. 창이 최소화됐으면 펼치고, "
                    "그래도 안 되면 전체 화면 캡처를 써줘. "
                    "(scrcpy를 --render-driver=software 로 켜면 나아질 수 있어)"
                )
        file_header_size = 14
        info_size = ctypes.sizeof(BitmapInfoHeader)
        offset = file_header_size + info_size
        file_size = offset + len(raw_pixels)
        bmp = (
            b"BM"
            + struct.pack("<IHHI", file_size, 0, 0, offset)
            + bytes(header)
            + raw_pixels
        )
        return bmp
    finally:
        gdi32.SelectObject(mem_dc, old)
        gdi32.DeleteObject(bitmap)
        gdi32.DeleteDC(mem_dc)
        user32.ReleaseDC(0, screen_dc)


def capture_mirror_window():
    """미러링 창을 캡처해 PixelImage 반환. 창이 없으면 CaptureError."""
    user32 = _user32()
    found = find_mirror_window()
    if found is None:
        raise CaptureError(
            "미러링 창을 못 찾았어. scrcpy 미러링 창(기기 모델명 제목 또는 헬퍼가 실행한 창)이 "
            "떠 있는지 확인하거나, 📅 일정 탭의 '미러링 실행'으로 켜줘. "
            "다른 SDL 게임 창은 미러링 창으로 보지 않아. 전체 화면 캡처도 쓸 수 있어."
        )
    hwnd, _title = found
    left, top, width, height = _window_rect(user32, hwnd)
    bmp = _capture_rect_to_bmp(left, top, width, height, hwnd=hwnd)
    return imaging.decode_bmp(bmp)


def capture_full_screen():
    """전체 화면(주 모니터) 캡처. Windows 전용."""
    user32 = _user32()
    width = user32.GetSystemMetrics(0)   # SM_CXSCREEN
    height = user32.GetSystemMetrics(1)  # SM_CYSCREEN
    if width <= 0 or height <= 0:
        raise CaptureError("화면 크기를 못 읽었어.")
    bmp = _capture_rect_to_bmp(0, 0, width, height)
    return imaging.decode_bmp(bmp)


def default_capture_dir():
    """캡처 저장 기본 폴더 (사용자 그림 폴더 아래, 없으면 홈)."""
    pictures = os.path.join(os.path.expanduser("~"), "Pictures")
    base = pictures if os.path.isdir(pictures) else os.path.expanduser("~")
    return os.path.join(base, "kazena-helper-captures")
