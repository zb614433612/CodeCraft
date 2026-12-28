# win-focus.ps1 - bring a top-level window to the foreground and report its current rectangle.
#
# Why this exists
# ---------------
# Background message posting can reach a window without focus, but two things still need a
# real foreground window: (a) a window that is minimized has no visible rectangle to screenshot
# and most apps ignore posted input while iconic; (b) some controls only respond to real input.
# So the model needs a way to say "bring window N forward".
#
# Usage:
#   powershell -NoProfile -ExecutionPolicy Bypass -File win-focus.ps1 -Hwnd <long> -OutFile <path>
#
# Output JSON (UTF-8 without BOM):
#   {"ok":<bool>,"reason":"","hwnd":<long>,"title":"...","x":<int>,"y":<int>,"w":<int>,"h":<int>,
#    "foreground":<bool>,"minimized":<bool>}
#   reason values: ok / not_found / minimized_could_not_restore / focus_refused
#
# Notes (measured / documented Windows behaviour):
#   * ShowWindow(SW_RESTORE = 9) is needed first: an iconic window ignores SetForegroundWindow
#   * SetForegroundWindow only works when the caller is allowed to steal focus; a background
#     process is often refused. The standard workaround is a brief ALT key press (or
#     AttachThreadInput). We do the minimal: ShowWindow + SetForegroundWindow, then report
#     whether GetForegroundWindow actually became the target - the caller shows that truth
#     instead of pretending success.
#
# IMPORTANT: pure ASCII only - PS 5.1 decodes BOM-less scripts with the system ANSI codepage.

param(
    [long]$Hwnd = 0,
    [string]$OutFile = "win-focus.json"
)

$ErrorActionPreference = 'Continue'

# Guard: uia-worker is a long-lived PowerShell session and re-runs this script; a second Add-Type
# for an already-loaded type throws, and the catch below would turn that into a permanent
# win32_unavailable for every later focus call.
try {
    if (-not ('CodeCraftFocus' -as [type])) {
        Add-Type -TypeDefinition @"
using System;
using System.Runtime.InteropServices;

public static class CodeCraftFocus {
    [DllImport("user32.dll")] public static extern bool IsWindow(IntPtr hWnd);
    [DllImport("user32.dll")] public static extern bool IsWindowVisible(IntPtr hWnd);
    [DllImport("user32.dll")] public static extern bool IsIconic(IntPtr hWnd);
    [DllImport("user32.dll")] public static extern bool ShowWindow(IntPtr hWnd, int nCmdShow);
    [DllImport("user32.dll")] public static extern bool SetForegroundWindow(IntPtr hWnd);
    [DllImport("user32.dll")] public static extern IntPtr GetForegroundWindow();
    [DllImport("user32.dll")] public static extern bool BringWindowToTop(IntPtr hWnd);
    [DllImport("user32.dll")] public static extern bool GetWindowRect(IntPtr hWnd, out RECT lpRect);
    [DllImport("user32.dll")] public static extern bool SetWindowPos(IntPtr hWnd, IntPtr hWndInsertAfter,
        int X, int Y, int cx, int cy, uint uFlags);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] public static extern int GetWindowText(IntPtr hWnd,
        System.Text.StringBuilder lpString, int nMaxCount);
    [DllImport("user32.dll")] public static extern bool AttachThreadInput(uint idAttach, uint idAttachTo, bool fAttach);
    [DllImport("user32.dll")] public static extern uint GetWindowThreadProcessId(IntPtr hWnd, out uint lpdwProcessId);
    [DllImport("kernel32.dll")] public static extern uint GetCurrentThreadId();

    [StructLayout(LayoutKind.Sequential)]
    public struct RECT { public int Left; public int Top; public int Right; public int Bottom; }

    public static bool ForceForeground(IntPtr hWnd) {
        // Attach to the current foreground thread so SetForegroundWindow is permitted.
        IntPtr fg = GetForegroundWindow();
        uint fgPid = 0;
        uint fgThread = fg == IntPtr.Zero ? 0 : GetWindowThreadProcessId(fg, out fgPid);
        uint curThread = GetCurrentThreadId();
        bool attached = false;
        try {
            if (fgThread != 0 && fgThread != curThread) {
                attached = AttachThreadInput(curThread, fgThread, true);
            }
            BringWindowToTop(hWnd);
            SetForegroundWindow(hWnd);
        } finally {
            if (attached) { AttachThreadInput(curThread, fgThread, false); }
        }
        return GetForegroundWindow() == hWnd;
    }
}
"@ -ErrorAction Stop
    }
} catch {
    $payload = [PSCustomObject]@{ ok = $false; reason = 'win32_unavailable'; hwnd = $Hwnd; title = '';
        x = 0; y = 0; w = 0; h = 0; foreground = $false; minimized = $false }
    $json = ConvertTo-Json -InputObject $payload -Compress
    [System.IO.File]::WriteAllText($OutFile, $json, (New-Object System.Text.UTF8Encoding($false)))
    Write-Output 'FOCUS_ERR=win32_unavailable'
    exit 0
}

function Write-Result($payload) {
    $json = ConvertTo-Json -InputObject $payload -Depth 3 -Compress
    [System.IO.File]::WriteAllText($OutFile, $json, (New-Object System.Text.UTF8Encoding($false)))
}

if ($Hwnd -le 0) {
    Write-Result ([PSCustomObject]@{ ok = $false; reason = 'bad_hwnd'; hwnd = $Hwnd; title = '';
        x = 0; y = 0; w = 0; h = 0; foreground = $false; minimized = $false })
    Write-Output 'FOCUS_ERR=bad_hwnd'
    exit 0
}

$h = [IntPtr]$Hwnd
if (-not [CodeCraftFocus]::IsWindow($h)) {
    Write-Result ([PSCustomObject]@{ ok = $false; reason = 'not_found'; hwnd = $Hwnd; title = '';
        x = 0; y = 0; w = 0; h = 0; foreground = $false; minimized = $false })
    Write-Output 'FOCUS_ERR=not_found'
    exit 0
}

# Restore an iconic window first - SetForegroundWindow has no effect while minimized.
if ([CodeCraftFocus]::IsIconic($h)) {
    [void][CodeCraftFocus]::ShowWindow($h, 9)   # SW_RESTORE
    Start-Sleep -Milliseconds 150
}

$fgOk = [CodeCraftFocus]::ForceForeground($h)
if (-not $fgOk) {
    # Fall back to a plain top-most push (SWP_NOSIZE|SWP_NOMOVE) and re-check.
    [void][CodeCraftFocus]::SetWindowPos($h, [IntPtr](-1), 0, 0, 0, 0, 0x0003)
    Start-Sleep -Milliseconds 80
    [void][CodeCraftFocus]::SetWindowPos($h, [IntPtr](-2), 0, 0, 0, 0, 0x0003)   # HWND_NOTOPMOST
    $fgOk = ([CodeCraftFocus]::GetForegroundWindow() -eq $h)
}

$sb = New-Object System.Text.StringBuilder 512
[void][CodeCraftFocus]::GetWindowText($h, $sb, 512)
$r = New-Object CodeCraftFocus+RECT
$hasRect = [CodeCraftFocus]::GetWindowRect($h, [ref]$r)
$w = 0; $hh = 0
if ($hasRect) { $w = $r.Right - $r.Left; $hh = $r.Bottom - $r.Top }

Write-Result ([PSCustomObject]@{
    ok         = [bool]$fgOk
    reason     = $(if ($fgOk) { 'ok' } else { 'focus_refused' })
    hwnd       = $Hwnd
    title      = $sb.ToString()
    x          = [int]$r.Left
    y          = [int]$r.Top
    w          = [int]$w
    h          = [int]$hh
    foreground = [bool]$fgOk
    minimized  = [bool][CodeCraftFocus]::IsIconic($h)
})

Write-Output ("FOCUS_OK=" + $fgOk)
Write-Output ("OUT=" + $OutFile)
