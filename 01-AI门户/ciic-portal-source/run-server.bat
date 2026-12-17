@echo off
chcp 65001 > nul
echo ========================================
echo 启动 MateClaw Server
echo ========================================
echo.

REM 设置Maven路径
set PATH=%PATH%;C:\Maven\apache-maven-3.9.16\bin

REM 切换到项目目录
cd /d "d:\Desktop\杂\project\mateclaw-main\mateclaw-server"

REM 运行Maven
echo 正在启动 Spring Boot...
mvn spring-boot:run

pause