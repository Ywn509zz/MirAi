@echo off
rem Compile MirAi Station pour Windows (Visual Studio Build Tools 2022, x64).
setlocal
cd /d "%~dp0"
call "C:\Program Files (x86)\Microsoft Visual Studio\2022\BuildTools\VC\Auxiliary\Build\vcvars64.bat" >nul || exit /b 1
if not exist build mkdir build
cl /nologo /O2 /EHsc /std:c++20 /utf-8 /W3 /MT /DUNICODE /D_UNICODE /Fobuild\ /Fe:build\MirAiStation.exe src\*.cpp ^
   /link /SUBSYSTEM:WINDOWS winmm.lib || exit /b 1
copy /y ..\server\build\mirai-station.jar build\ >nul
copy /y ..\mac\Resources\logo.png build\ >nul
if not exist build\platform-tools xcopy /e /i /q "%USERPROFILE%\MirAi\platform-tools" build\platform-tools >nul
echo build\MirAiStation.exe
