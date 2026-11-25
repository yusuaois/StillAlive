@echo off
rem Usage: demo.cmd [--serial ^<serial^>] replay ^<scenario^>, incident, pause, resume, seek HH:mm, screen-off, status, reset-today
"%~dp0..\..\ml\.venv\Scripts\python.exe" "%~dp0demo.py" %*
