@echo off
chcp 65001 >nul
title RGB Studio
cd /d "%~dp0"
where python >nul 2>nul
if errorlevel 1 (
  echo Python is not installed. Download it from https://www.python.org/downloads/ ^(tick "Add python.exe to PATH"^)
  echo Or download the ready RGB-Studio.exe instead.
  pause
  exit /b 1
)
python -m pip install --quiet --disable-pip-version-check -r requirements.txt
python rgb_studio.py
pause
