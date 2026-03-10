@echo off
echo Starting OMR Scanner Server on port 8080...
echo Open http://localhost:8080 in your browser.
echo Press Ctrl+C to stop.
echo.
java -cp ".;mysql-connector-java.jar" OMRServer
pause
