@echo off
REM Lance l'assistant Badge (remplace start_transcription.bat). A mettre dans shell:startup
cd /d C:\IA\transcription
call .venv\Scripts\activate.bat
set WHISPER_MODEL=large-v3-turbo
set WHISPER_DEVICE=cuda
set OLLAMA_MODEL=gemma4:12b
python server_assistant.py
