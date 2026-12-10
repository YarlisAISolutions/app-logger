@echo off
rem App Logger launcher for Windows. Tail any log. Any app. Any OS.
rem
rem Uses the Java runtime bundled in ..\runtime when present, else %JAVA_HOME%,
rem else java.exe on the PATH. Extra JVM options: APPLOGGER_JAVA_OPTS.
rem No parenthesised blocks below: install paths such as
rem "C:\Program Files (x86)\App Logger" would break them.
setlocal

set "APP_HOME=%~dp0.."
for %%I in ("%APP_HOME%") do set "APP_HOME=%%~fI"

set "JAVA_EXE=%APP_HOME%\runtime\bin\java.exe"
if exist "%JAVA_EXE%" goto run

if not defined JAVA_HOME goto javaOnPath
set "JAVA_HOME=%JAVA_HOME:"=%"
set "JAVA_EXE=%JAVA_HOME%\bin\java.exe"
if exist "%JAVA_EXE%" goto run

:javaOnPath
set "JAVA_EXE=java.exe"
where /q java.exe
if errorlevel 1 goto noJava

:run
"%JAVA_EXE%" -XX:+UseSerialGC -Xms16m -Xmx256m -Dfile.encoding=UTF-8 %APPLOGGER_JAVA_OPTS% -jar "%APP_HOME%\lib\applogger.jar" %*
exit /b %ERRORLEVEL%

:noJava
echo applogger: no Java runtime found. 1>&2
echo   Expected "%APP_HOME%\runtime\bin\java.exe", "%%JAVA_HOME%%\bin\java.exe" or java.exe on the PATH. 1>&2
echo   Install Java 17 or newer, or use a release archive that bundles the runtime. 1>&2
exit /b 1
