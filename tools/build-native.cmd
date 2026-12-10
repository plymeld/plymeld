@echo off
rem Builds the plymeld CLI as a Windows executable with GraalVM native-image (the Windows twin of
rem build-native.sh). Needs GRAALVM_HOME (a GraalVM for JDK 21 with native-image) and Visual Studio 2022's C++ build
rem tools (vcvars64.bat: the Community edition's default path unless VS_VCVARS names another).
rem Input: the CLI's installDist jars, copied to a Windows folder (LIB, default %TEMP%\plymeld-cli\lib: a UNC path to WSL
rem does not survive the link step; PLYMELD_LIB overrides, LIB itself is MSVC's). Output: %OUT%\plymeld.exe (default %TEMP%\plymeld-cli\native).
rem The reachability metadata is in the CLI's jar (META-INF/native-image), traced on Linux and on Windows by
rem tools/native-smoke.sh trace (Windows' imaging reaches JNI members Linux's does not); CI and the release run every
rem command with the executable this builds (tools/native-smoke.sh check, under Git's bash).
rem PLYMELD_PGO=1 makes a profile-guided build instead, as build-native.sh does (an experiment the release does not use,
rem DECISIONS 78): an instrumented executable in %OUT%-pgo\instrumented, the training run of tools/pgo-train.sh under Git's
rem bash (PLYMELD_BASH, default Git for Windows' bin\bash.exe) into %OUT%-pgo\profiles, and %OUT%\plymeld.exe built from
rem those profiles. Without PLYMELD_PGO the build is the release's, unchanged.
setlocal enabledelayedexpansion
if "%GRAALVM_HOME%"=="" ( echo set GRAALVM_HOME to a GraalVM for JDK 21 with native-image & exit /b 1 )
if "%VS_VCVARS%"=="" set "VS_VCVARS=C:\Program Files\Microsoft Visual Studio\2022\Community\VC\Auxiliary\Build\vcvars64.bat"
if "%PLYMELD_LIB%"=="" set "LIBDIR=%TEMP%\plymeld-cli\lib"
if not "%PLYMELD_LIB%"=="" set "LIBDIR=%PLYMELD_LIB%"
if "%OUT%"=="" set "OUT=%TEMP%\plymeld-cli\native"
if not exist "%LIBDIR%\plymeld-cli-*.jar" ( echo no %LIBDIR%\plymeld-cli-*.jar: copy plymeld-cli\build\install\plymeld\lib there first & exit /b 1 )
call "%VS_VCVARS%" >nul || ( echo vcvars64.bat failed: is Visual Studio 2022 with the C++ build tools installed? & exit /b 1 )
set "CP="
for %%f in ("%LIBDIR%\*.jar") do set "CP=!CP!%%f;"
set "CP=!CP:~0,-1!"
if not exist "%OUT%" mkdir "%OUT%"
rem the executable's icon (PLYMELD_ICO, default the set `./gradlew :plymeld-ui:icons` writes, copied beside the jars): a
rem resource script compiled by the Windows SDK's rc.exe (on PATH after vcvars64) and handed to the linker
if "%PLYMELD_ICO%"=="" set "PLYMELD_ICO=%LIBDIR%\..\icons\plymeld.ico"
set "ICONOPT="
if exist "%PLYMELD_ICO%" (
  copy /y "%PLYMELD_ICO%" "%OUT%\plymeld.ico" >nul
  echo 1 ICON "plymeld.ico"> "%OUT%\plymeld.rc"
  rc.exe /nologo /fo "%OUT%\plymeld.res" "%OUT%\plymeld.rc" || ( echo rc.exe failed: the executable gets no icon )
  if exist "%OUT%\plymeld.res" set "ICONOPT=-H:NativeLinkerOption=%OUT%\plymeld.res"
)
if "%PLYMELD_PGO%"=="1" goto pgo
set "BUILD=%OUT%"
call :build %* || exit /b 1
exit /b 0

rem the profile-guided build: instrumented, trained, built from the profiles
:pgo
set "PGODIR=%OUT%-pgo"
if exist "%PGODIR%" rmdir /s /q "%PGODIR%"
if "%PLYMELD_BASH%"=="" set "PLYMELD_BASH=%ProgramFiles%\Git\bin\bash.exe"
if not exist "%PLYMELD_BASH%" ( echo no bash at %PLYMELD_BASH%: the training run needs Git for Windows' bash, or PLYMELD_BASH naming one & exit /b 1 )
set "BUILD=%PGODIR%\instrumented"
call :build --pgo-instrument %* || exit /b 1
rem the script's path with forward slashes, which bash reads as a path
set "TRAIN=%~dp0pgo-train.sh"
set "TRAIN=!TRAIN:\=/!"
"%PLYMELD_BASH%" "!TRAIN!" "%PGODIR%\instrumented\plymeld.exe" "%PGODIR%\profiles" || exit /b 1
set "PROFILES="
for %%f in ("%PGODIR%\profiles\*.iprof") do set "PROFILES=!PROFILES!,%%f"
set "PROFILES=!PROFILES:~1!"
set "BUILD=%OUT%"
call :build "--pgo=!PROFILES!" %* || exit /b 1
exit /b 0

rem :build [OPTIONS...]: the command line as %BUILD%\plymeld.exe, with the release's options and any further OPTIONS
:build
if not exist "%BUILD%" mkdir "%BUILD%"
rem arguments reach plymeld as typed: native-image links a Windows executable with the C runtime's wildcard expansion
rem (setargv.obj) unless -H:-EnableWildcardExpansion, which would turn an unquoted `-cf config\0*.toml` into several
rem words before plymeld reads it; plymeld expands its own globs, the same way on every platform
call "%GRAALVM_HOME%\bin\native-image.cmd" --no-fallback -O2 -H:+ReportExceptionStackTraces -H:+UnlockExperimentalVMOptions -H:-EnableWildcardExpansion -H:-UnlockExperimentalVMOptions -H:IncludeResources="config/.*\.toml|plymeld-version\.txt|plymeld-update-feed\.txt" --initialize-at-build-time=org.slf4j,org.apache.sshd.common.file.root.RootedFileSystemProvider !ICONOPT! -cp "!CP!" plymeld.cli.MainKt -o "%BUILD%\plymeld" %* || exit /b 1
rem the executable's own folder is its java.home (JavaHome.kt): the JDK's fonts read their configuration from its lib\
rem (fontconfig.bfc, which the JDK ships on Windows), so lib\ goes beside the executable with that file
if not exist "%BUILD%\lib" mkdir "%BUILD%\lib"
if exist "%GRAALVM_HOME%\lib\fontconfig.bfc" copy /y "%GRAALVM_HOME%\lib\fontconfig.bfc" "%BUILD%\lib\" >nul
exit /b 0
