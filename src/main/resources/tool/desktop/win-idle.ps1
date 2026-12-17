# win-idle.ps1 - how long since the last user keyboard/mouse input on this desktop.
#
# Why this exists
# ---------------
# System-level key/mouse input goes through the real desktop input queue. If the user is typing
# or moving the mouse right now, our click lands in the middle of their own work (and the click
# they meant to make may be swallowed by us). Reading the idle time lets the caller wait for a
# quiet gap - and give up instead of injecting input on top of the user's input.
#
# Usage:
#   powershell -NoProfile -ExecutionPolicy Bypass -File win-idle.ps1 -OutFile <path>
#
# Output JSON (UTF-8 without BOM):
#   {"idleMs":<milliseconds since the last input, or -1 when unavailable>}
#
# Notes:
#   * GetLastInputInfo reports the tick of the last input event for the current session
#     (keyboard AND mouse). It does not include injected input from other processes reliably,
#     which is fine here: we only need "is the human active right now".
#   * The type is only added once per PowerShell session (Add-Type fails if it already exists),
#     because this script runs inside the long-lived uia-worker process.
#
# IMPORTANT: pure ASCII only - PS 5.1 decodes BOM-less scripts with the system ANSI codepage.

param(
    [string]$OutFile = "win-idle.json"
)

$ErrorActionPreference = 'Continue'

$idle = -1
try {
    if (-not ('CodeCraftIdle' -as [type])) {
        Add-Type -TypeDefinition @"
using System;
using System.Runtime.InteropServices;

public static class CodeCraftIdle {
    [StructLayout(LayoutKind.Sequential)]
    public struct LASTINPUTINFO { public uint cbSize; public uint dwTime; }

    [DllImport("user32.dll")] public static extern bool GetLastInputInfo(ref LASTINPUTINFO plii);

    public static long IdleMs() {
        LASTINPUTINFO info = new LASTINPUTINFO();
        info.cbSize = (uint)Marshal.SizeOf(typeof(LASTINPUTINFO));
        if (!GetLastInputInfo(ref info)) { return -1; }
        uint now = (uint)Environment.TickCount;
        // unchecked: the tick counter wraps every ~49 days
        return (long)unchecked(now - info.dwTime);
    }
}
"@ -ErrorAction Stop
    }
    $idle = [CodeCraftIdle]::IdleMs()
} catch {
    $idle = -1
}

$payload = [PSCustomObject]@{ idleMs = [int64]$idle }
$json = ConvertTo-Json -InputObject $payload -Depth 2 -Compress
if ([string]::IsNullOrEmpty($json)) { $json = '{"idleMs":-1}' }
[System.IO.File]::WriteAllText($OutFile, $json, (New-Object System.Text.UTF8Encoding($false)))

Write-Output ("IDLE_MS=" + $idle)
Write-Output ("OUT=" + $OutFile)
