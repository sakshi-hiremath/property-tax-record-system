@echo off
echo Compiling Property Tax Record System...
if not exist out mkdir out
javac -encoding UTF-8 -cp "lib\mysql-connector-j-8.4.0.jar" -d out src\com\propertytax\*.java
if %errorlevel% neq 0 (
    echo Compilation failed!
    pause
    exit /b 1
)
echo Starting server on http://localhost:8080 ...
java -cp "out;lib\mysql-connector-j-8.4.0.jar" com.propertytax.AppServer
pause
