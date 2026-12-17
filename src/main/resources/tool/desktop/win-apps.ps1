# win-apps.ps1 - list installed Start-menu apps (shell:AppsFolder) and launch one.
#
# Why this exists
# ---------------
# Until now the model could only address windows that were already open. It could not say
# "start Notepad first". This script enumerates the shell:AppsFolder items (the same list the
# Start menu shows: packaged apps + desktop shortcuts) and can launch one by its target id.
#
# Usage:
#   powershell -NoProfile -ExecutionPolicy Bypass -File win-apps.ps1 -Action list -Query "" -OutFile <json>
#   powershell -NoProfile -ExecutionPolicy Bypass -File win-apps.ps1 -Action launch -Target <aumid|exe path> -OutFile <json>
#
# Output JSON (UTF-8 without BOM):
#   list:   {"total":<all>,"capped":<bool>,"apps":[{"name":"...","target":"..."}, ...]}
#   launch: {"ok":<bool>,"reason":"appsFolder|exe|<error message>"}
#
# Notes:
#   * The folder enumeration can take a second or so; it is only called for the `apps` action.
#   * `target` is the shell parsing name: an AUMID for packaged apps, an exe path (or shortcut
#     path) for classic apps. `launch` accepts either form.
#
# IMPORTANT: pure ASCII only - PS 5.1 decodes BOM-less scripts with the system ANSI codepage.

param(
    [string]$Action = "list",
    [string]$Query = "",
    [string]$Target = "",
    [string]$OutFile = "win-apps.json",
    [int]$MaxApps = 160
)

$ErrorActionPreference = 'Continue'

function Write-Payload($payload) {
    $json = ConvertTo-Json -InputObject $payload -Depth 4 -Compress
    if ([string]::IsNullOrEmpty($json)) { $json = '{}' }
    [System.IO.File]::WriteAllText($OutFile, $json, (New-Object System.Text.UTF8Encoding($false)))
}

$act = $Action.ToLowerInvariant()

if ($act -eq 'launch') {
    $ok = $false
    $reason = ''
    if ($Target -eq '') {
        $reason = 'empty_target'
    } else {
        try {
            if ($Target -match '^[A-Za-z]:\\') {
                Start-Process -FilePath $Target | Out-Null
                $reason = 'exe'
            } else {
                Start-Process -FilePath ('shell:AppsFolder\' + $Target) | Out-Null
                $reason = 'appsFolder'
            }
            $ok = $true
        } catch {
            $reason = ($_.Exception.Message -replace "[\r\n]+", ' ')
        }
    }
    Write-Payload ([PSCustomObject]@{ ok = $ok; reason = $reason })
    Write-Output ("LAUNCH_OK=" + $ok)
    Write-Output ("LAUNCH_REASON=" + $reason)
    exit 0
}

$apps = @()
$total = 0
$capped = $false
$q = $Query.Trim().ToLowerInvariant()

try {
    $shell = New-Object -ComObject Shell.Application
    $folder = $shell.NameSpace('shell:AppsFolder')
    if ($null -ne $folder) {
        foreach ($item in $folder.Items()) {
            $total++
            $name = ''
            $target = ''
            try { $name = [string]$item.Name } catch { }
            try { $target = [string]$item.Path } catch { }
            if ($name.Trim() -eq '') { continue }
            if ($q -ne '' -and -not ($name.ToLowerInvariant().Contains($q) -or $target.ToLowerInvariant().Contains($q))) { continue }
            if ($apps.Count -ge $MaxApps) { $capped = $true; break }
            $apps += [PSCustomObject]@{ name = $name.Trim(); target = $target }
        }
    }
} catch { }

Write-Payload ([PSCustomObject]@{ total = $total; capped = $capped; apps = @($apps) })
Write-Output ("APPS_TOTAL=" + $total)
Write-Output ("APPS_OUT=" + $apps.Count)
Write-Output ("OUT=" + $OutFile)
