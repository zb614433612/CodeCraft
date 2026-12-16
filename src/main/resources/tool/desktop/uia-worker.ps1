# uia-worker.ps1 - long-lived PowerShell host for the desktop automation scripts.
#
# Why this exists
# ---------------
# Starting a fresh powershell.exe for every element dump costs ~2.1s on this machine, of which
# only ~0.8s is the actual UIAutomation work. The rest is process start (~0.3s), assembly load
# and the script parse. Measured in one host: first call 1712ms, later calls 773ms. Re-using one
# host therefore saves ~1.3s per call - and a single agent turn can call this a dozen times.
#
# Protocol (line based, UTF-8 over stdin/stdout so nothing depends on the console code page)
# ---------
#   request  : one line, base64(utf8(json)) =
#              {"op":"dump","script":"<abs path>","params":{"Region":"0,0,..","OutFile":"<path>"}}
#   response : "OK <op>"            - the script ran and exited 0
#              "ERR <message>"      - the script threw, or the request could not be decoded
#   startup  : the host prints "<marker>" once after loading the UIAutomation assemblies, so the
#              Java side knows the (one-off) warm-up is done.
#   shutdown : "quit", or EOF on stdin.
#
# Notes
# -----
# * Parameters are passed as a NAMED hashtable, not a positional array. Measured: splatting a
#   positional array made PowerShell re-parse "0,0,100000,100000" as an int array, so the next
#   argument landed on the following parameter and binding failed with a type error.
# * The invoked scripts call `exit 0` on their error paths. Verified: `exit` inside a script
#   invoked from a host with the call operator ends that script only - the host keeps running.
# * The scripts write progress to stdout; it is discarded with `| Out-Null` so it cannot be
#   confused with the response line.
# * IMPORTANT: this file MUST stay pure ASCII - PowerShell 5.1 decodes BOM-less scripts with the
#   system ANSI codepage (GBK on zh-CN) and a non-ASCII comment with an odd byte count swallows
#   the following newline.

param(
    [string]$Marker = "DSH_UIA_WORKER_READY"
)

$ErrorActionPreference = 'Continue'
$utf8 = New-Object System.Text.UTF8Encoding($false)
[Console]::OutputEncoding = $utf8

# ---- one-off warm-up: the assembly load is what the cold path pays on every single call ----
try {
    Add-Type -AssemblyName UIAutomationClient -ErrorAction Stop
    Add-Type -AssemblyName UIAutomationTypes -ErrorAction Stop
} catch { }

[Console]::Out.WriteLine($Marker)
[Console]::Out.Flush()

while ($true) {
    $line = [Console]::In.ReadLine()
    if ($null -eq $line) { break }
    $line = $line.Trim()
    if ($line -eq '') { continue }
    if ($line -eq 'quit') { break }

    $op = ''
    $script = ''
    $params = @{}
    try {
        $json = $utf8.GetString([System.Convert]::FromBase64String($line))
        $req = $json | ConvertFrom-Json
        $op = [string]$req.op
        $script = [string]$req.script
        if ($null -ne $req.params) {
            foreach ($p in $req.params.PSObject.Properties) {
                $params[$p.Name] = [string]$p.Value
            }
        }
    } catch {
        [Console]::Out.WriteLine('ERR bad-request')
        [Console]::Out.Flush()
        continue
    }

    try {
        & $script @params | Out-Null
        [Console]::Out.WriteLine('OK ' + $op)
    } catch {
        $msg = '' + $_.Exception.Message
        $msg = $msg -replace "[\r\n]+", ' '
        [Console]::Out.WriteLine('ERR ' + $msg)
    }
    [Console]::Out.Flush()
}
