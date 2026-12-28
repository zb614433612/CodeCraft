# win-list.ps1 - enumerate top-level desktop windows for the window-level automation model.
#
# Why this exists
# ---------------
# The element dump and the screenshot both work on screen rectangles, so there is no "window"
# object anywhere: the model cannot say "the Save button in the dialog I just opened" and cannot
# ask for a screenshot scoped to one window. harness-style CUA models address an app/window
# first and use window-relative coordinates. This script is the window source.
#
# Usage:
#   powershell -NoProfile -ExecutionPolicy Bypass -File win-list.ps1 -OutFile <path>
#
# Output JSON (UTF-8 without BOM):
#   {"total":<all top-level windows>,"capped":<bool>,
#    "windows":[{"hwnd":<long>,"title":"...","cls":"...","pid":<int>,"proc":"notepad",
#                "x":<int>,"y":<int>,"w":<int>,"h":<int>,"dpi":<int>,
#                "minimized":<bool>,"foreground":<bool>,"frame":"dwm|rect"}, ...]}
#   Coordinates are PHYSICAL pixels (SetProcessDpiAwareness(2) below).
#   x/y/w/h describe the VISIBLE window area (DWMWA_EXTENDED_FRAME_BOUNDS), which is the same
#   space as the UIA element rects. "frame" says which rect we actually used:
#     dwm  = DWM extended frame bounds (visible area, preferred)
#     rect = GetWindowRect fallback (includes the invisible resize border, ~7-8px per side)
#   Two independent script runs can disagree on that, so the caller must compare "frame" between
#   win-list.ps1 and win-capture.ps1 instead of trusting the numbers to be equal.
#   Order = top-level z-order (EnumWindows order) after filtering, foreground first.
#
# Filtering (what counts as a "real" user-facing window):
#   * IsWindowVisible must be true
#   * title must be non-empty (kills the hundreds of message-only / hidden helper windows)
#   * WS_EX_TOOLWINDOW dropped (floating palettes/tooltips add noise, not addressable targets)
#   * DWM-cloaked windows dropped (UWP apps keep hidden windows alive; they look real to
#     IsWindowVisible but cannot be seen or screenshotted)
#
# IMPORTANT: pure ASCII only - PowerShell 5.1 decodes BOM-less scripts with the system ANSI
# codepage (GBK on zh-CN) and a non-ASCII comment with an odd byte count swallows a newline.

param(
    [string]$OutFile = "win-list.json",
    [int]$MaxWindows = 40
)

$ErrorActionPreference = 'Continue'

# Physical-pixel coordinates (same space as java.awt.Robot screenshots and the UIA dump).
# Guard: uia-worker is a long-lived PowerShell session and re-runs this script; a second Add-Type
# for an already-loaded type throws, which the catch below would silently swallow.
try {
    if (-not ('CodeCraftWin' -as [type])) {
        Add-Type -TypeDefinition @"
using System;
using System.Runtime.InteropServices;
using System.Text;

public static class CodeCraftWin {
    public delegate bool EnumWindowsProc(IntPtr hWnd, IntPtr lParam);

    [DllImport("user32.dll")] public static extern bool EnumWindows(EnumWindowsProc lpEnumFunc, IntPtr lParam);
    [DllImport("user32.dll")] public static extern bool IsWindowVisible(IntPtr hWnd);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] public static extern int GetWindowText(IntPtr hWnd, StringBuilder lpString, int nMaxCount);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] public static extern int GetWindowTextLength(IntPtr hWnd);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] public static extern int GetClassName(IntPtr hWnd, StringBuilder lpClassName, int nMaxCount);
    [DllImport("user32.dll")] public static extern uint GetWindowThreadProcessId(IntPtr hWnd, out uint lpdwProcessId);
    [DllImport("user32.dll")] public static extern bool GetWindowRect(IntPtr hWnd, out RECT lpRect);
    [DllImport("user32.dll")] public static extern bool IsIconic(IntPtr hWnd);
    [DllImport("user32.dll")] public static extern IntPtr GetForegroundWindow();
    [DllImport("user32.dll")] public static extern IntPtr GetWindowLongPtr(IntPtr hWnd, int nIndex);
    [DllImport("dwmapi.dll")] public static extern int DwmGetWindowAttribute(IntPtr hwnd, int dwAttribute, out int pvAttribute, int cbAttribute);
    // RECT overload for DWMWA_EXTENDED_FRAME_BOUNDS (attr 9, cbAttribute = sizeof(RECT) = 16).
    [DllImport("dwmapi.dll")] public static extern int DwmGetWindowAttribute(IntPtr hwnd, int dwAttribute, out RECT pvAttribute, int cbAttribute);
    [DllImport("user32.dll")] public static extern uint GetDpiForWindow(IntPtr hWnd);

    [StructLayout(LayoutKind.Sequential)]
    public struct RECT { public int Left; public int Top; public int Right; public int Bottom; }

    public static int GetExStyle(IntPtr hWnd) {
        return (int)GetWindowLongPtr(hWnd, -20);   // GWL_EXSTYLE
    }

    public static bool IsCloaked(IntPtr hWnd) {
        try {
            int cloaked = 0;
            int hr = DwmGetWindowAttribute(hWnd, 14, out cloaked, 4);   // DWMWA_CLOAKED
            return hr == 0 && cloaked != 0;
        } catch { return false; }
    }
}
"@ -ErrorAction Stop
    }
} catch { }

# DPI awareness is a separate type so the win enum still works if shcore.dll is missing.
# Same guard as above (re-run in a long-lived session must not re-add the type).
# Note: without the guard the Add-Type throw would jump to the catch below and also skip
# [void][CodeCraftDpi]::SetProcessDpiAwareness(2) further down -> from the 2nd call on the process
# would silently stay DPI-unaware (logical pixels, no longer matching the screenshot space).
# NOTE: the CodeCraftDpi class body below must stay identical to the copy in uia-dump.ps1 - change BOTH.
try {
    if (-not ('CodeCraftDpi' -as [type])) {
        Add-Type -TypeDefinition @"
using System.Runtime.InteropServices;
public static class CodeCraftDpi {
    [DllImport("shcore.dll")] public static extern int SetProcessDpiAwareness(int value);
}
"@ -ErrorAction Stop
    }
    [void][CodeCraftDpi]::SetProcessDpiAwareness(2)
} catch { }

$handles = New-Object System.Collections.ArrayList
$foreground = [CodeCraftWin]::GetForegroundWindow()
$total = 0

$callback = [CodeCraftWin+EnumWindowsProc]{
    param([IntPtr]$hWnd, [IntPtr]$lParam)

    $script:total = $script:total + 1
    if (-not [CodeCraftWin]::IsWindowVisible($hWnd)) { return $true }

    $len = [CodeCraftWin]::GetWindowTextLength($hWnd)
    if ($len -le 0) { return $true }

    # Drop tool windows (palettes / tooltips) - not addressable targets.
    $exStyle = [CodeCraftWin]::GetExStyle($hWnd)
    if (($exStyle -band 0x00000080) -ne 0) { return $true }   # WS_EX_TOOLWINDOW

    # Drop DWM-cloaked shells (UWP keeps invisible windows alive).
    if ([CodeCraftWin]::IsCloaked($hWnd)) { return $true }

    $sb = New-Object System.Text.StringBuilder (($len + 1) * 2)
    [void][CodeCraftWin]::GetWindowText($hWnd, $sb, $sb.Capacity)
    $title = $sb.ToString().Trim()
    if ($title.Length -eq 0) { return $true }

    $clsSb = New-Object System.Text.StringBuilder 256
    [void][CodeCraftWin]::GetClassName($hWnd, $clsSb, 256)

    $procId = 0
    [void][CodeCraftWin]::GetWindowThreadProcessId($hWnd, [ref]$procId)

    # Window rect: prefer DWM extended frame bounds (= the area the user actually sees, and the
    # same space as the UIA element rects). Fall back to GetWindowRect when DWM cannot answer,
    # and record which one we used in "frame" so nobody mixes the two.
    $r = New-Object CodeCraftWin+RECT
    if (-not [CodeCraftWin]::GetWindowRect($hWnd, [ref]$r)) { return $true }
    $frame = 'rect'
    $iconic = $false
    try { $iconic = [bool][CodeCraftWin]::IsIconic($hWnd) } catch { }
    if (-not $iconic) {
        # Minimized windows sit off-screen; DWM returns empty/garbage there, so only ask when not iconic.
        try {
            $ef = New-Object CodeCraftWin+RECT
            $efHr = [CodeCraftWin]::DwmGetWindowAttribute($hWnd, 9, [ref]$ef, 16)
            if ($efHr -eq 0 -and $ef.Right -gt $ef.Left -and $ef.Bottom -gt $ef.Top) {
                $r = $ef
                $frame = 'dwm'
            }
        } catch { }
    }
    $w = $r.Right - $r.Left
    $h = $r.Bottom - $r.Top
    if ($w -le 0 -or $h -le 0) { return $true }

    $script:dpiValue = 0
    try { $script:dpiValue = [int][CodeCraftWin]::GetDpiForWindow($hWnd) } catch { }

    [void]$script:handles.Add([PSCustomObject]@{
        hwnd       = [int64]$hWnd
        title      = $title
        cls        = $clsSb.ToString()
        pid        = [int]$procId
        x          = [int]$r.Left
        y          = [int]$r.Top
        w          = [int]$w
        h          = [int]$h
        frame      = $frame
        minimized  = $iconic
        foreground = ([bool]($hWnd -eq $script:foreground))
        dpi        = $script:dpiValue
    })
    return $true
}

[void][CodeCraftWin]::EnumWindows($callback, [IntPtr]::Zero)

# Sort: foreground first, then keep z-order for the rest.
$ordered = @()
foreach ($it in $handles) { if ($it.foreground) { $ordered += $it } }
foreach ($it in $handles) { if (-not $it.foreground) { $ordered += $it } }

$capped = ($ordered.Count -gt $MaxWindows)
$result = @()
for ($i = 0; $i -lt $ordered.Count -and $i -lt $MaxWindows; $i++) {
    $it = $ordered[$i]
    # process name is nice-to-have; a dead pid is normal (window outlives its process briefly)
    $procName = ''
    try { $procName = (Get-Process -Id $it.pid -ErrorAction Stop).ProcessName } catch { }
    $result += [PSCustomObject]@{
        hwnd      = $it.hwnd
        title     = $it.title
        cls       = $it.cls
        pid       = $it.pid
        proc      = $procName
        x         = $it.x
        y         = $it.y
        w         = $it.w
        h         = $it.h
        frame     = $it.frame
        minimized = $it.minimized
        foreground = $it.foreground
        dpi        = $it.dpi
    }
}

$payload = [PSCustomObject]@{
    total   = $total
    capped  = $capped
    windows = @($result)
}
$json = ConvertTo-Json -InputObject $payload -Depth 4 -Compress
if ([string]::IsNullOrEmpty($json)) { $json = '{"total":0,"capped":false,"windows":[]}' }
[System.IO.File]::WriteAllText($OutFile, $json, (New-Object System.Text.UTF8Encoding($false)))

Write-Output ("WIN_TOTAL=" + $total)
Write-Output ("WIN_OUT=" + $result.Count)
Write-Output ("OUT=" + $OutFile)
