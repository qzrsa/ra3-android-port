@echo off
rem Rebuilds native_probe.exe with the MSVC Build Tools already on this machine.
rem Zig is not installed here, so build_host.sh cannot run; this is its stand-in.
setlocal
set VCVARS="C:\Program Files (x86)\Microsoft Visual Studio\2022\BuildTools\VC\Auxiliary\Build\vcvars64.bat"
call %VCVARS% >nul
if errorlevel 1 (
    echo vcvars failed
    exit /b 1
)
cd /d "%~dp0.."
if not exist build_host mkdir build_host
cl /nologo /std:c++17 /O2 /EHsc /I native\include ^
   native\tools\native_probe.cpp ^
   native\src\big_archive.cpp ^
   native\src\refpack.cpp ^
   native\src\tga.cpp ^
   native\src\dds.cpp ^
   native\src\map_file.cpp ^
   native\src\csf.cpp ^
   native\src\skudef.cpp ^
   native\src\big_set.cpp ^
   native\src\w3dmesh.cpp ^
   native\src\w3dhierarchy.cpp ^
   native\src\w3danim.cpp ^
   native\src\w3dskin.cpp ^
   /Fo:build_host\ /Fe:native\native_probe.exe
if errorlevel 1 exit /b 1
echo built native\native_probe.exe
