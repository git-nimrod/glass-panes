@echo off
rem Double-click this to check a Mirror 1.1 (NXP board) for Lemon Glass Panes. Keep it next to install-mirror11.ps1.
title Lemon Glass Panes Mirror 1.1
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0install-mirror11.ps1" -Guided %*
