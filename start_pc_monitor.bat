@echo off
chcp 65001 >nul
cd /d "%~dp0"
echo 正在检查并清理旧版监控服务进程 (端口 18765)...
powershell -NoProfile -Command "$conns = Get-NetTCPConnection -LocalPort 18765 -State Listen -ErrorAction SilentlyContinue; foreach ($c in $conns) { $p = Get-Process -Id $c.OwningProcess -ErrorAction SilentlyContinue; if ($p -and $p.ProcessName -like 'python*') { Write-Host ('[重启] 结束旧进程 PID=' + $p.Id); Stop-Process -Id $p.Id -Force -ErrorAction SilentlyContinue } }"
timeout /t 1 /nobreak >nul
echo 正在启动 小米 17 Pro Max 背屏小眼睛 PC 监控服务...
python pc\server.py --open
pause
