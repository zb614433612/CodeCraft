# win-capture.ps1 - capture ONE window's own pixels (PrintWindow), not a screen copy of its rect.
#
# Why this exists
# ---------------
# java.awt.Robot.createScreenCapture(windowRect) copies whatever is ON SCREEN inside the rect: if
# another window covers part of the target, that other window ends up in the picture. PrintWindow
# asks the target window to paint itself into a bitmap, so overlapping windows (and the cursor)
# are not included.
#
# Usage:
#   powershell -NoProfile -ExecutionPolicy Bypass -File win-capture.ps1 -Hwnd <long> -PngFile <path> -OutFile <json>
#
# Output JSON (UTF-8 without BOM):
#   {"ok":<bool>,"reason":"ok|bad_params|bad_window|no_rect|empty_rect|printwindow_failed|black_frame|save_failed","w":<int>,"h":<int>}
#
# Notes:
#   * PW_RENDERFULLCONTENT (2) is what makes modern DWM-composited windows render properly; if it
#     fails we retry once with the legacy flag 0.
#   * Some applications (hardware overlays / a few UWP surfaces) return success but paint an
#     all-black bitmap. We sample a 16x16 grid and report black_frame so the caller can fall back
#     to the screen-rect capture.
#   * The type check keeps Add-Type from failing when this script runs twice in the same PowerShell
#     session (the long-lived uia-worker).
#
# IMPORTANT: pure ASCII only - PS 5.1 decodes BOM-less scripts with the system ANSI codepage.

param(
    [long]$Hwnd = 0,
    [string]$PngFile = "",
    [string]$OutFile = ""
)

$ErrorActionPreference = 'Continue'

function Write-Result($ok, $reason, $w, $h) {
    $payload = [PSCustomObject]@{ ok = $ok; reason = $reason; w = $w; h = $h }
    try {
        [System.IO.File]::WriteAllText($OutFile, (ConvertTo-Json -InputObject $payload -Compress), (New-Object System.Text.UTF8Encoding($false)))
    } catch { }
    Write-Output ("CAPTURE_OK=" + $ok)
    Write-Output ("CAPTURE_REASON=" + $reason)
}

if ($Hwnd -le 0 -or $PngFile -eq '' -or $OutFile -eq '') {
    Write-Result $false 'bad_params' 0 0
    exit 0
}

try {
    if (-not ('CodeCraftWinCap' -as [type])) {
        Add-Type -TypeDefinition @"
using System;
using System.Runtime.InteropServices;

public static class CodeCraftWinCap {
    [StructLayout(LayoutKind.Sequential)]
    public struct RECT { public int Left; public int Top; public int Right; public int Bottom; }

    [DllImport("user32.dll")] public static extern bool GetWindowRect(IntPtr hWnd, out RECT lpRect);
    [DllImport("user32.dll")] public static extern bool PrintWindow(IntPtr hwnd, IntPtr hdcBlt, uint nFlags);
    [DllImport("user32.dll")] public static extern bool IsWindow(IntPtr hWnd);
    [DllImport("shcore.dll")] public static extern int SetProcessDpiAwareness(int value);
}
"@ -ErrorAction Stop
    }
    # Physical pixels, same space as the UIA dump and the window rect.
    [void][CodeCraftWinCap]::SetProcessDpiAwareness(2)
} catch { }

try {
    Add-Type -AssemblyName System.Drawing -ErrorAction Stop
} catch {
    Write-Result $false 'drawing_unavailable' 0 0
    exit 0
}

$h = [IntPtr]$Hwnd
if (-not [CodeCraftWinCap]::IsWindow($h)) { Write-Result $false 'bad_window' 0 0; exit 0 }

$r = New-Object CodeCraftWinCap+RECT
if (-not [CodeCraftWinCap]::GetWindowRect($h, [ref]$r)) { Write-Result $false 'no_rect' 0 0; exit 0 }
$w = $r.Right - $r.Left
$hgt = $r.Bottom - $r.Top
if ($w -le 0 -or $hgt -le 0) { Write-Result $false 'empty_rect' 0 0; exit 0 }

$bitmap = New-Object System.Drawing.Bitmap -ArgumentList $w, $hgt
$graphics = [System.Drawing.Graphics]::FromImage($bitmap)
$hdc = $graphics.GetHdc()
$ok = $false
try {
    $ok = [CodeCraftWinCap]::PrintWindow($h, $hdc, 2)    # PW_RENDERFULLCONTENT
} finally {
    $graphics.ReleaseHdc($hdc)
}
if (-not $ok) {
    $hdc2 = $graphics.GetHdc()
    try { $ok = [CodeCraftWinCap]::PrintWindow($h, $hdc2, 0) } finally { $graphics.ReleaseHdc($hdc2) }
}
$graphics.Dispose()
if (-not $ok) { $bitmap.Dispose(); Write-Result $false 'printwindow_failed' 0 0; exit 0 }

# Black-frame check (16x16 sample grid): PrintWindow can "succeed" and still paint black.
$nonBlack = 0
$samples = 0
$stepX = [Math]::Max(1, [int]($w / 16))
$stepY = [Math]::Max(1, [int]($hgt / 16))
for ($y = 0; $y -lt $hgt; $y += $stepY) {
    for ($x = 0; $x -lt $w; $x += $stepX) {
        $samples++
        $c = $bitmap.GetPixel($x, $y)
        if ($c.R -gt 8 -or $c.G -gt 8 -or $c.B -gt 8) { $nonBlack++ }
    }
}
if ($samples -gt 0 -and $nonBlack -eq 0) { $bitmap.Dispose(); Write-Result $false 'black_frame' 0 0; exit 0 }

try {
    $bitmap.Save($PngFile, [System.Drawing.Imaging.ImageFormat]::Png)
    $bitmap.Dispose()
    Write-Result $true 'ok' $w $hgt
} catch {
    try { $bitmap.Dispose() } catch { }
    Write-Result $false ('save_failed: ' + $_.Exception.Message) 0 0
}
