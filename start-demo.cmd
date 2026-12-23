@echo off
setlocal
cd /d "%~dp0"
set "ENABLE_EVAL=true"
set "WEBHOOK_SECRET=whsec_aiopen_r2_test"
echo Starting Tomato Live locally. Open http://localhost:8080/app after startup.
echo This mode uses simulated payments and evaluation accounts.
java -jar dist/tomato-live-1.0.0.jar --server.address=127.0.0.1
if errorlevel 1 pause
