"""OCR: 1순위 Windows 내장 OCR(한국어), 2순위 tesseract.

둘 다 없으면 OcrUnavailable로 솔직히 알리고, 화면에서는 수동 입력을 받는다.
인식 결과는 원문 그대로 돌려준다. 없는 내용을 지어내지 않는다.
"""

import os
import shutil
import subprocess
import sys
import tempfile


class OcrUnavailable(Exception):
    """쓸 수 있는 OCR이 없을 때. 메시지는 화면에 그대로 보여준다."""


class OcrFailed(Exception):
    """OCR 실행은 됐지만 실패했을 때."""


def parse_ocr_output(raw):
    """OCR 출력 정리: 빈 줄 제거, 줄 단위 텍스트 반환."""
    if raw is None:
        return ""
    lines = [line.strip() for line in str(raw).lstrip("\ufeff").replace("\r\n", "\n").split("\n")]
    return "\n".join(line for line in lines if line)


# Windows.Media.Ocr를 PowerShell로 호출한다. 한국어 언어 팩이 없으면
# TryCreateFromLanguage가 null을 돌려주고, 그때는 사용자 프로필 언어로 재시도한다.
_WINDOWS_OCR_SCRIPT = r"""
param([Parameter(Mandatory=$true)][string]$ImagePath)
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8
Add-Type -AssemblyName System.Runtime.WindowsRuntime
$asTaskGeneric = ([System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object {
    $_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and
    $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1'
})[0]
function Await($WinRtTask, $ResultType) {
    $asTask = $asTaskGeneric.MakeGenericMethod($ResultType)
    $netTask = $asTask.Invoke($null, @($WinRtTask))
    $netTask.Wait(-1) | Out-Null
    return $netTask.Result
}
[Windows.Storage.StorageFile, Windows.Storage, ContentType = WindowsRuntime] | Out-Null
[Windows.Graphics.Imaging.BitmapDecoder, Windows.Graphics.Imaging, ContentType = WindowsRuntime] | Out-Null
[Windows.Media.Ocr.OcrEngine, Windows.Foundation, ContentType = WindowsRuntime] | Out-Null
[Windows.Globalization.Language, Windows.Globalization, ContentType = WindowsRuntime] | Out-Null
$file = Await ([Windows.Storage.StorageFile]::GetFileFromPathAsync($ImagePath)) ([Windows.Storage.StorageFile])
$stream = Await ($file.OpenAsync([Windows.Storage.FileAccessMode]::Read)) ([Windows.Storage.Streams.IRandomAccessStream])
$decoder = Await ([Windows.Graphics.Imaging.BitmapDecoder]::CreateAsync($stream)) ([Windows.Graphics.Imaging.BitmapDecoder])
$bitmap = Await ($decoder.GetSoftwareBitmapAsync()) ([Windows.Graphics.Imaging.SoftwareBitmap])
$engine = [Windows.Media.Ocr.OcrEngine]::TryCreateFromLanguage(
    (New-Object Windows.Globalization.Language 'ko'))
if ($null -eq $engine) {
    $engine = [Windows.Media.Ocr.OcrEngine]::TryCreateFromUserProfileLanguages()
}
if ($null -eq $engine) {
    Write-Error 'OCR_ENGINE_UNAVAILABLE'
    exit 3
}
$result = Await ($engine.RecognizeAsync($bitmap)) ([Windows.Media.Ocr.OcrResult])
foreach ($line in $result.Lines) {
    Write-Output $line.Text
}
"""


def _windows_ocr(png_path):
    powershell = shutil.which("powershell") or shutil.which("pwsh")
    if not powershell:
        raise OcrUnavailable("PowerShell을 못 찾아서 윈도우 내장 OCR을 쓸 수 없어.")
    script_path = None
    try:
        with tempfile.NamedTemporaryFile(
            "w", suffix=".ps1", delete=False, encoding="utf-8-sig"
        ) as f:
            f.write(_WINDOWS_OCR_SCRIPT)
            script_path = f.name
        proc = subprocess.run(
            [
                powershell, "-NoProfile", "-NonInteractive",
                "-ExecutionPolicy", "Bypass",
                "-File", script_path, "-ImagePath", os.path.abspath(png_path),
            ],
            capture_output=True, text=True, encoding="utf-8", errors="replace",
            timeout=60,
        )
    except subprocess.TimeoutExpired:
        raise OcrFailed("윈도우 OCR이 60초 안에 끝나지 않았어.")
    except OcrUnavailable:
        raise
    except OSError as exc:
        raise OcrFailed(f"윈도우 OCR 실행 실패: {exc}")
    finally:
        if script_path:
            try:
                os.unlink(script_path)
            except OSError:
                pass
    if proc.returncode == 3 or "OCR_ENGINE_UNAVAILABLE" in (proc.stderr or ""):
        raise OcrUnavailable(
            "윈도우 OCR 엔진을 만들 수 없어. 설정 → 시간 및 언어에서 한국어 언어 팩(OCR 포함)이 있는지 확인해줘."
        )
    if proc.returncode != 0:
        detail = parse_ocr_output(proc.stderr)[:300]
        raise OcrFailed(f"윈도우 OCR 실패 (코드 {proc.returncode}). {detail}".strip())
    return parse_ocr_output(proc.stdout)


def _tesseract_ocr(png_path):
    exe = shutil.which("tesseract")
    if not exe:
        raise OcrUnavailable("tesseract가 설치돼 있지 않아.")
    last_error = ""
    for lang in ("kor+eng", "kor", "eng"):
        try:
            proc = subprocess.run(
                [exe, os.path.abspath(png_path), "stdout", "-l", lang, "--psm", "6"],
                capture_output=True, text=True, encoding="utf-8", errors="replace",
                timeout=60,
            )
        except subprocess.TimeoutExpired:
            raise OcrFailed("tesseract가 60초 안에 끝나지 않았어.")
        except OSError as exc:
            raise OcrFailed(f"tesseract 실행 실패: {exc}")
        if proc.returncode == 0:
            return parse_ocr_output(proc.stdout)
        last_error = parse_ocr_output(proc.stderr)[:300]
        if "language" not in last_error.lower() and "tessdata" not in last_error.lower():
            break
    raise OcrFailed(f"tesseract 인식 실패. {last_error}".strip())


def available_engines():
    """지금 환경에서 시도할 수 있는 OCR 엔진 이름 목록 (실행 보장 아님)."""
    engines = []
    if sys.platform.startswith("win"):
        engines.append("Windows 내장 OCR")
    if shutil.which("tesseract"):
        engines.append("tesseract")
    return engines


def ocr_png(png_path):
    """PNG 파일 OCR. (텍스트, 엔진이름) 반환.

    쓸 수 있는 엔진이 없으면 OcrUnavailable, 실행 실패면 OcrFailed.
    """
    if not os.path.isfile(png_path):
        raise OcrFailed("인식할 이미지 파일이 없어. 먼저 캡처해줘.")
    errors = []
    if sys.platform.startswith("win"):
        try:
            return _windows_ocr(png_path), "Windows 내장 OCR"
        except (OcrUnavailable, OcrFailed) as exc:
            errors.append(str(exc))
    if shutil.which("tesseract"):
        try:
            return _tesseract_ocr(png_path), "tesseract"
        except (OcrUnavailable, OcrFailed) as exc:
            errors.append(str(exc))
    if errors:
        raise OcrUnavailable(
            "OCR을 쓸 수 없어. " + " / ".join(errors)
            + " 아래 수동 입력 칸에 카드·전투원 이름을 직접 적어줘."
        )
    raise OcrUnavailable(
        "이 PC에서 쓸 수 있는 OCR이 없어 (윈도우 내장 OCR 또는 tesseract 필요). "
        "아래 수동 입력 칸에 카드·전투원 이름을 직접 적어줘."
    )


def ocr_image(image):
    """PixelImage OCR. 임시 PNG로 저장해 인식하고 지운다."""
    fd, path = tempfile.mkstemp(suffix=".png", prefix="kazena-ocr-")
    os.close(fd)
    try:
        image.save_png(path)
        return ocr_png(path)
    finally:
        try:
            os.unlink(path)
        except OSError:
            pass
