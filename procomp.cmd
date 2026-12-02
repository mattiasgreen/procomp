@echo off
setlocal
set "SCRIPT_DIR=%~dp0"
set "JAVA_BIN=java"
if defined JAVA_HOME if exist "%JAVA_HOME%\bin\java.exe" set "JAVA_BIN=%JAVA_HOME%\bin\java.exe"
"%JAVA_BIN%" -XX:+UseSerialGC -Xms16m -Xmx256m -XX:TieredStopAtLevel=1 -XX:MaxHeapFreeRatio=30 -XX:MinHeapFreeRatio=15 %PROCOMP_JAVA_OPTS% "%SCRIPT_DIR%src\procomp\cli\Procomp.java" %*
exit /b %ERRORLEVEL%
