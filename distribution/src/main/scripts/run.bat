@echo off
cd /d "%~dp0"
rem javaw, so that no console window comes with the app. To see the app's
rem console log, run:  java -jar xi-app.jar
start "" javaw -jar xi-app.jar %*
