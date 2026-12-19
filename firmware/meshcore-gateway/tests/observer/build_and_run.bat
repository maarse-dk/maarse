@echo off
rem Native test build for the observer publisher (MSVC). Needs the pinned MeshCore checkout in ..\..\src
rem (build.ps1 fetches it) only for lib\ed25519, which is used to verify JWT signatures.
setlocal
call "C:\Program Files (x86)\Microsoft Visual Studio\2022\BuildTools\VC\Auxiliary\Build\vcvars64.bat" >nul || exit /b 1
set OBS=..\..\firmware\maarse_repeater\observer
set ED=..\..\src\lib\ed25519
if not exist out mkdir out
cl /nologo /std:c++17 /EHsc /W3 /Fo:out\ /Fe:out\test_observer.exe test_observer.cpp %OBS%\Codec.cpp %OBS%\Jwt.cpp %OBS%\Messages.cpp %OBS%\Url.cpp %OBS%\Mqtt.cpp %OBS%\WebSocket.cpp %OBS%\ObserverConfig.cpp %OBS%\Publisher.cpp %ED%\add_scalar.c %ED%\fe.c %ED%\ge.c %ED%\keypair.c %ED%\sc.c %ED%\sha512.c %ED%\sign.c %ED%\verify.c %ED%\key_exchange.c || exit /b 1
out\test_observer.exe
