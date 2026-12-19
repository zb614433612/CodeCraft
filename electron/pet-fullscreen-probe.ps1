# pet-fullscreen-probe.ps1 -- ASCII ONLY, no BOM.
# (PowerShell 5.1 decodes a BOM-less script as ANSI; any non-ASCII char can eat a line break.
#  The project already hit this once -- see ResourceAssetContractTest.ps1ScriptsMustBePureAscii.)
#
# Long-running worker: prints one line every 500ms, never exits by itself
# (the Electron main process kills it when the app quits).
# Line protocol:  FS|<isFullscreen>|<showCmd>|<hwnd>|<wx>|<wy>|<ww>|<wh>|<mw>|<mh>|<className>
#   className is the 11th (informational) field; the consumer only reads fields 0 and 1.
#
# All judgment is done INSIDE this process: GetWindowRect and System.Windows.Forms.Screen
# share the same (virtualized) coordinate space here, so no cross-process DPI alignment is
# needed. That is the single most common source of bugs in probes like this.
#
# Fullscreen rule (BUG-03 fixed):
#   1) hwnd = GetForegroundWindow(); hwnd == 0 -> 0
#   2) foreground class is a SHELL class (Progman / WorkerW / Shell_TrayWnd / ...) -> 0
#      <-- the desktop and the taskbar are full-screen by nature and must never be
#      treated as a fullscreen app (clicking the desktop used to hide the pet)
#   3) showCmd == SW_SHOWMAXIMIZED (3) -> 0  (a maximized window is NOT fullscreen)
#   4) window rect covers the whole Bounds (taskbar area included) of the screen that
#      contains the window center -> 1, otherwise 0.

Add-Type -AssemblyName System.Windows.Forms
Add-Type -AssemblyName System.Drawing

$src = @'
using System;
using System.Runtime.InteropServices;
using System.Text;

public static class FsNative {
  [DllImport("user32.dll")] public static extern IntPtr GetForegroundWindow();
  [DllImport("user32.dll")] public static extern bool GetWindowRect(IntPtr hWnd, out RECT r);
  [DllImport("user32.dll")] public static extern bool GetWindowPlacement(IntPtr hWnd, ref WINDOWPLACEMENT p);
  [DllImport("user32.dll", CharSet = CharSet.Unicode)]
  public static extern int GetClassName(IntPtr hWnd, StringBuilder sb, int maxCount);

  [StructLayout(LayoutKind.Sequential)]
  public struct RECT { public int Left; public int Top; public int Right; public int Bottom; }

  [StructLayout(LayoutKind.Sequential)]
  public struct POINT { public int X; public int Y; }

  [StructLayout(LayoutKind.Sequential)]
  public struct WINDOWPLACEMENT {
    public int length;
    public int flags;
    public int showCmd;
    public POINT minPosition;
    public POINT maxPosition;
    public RECT normalPosition;
  }

  public static string ClassOf(IntPtr hWnd) {
    StringBuilder sb = new StringBuilder(256);
    int n = GetClassName(hWnd, sb, sb.Capacity);
    return n > 0 ? sb.ToString() : "";
  }
}
'@

Add-Type -TypeDefinition $src

# Shell / desktop window classes: full-screen by nature, never a "fullscreen app".
# Progman = desktop, WorkerW = wallpaper host, Shell_TrayWnd = taskbar,
# Shell_SecondaryTrayWnd = taskbars on other monitors, Windows.UI.Core.CoreWindow = Start menu /
# search / lock screen (UWP shell), ApplicationManager_DesktopShellWindow = desktop shell host,
# MultitaskingViewFrame / XamlExplorerHostIslandWindow = task view and Alt+Tab surfaces.
$shellClasses = @(
  'Progman',
  'WorkerW',
  'Shell_TrayWnd',
  'Shell_SecondaryTrayWnd',
  'ApplicationManager_DesktopShellWindow',
  'MultitaskingViewFrame',
  'XamlExplorerHostIslandWindow',
  'ForegroundStaging',
  'Windows.UI.Core.CoreWindow',
  'TaskListThumbnailWnd',
  'SysShadow'
)

while ($true) {
  $fs = 0
  $showCmd = 0
  $hwnd = [int64]0
  $wx = 0; $wy = 0; $ww = 0; $wh = 0; $mw = 0; $mh = 0
  $cls = ''
  try {
    $h = [FsNative]::GetForegroundWindow()
    $hwnd = $h.ToInt64()
    if ($h -ne [IntPtr]::Zero) {
      $cls = [FsNative]::ClassOf($h)
      $r = New-Object FsNative+RECT
      [void][FsNative]::GetWindowRect($h, [ref]$r)
      $wp = New-Object FsNative+WINDOWPLACEMENT
      $wp.length = [System.Runtime.InteropServices.Marshal]::SizeOf($wp)
      [void][FsNative]::GetWindowPlacement($h, [ref]$wp)
      $showCmd = $wp.showCmd
      $wx = $r.Left; $wy = $r.Top
      $ww = $r.Right - $r.Left; $wh = $r.Bottom - $r.Top
      $cx = [int](($r.Left + $r.Right) / 2)
      $cy = [int](($r.Top + $r.Bottom) / 2)
      $scr = [System.Windows.Forms.Screen]::FromPoint((New-Object System.Drawing.Point($cx, $cy)))
      $b = $scr.Bounds
      $mw = $b.Width; $mh = $b.Height
      if ($shellClasses -contains $cls) { $fs = 0 }
      elseif ($showCmd -ne 3 -and $r.Left -le $b.Left -and $r.Top -le $b.Top -and
          $r.Right -ge $b.Right -and $r.Bottom -ge $b.Bottom) { $fs = 1 }
    }
  } catch {
    $fs = 0
  }
  [Console]::Out.WriteLine("FS|" + $fs + "|" + $showCmd + "|" + $hwnd + "|" + $wx + "|" + $wy + "|" + $ww + "|" + $wh + "|" + $mw + "|" + $mh + "|" + $cls)
  [Console]::Out.Flush()
  Start-Sleep -Milliseconds 500
}
