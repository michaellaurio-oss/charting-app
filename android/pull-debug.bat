@echo off
rem Copies the app's database and visit recordings from the phone into android\debug\ so Claude can
rem check the timing of audio clips. Fictional patients only. The debug folder is not committed.
cd /d "%~dp0"
set ANDROID_DIR=D:\Users\%USERNAME%\Android
if exist "%~dp0install.local.bat" call "%~dp0install.local.bat"
set ADB=%ANDROID_DIR%\sdk\platform-tools\adb.exe
set PKG=com.laurio.charting
if not exist debug mkdir debug

echo === Copying the database ===
"%ADB%" exec-out run-as %PKG% cat databases/charting.db > debug\charting.db
"%ADB%" exec-out run-as %PKG% cat databases/charting.db-wal > debug\charting.db-wal 2>nul
"%ADB%" exec-out run-as %PKG% cat databases/charting.db-shm > debug\charting.db-shm 2>nul

echo === Copying the recordings ===
for /f "delims=" %%f in ('"%ADB%" exec-out run-as %PKG% ls -1 files/audio') do (
  echo   %%f
  "%ADB%" exec-out run-as %PKG% cat files/audio/%%f > "debug\%%f"
)

echo.
echo Done. Tell Claude the files are in android\debug.
pause
