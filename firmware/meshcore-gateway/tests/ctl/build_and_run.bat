@echo off
rem Native test build for the config/status/CLI control family (MSVC). Pure C++17, no MeshCore checkout needed.
setlocal
call "C:\Program Files (x86)\Microsoft Visual Studio\2022\BuildTools\VC\Auxiliary\Build\vcvars64.bat" >nul || exit /b 1
set R=..\..\firmware\maarse_repeater
if not exist out mkdir out
cl /nologo /std:c++17 /EHsc /W3 /Fo:out\ /Fe:out\test_ctl.exe test_ctl.cpp %R%\ctl\ControlService.cpp %R%\ctl\CtlPolicy.cpp %R%\ctl\TrialChange.cpp %R%\net\KissShim.cpp %R%\config\Registry.cpp %R%\config\ConfigService.cpp %R%\config\Frontends.cpp %R%\observer\ObserverConfig.cpp %R%\observer\Url.cpp || exit /b 1
out\test_ctl.exe
