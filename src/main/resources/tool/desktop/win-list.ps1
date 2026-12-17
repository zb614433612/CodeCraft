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
#                "minimized":<bool>,"foreground":<bool>}, ...]}
#   Coordinates are PHYSICAL pixels (SetProcessDpiAwareness(2) below).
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
try {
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
} catch { }

# DPI awareness is a separate type so the win enum still works if shcore.dll is missing.
try {
    Add-Type -TypeDefinition @"
using System.Runtime.InteropServices;
public static class CodeCraftDpi {
    [DllImport("shcore.dll")] public static extern int SetProcessDpiAwareness(int value);
}
"@ -ErrorAction Stop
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

    $r = New-Object CodeCraftWin+RECT
    if (-not [CodeCraftWin]::GetWindowRect($hWnd, [ref]$r)) { return $true }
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
        minimized  = [bool][CodeCraftWin]::IsIconic($hWnd)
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
