# Measures the phone's hotspot speed with the phone's own Wi-Fi OFF.
# Needs: phone on the USB cable, hotspot on, this PC connected to the hotspot.
# Results go to tools\hotspot-speed.log (and on screen).

$ErrorActionPreference = 'Continue'
$adb  = "$env:LOCALAPPDATA\TapDropToolchain\sdk\platform-tools\adb.exe"
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$log  = Join-Path $here 'hotspot-speed.log'

function Say($t) { Write-Host $t; Add-Content -Path $log -Value $t -Encoding utf8 }

Set-Content -Path $log -Value "Hotspot speed test $(Get-Date -Format 'yyyy-MM-dd HH:mm:ss')" -Encoding utf8

# the phone's hotspot address (wlan2 or whichever interface carries the hotspot)
$ip = (& $adb shell "ip -4 addr" | Select-String 'inet (10\.\d+\.\d+\.\d+|192\.168\.\d+\.\d+)/\d+ .*(wlan[1-9]|ap\d|swlan\d)' |
       ForEach-Object { $_.Matches[0].Groups[1].Value } | Select-Object -First 1)
if (-not $ip) { Say 'Could not find the hotspot address. Is the hotspot on and the phone on USB?'; exit 1 }
Say "Phone hotspot address: $ip"

Write-Host ''
Write-Host 'Now turn Wi-Fi OFF on the phone (keep the hotspot on).' -ForegroundColor Yellow
Write-Host 'The test starts in 20 seconds...' -ForegroundColor Yellow
for ($i = 20; $i -gt 0; $i--) { Write-Host -NoNewline "$i "; Start-Sleep 1 }
Write-Host ''

$wifi = (& $adb shell "cmd wifi status" | Select-Object -First 2) -join ' / '
Say "Phone Wi-Fi: $wifi"
Say ((& $adb shell "dumpsys wifi" | Select-String 'mCurrentSoftApInfoMap' | Select-Object -First 1).Line.Trim())

for ($run = 1; $run -le 2; $run++) {
    Say "--- run $run (2 GB) ---"
    $job = Start-Job -ScriptBlock { param($a) & $a shell "head -c 2000000000 /dev/zero | nc -l -p 9999" } -ArgumentList $adb
    Start-Sleep 2
    node (Join-Path $here 'recv.js') $ip 9999 | ForEach-Object { Say $_ }
    Stop-Job $job -ErrorAction SilentlyContinue; Remove-Job $job -Force -ErrorAction SilentlyContinue
}

[console]::beep(880, 300); [console]::beep(1100, 300)
Say ''
Say 'Done. Turn Wi-Fi back ON on the phone, then tell Claude.'
