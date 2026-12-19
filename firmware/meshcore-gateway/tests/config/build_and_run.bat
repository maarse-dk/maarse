@echo off
rem Native test build for the configuration layer (MSVC). Pure C++17, no MeshCore checkout needed.
setlocal
call "C:\Program Files (x86)\Microsoft Visual Studio\2022\BuildTools\VC\Auxiliary\Build\vcvars64.bat" >nul || exit /b 1
set CFG=..\..\firmware\maarse_repeater\config
set OBS=..\..\firmware\maarse_repeater\observer
if not exist out mkdir out
cl /nologo /std:c++17 /EHsc /W3 /Fo:out\ /Fe:out\test_config.exe test_config.cpp %CFG%\Registry.cpp %CFG%\ConfigService.cpp %CFG%\Frontends.cpp %OBS%\ObserverConfig.cpp %OBS%\Url.cpp || exit /b 1
out\test_config.exe
