$ErrorActionPreference = 'Stop'
[Console]::InputEncoding = [System.Text.Encoding]::UTF8
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8

function Emit-Json($obj) {
    $json = $obj | ConvertTo-Json -Compress -Depth 4
    [Console]::Out.WriteLine($json)
    exit 0
}

try {
    $raw = [Console]::In.ReadToEnd()
    if ([string]::IsNullOrWhiteSpace($raw)) {
        Emit-Json @{ found = $false; reason = 'empty_input' }
    }
    $req = $raw | ConvertFrom-Json
    $hwndVal = [Int64]$req.hwnd
    $mode = [string]$req.mode
    $targetText = [string]$req.targetText
    $interactiveModal = [bool]$req.interactiveModal

    # Align DPI awareness with Python's physical pixel space (SetCursorPos)
    try {
        Add-Type -TypeDefinition @"
using System;
using System.Runtime.InteropServices;
public static class RearEyesDpi {
    [DllImport("user32.dll")] public static extern bool SetProcessDpiAwarenessContext(IntPtr value);
    [DllImport("user32.dll")] public static extern bool SetProcessDPIAware();
}
"@ -ErrorAction SilentlyContinue
        if (-not [RearEyesDpi]::SetProcessDpiAwarenessContext([IntPtr](-4))) {
            [void][RearEyesDpi]::SetProcessDPIAware()
        }
    } catch {}

    Add-Type -AssemblyName UIAutomationClient
    Add-Type -AssemblyName UIAutomationTypes

    $root = [System.Windows.Automation.AutomationElement]::FromHandle([IntPtr]$hwndVal)
    if ($null -eq $root) {
        Emit-Json @{ found = $false; reason = 'null_root' }
    }

    $winRect = $root.Current.BoundingRectangle
    $winW = if ($winRect.Width -gt 10) { [double]$winRect.Width } else { 1280.0 }
    $winH = if ($winRect.Height -gt 10) { [double]$winRect.Height } else { 800.0 }
    $winTop = [double]$winRect.Top

    $scopeDesc = [System.Windows.Automation.TreeScope]::Descendants
    $propCT = [System.Windows.Automation.AutomationElement]::ControlTypeProperty
    $propEnabled = [System.Windows.Automation.AutomationElement]::IsEnabledProperty
    $propOffscreen = [System.Windows.Automation.AutomationElement]::IsOffscreenProperty

    function Make-OrCT($ctList) {
        $conds = New-Object 'System.Collections.Generic.List[System.Windows.Automation.Condition]'
        foreach ($ct in $ctList) {
            $conds.Add((New-Object System.Windows.Automation.PropertyCondition($propCT, $ct))) | Out-Null
        }
        if ($conds.Count -eq 1) { return $conds[0] }
        return New-Object System.Windows.Automation.OrCondition($conds.ToArray())
    }

    function Query-Controls($ctList) {
        $baseCond = New-Object System.Windows.Automation.AndCondition(
            (New-Object System.Windows.Automation.PropertyCondition($propEnabled, $true)),
            (New-Object System.Windows.Automation.PropertyCondition($propOffscreen, $false)),
            (Make-OrCT $ctList)
        )
        $res = $root.FindAll($scopeDesc, $baseCond)
        if ($null -eq $res -or $res.Count -eq 0) {
            # Chromium/Electron lazily activates UIA accessibility tree on first query; retry once
            Start-Sleep -Milliseconds 180
            $res = $root.FindAll($scopeDesc, $baseCond)
        }
        return $res
    }

    function Normalize-Label([string]$s) {
        if ([string]::IsNullOrWhiteSpace($s)) { return '' }
        $t = $s.Trim()
        $t = [Regex]::Replace($t, '[\r\n]+', ' ')
        # Strip leading numbering: '1. ', '2) ', 'A. ', '1、', or bare '1 '
        $t = [Regex]::Replace($t, '^(?:[-*•]\s*)?(?:\d{1,2}[\.、\)\]:：]\s*|[A-Za-z][\.、\)\]:：]\s*|\d{1,2}\s+)', '')
        # Strip leading/trailing recommendation badges
        $t = [Regex]::Replace($t, '^(?:\(\s*recommended\s*\)|recommended|\(\s*推荐\s*\)|【推荐】|推荐)\s*[:：\-]?\s*', '', [System.Text.RegularExpressions.RegexOptions]::IgnoreCase)
        $t = [Regex]::Replace($t, '\s*(?:\(\s*recommended\s*\)|recommended|\(\s*推荐\s*\)|【推荐】|推荐)$', '', [System.Text.RegularExpressions.RegexOptions]::IgnoreCase)
        $t = [Regex]::Replace($t, '\s+', ' ').Trim().ToLowerInvariant()
        return $t
    }

    function Get-Center($el) {
        try {
            $pt = $el.GetClickablePoint()
            return @{ ok = $true; x = [int][Math]::Round($pt.X); y = [int][Math]::Round($pt.Y) }
        } catch {}
        try {
            $r = $el.Current.BoundingRectangle
            if (-not [double]::IsInfinity($r.X) -and -not [double]::IsInfinity($r.Y) -and $r.Width -ge 8 -and $r.Height -ge 8) {
                return @{
                    ok = $true
                    x = [int][Math]::Round($r.Left + $r.Width * 0.5)
                    y = [int][Math]::Round($r.Top + $r.Height * 0.5)
                }
            }
        } catch {}
        return @{ ok = $false; x = 0; y = 0 }
    }

    function Try-Activate($el, [string]$ctName) {
        try {
            if ($ctName -eq 'RadioButton' -or $ctName -eq 'ListItem') {
                $pat = $null
                if ($el.TryGetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern, [ref]$pat)) {
                    $pat.Select()
                    return $true
                }
            }
        } catch {}
        try {
            if ($ctName -eq 'CheckBox') {
                $pat = $null
                if ($el.TryGetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern, [ref]$pat)) {
                    $pat.Toggle()
                    return $true
                }
            }
        } catch {}
        try {
            if ($ctName -eq 'Button' -or $ctName -eq 'RadioButton' -or $ctName -eq 'ListItem' -or $ctName -eq 'MenuItem' -or $ctName -eq 'Hyperlink') {
                $pat = $null
                if ($el.TryGetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern, [ref]$pat)) {
                    $pat.Invoke()
                    return $true
                }
            }
        } catch {}
        return $false
    }

    function Find-Best-Option($collection, [string]$normTarget, [bool]$preferInteractive) {
        $best = $null
        $bestScore = -1
        $bestLen = 99999
        if ($null -eq $collection) { return $null }
        $count = [Math]::Min($collection.Count, 2500)
        for ($i = 0; $i -lt $count; $i++) {
            try {
                $el = $collection.Item($i)
                $r = $el.Current.BoundingRectangle
                if ([double]::IsInfinity($r.Width) -or $r.Width -lt 20 -or $r.Height -lt 14 -or $r.Height -gt 220) { continue }
                if ($r.Width -gt ($winW * 0.92) -and $r.Height -gt 140) { continue }
                $name = [string]$el.Current.Name
                $normName = Normalize-Label $name
                if ([string]::IsNullOrEmpty($normName)) { continue }

                $score = 0
                if ($normName -eq $normTarget) {
                    $score = 100
                } elseif ($normName.Contains($normTarget) -and $normName.Length -le ($normTarget.Length + 48)) {
                    $score = 88
                } elseif ($normTarget.Contains($normName) -and $normName.Length -ge 4) {
                    $score = 74
                } elseif ($normTarget.Length -ge 8 -and $normName.Length -ge 8 -and $normName.StartsWith($normTarget.Substring(0, [Math]::Min(12, $normTarget.Length)))) {
                    $score = 68
                }
                if ($score -le 0) { continue }
                $ct = $el.Current.ControlType.ProgrammaticName -replace '^ControlType\.', ''
                if ($preferInteractive) { $score += 8 }
                # Prefer controls closer to the lower half (active question card sits at bottom of conversation)
                $relY = [Math]::Max(0.0, [Math]::Min(1.0, (($r.Top + $r.Height * 0.5) - $winTop) / $winH))
                $score += [int]($relY * 6)
                if ($score -gt $bestScore -or ($score -eq $bestScore -and $normName.Length -lt $bestLen)) {
                    $pt = Get-Center $el
                    if ($pt.ok) {
                        $bestScore = $score
                        $bestLen = $normName.Length
                        $best = @{ el = $el; ct = $ct; name = $name; x = $pt.x; y = $pt.y; score = $score }
                    }
                }
            } catch {}
        }
        return $best
    }

    if ($mode -eq 'option') {
        $normTarget = Normalize-Label $targetText
        if ([string]::IsNullOrEmpty($normTarget)) {
            Emit-Json @{ found = $false; reason = 'empty_target' }
        }
        # Pass 1: Fast native query on interactive controls only
        $interactiveCTs = @(
            [System.Windows.Automation.ControlType]::Button,
            [System.Windows.Automation.ControlType]::RadioButton,
            [System.Windows.Automation.ControlType]::CheckBox,
            [System.Windows.Automation.ControlType]::ListItem,
            [System.Windows.Automation.ControlType]::MenuItem,
            [System.Windows.Automation.ControlType]::Hyperlink
        )
        $col1 = Query-Controls $interactiveCTs
        $best = Find-Best-Option $col1 $normTarget $true

        # Pass 2: Fallback to Text / Custom elements (e.g. React clickable div cards)
        if ($null -eq $best) {
            $fallbackCTs = @(
                [System.Windows.Automation.ControlType]::Text,
                [System.Windows.Automation.ControlType]::Custom
            )
            $col2 = Query-Controls $fallbackCTs
            $best = Find-Best-Option $col2 $normTarget $false
        }

        if ($null -eq $best) {
            $c1 = if ($col1) { $col1.Count } else { 0 }
            Emit-Json @{ found = $false; reason = 'option_not_found'; interactiveCount = $c1 }
        }
        $invoked = Try-Activate $best.el $best.ct
        Emit-Json @{
            found = $true
            invoked = $invoked
            label = $best.name
            controlType = $best.ct
            score = $best.score
            x = $best.x
            y = $best.y
        }
    }
    elseif ($mode -eq 'submit') {
        # Match ONLY genuine send/submit/confirm reply buttons — never Allow/Approve/Run OS permission buttons!
        $submitRe = '^(?:submit|submit answer|submit answers|send|send message|confirm|next|done|ok|提交|提交回答|发送|发送消息|确认|确认提交|下一步|完成|确定)$'
        $excludeRe = '(?:cancel|close|dismiss|skip|reject|deny|allow|approve|run|always|stop|abort|取消|关闭|忽略|跳过|拒绝|允许|批准|运行|停止)'
        $col = Query-Controls @([System.Windows.Automation.ControlType]::Button)
        $best = $null
        $bestScore = -1

        if ($null -ne $col) {
            $count = [Math]::Min($col.Count, 1200)
            for ($i = 0; $i -lt $count; $i++) {
                try {
                    $el = $col.Item($i)
                    $r = $el.Current.BoundingRectangle
                    if ([double]::IsInfinity($r.Width) -or $r.Width -lt 18 -or $r.Width -gt 260 -or $r.Height -lt 18 -or $r.Height -gt 72) { continue }
                    $name = ([string]$el.Current.Name).Trim()
                    $help = ([string]$el.Current.HelpText).Trim()
                    $cand = if ($name) { $name } else { $help }
                    if ([string]::IsNullOrWhiteSpace($cand)) { continue }
                    $low = $cand.ToLowerInvariant()
                    if ($low -match $excludeRe) { continue }

                    $score = 0
                    if ($low -match $submitRe) {
                        $score = 100
                    } elseif ($low -match '^(?:send|submit|发送|提交)\b' -and $low.Length -le 24) {
                        $score = 84
                    } elseif ($help -and $help.ToLowerInvariant() -match '^(?:send|submit|发送|提交)' -and $help.Length -le 28) {
                        $score = 78
                    }
                    if ($score -le 0) { continue }

                    $relY = [Math]::Max(0.0, [Math]::Min(1.0, (($r.Top + $r.Height * 0.5) - $winTop) / $winH))
                    $score += [int]($relY * 15)
                    if ($score -gt $bestScore) {
                        $pt = Get-Center $el
                        if ($pt.ok) {
                            $bestScore = $score
                            $best = @{ el = $el; name = $cand; x = $pt.x; y = $pt.y; score = $score }
                        }
                    }
                } catch {}
            }
        }

        if ($null -eq $best) {
            Emit-Json @{ found = $false; reason = 'submit_not_found' }
        }
        $invoked = Try-Activate $best.el 'Button'
        Emit-Json @{
            found = $true
            invoked = $invoked
            label = $best.name
            x = $best.x
            y = $best.y
            score = $best.score
        }
    }
    elseif ($mode -eq 'other_option') {
        $otherRe = '^(?:other|custom|type your own|something else|其他|其它|自定义|手动输入)'
        $col = Query-Controls @(
            [System.Windows.Automation.ControlType]::Button,
            [System.Windows.Automation.ControlType]::RadioButton,
            [System.Windows.Automation.ControlType]::ListItem,
            [System.Windows.Automation.ControlType]::Text
        )
        if ($null -ne $col) {
            $count = [Math]::Min($col.Count, 1500)
            for ($i = 0; $i -lt $count; $i++) {
                try {
                    $el = $col.Item($i)
                    $r = $el.Current.BoundingRectangle
                    if ([double]::IsInfinity($r.Width) -or $r.Width -lt 24 -or $r.Height -lt 16 -or $r.Height -gt 96) { continue }
                    $norm = Normalize-Label ([string]$el.Current.Name)
                    if ($norm -match $otherRe -and $norm.Length -le 32) {
                        $ct = $el.Current.ControlType.ProgrammaticName -replace '^ControlType\.', ''
                        $pt = Get-Center $el
                        if ($pt.ok) {
                            $invoked = Try-Activate $el $ct
                            Emit-Json @{ found = $true; invoked = $invoked; label = [string]$el.Current.Name; x = $pt.x; y = $pt.y }
                        }
                    }
                } catch {}
            }
        }
        Emit-Json @{ found = $false; reason = 'other_not_found' }
    }
    elseif ($mode -eq 'composer') {
        $goodChatRe = '(?:ask|message|chat|prompt|follow[\s\-]?up|agent|anything|codex|antigravity|reply|answer|type|input|输入|提问|回复|回答|消息|发送|对话|交代|指令)'
        $modalGoodRe = '(?:other|custom|answer|reply|specify|其他|其它|自定义|回答|回复|补充)'
        $badRe = '(?:find|search|filter|replace|terminal|console|address|url|breadcrumb|commit|branch|extension|搜索|查找|筛选|替换|地址|终端|提交信息|扩展)'
        $col = Query-Controls @(
            [System.Windows.Automation.ControlType]::Edit,
            [System.Windows.Automation.ControlType]::Document
        )
        $best = $null
        $bestScore = -999

        if ($null -ne $col) {
            $count = [Math]::Min($col.Count, 600)
            for ($i = 0; $i -lt $count; $i++) {
                try {
                    $el = $col.Item($i)
                    $r = $el.Current.BoundingRectangle
                    if ([double]::IsInfinity($r.Width) -or $r.Width -lt 80 -or $r.Height -lt 18) { continue }
                    if ($r.Height -gt ($winH * 0.48)) { continue }

                    $vp = $null
                    if ($el.TryGetCurrentPattern([System.Windows.Automation.ValuePattern]::Pattern, [ref]$vp)) {
                        if ($vp.Current.IsReadOnly) { continue }
                    }

                    $ct = $el.Current.ControlType.ProgrammaticName -replace '^ControlType\.', ''
                    $name = ([string]$el.Current.Name).Trim()
                    $help = ([string]$el.Current.HelpText).Trim()
                    $aid = ([string]$el.Current.AutomationId).Trim()
                    $cls = ([string]$el.Current.ClassName).Trim()
                    $meta = "$name $help $aid $cls".ToLowerInvariant()

                    $score = 10
                    if ($interactiveModal -and $meta -match $modalGoodRe) { $score += 45 }
                    if ($meta -match $goodChatRe) { $score += 32 }
                    if ($meta -match $badRe) { $score -= 85 }
                    if ($meta -match 'monaco|quickinput|editor|output') { $score -= 70 }
                    if ($ct -eq 'Edit') { $score += 6 }
                    if ($r.Height -ge 22 -and $r.Height -le 220) { $score += 6 }

                    $relY = [Math]::Max(0.0, [Math]::Min(1.0, (($r.Top + $r.Height * 0.5) - $winTop) / $winH))
                    $score += [int]($relY * 22)
                    if ($relY -lt 0.14 -and $meta -notmatch $goodChatRe) { $score -= 35 }

                    if ($score -gt $bestScore) {
                        $pt = Get-Center $el
                        if ($pt.ok) {
                            $bestScore = $score
                            $best = @{ el = $el; name = $name; ct = $ct; x = $pt.x; y = $pt.y; score = $score }
                        }
                    }
                } catch {}
            }
        }

        $minScore = if ($interactiveModal) { 12 } else { 20 }
        if ($null -eq $best -or $best.score -lt $minScore) {
            Emit-Json @{ found = $false; reason = 'composer_not_found'; bestScore = $bestScore }
        }
        try { $best.el.SetFocus() } catch {}
        Emit-Json @{
            found = $true
            label = $best.name
            controlType = $best.ct
            score = $best.score
            x = $best.x
            y = $best.y
        }
    }
    else {
        Emit-Json @{ found = $false; reason = 'unknown_mode' }
    }
}
catch {
    Emit-Json @{ found = $false; reason = 'exception'; error = $_.Exception.Message }
}
