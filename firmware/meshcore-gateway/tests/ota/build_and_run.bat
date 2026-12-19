@echo off
rem Native test build for the OTA update core (MSVC). Pure C++17 plus MeshCore's bundled Ed25519 (C).
setlocal
call "C:\Program Files (x86)\Microsoft Visual Studio\2022\BuildTools\VC\Auxiliary\Build\vcvars64.bat" >nul || exit /b 1
set OTA=..\..\firmware\maarse_repeater\ota
set ED=..\..\src\lib\ed25519
if not exist out mkdir out
cl /nologo /TC /W3 /c /Fo:out\ /I %ED% %ED%\add_scalar.c %ED%\fe.c %ED%\ge.c %ED%\key_exchange.c %ED%\keypair.c %ED%\sc.c %ED%\sha512.c %ED%\sign.c %ED%\verify.c || exit /b 1
cl /nologo /std:c++17 /EHsc /W3 /Fo:out\ /Fe:out\test_ota.exe /I %ED% /I %OTA% test_ota.cpp %OTA%\OtaProtocol.cpp %OTA%\OtaReceiver.cpp %OTA%\OtaValidator.cpp out\add_scalar.obj out\fe.obj out\ge.obj out\key_exchange.obj out\keypair.obj out\sc.obj out\sha512.obj out\sign.obj out\verify.obj || exit /b 1
out\test_ota.exe
