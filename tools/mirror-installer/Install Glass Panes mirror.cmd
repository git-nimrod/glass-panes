@echo off
rem Double-click this to install Lemon Glass Panes on a Lululemon Studio mirror (MSM8916 board).
rem Keep it in the same folder as install-mirror.ps1. It runs that script for this window only (nothing is changed in
rem Windows' settings), asks for your Wi-Fi network, downloads what it needs, and asks before it erases the mirror.
title Lemon Glass Panes mirror installer
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0install-mirror.ps1" -Guided %*
echo.
pause
