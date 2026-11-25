@echo off
rem Usage: start_demo.cmd [--install] [--browser] [--keep-today] [--date yyyy-mm-dd]
"%~dp0..\..\ml\.venv\Scripts\python.exe" "%~dp0demo.py" start %*
