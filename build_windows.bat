@echo off
chcp 65001 >nul
setlocal
cd /d "%~dp0"

echo ============================================
echo  카제나 헬퍼 - Windows EXE 빌드
echo ============================================

python --version || goto :error
python -c "import tkinter" || goto :tk_error

echo.
echo [1/4] 데이터 검증
python scripts\validate_data.py || goto :error

echo.
echo [2/4] 테스트 실행
python -m unittest discover -s tests -v || goto :error

echo.
echo [3/4] PyInstaller 설치/업데이트
python -m pip install --upgrade pip pyinstaller || goto :error

echo.
echo [4/4] EXE 빌드
python -m PyInstaller --noconfirm --clean --onefile --windowed --noconsole --name Kazena-Helper --add-data "kazena_helper/data/game_data.json;kazena_helper/data" --add-data "kazena_helper/data/sync_manifest.json;kazena_helper/data" main.py || goto :error

echo.
echo 완료: dist\Kazena-Helper.exe
pause
exit /b 0

:tk_error
echo.
echo [오류] tkinter 가 없습니다. 파이썬 설치 시 "tcl/tk and IDLE" 를 포함해 다시 설치하세요.
pause
exit /b 1

:error
echo.
echo [오류] 빌드에 실패했습니다. 위 로그를 확인하세요.
pause
exit /b 1
