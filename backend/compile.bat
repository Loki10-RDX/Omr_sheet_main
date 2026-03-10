@echo off
echo Compiling OMR Server...
javac -cp ".;mysql-connector-java.jar" OMRServer.java
IF %ERRORLEVEL% NEQ 0 (
    echo [ERROR] Compilation failed. Make sure mysql-connector-java.jar is in the backend folder.
    pause
    exit /b 1
)
echo [OK] Compilation successful.
pause
