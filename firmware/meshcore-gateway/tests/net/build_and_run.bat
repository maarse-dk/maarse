@echo off
rem Native tests for the tunnel KISS shim, backoff and settings helpers (MSVC Build Tools).
setlocal
call "C:\Program Files (x86)\Microsoft Visual Studio\2022\BuildTools\VC\Auxiliary\Build\vcvars64.bat" >nul || exit /b 1
set NET=..\..\firmware\maarse_repeater\net
if not exist out mkdir out
cl /nologo /std:c++17 /EHsc /W3 /Fo:out\ /Fe:out\test_net.exe test_net.cpp %NET%\KissShim.cpp %NET%\NetSettings.cpp || exit /b 1
out\test_net.exe
