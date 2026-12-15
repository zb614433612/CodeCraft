# uia-dump.ps1 - UIAutomation element dump for SoM (Set-of-Mark) desktop automation (batch4)
#
# Enumerates interactive UI elements intersecting a physical-pixel region and writes a
# JSON object for the Java side (UiaElementDetector).
#
# Usage:
#   powershell -NoProfile -ExecutionPolicy Bypass -File uia-dump.ps1 -Region "x,y,w,h" -OutFile <path>
#
# JSON shape:
#   {"total":<enumerated>,"matched":<after filter>,"capped":<bool>,
#    "elements":[{"name","type","x","y","w","h","enabled","aid","caps"}, ...]}
#   All coordinates are physical pixels. "caps" is a comma-separated capability list
#   (invoke/value/select/expand/toggle) telling the Java side whether the element can be
#   triggered semantically (no coordinates needed).
#
# IMPORTANT: this file MUST stay pure ASCII. PowerShell 5.1 decodes BOM-less scripts with the
# system ANSI codepage (GBK on zh-CN), so a non-ASCII comment with an odd byte count swallows
# the following newline and breaks parsing. Keep all comments English ASCII only.
#
# Design notes (batch4, measured on this machine):
#   * SetProcessDpiAwareness(2) -> BoundingRectangle is in physical pixels (same space as Robot screenshots)
#   * CacheRequest batches property retrieval: legacy version read Current properties one by one for
#     ~469 elements = thousands of cross-process COM calls (~1s). Cached mode does it in one round
#     trip; scanning 469 elements from cache takes ~37ms.
#   * CacheRequest.Activate() returns an IDisposable that MUST be disposed (there is no Deactivate).
#   * Intersection filter drops hidden/tray windows parked at ~(-32000,-32000) whose IsOffscreen=false
#   * Taskbar items are ControlType "Pane" -> filter uses (interactive types UNION non-empty name)
#   * Duplicate rects deduped; interactive elements sorted first (stable tree order kept within groups)
#   * GetSupportedPatterns() is only called for the selected elements (<=80, ~250ms), not for all
#   * ControlViewCondition enumeration is ~2x faster than TrueCondition with the same set

param(
    [string]$Region = "",
    [string]$OutFile = "uia-elements.json",
    [int]$MaxElements = 80,
    [int]$MinSize = 8
)

$ErrorActionPreference = 'Continue'

# ---- 1) Per-Monitor DPI awareness (best effort; failure ignored) ----
try {
    Add-Type -TypeDefinition @"
using System.Runtime.InteropServices;
public static class CodeCraftDpi {
    [DllImport("shcore.dll")] public static extern int SetProcessDpiAwareness(int value);
}
"@ -ErrorAction Stop
    [void][CodeCraftDpi]::SetProcessDpiAwareness(2)   # 2 = PROCESS_PER_MONITOR_DPI_AWARE
} catch { }

# ---- 2) Parse -Region "x,y,w,h" (physical pixels; x/y may be negative) ----
$hasRegion = $false
$regX = 0; $regY = 0; $regW = 0; $regH = 0
if ($Region -match '^\s*-?\d+\s*,\s*-?\d+\s*,\s*\d+\s*,\s*\d+\s*$') {
    $p = $Region -split ','
    $regX = [int]$p[0].Trim()
    $regY = [int]$p[1].Trim()
    $regW = [int]$p[2].Trim()
    $regH = [int]$p[3].Trim()
    if ($regW -gt 0 -and $regH -gt 0) { $hasRegion = $true }
}

# ---- 3) Strict-overlap intersection test (shared edges do not count) ----
function Test-RegionIntersect([double]$x1, [double]$y1, [double]$w1, [double]$h1,
                              [double]$x2, [double]$y2, [double]$w2, [double]$h2) {
    if ($w1 -le 0 -or $h1 -le 0 -or $w2 -le 0 -or $h2 -le 0) { return $false }
    return -not (($x1 + $w1) -le $x2 -or $x1 -ge ($x2 + $w2) -or ($y1 + $h1) -le $y2 -or $y1 -ge ($y2 + $h2))
}

# ---- 4) Load UIAutomation and enumerate in CACHED mode (single batched COM round-trip) ----
Add-Type -AssemblyName UIAutomationClient -ErrorAction Stop
Add-Type -AssemblyName UIAutomationTypes -ErrorAction Stop

$root = [System.Windows.Automation.AutomationElement]::RootElement

$cache = New-Object System.Windows.Automation.CacheRequest
$cache.TreeFilter = [System.Windows.Automation.Automation]::ControlViewCondition
foreach ($prop in @(
        [System.Windows.Automation.AutomationElement]::NameProperty,
        [System.Windows.Automation.AutomationElement]::ControlTypeProperty,
        [System.Windows.Automation.AutomationElement]::BoundingRectangleProperty,
        [System.Windows.Automation.AutomationElement]::IsOffscreenProperty,
        [System.Windows.Automation.AutomationElement]::IsEnabledProperty,
        [System.Windows.Automation.AutomationElement]::AutomationIdProperty)) {
    $cache.Add($prop)
}
$all = $null
$activation = $cache.Activate()
try {
    $all = $root.FindAll([System.Windows.Automation.TreeScope]::Descendants,
                         [System.Windows.Automation.Automation]::ControlViewCondition)
} finally {
    if ($activation) { $activation.Dispose() }
}

$totalCount = 0
if ($all -ne $null) { $totalCount = $all.Count }

# Interactive control types (POC set). "Pane" intentionally absent: taskbar items are Pane-typed
# but have names, so they pass through the "non-empty name" branch of the filter.
$interactiveTypes = @('Button', 'Edit', 'ListItem', 'TabItem', 'MenuItem', 'CheckBox',
                      'ComboBox', 'Hyperlink', 'RadioButton', 'TreeItem', 'SplitButton')

# ---- 5) Filter / dedupe / bucket (all reads hit the cache: no extra COM round-trips) ----
# NOTE: use plain PowerShell arrays here - generic List[object] breaks ConvertTo-Json in PS 5.1.
# Buckets are ordered by usefulness for the model. Window elements come first: there are only a
# handful of top-level windows but they carry the app/window boundaries the model needs, and the
# element cap would otherwise squeeze them out behind a wall of interactive controls.
$windows = @()      # ControlType Window (top-level window bounds + title)
$preferred = @()    # interactive control types (named or not)
$namedOther = @()   # non-interactive but named (Text / Pane ... context + text anchors)
$seen = New-Object System.Collections.Generic.HashSet[string]

foreach ($el in $all) {
    try {
        $c = $el.Cached
        $r = $c.BoundingRectangle
        if ($r.IsEmpty) { continue }
        if ($r.Width -lt $MinSize -or $r.Height -lt $MinSize) { continue }
        if ($c.IsOffscreen) { continue }
        if ($hasRegion -and -not (Test-RegionIntersect $r.X $r.Y $r.Width $r.Height $regX $regY $regW $regH)) { continue }

        $ct = $c.ControlType.ProgrammaticName -replace '^ControlType\.', ''
        $nm = $c.Name
        $hasName = $false
        $nameText = ''
        if ($nm -and $nm.Trim().Length -gt 0) {
            $hasName = $true
            $nameText = $nm.Trim()
        }
        $isInteractive = $interactiveTypes -contains $ct
        $isWindow = ($ct -eq 'Window')
        if (-not $hasName -and -not $isInteractive -and -not $isWindow) { continue }

        $key = '' + [int]$r.X + ',' + [int]$r.Y + ',' + [int]$r.Width + ',' + [int]$r.Height
        if ($seen.Contains($key)) { continue }
        [void]$seen.Add($key)

        $aid = ''
        try { $aid = [string]$c.AutomationId } catch { }
        $enabled = $true
        try { $enabled = [bool]$c.IsEnabled } catch { }

        $item = [PSCustomObject]@{
            name    = $nameText
            type    = $ct
            x       = [int]$r.X
            y       = [int]$r.Y
            w       = [int]$r.Width
            h       = [int]$r.Height
            enabled = $enabled
            aid     = $aid
            caps    = ''
            elref   = $el
        }
        if ($isWindow) { $windows += $item }
        elseif ($isInteractive) { $preferred += $item }
        else { $namedOther += $item }
    } catch { }
}

$matchedCount = $windows.Count + $preferred.Count + $namedOther.Count

# ---- 6) Cap: windows first, then interactive, then named non-interactive (stable order) ----
$result = @()
foreach ($it in $windows) {
    if ($result.Count -ge $MaxElements) { break }
    $result += $it
}
foreach ($it in $preferred) {
    if ($result.Count -ge $MaxElements) { break }
    $result += $it
}
foreach ($it in $namedOther) {
    if ($result.Count -ge $MaxElements) { break }
    $result += $it
}
$capped = ($matchedCount -gt $result.Count)

# ---- 7) Capability probe (selected elements only; enables semantic coordinate-free actions) ----
foreach ($it in $result) {
    $caps = ''
    try {
        $patterns = $it.elref.GetSupportedPatterns()
        $list = @()
        foreach ($pt in $patterns) {
            $pn = [string]$pt.ProgrammaticName
            if ($pn -like '*InvokePattern*') { $list += 'invoke' }
            elseif ($pn -like '*ValuePattern*') { $list += 'value' }
            elseif ($pn -like '*SelectionItemPattern*') { $list += 'select' }
            elseif ($pn -like '*ExpandCollapsePattern*') { $list += 'expand' }
            elseif ($pn -like '*TogglePattern*') { $list += 'toggle' }
        }
        if ($list.Count -gt 0) { $caps = ($list | Select-Object -Unique) -join ',' }
    } catch { }
    $it.caps = $caps
}

# ---- 8) Strip internal refs, then write JSON (UTF-8 without BOM; file transport verified in POC) ----
$outItems = @()
foreach ($it in $result) {
    $outItems += [PSCustomObject]@{
        name    = $it.name
        type    = $it.type
        x       = $it.x
        y       = $it.y
        w       = $it.w
        h       = $it.h
        enabled = $it.enabled
        aid     = $it.aid
        caps    = $it.caps
    }
}

$payload = [PSCustomObject]@{
    total    = $totalCount
    matched  = $matchedCount
    capped   = $capped
    elements = @($outItems)
}
$json = ConvertTo-Json -InputObject $payload -Depth 4 -Compress
if ([string]::IsNullOrEmpty($json)) { $json = '{"total":0,"matched":0,"capped":false,"elements":[]}' }
[System.IO.File]::WriteAllText($OutFile, $json, (New-Object System.Text.UTF8Encoding($false)))

# ASCII-safe console summary (stdout encoding is unreliable for non-ASCII)
Write-Output ("UIA_TOTAL=" + $totalCount)
Write-Output ("UIA_MATCHED=" + $matchedCount)
Write-Output ("UIA_OUT=" + $result.Count)
Write-Output ("OUT=" + $OutFile)
