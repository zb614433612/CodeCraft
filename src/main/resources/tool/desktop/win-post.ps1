# win-post.ps1 - background (posted) input to a target window: click / scroll / key.
#
# Why this exists
# ---------------
# java.awt.Robot always moves the real cursor and requires the target to be in front. That means
# every coordinate click steals the user's mouse, may interrupt their typing, and simply fails
# when the window is covered or minimized. harness-style CUA posts mouse/key messages straight
# to the window's child control instead - no cursor movement, no foreground switch.
#
# Usage:
#   powershell -NoProfile -ExecutionPolicy Bypass -File win-post.ps1 -Hwnd <long> -Action <click|scroll|key> ^
#       -ScreenX <int> -ScreenY <int> [-Button left|right|middle] [-Clicks 1] [-Amount 3] ^
#       [-Key <virtual-key code>] [-Modifiers 17,16] -OutFile <path>
#   -Key / -Modifiers take numeric virtual-key codes. Key-name parsing stays in Java
#   (desktop_control already owns that table) so there is ONE key mapping, not two that drift:
#   the duplicated table here got digits wrong ('5' became VK 5 instead of 0x35) and missed f7-f12.
#
# Output JSON (UTF-8 without BOM):
#   {"ok":<bool>,"reason":"...","target":<child hwnd>,"x":<client x>,"y":<client y>,"scale":<double>}
#   reason: ok / bad_hwnd / point_not_in_window / no_target_control / bad_action / <exception>
#   "scale" is the DPI ratio applied to the posted coordinates (1.0 at 100% scaling = identity);
#   it is a pure add-on field - callers that do not read it keep working.
#
# Message encoding notes (the parts that are easy to get wrong):
#   * lParam for mouse messages is in CLIENT coordinates of the hwnd the message is sent to
#   * WM_MOUSEWHEEL wants SCREEN coordinates in lParam, and the delta in the HIGH word of wParam
#   * a double click is DOWN / UP / DBLCLK / UP - sending DBLCLK alone does nothing
#   * keys are posted to the focused child (GetGUIThreadInfo), not to the top-level window
#   * WindowFromPoint / ScreenToClient answer in PHYSICAL pixels because this process calls
#     SetProcessDpiAwareness(2) at startup; a receiver that is DPI UNAWARE expects its own logical
#     units, so the client coordinates are divided by the scale factor for those windows only
#
# IMPORTANT: pure ASCII only - PS 5.1 decodes BOM-less scripts with the system ANSI codepage.

param(
    [long]$Hwnd = 0,
    [string]$Action = "click",
    [int]$ScreenX = 0,
    [int]$ScreenY = 0,
    [string]$Button = "left",
    [int]$Clicks = 1,
    [int]$Amount = 0,
    [int]$Key = 0,
    [string]$Modifiers = "",
    [string]$OutFile = "win-post.json"
)

$ErrorActionPreference = 'Continue'

# Guard: uia-worker is a long-lived PowerShell process and re-runs this script in the SAME session.
# A second Add-Type for an already-loaded type throws, and the catch below would turn that into a
# permanent win32_unavailable for every later posted input. Same existence check as the
# CodeCraftPostDpi block below and win-capture.ps1.
try {
    if (-not ('CodeCraftPost' -as [type])) {
        Add-Type -TypeDefinition @"
using System;
using System.Runtime.InteropServices;

public static class CodeCraftPost {
    [StructLayout(LayoutKind.Sequential)]
    public struct POINT { public int X; public int Y; }

    [StructLayout(LayoutKind.Sequential)]
    public struct RECT { public int Left; public int Top; public int Right; public int Bottom; }

    [StructLayout(LayoutKind.Sequential)]
    public struct GUITHREADINFO {
        public int cbSize;
        public int flags;
        public IntPtr hwndActive;
        public IntPtr hwndFocus;
        public IntPtr hwndCapture;
        public IntPtr hwndMenuOwner;
        public IntPtr hwndMoveSize;
        public IntPtr hwndCaret;
        public RECT rcCaret;
    }

    [DllImport("user32.dll")] public static extern bool IsWindow(IntPtr hWnd);
    [DllImport("user32.dll")] public static extern IntPtr WindowFromPoint(POINT pt);
    [DllImport("user32.dll")] public static extern IntPtr GetAncestor(IntPtr hWnd, uint gaFlags);
    [DllImport("user32.dll")] public static extern bool ScreenToClient(IntPtr hWnd, ref POINT lpPoint);
    [DllImport("user32.dll")] public static extern bool PostMessage(IntPtr hWnd, uint Msg, IntPtr wParam, IntPtr lParam);
    [DllImport("user32.dll")] public static extern uint GetWindowThreadProcessId(IntPtr hWnd, out uint lpdwProcessId);
    [DllImport("user32.dll")] public static extern bool GetGUIThreadInfo(uint idThread, ref GUITHREADINFO pgui);
    [DllImport("user32.dll")] public static extern bool SetForegroundWindow(IntPtr hWnd);
    [DllImport("user32.dll")] public static extern uint GetDpiForWindow(IntPtr hWnd);
    [DllImport("user32.dll")] public static extern IntPtr GetWindowDpiAwarenessContext(IntPtr hWnd);
    [DllImport("user32.dll")] public static extern int GetAwarenessFromDpiAwarenessContext(IntPtr value);

    public static IntPtr MakeLParam(int lo, int hi) {
        return (IntPtr)((hi << 16) | (lo & 0xFFFF));
    }
}
"@ -ErrorAction Stop
    }
} catch {
    $payload = [PSCustomObject]@{ ok = $false; reason = 'win32_unavailable'; target = 0; x = 0; y = 0; scale = 1.0 }
    [System.IO.File]::WriteAllText($OutFile, (ConvertTo-Json -InputObject $payload -Compress), (New-Object System.Text.UTF8Encoding($false)))
    Write-Output 'POST_ERR=win32_unavailable'
    exit 0
}

# DPI awareness is a separate type so posted input still works if shcore.dll is missing.
# Same call as win-list.ps1 / win-capture.ps1 / uia-dump.ps1: without it WindowFromPoint and
# ScreenToClient answer in VIRTUALIZED (logical) coordinates while the caller passes physical
# pixels - at 125%/150% scaling the hit test would land on the wrong control.
try {
    if (-not ('CodeCraftPostDpi' -as [type])) {
        Add-Type -TypeDefinition @"
using System.Runtime.InteropServices;
public static class CodeCraftPostDpi {
    [DllImport("shcore.dll")] public static extern int SetProcessDpiAwareness(int value);
}
"@ -ErrorAction Stop
    }
    [void][CodeCraftPostDpi]::SetProcessDpiAwareness(2)
} catch { }

function Write-Result($ok, $reason, $target, $cx, $cy, $scale = 1.0) {
    $payload = [PSCustomObject]@{ ok = $ok; reason = $reason; target = [int64]$target; x = $cx; y = $cy; scale = [double]$scale }
    [System.IO.File]::WriteAllText($OutFile, (ConvertTo-Json -InputObject $payload -Compress), (New-Object System.Text.UTF8Encoding($false)))
}

$h = [IntPtr]$Hwnd
if ($Hwnd -le 0 -or -not [CodeCraftPost]::IsWindow($h)) {
    Write-Result $false 'bad_hwnd' 0 0 0
    Write-Output 'POST_ERR=bad_hwnd'
    exit 0
}

$act = $Action.ToLowerInvariant()

# ---- key: post to the focused child of the window's thread ----
if ($act -eq 'key') {
    if ($Key -le 0) {
        Write-Result $false 'bad_key' 0 0 0
        Write-Output 'POST_ERR=bad_key'
        exit 0
    }
    $procId = 0
    $threadId = [CodeCraftPost]::GetWindowThreadProcessId($h, [ref]$procId)
    $focus = [IntPtr]::Zero
    try {
        $info = New-Object CodeCraftPost+GUITHREADINFO
        $info.cbSize = [System.Runtime.InteropServices.Marshal]::SizeOf($info)
        if ([CodeCraftPost]::GetGUIThreadInfo($threadId, [ref]$info)) { $focus = $info.hwndFocus }
    } catch { }
    # no focus info -> fall back to the top-level window itself
    $target = if ($focus -ne [IntPtr]::Zero) { $focus } else { $h }

    $vk = $Key

    # Note: modifiers are posted as separate DOWN/UP around the key; apps that read
    # GetKeyState() instead of the message stream will not see them - callers should
    # fall back to system-level input when a shortcut has no effect.
    $modKeys = @()
    if ($Modifiers -ne '') {
        foreach ($m in ($Modifiers -split ',')) {
            $n = 0
            if ([int]::TryParse($m.Trim(), [ref]$n) -and $n -gt 0) { $modKeys += $n }
        }
    }
    foreach ($mk in $modKeys) { [void][CodeCraftPost]::PostMessage($target, 0x0100, [IntPtr]$mk, [IntPtr]0) }
    [void][CodeCraftPost]::PostMessage($target, 0x0100, [IntPtr]$vk, [IntPtr]0)
    [void][CodeCraftPost]::PostMessage($target, 0x0101, [IntPtr]$vk, [IntPtr]0)
    for ($i = $modKeys.Count - 1; $i -ge 0; $i--) {
        [void][CodeCraftPost]::PostMessage($target, 0x0101, [IntPtr]$modKeys[$i], [IntPtr]0)
    }
    Write-Result $true 'ok' $target 0 0
    Write-Output ("POST_OK=True target=" + $target)
    Write-Output ("OUT=" + $OutFile)
    exit 0
}

# ---- mouse actions need a point inside the target window ----
$pt = New-Object CodeCraftPost+POINT
$pt.X = $ScreenX
$pt.Y = $ScreenY
$child = [CodeCraftPost]::WindowFromPoint($pt)
if ($child -eq [IntPtr]::Zero) {
    Write-Result $false 'no_target_control' 0 0 0
    Write-Output 'POST_ERR=no_target_control'
    exit 0
}
$root = [CodeCraftPost]::GetAncestor($child, 2)   # GA_ROOT
if ($root -ne $h) {
    Write-Result $false 'point_not_in_window' $child 0 0
    Write-Output 'POST_ERR=point_not_in_window'
    exit 0
}

# client coordinates of the child control (lParam must be client-relative)
$cpt = New-Object CodeCraftPost+POINT
$cpt.X = $ScreenX
$cpt.Y = $ScreenY
[void][CodeCraftPost]::ScreenToClient($child, [ref]$cpt)

# ScreenToClient answers in PHYSICAL pixels (this process is DPI aware). A receiver that is DPI
# UNAWARE interprets the client coordinates we post in its own logical units, so divide by the
# ratio - only for unaware receivers, and only when it is not 1.0 (at 100% scaling $scale = 1.0
# and every coordinate is bit-identical to the previous behaviour).
$scale = 1.0
try {
    $dpi = [int][CodeCraftPost]::GetDpiForWindow($child)
    $awareCtx = [CodeCraftPost]::GetWindowDpiAwarenessContext($child)
    $level = [int][CodeCraftPost]::GetAwarenessFromDpiAwarenessContext($awareCtx)
    if ($level -eq 0 -and $dpi -gt 96) { $scale = 96.0 / [double]$dpi }
} catch { $scale = 1.0 }
$lParam = [CodeCraftPost]::MakeLParam([int][Math]::Round($cpt.X * $scale), [int][Math]::Round($cpt.Y * $scale))

if ($act -eq 'click') {
    $down = 0x0201; $up = 0x0202; $dbl = 0x0203
    $btn = $Button.ToLowerInvariant()
    if ($btn -eq 'right') { $down = 0x0204; $up = 0x0205; $dbl = 0x0206 }
    elseif ($btn -eq 'middle') { $down = 0x0207; $up = 0x0208; $dbl = 0x0209 }

    $n = [Math]::Max(1, [Math]::Min(3, $Clicks))
    if ($n -ge 2) {
        # double click needs DOWN / UP / DBLCLK / UP to be recognised by most apps
        [void][CodeCraftPost]::PostMessage($child, $down, [IntPtr]1, $lParam)
        [void][CodeCraftPost]::PostMessage($child, $up, [IntPtr]0, $lParam)
        [void][CodeCraftPost]::PostMessage($child, $dbl, [IntPtr]1, $lParam)
        [void][CodeCraftPost]::PostMessage($child, $up, [IntPtr]0, $lParam)
    } else {
        [void][CodeCraftPost]::PostMessage($child, $down, [IntPtr]1, $lParam)
        [void][CodeCraftPost]::PostMessage($child, $up, [IntPtr]0, $lParam)
    }
    Write-Result $true 'ok' $child $cpt.X $cpt.Y $scale
    Write-Output ("POST_OK=True target=" + $child)
    Write-Output ("OUT=" + $OutFile)
    exit 0
}

if ($act -eq 'scroll') {
    if ($Amount -eq 0) {
        Write-Result $false 'bad_amount' $child 0 0
        Write-Output 'POST_ERR=bad_amount'
        exit 0
    }
    # WM_MOUSEWHEEL: delta in the HIGH word of wParam, SCREEN coords in lParam.
    # Convention here matches the tool: positive = up.
    $delta = $Amount * 120
    $wParam = [IntPtr](($delta -shl 16) -band 0xFFFF0000)
    # SCREEN coordinates are converted too, but only when the ratio is not 1.0 (unaware receivers
    # read them as logical units). At 100% scaling this is a no-op.
    if ($scale -ne 1.0) {
        $screenLParam = [CodeCraftPost]::MakeLParam([int][Math]::Round($ScreenX * $scale), [int][Math]::Round($ScreenY * $scale))
    } else {
        $screenLParam = [CodeCraftPost]::MakeLParam($ScreenX, $ScreenY)
    }
    [void][CodeCraftPost]::PostMessage($child, 0x020A, $wParam, $screenLParam)
    Write-Result $true 'ok' $child $cpt.X $cpt.Y $scale
    Write-Output ("POST_OK=True target=" + $child)
    Write-Output ("OUT=" + $OutFile)
    exit 0
}

Write-Result $false 'bad_action' $child 0 0
Write-Output 'POST_ERR=bad_action'
