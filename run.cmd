@echo off
cd /d "%~dp0"
javac --release 17 -d out src/*.java tests/*.java
if errorlevel 1 goto fail
java -cp "out;lib/*" Launcher %1
if errorlevel 1 goto fail
exit /b 0
:fail
pause
exit /b 1
