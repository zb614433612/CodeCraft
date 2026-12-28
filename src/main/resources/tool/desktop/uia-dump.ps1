# uia-dump.ps1 - UIAutomation element dump for SoM (Set-of-Mark) desktop automation (batch5)
#
# Enumerates interactive UI elements in a physical-pixel region and writes a JSON object for
# the Java side (UiaElementDetector).
#
# Usage:
#   powershell -NoProfile -ExecutionPolicy Bypass -File uia-dump.ps1 -Region "x,y,w,h" -OutFile <path>
#
# JSON shape:
#   {"snapshotId":"<guid>","total":<enumerated>,"matched":<after filter>,"capped":<bool>,
#    "elements":[{"name","type","x","y","w","h","enabled","aid","caps","val","focused","sel","exp","depth"}, ...]}
#   snapshotId identifies the retained element references kept in the worker process: uia-act.ps1
#   can dispatch through them directly instead of re-scanning and scoring the tree again.
#   All coordinates are physical pixels. "caps" is a comma-separated capability list
#   (invoke/value/select/expand/toggle) telling the Java side whether the element can be
#   triggered semantically (no coordinates needed).
#   batch5 additions (mirrors the DeepSeek Harness CUA observation set):
#     val     - current control text (ValuePattern.Value; truncated to 200 chars). Empty when
#               the control has no value pattern. This is what makes "is the input already
#               filled?" answerable without looking at pixels.
#     focused - HasKeyboardFocus (true only for the one element that owns keyboard focus)
#     sel     - SelectionItemPattern.IsSelected, or null when the control has no such pattern
#     exp     - ExpandCollapsePattern state: collapsed/expanded/partially/leaf, or null
#     depth   - visual nesting depth (number of emitted elements whose rectangle strictly
#               contains this one). Lets the Java side print an indented tree instead of a
#               flat list, so the model can tell which dialog a "Save" button belongs to.
#
# IMPORTANT: this file MUST stay pure ASCII. PowerShell 5.1 decodes BOM-less scripts with the
# system ANSI codepage (GBK on zh-CN), so a non-ASCII comment with an odd byte count swallows
# the following newline and breaks parsing. Keep all comments English ASCII only.
#
# Design notes (measured on this machine):
#   * SetProcessDpiAwareness(2) -> BoundingRectangle is in physical pixels (same space as Robot screenshots)
#   * CacheRequest batches property retrieval: one-round-trip reads instead of per-property COM calls.
#     Scanning ~450 elements from cache takes ~40ms; adding the three pattern properties to the same
#     cache request costs nothing measurable (measured 434ms vs 436ms for the full FindAll).
#   * CacheRequest.Activate() returns an IDisposable that MUST be disposed (there is no Deactivate).
#   * Enumeration uses FindAll (one batched call, ~0.45s). A per-node TreeWalker DFS was measured at
#     ~1.08s for the same tree - 2.4x slower - so it is NOT used for enumeration. Depth is computed
#     from rectangle containment over the <=80 emitted rows (pure arithmetic, ~0ms); walking UIA
#     parents instead was measured at ~760ms of COM round-trips.
#   * Intersection filter drops hidden/tray windows parked at ~(-32000,-32000) whose IsOffscreen=false
#   * Taskbar items are ControlType "Pane" -> filter uses (interactive types UNION non-empty name)
#   * Duplicate rects deduped; interactive elements sorted first (stable document order kept within groups)
#   * GetSupportedPatterns() is only called for the selected elements (<=80, ~250ms), not for all

param(
    [string]$Region = "",
    [string]$OutFile = "uia-elements.json",
    [int]$MaxElements = 80,
    [int]$MinSize = 8
)

$ErrorActionPreference = 'Continue'

# Snapshot identity. The Java side passes this id plus an element number back to uia-act.ps1 so
# the retained AutomationElement can be used directly (no re-scan, no heuristic scoring).
$snapshotId = [guid]::NewGuid().ToString('N')

# ---- 1) Per-Monitor DPI awareness (best effort; failure ignored) ----
# Guard: uia-worker is a long-lived PowerShell session and re-runs this script; a second Add-Type
# for an already-loaded type throws (CodeCraftDpi may already exist from win-list.ps1).
# NOTE: this CodeCraftDpi class body must stay identical to the copy in win-list.ps1 - change BOTH.
try {
    if (-not ('CodeCraftDpi' -as [type])) {
        Add-Type -TypeDefinition @"
using System.Runtime.InteropServices;
public static class CodeCraftDpi {
    [DllImport("shcore.dll")] public static extern int SetProcessDpiAwareness(int value);
}
"@ -ErrorAction Stop
    }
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

$AE = [System.Windows.Automation.AutomationElement]
$root = $AE::RootElement

$cache = New-Object System.Windows.Automation.CacheRequest
$cache.TreeFilter = [System.Windows.Automation.Automation]::ControlViewCondition
foreach ($prop in @(
        $AE::NameProperty,
        $AE::ControlTypeProperty,
        $AE::BoundingRectangleProperty,
        $AE::IsOffscreenProperty,
        $AE::IsEnabledProperty,
        $AE::AutomationIdProperty,
        $AE::HasKeyboardFocusProperty)) {
    $cache.Add($prop)
}
# Pattern properties are cached in the same request, so the extra batch5 fields cost no
# additional cross-process calls. A control that lacks a pattern has no cached value for it
# (GetCachedPattern throws, which the probes below swallow).
foreach ($pp in @(
        [System.Windows.Automation.ValuePattern]::ValueProperty,
        [System.Windows.Automation.SelectionItemPattern]::IsSelectedProperty,
        [System.Windows.Automation.ExpandCollapsePattern]::ExpandCollapseStateProperty)) {
    try { $cache.Add($pp) } catch { }
}

# Interactive control types (POC set). "Pane" intentionally absent: taskbar items are Pane-typed
# but have names, so they pass through the "non-empty name" branch of the filter.
$interactiveTypes = @('Button', 'Edit', 'ListItem', 'TabItem', 'MenuItem', 'CheckBox',
                      'ComboBox', 'Hyperlink', 'RadioButton', 'TreeItem', 'SplitButton')

# NOTE: use plain PowerShell arrays here - generic List[object] breaks ConvertTo-Json in PS 5.1.
$windows = @()      # ControlType Window (top-level window bounds + title)
$preferred = @()    # interactive control types (named or not)
$namedOther = @()   # non-interactive but named (Text / Pane ... context + text anchors)
$seen = New-Object System.Collections.Generic.HashSet[string]
$totalCount = 0
$order = 0
# Elements that were enumerated but failed to read (disappeared mid-scan, or the provider refused).
# Reported so the caller can say "N elements could not be read" instead of pretending the tree is complete.
$unreadable = 0

$walker = [System.Windows.Automation.TreeWalker]::ControlViewWalker

$activation = $cache.Activate()
try {
    $all = $root.FindAll([System.Windows.Automation.TreeScope]::Descendants,
                         [System.Windows.Automation.Automation]::ControlViewCondition)
    if ($all -ne $null) { $totalCount = $all.Count }

    foreach ($el in $all) {
        $order++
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
            $focused = $false
            try { $focused = [bool]$c.HasKeyboardFocus } catch { }

            # NOTE: val/sel/exp are NOT probed here. The three GetCachedPattern probes cost
            # ~0.5ms per element (measured 218ms over 402 candidates), while the old script
            # only ever touched the <=80 rows it emitted. They are filled in after the cap
            # below instead (see step 4.5).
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
                val     = ''
                focused = $focused
                sel     = $null
                exp     = $null
                depth   = 0
                order   = $order
                elref   = $el
            }
            if ($isWindow) { $windows += $item }
            elseif ($isInteractive) { $preferred += $item }
            else { $namedOther += $item }
        } catch { $unreadable++ }
    }

    # ---- 4.5) Cap + per-row field probes (still inside the cache scope) ----
    $matchedCount = $windows.Count + $preferred.Count + $namedOther.Count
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

    # Emit in tree (document) order so the indentation produced by the Java side reads as a tree.
    $result = @($result | Sort-Object -Property order)

    foreach ($it in $result) {
        $el = $it.elref
        $val = ''
        try {
            $vp = $el.GetCachedPattern([System.Windows.Automation.ValuePattern]::Pattern)
            if ($vp -ne $null) {
                $raw = $vp.Cached.Value
                if ($raw -ne $null) { $val = [string]$raw }
                if ($val.Length -gt 200) { $val = $val.Substring(0, 200) + '...' }
                $val = $val -replace "[`r`n`t]+", ' '
            }
        } catch { }
        $it.val = $val

        try {
            $sp = $el.GetCachedPattern([System.Windows.Automation.SelectionItemPattern]::Pattern)
            if ($sp -ne $null) { $it.sel = [bool]$sp.Cached.IsSelected }
        } catch { }

        try {
            $ep = $el.GetCachedPattern([System.Windows.Automation.ExpandCollapsePattern]::Pattern)
            if ($ep -ne $null) { $it.exp = ([string]$ep.Cached.ExpandCollapseState).ToLowerInvariant() }
        } catch { }
    }
} finally {
    if ($activation) { $activation.Dispose() }
}

# ---- 5.5) Depth for the emitted rows (pure in-memory rectangle containment) ----
# Walking UIA parents for 80 rows costs ~760ms of COM round-trips (measured) - not worth it.
# Visual nesting is what the model actually reads: a dialog's buttons sit inside the dialog's
# rectangle. So depth = how many other emitted elements strictly contain this one's centre.
# Only rectangle arithmetic over the <=80 rows, so it costs no measurable time.
$byArea = @($result | Sort-Object -Property @{Expression = { $_.w * $_.h }} -Descending)
for ($i = 0; $i -lt $byArea.Count; $i++) {
    $it = $byArea[$i]
    $d = 0
    $cx = $it.x + $it.w / 2.0
    $cy = $it.y + $it.h / 2.0
    for ($j = 0; $j -lt $byArea.Count; $j++) {
        if ($i -eq $j) { continue }
        $other = $byArea[$j]
        if (($other.w * $other.h) -le ($it.w * $it.h)) { continue }
        if ($cx -lt $other.x -or $cx -gt ($other.x + $other.w)) { continue }
        if ($cy -lt $other.y -or $cy -gt ($other.y + $other.h)) { continue }
        $d++
    }
    $it.depth = $d
}

# ---- 6) Capability probe (selected elements only; enables semantic coordinate-free actions) ----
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
            elseif ($pn -like '*ScrollItemPattern*') { $list += 'scrollitem' }
        }
        if ($list.Count -gt 0) { $caps = ($list | Select-Object -Unique) -join ',' }
    } catch { }
    $it.caps = $caps
}

# ---- 6.5) Retain this snapshot's native element references in the worker process ----
# The element objects live in the long-lived uia-worker.ps1 process. A later uia-act.ps1 call
# carrying (snapshotId, elementId) dispatches through the retained object directly: no full
# re-scan and no heuristic scoring, so a same-named control cannot be hit by mistake.
# Only the most recent 8 snapshots are kept (each holds at most 80 elements).
try {
    if ($null -eq $global:CC_UIA_SNAPSHOTS) { $global:CC_UIA_SNAPSHOTS = @{} }
    if ($null -eq $global:CC_UIA_SNAPSHOT_ORDER) { $global:CC_UIA_SNAPSHOT_ORDER = New-Object System.Collections.ArrayList }
    $snapMap = @{}
    $snapIndex = 0
    foreach ($it in $result) {
        $snapIndex++
        if ($null -ne $it.elref) { $snapMap[[string]$snapIndex] = $it.elref }
    }
    $global:CC_UIA_SNAPSHOTS[$snapshotId] = $snapMap
    [void]$global:CC_UIA_SNAPSHOT_ORDER.Add($snapshotId)
    while ($global:CC_UIA_SNAPSHOT_ORDER.Count -gt 8) {
        $oldId = $global:CC_UIA_SNAPSHOT_ORDER[0]
        $global:CC_UIA_SNAPSHOT_ORDER.RemoveAt(0)
        $global:CC_UIA_SNAPSHOTS.Remove($oldId)
    }
} catch { }

# ---- 7) Strip internal refs, then write JSON (UTF-8 without BOM; file transport verified in POC) ----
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
        val     = $it.val
        focused = $it.focused
        sel     = $it.sel
        exp     = $it.exp
        depth   = $it.depth
    }
}

$payload = [PSCustomObject]@{
    snapshotId = $snapshotId
    total      = $totalCount
    matched    = $matchedCount
    capped     = $capped
    unreadable = $unreadable
    elements   = @($outItems)
}
$json = ConvertTo-Json -InputObject $payload -Depth 4 -Compress
if ([string]::IsNullOrEmpty($json)) { $json = '{"total":0,"matched":0,"capped":false,"elements":[]}' }
[System.IO.File]::WriteAllText($OutFile, $json, (New-Object System.Text.UTF8Encoding($false)))

# ASCII-safe console summary (stdout encoding is unreliable for non-ASCII)
Write-Output ("UIA_TOTAL=" + $totalCount)
Write-Output ("UIA_MATCHED=" + $matchedCount)
Write-Output ("UIA_OUT=" + $result.Count)
Write-Output ("OUT=" + $OutFile)
