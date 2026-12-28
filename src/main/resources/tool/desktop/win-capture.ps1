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
#   {"ok":<bool>,"reason":"ok|bad_params|bad_window|no_rect|empty_rect|printwindow_failed|black_frame|save_failed",
#    "w":<int>,"h":<int>,"frame":"dwm|rect",
#    "diag":{"wr":[l,t,r,b],"ef":[l,t,r,b],"crop":[x,y,w,h],"nonBlack":<int>,"samples":<int>}}
#   w/h are the FINAL image size (after cropping to the visible area).
#   "frame" says which rect the image corresponds to:
#     dwm  = cropped to DWMWA_EXTENDED_FRAME_BOUNDS (visible area, what the caller wants)
#     rect = full GetWindowRect (no crop, invisible borders kept)
#   "diag" is diagnostics only (pre-crop black-frame counters + the raw rects): it never takes part
#   in any decision - it exists so a human can check by eye how much was cropped.
#
# Notes:
#   * PW_RENDERFULLCONTENT (2) is what makes modern DWM-composited windows render properly; if it
#     fails we retry once with the legacy flag 0.
#   * Some applications (hardware overlays / a few UWP surfaces) return success but paint an
#     all-black bitmap. We sample a 16x16 grid and report black_frame so the caller can fall back
#     to the screen-rect capture. The sample runs BEFORE cropping (the borders may be the only
#     non-black pixels) and again AFTER cropping (a leftover all-black image must still be
#     reported instead of being passed on as a valid screenshot).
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

# Crop the painted bitmap down to the visible area (DWMWA_EXTENDED_FRAME_BOUNDS).
# Plain script-level constant on purpose: it is an implementation detail, NOT a configuration knob.
# Do NOT turn it into param(...) and do NOT read it from the environment or from arguments - if it
# ever became externally settable it would be a hidden config item. Recorded in 07-dev-log.md (B3).
$enableCrop = $true

function Write-Result($ok, $reason, $w, $h, [string]$frame = 'rect', $diag = $null) {
    $payload = [PSCustomObject]@{ ok = $ok; reason = $reason; w = $w; h = $h; frame = $frame; diag = $diag }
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
    [DllImport("dwmapi.dll")] public static extern int DwmGetWindowAttribute(IntPtr hwnd, int dwAttribute, out RECT pvAttribute, int cbAttribute);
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

# Visible area (DWM extended frame bounds, attr 9). We still PAINT the full GetWindowRect bitmap
# below: PrintWindow paints in window coordinates whose origin is the GetWindowRect origin, so
# creating the bitmap at the smaller size would shift the content up/left - cropping at the very
# end is reversible and keeps the painted pixels aligned with the UIA element rects.
$efValid = $false
$ef = New-Object CodeCraftWinCap+RECT
try {
    $efHr = [CodeCraftWinCap]::DwmGetWindowAttribute($h, 9, [ref]$ef, 16)
    if ($efHr -eq 0 -and $ef.Right -gt $ef.Left -and $ef.Bottom -gt $ef.Top) { $efValid = $true }
} catch { }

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
$preNonBlack = $nonBlack
$preSamples = $samples

# --- Crop to the visible area ---------------------------------------------------------------
$frame = 'rect'
$cropLeft = 0
$cropTop = 0
$cw = $w
$ch = $hgt
if ($enableCrop -and $efValid) {
    $wantLeft = [int]($ef.Left - $r.Left)
    $wantTop = [int]($ef.Top - $r.Top)
    $wantW = [int]($ef.Right - $ef.Left)
    $wantH = [int]($ef.Bottom - $ef.Top)
    if ($wantLeft -ge 0 -and $wantTop -ge 0 -and $wantW -gt 0 -and $wantH -gt 0 -and ($wantLeft + $wantW) -le $w -and ($wantTop + $wantH) -le $hgt) {
        $cropLeft = $wantLeft
        $cropTop = $wantTop
        $cw = $wantW
        $ch = $wantH
        $cropRect = New-Object System.Drawing.Rectangle -ArgumentList $cropLeft, $cropTop, $cw, $ch
        $cropped = [System.Drawing.Bitmap]$bitmap.Clone($cropRect, $bitmap.PixelFormat)
        $bitmap.Dispose()
        $bitmap = $cropped
        $frame = 'dwm'
        $w = $cw
        $hgt = $ch
        # Black-frame check again AFTER cropping: the borders we just removed may have been the only
        # non-black pixels, and an all-black remainder must still be reported as black_frame.
        $postNonBlack = 0
        $postSamples = 0
        $stepX2 = [Math]::Max(1, [int]($w / 16))
        $stepY2 = [Math]::Max(1, [int]($hgt / 16))
        for ($y2 = 0; $y2 -lt $hgt; $y2 += $stepY2) {
            for ($x2 = 0; $x2 -lt $w; $x2 += $stepX2) {
                $postSamples++
                $c2 = $bitmap.GetPixel($x2, $y2)
                if ($c2.R -gt 8 -or $c2.G -gt 8 -or $c2.B -gt 8) { $postNonBlack++ }
            }
        }
        if ($postSamples -gt 0 -and $postNonBlack -eq 0) { $bitmap.Dispose(); Write-Result $false 'black_frame' 0 0 $frame; exit 0 }
    } else {
        # The DWM rect does not fit inside the painted rect: do not crop, keep the full image.
        $cropLeft = 0
        $cropTop = 0
        $cw = $w
        $ch = $hgt
    }
}

$diag = [PSCustomObject]@{
    wr = @([int]$r.Left, [int]$r.Top, [int]$r.Right, [int]$r.Bottom)
    ef = @([int]$ef.Left, [int]$ef.Top, [int]$ef.Right, [int]$ef.Bottom)
    crop = @([int]$cropLeft, [int]$cropTop, [int]$cw, [int]$ch)
    nonBlack = $preNonBlack
    samples = $preSamples
}

try {
    $bitmap.Save($PngFile, [System.Drawing.Imaging.ImageFormat]::Png)
    $bitmap.Dispose()
    Write-Result $true 'ok' $w $hgt $frame $diag
} catch {
    try { $bitmap.Dispose() } catch { }
    Write-Result $false ('save_failed: ' + $_.Exception.Message) 0 0
}
