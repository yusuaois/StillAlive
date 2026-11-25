@echo off
rem Usage: stop_demo.cmd [--keep-thingsboard] [--keep-emulator]
"%~dp0..\..\ml\.venv\Scripts\python.exe" "%~dp0demo.py" stop %*
