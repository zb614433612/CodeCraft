# win-display.ps1 - physical-pixel display geometry (monitor rects + virtual screen union).
#
# Why this exists
# ---------------
# The Java side used to ask AWT (GraphicsEnvironment / GraphicsDevice) for screen geometry. This
# project's coordinate protocol is PHYSICAL pixels and the window list / capture / UIA scripts all
# switch themselves to per-monitor DPI awareness - AWT does not necessarily agree with them, and
# those calls are the last hard dependency on a Java desktop session for geometry. One script, one
# JSON, one coordinate space (same as the window rects and the UIA element rects).
#
# Usage:
#   powershell -NoProfile -ExecutionPolicy Bypass -File win-display.ps1 -OutFile <path>
#
# Output JSON (UTF-8 without BOM):
#   {"count":<int>,
#    "virtual":{"x":<int>,"y":<int>,"w":<int>,"h":<int>},
#    "monitors":[{"x":<int>,"y":<int>,"w":<int>,"h":<int>,"primary":<bool>}, ...]}
#   Monitor rects are rcMonitor in PHYSICAL pixels (SetProcessDpiAwareness(2) below).
#   "virtual" is the union of all monitor rects.
#
# STDOUT MUST STAY SILENT: the caller (UiaScriptRunner) judges success by the stdout response line
# and treats anything that is not OK / ERR as a failure. The result goes to -OutFile only.
#
# IMPORTANT: pure ASCII only - PowerShell 5.1 decodes BOM-less scripts with the system ANSI codepage
# (GBK on zh-CN) and a non-ASCII comment with an odd byte count swallows a newline.

param(
    [string]$OutFile = "win-display.json"
)

$ErrorActionPreference = 'Continue'

# Physical-pixel coordinates (SetProcessDpiAwareness(2) below makes EnumDisplayMonitors answer in
# physical pixels; without it a 125%/150% display reports scaled-down rects).
try {
    if (-not ('CodeCraftDisp' -as [type])) {
        Add-Type -TypeDefinition @"
using System;
using System.Collections.Generic;
using System.Runtime.InteropServices;

public static class CodeCraftDisp {
    [StructLayout(LayoutKind.Sequential)]
    public struct RECT { public int Left; public int Top; public int Right; public int Bottom; }

    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    public struct MONITORINFOEX {
        public int cbSize;
        public RECT rcMonitor;
        public RECT rcWork;
        public uint dwFlags;
        [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 32)] public string szDevice;
    }

    public delegate bool MonitorEnumProc(IntPtr hMonitor, IntPtr hdc, ref RECT lprcMonitor, IntPtr dwData);

    [DllImport("user32.dll")] public static extern bool EnumDisplayMonitors(IntPtr hdc, IntPtr lprcClip, MonitorEnumProc lpfnEnum, IntPtr dwData);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] public static extern bool GetMonitorInfo(IntPtr hMonitor, ref MONITORINFOEX lpmi);

    public class Monitor {
        public int X;
        public int Y;
        public int W;
        public int H;
        public bool Primary;
    }

    public static List<Monitor> Collect() {
        List<Monitor> result = new List<Monitor>();
        MonitorEnumProc proc = delegate(IntPtr hMon, IntPtr hdc, ref RECT rc, IntPtr data) {
            RECT r = rc;
            bool primary = false;
            try {
                MONITORINFOEX info = new MONITORINFOEX();
                info.cbSize = Marshal.SizeOf(typeof(MONITORINFOEX));
                info.szDevice = "";
                if (GetMonitorInfo(hMon, ref info)) {
                    r = info.rcMonitor;
                    primary = (info.dwFlags & 1) != 0;
                }
            } catch { }
            Monitor m = new Monitor();
            m.X = r.Left;
            m.Y = r.Top;
            m.W = r.Right - r.Left;
            m.H = r.Bottom - r.Top;
            m.Primary = primary;
            result.Add(m);
            return true;
        };
        EnumDisplayMonitors(IntPtr.Zero, IntPtr.Zero, proc, IntPtr.Zero);
        GC.KeepAlive(proc);
        return result;
    }
}
"@ -ErrorAction Stop
    }
} catch { }

# DPI awareness is a separate type so the enumeration still works if shcore.dll is missing.
try {
    if (-not ('CodeCraftDispDpi' -as [type])) {
        Add-Type -TypeDefinition @"
using System.Runtime.InteropServices;
public static class CodeCraftDispDpi {
    [DllImport("shcore.dll")] public static extern int SetProcessDpiAwareness(int value);
}
"@ -ErrorAction Stop
    }
    [void][CodeCraftDispDpi]::SetProcessDpiAwareness(2)
} catch { }

$monitors = @()
try {
    $monitors = [CodeCraftDisp]::Collect()
} catch {
    $monitors = @()
}

$items = @()
$first = $true
$minX = 0
$minY = 0
$maxX = 0
$maxY = 0
foreach ($m in $monitors) {
    $items += [PSCustomObject]@{
        x       = [int]$m.X
        y       = [int]$m.Y
        w       = [int]$m.W
        h       = [int]$m.H
        primary = [bool]$m.Primary
    }
    $right = [int]($m.X + $m.W)
    $bottom = [int]($m.Y + $m.H)
    if ($first) {
        $minX = [int]$m.X
        $minY = [int]$m.Y
        $maxX = $right
        $maxY = $bottom
        $first = $false
    } else {
        if ([int]$m.X -lt $minX) { $minX = [int]$m.X }
        if ([int]$m.Y -lt $minY) { $minY = [int]$m.Y }
        if ($right -gt $maxX) { $maxX = $right }
        if ($bottom -gt $maxY) { $maxY = $bottom }
    }
}

$payload = [PSCustomObject]@{
    count    = [int]$items.Count
    virtual  = [PSCustomObject]@{ x = $minX; y = $minY; w = [int]($maxX - $minX); h = [int]($maxY - $minY) }
    monitors = @($items)
}

try {
    $json = ConvertTo-Json -InputObject $payload -Depth 4 -Compress
    if ([string]::IsNullOrEmpty($json)) {
        $json = '{"count":0,"virtual":{"x":0,"y":0,"w":0,"h":0},"monitors":[]}'
    }
    [System.IO.File]::WriteAllText($OutFile, $json, (New-Object System.Text.UTF8Encoding($false)))
} catch { }
