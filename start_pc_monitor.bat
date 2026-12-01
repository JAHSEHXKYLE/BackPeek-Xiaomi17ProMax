@echo off
chcp 65001 >nul
cd /d "%~dp0"
echo 正在启动 小米 17 Pro Max 背屏小眼睛 PC 监控服务...
python pc\server.py --open
pause
