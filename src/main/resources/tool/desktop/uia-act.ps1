# uia-act.ps1 - UIAutomation semantic element action for desktop automation (batch4)
#
# Performs a pattern-based action on a UI element WITHOUT moving the mouse:
# the element is located by AutomationId / Name / ControlType / BoundingRectangle, then
# triggered through its control pattern (Invoke / Value / SelectionItem / ExpandCollapse / Toggle).
# This makes automation immune to occlusion, minimized windows and DPI scaling.
#
# Usage:
#   powershell -NoProfile -ExecutionPolicy Bypass -File uia-act.ps1 -Action click -Name "Save" -Type Button -OutFile <path>
#   powershell -NoProfile -ExecutionPolicy Bypass -File uia-act.ps1 -Action setvalue -Aid "search_edit" -Value "hello" -OutFile <path>
#
# Actions:
#   click      auto-pick best pattern: invoke > select > toggle > expand
#   invoke     InvokePattern.Invoke()
#   setvalue   ValuePattern.SetValue(<Value>)
#   focus      AutomationElement.SetFocus()
#   select     SelectionItemPattern.Select()
#   expand     ExpandCollapsePattern.Expand()
#   collapse   ExpandCollapsePattern.Collapse()
#   toggle     TogglePattern.Toggle()
#
# Locating order:
#   (1) snapshotId + elementId -> the element object retained by uia-dump.ps1 in this worker
#       (no tree scan at all; a vanished element or an evicted snapshot fails with stale_snapshot);
#   (2) a fast exact-match pass (AutomationId / Name equality, UIA-side filtering);
#   (3) a full enumeration pass that scores candidates (aid exact > name exact > name contains,
#       plus ControlType and rectangle-center proximity bonuses) and picks the best one.
#
# Output JSON:
#   success: {"ok":true,"action":..,"used":..,"matchedBy":..,"name":..,"type":..,"aid":..,
#             "x":..,"y":..,"w":..,"h":..,"caps":..,"candidates":N}
#   failure: {"ok":false,"reason":"not_found|no_pattern|error","message":..,
#             "name":..,"type":..,"aid":..,"x":..,"y":..,"w":..,"h":..,"caps":..}
#
# IMPORTANT: this file MUST stay pure ASCII. PowerShell 5.1 decodes BOM-less scripts with the
# system ANSI codepage (GBK on zh-CN); a non-ASCII comment with an odd byte count swallows the
# following newline and breaks parsing.

param(
    [string]$Action = "",
    [string]$Name = "",
    [string]$Type = "",
    [string]$Aid = "",
    [string]$Rect = "",
    [string]$Value = "",
    [string]$SnapshotId = "",
    [string]$ElementId = "",
    [string]$OutFile = "uia-act-result.json",
    [string]$ParamFile = ""
)

$ErrorActionPreference = 'Continue'

# ---- 0) Load parameters from a UTF-8 JSON file when provided ----
# Rationale: Chinese element names passed through the Windows command line can be mangled by
# codepage conversion (the JVM builds the command line in the system ANSI codepage). A UTF-8
# JSON file is codepage-safe, so the Java side always uses this path.
if ($ParamFile -ne '') {
    try {
        $cfg = Get-Content -Path $ParamFile -Raw -Encoding UTF8 | ConvertFrom-Json
        if ($null -ne $cfg.action) { $Action = [string]$cfg.action }
        if ($null -ne $cfg.name) { $Name = [string]$cfg.name }
        if ($null -ne $cfg.type) { $Type = [string]$cfg.type }
        if ($null -ne $cfg.aid) { $Aid = [string]$cfg.aid }
        if ($null -ne $cfg.rect) { $Rect = [string]$cfg.rect }
        if ($null -ne $cfg.value) { $Value = [string]$cfg.value }
        if ($null -ne $cfg.snapshotId) { $SnapshotId = [string]$cfg.snapshotId }
        if ($null -ne $cfg.elementId) { $ElementId = [string]$cfg.elementId }
        if ($null -ne $cfg.outFile -and [string]$cfg.outFile -ne '') { $OutFile = [string]$cfg.outFile }
    } catch { }
}

$result = [PSCustomObject]@{
    ok         = $false
    reason     = 'error'
    message    = ''
    action     = $Action
    used       = ''
    matchedBy  = ''
    name       = ''
    type       = ''
    aid        = ''
    x          = 0
    y          = 0
    w          = 0
    h          = 0
    caps       = ''
    candidates = 0
}

function Write-Result {
    param([PSCustomObject]$Payload)
    $json = ConvertTo-Json -InputObject $Payload -Depth 4 -Compress
    if ([string]::IsNullOrEmpty($json)) { $json = '{"ok":false,"reason":"error","message":"json serialize failed"}' }
    try {
        [System.IO.File]::WriteAllText($OutFile, $json, (New-Object System.Text.UTF8Encoding($false)))
    } catch { }
    Write-Output ("UIA_ACT_OK=" + $Payload.ok)
    Write-Output ("UIA_ACT_REASON=" + $Payload.reason)
    Write-Output ("UIA_ACT_OUT=" + $OutFile)
}

if ($Action -eq '') {
    $result.reason = 'error'
    $result.message = 'missing action (pass -Action or -ParamFile)'
    Write-Result -Payload $result
    exit 0
}

# ---- 1) DPI awareness (keeps reported rectangles in physical pixels, same space as screenshots) ----
# Guard: uia-worker is a long-lived PowerShell session and re-runs this script; a second Add-Type
# for an already-loaded type throws, which the catch below would silently swallow.
try {
    if (-not ('CodeCraftDpiAct' -as [type])) {
        Add-Type -TypeDefinition @"
using System.Runtime.InteropServices;
public static class CodeCraftDpiAct {
    [DllImport("shcore.dll")] public static extern int SetProcessDpiAwareness(int value);
}
"@ -ErrorAction Stop
    }
    [void][CodeCraftDpiAct]::SetProcessDpiAwareness(2)
} catch { }

# ---- 2) Parse -Rect "x,y,w,h" ----
$hasRect = $false
$rcX = 0; $rcY = 0; $rcW = 0; $rcH = 0
if ($Rect -match '^\s*-?\d+\s*,\s*-?\d+\s*,\s*\d+\s*,\s*\d+\s*$') {
    $p = $Rect -split ','
    $rcX = [int]$p[0].Trim()
    $rcY = [int]$p[1].Trim()
    $rcW = [int]$p[2].Trim()
    $rcH = [int]$p[3].Trim()
    if ($rcW -gt 0 -and $rcH -gt 0) { $hasRect = $true }
}

# ---- 3) Load UIAutomation ----
try {
    Add-Type -AssemblyName UIAutomationClient -ErrorAction Stop
    Add-Type -AssemblyName UIAutomationTypes -ErrorAction Stop
} catch {
    $result.message = 'UIAutomation assembly unavailable: ' + $_.Exception.Message
    Write-Result -Payload $result
    exit 0
}

$AE = [System.Windows.Automation.AutomationElement]
$capabilityOrder = @('invoke', 'select', 'toggle', 'expand')

function Get-Caps($element) {
    $caps = ''
    try {
        $patterns = $element.GetSupportedPatterns()
        $list = @()
        foreach ($pt in $patterns) {
            $pn = [string]$pt.ProgrammaticName
            if ($pn -like '*InvokePattern*') { $list += 'invoke' }
            elseif ($pn -like '*ValuePattern*') { $list += 'value' }
            elseif ($pn -like '*SelectionItemPattern*') { $list += 'select' }
            elseif ($pn -like '*ExpandCollapsePattern*') { $list += 'expand' }
            elseif ($pn -like '*TogglePattern*') { $list += 'toggle' }
            elseif ($pn -like '*ScrollItemPattern*') { $list += 'scrollitem' }
        }
        if ($list.Count -gt 0) { $caps = ($list | Select-Object -Unique) -join ',' }
    } catch { }
    return $caps
}

function Get-Info($element) {
    $info = [PSCustomObject]@{ name = ''; type = ''; aid = ''; x = 0; y = 0; w = 0; h = 0 }
    try {
        $info.name = [string]$element.Current.Name
        $info.type = ([string]$element.Current.ControlType.ProgrammaticName) -replace '^ControlType\.', ''
        $info.aid = [string]$element.Current.AutomationId
        $r = $element.Current.BoundingRectangle
        if (-not $r.IsEmpty) {
            $info.x = [int]$r.X; $info.y = [int]$r.Y
            $info.w = [int]$r.Width; $info.h = [int]$r.Height
        }
    } catch { }
    return $info
}

# ---- 3.5) Snapshot direct reference (tried first: no scan, no scoring) ----
# When the caller passes the snapshotId + elementId of a preceding uia-dump.ps1 run, the
# retained AutomationElement is used as-is. Snapshots live in the long-lived worker process,
# so a worker restart, an evicted snapshot or a vanished element is reported as stale_snapshot
# instead of falling back to a heuristic that might hit a different same-named control.
$best = $null
$bestScore = -1
$bestMatchedBy = ''
$candidates = 0
$root = $AE::RootElement

if ($SnapshotId -ne '' -and $ElementId -ne '') {
    $snapMap = $null
    try {
        if ($null -ne $global:CC_UIA_SNAPSHOTS) { $snapMap = $global:CC_UIA_SNAPSHOTS[$SnapshotId] }
    } catch { }
    if ($null -eq $snapMap) {
        $result.ok = $false
        $result.reason = 'stale_snapshot'
        $result.message = 'snapshot is no longer held by the worker (it restarted, or newer reads replaced it); read fresh UI state and use the new element numbers'
        Write-Result -Payload $result
        exit 0
    }
    $hit = $null
    try { $hit = $snapMap[[string]$ElementId] } catch { }
    if ($null -eq $hit) {
        $result.ok = $false
        $result.reason = 'stale_snapshot'
        $result.message = 'element number is not part of this snapshot; read fresh UI state and use the new element numbers'
        Write-Result -Payload $result
        exit 0
    }
    try { $null = $hit.Current.Name } catch {
        $result.ok = $false
        $result.reason = 'stale_snapshot'
        $result.message = 'the retained element no longer exists; read fresh UI state and use the new element numbers'
        Write-Result -Payload $result
        exit 0
    }
    $best = $hit
    $bestScore = 100
    $bestMatchedBy = 'snapshot'
}

# ---- 4) Locate the element (skipped when the snapshot reference resolved it) ----
if ($best -eq $null) {

# 4.1 fast exact pass: AutomationId equality / Name equality (UIA-side filtering, no full scan)
$exactConditions = @()
if ($Aid -ne '') {
    $exactConditions += (New-Object System.Windows.Automation.PropertyCondition($AE::AutomationIdProperty, $Aid))
}
if ($Name -ne '') {
    $exactConditions += (New-Object System.Windows.Automation.PropertyCondition($AE::NameProperty, $Name))
}
foreach ($cond in $exactConditions) {
    try {
        $hit = $root.FindFirst([System.Windows.Automation.TreeScope]::Descendants, $cond)
        if ($hit -ne $null) {
            $info = Get-Info $hit
            $okType = ($Type -eq '') -or ($info.type -eq $Type)
            if ($okType) {
                $best = $hit
                $bestScore = 100
                if ($info.aid -eq $Aid -and $Aid -ne '') { $bestMatchedBy = 'aid' } else { $bestMatchedBy = 'name' }
                break
            }
        }
    } catch { }
}

# 4.2 full scan fallback: score every candidate
if ($best -eq $null) {
    try {
        $cache = New-Object System.Windows.Automation.CacheRequest
        $cache.TreeFilter = [System.Windows.Automation.Automation]::ControlViewCondition
        foreach ($prop in @($AE::NameProperty, $AE::ControlTypeProperty, $AE::BoundingRectangleProperty,
                            $AE::IsOffscreenProperty, $AE::AutomationIdProperty)) {
            $cache.Add($prop)
        }
        $all = $null
        $act = $cache.Activate()
        try {
            $all = $root.FindAll([System.Windows.Automation.TreeScope]::Descendants,
                                 [System.Windows.Automation.Automation]::ControlViewCondition)
        } finally {
            if ($act) { $act.Dispose() }
        }

        foreach ($el in $all) {
            try {
                $c = $el.Cached
                $nm = $c.Name
                if ($nm -eq $null) { $nm = '' }
                $nm = ([string]$nm).Trim()
                $elAid = [string]$c.AutomationId
                $ct = ([string]$c.ControlType.ProgrammaticName) -replace '^ControlType\.', ''
                $r = $c.BoundingRectangle

                $score = 0
                $matchedBy = ''
                if ($Aid -ne '' -and $elAid -eq $Aid) { $score += 100; $matchedBy = 'aid' }
                if ($Name -ne '') {
                    if ($nm -eq $Name) { $score += 60; if ($matchedBy -eq '') { $matchedBy = 'name' } }
                    elseif ($nm -ieq $Name) { $score += 50; if ($matchedBy -eq '') { $matchedBy = 'nameIgnoreCase' } }
                    elseif ($nm -ne '' -and $nm.Contains($Name)) { $score += 30; if ($matchedBy -eq '') { $matchedBy = 'nameContains' } }
                }
                if ($score -le 0) { continue }
                if ($Type -ne '') {
                    if ($ct -eq $Type) { $score += 20 } else { $score -= 25 }
                }
                if ($hasRect -and -not $r.IsEmpty) {
                    $baseCx = $rcX + ($rcW / 2.0)
                    $baseCy = $rcY + ($rcH / 2.0)
                    $candCx = $r.X + ($r.Width / 2.0)
                    $candCy = $r.Y + ($r.Height / 2.0)
                    $dist = [Math]::Sqrt([Math]::Pow($baseCx - $candCx, 2) + [Math]::Pow($baseCy - $candCy, 2))
                    if ($dist -le 6) { $score += 40 }
                    elseif ($dist -le 24) { $score += 20 }
                    elseif ($dist -le 60) { $score += 5 }
                }
                if ($c.IsOffscreen) { $score -= 15 }
                $candidates++
                if ($score -gt $bestScore) {
                    $bestScore = $score
                    $best = $el
                    $bestMatchedBy = $matchedBy
                }
            } catch { }
        }
    } catch {
        $result.message = 'enumeration failed: ' + $_.Exception.Message
        Write-Result -Payload $result
        exit 0
    }
}

}   # end of "locate by criteria" block (skipped when the snapshot reference resolved it)

# ---- 5) Nothing found ----
if ($best -eq $null -or $bestScore -le 0) {
    $result.ok = $false
    $result.reason = 'not_found'
    $result.candidates = $candidates
    $result.message = 'no element matched the given criteria'
    Write-Result -Payload $result
    exit 0
}

# ---- 6) Fill element info into the result ----
$info = Get-Info $best
$caps = Get-Caps $best
$result.name = $info.name
$result.type = $info.type
$result.aid = $info.aid
$result.x = $info.x
$result.y = $info.y
$result.w = $info.w
$result.h = $info.h
$result.caps = $caps
$result.matchedBy = $bestMatchedBy
$result.candidates = $candidates

# ---- 7) Perform the action ----
$used = ''
$failure = ''
try {
    switch ($Action.ToLowerInvariant()) {
        'click' {
            foreach ($cap in $capabilityOrder) {
                if (-not ($caps -split ',' | Where-Object { $_ -eq $cap })) { continue }
                try {
                    $obj = $null
                    switch ($cap) {
                        'invoke' {
                            if ($best.TryGetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern, [ref]$obj)) {
                                ([System.Windows.Automation.InvokePattern]$obj).Invoke(); $used = 'invoke'; break
                            }
                        }
                        'select' {
                            if ($best.TryGetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern, [ref]$obj)) {
                                ([System.Windows.Automation.SelectionItemPattern]$obj).Select(); $used = 'select'; break
                            }
                        }
                        'toggle' {
                            if ($best.TryGetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern, [ref]$obj)) {
                                ([System.Windows.Automation.TogglePattern]$obj).Toggle(); $used = 'toggle'; break
                            }
                        }
                        'expand' {
                            if ($best.TryGetCurrentPattern([System.Windows.Automation.ExpandCollapsePattern]::Pattern, [ref]$obj)) {
                                ([System.Windows.Automation.ExpandCollapsePattern]$obj).Expand(); $used = 'expand'; break
                            }
                        }
                    }
                } catch { }
                if ($used -ne '') { break }
            }
            if ($used -eq '') { $failure = 'no_pattern' }
        }
        'invoke' {
            $obj = $null
            if ($best.TryGetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern, [ref]$obj)) {
                ([System.Windows.Automation.InvokePattern]$obj).Invoke(); $used = 'invoke'
            } else { $failure = 'no_pattern' }
        }
        'setvalue' {
            $obj = $null
            if ($best.TryGetCurrentPattern([System.Windows.Automation.ValuePattern]::Pattern, [ref]$obj)) {
                ([System.Windows.Automation.ValuePattern]$obj).SetValue($Value); $used = 'value'
            } else { $failure = 'no_pattern' }
        }
        'focus' {
            $best.SetFocus(); $used = 'focus'
        }
        'select' {
            $obj = $null
            if ($best.TryGetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern, [ref]$obj)) {
                ([System.Windows.Automation.SelectionItemPattern]$obj).Select(); $used = 'select'
            } else { $failure = 'no_pattern' }
        }
        'expand' {
            $obj = $null
            if ($best.TryGetCurrentPattern([System.Windows.Automation.ExpandCollapsePattern]::Pattern, [ref]$obj)) {
                ([System.Windows.Automation.ExpandCollapsePattern]$obj).Expand(); $used = 'expand'
            } else { $failure = 'no_pattern' }
        }
        'collapse' {
            $obj = $null
            if ($best.TryGetCurrentPattern([System.Windows.Automation.ExpandCollapsePattern]::Pattern, [ref]$obj)) {
                ([System.Windows.Automation.ExpandCollapsePattern]$obj).Collapse(); $used = 'collapse'
            } else { $failure = 'no_pattern' }
        }
        'toggle' {
            $obj = $null
            if ($best.TryGetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern, [ref]$obj)) {
                ([System.Windows.Automation.TogglePattern]$obj).Toggle(); $used = 'toggle'
            } else { $failure = 'no_pattern' }
        }
        'scrollintoview' {
            $obj = $null
            if ($best.TryGetCurrentPattern([System.Windows.Automation.ScrollItemPattern]::Pattern, [ref]$obj)) {
                ([System.Windows.Automation.ScrollItemPattern]$obj).ScrollIntoView(); $used = 'scrollintoview'
            } else { $failure = 'no_pattern' }
        }
        default {
            $failure = 'bad_action'
            $result.message = 'unknown action: ' + $Action
        }
    }
} catch {
    $failure = 'error'
    $result.message = $_.Exception.Message
}

if ($used -ne '' -and $failure -eq '') {
    $result.ok = $true
    $result.reason = ''
    $result.used = $used
    $result.message = ''
} else {
    $result.ok = $false
    $result.reason = $failure
    $result.used = ''
    if ($failure -eq 'no_pattern' -and $result.message -eq '') {
        $result.message = 'element does not support the requested pattern'
    }
}

Write-Result -Payload $result
exit 0
