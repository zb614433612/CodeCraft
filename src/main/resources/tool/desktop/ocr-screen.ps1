# ocr-screen.ps1 - Windows built-in OCR (Windows.Media.Ocr) text-block extraction (batch4)
#
# Fallback for the text-from-pixels path: when UIAutomation cannot expose any control (self-drawn UI,
# games, elevated processes), OCR still turns pixels into text + bounding boxes so the model can
# locate a target by its label instead of eyeballing grid ticks.
#
# Usage:
#   powershell -NoProfile -ExecutionPolicy Bypass -File ocr-screen.ps1 -ImagePath shot.png -OutFile result.json
#
# Output JSON:
#   {"ok":true,"lang":"zh-Hans-CN","imageWidth":W,"imageHeight":H,
#    "lines":[{"text":"...","x":..,"y":..,"w":..,"h":..}, ...]}
#   Coordinates are IMAGE pixels (same space as the input PNG); the Java side converts them to
#   physical screen pixels using the capture region and the standardize scale.
#   {"ok":false,"reason":"...","message":"..."} on failure.
#
# Requirements: Windows 10/11 with a matching OCR language pack. Zero third-party dependencies
# (Windows.Media.Ocr ships with the OS).
#
# IMPORTANT: this file MUST stay pure ASCII. PowerShell 5.1 decodes BOM-less scripts with the
# system ANSI codepage (GBK on zh-CN); a non-ASCII comment with an odd byte count swallows the
# following newline and breaks parsing.

param(
    [Parameter(Mandatory = $true)][string]$ImagePath,
    [string]$OutFile = "ocr-result.json",
    [int]$MaxLines = 80,
    [string]$Language = ""
)

$ErrorActionPreference = 'Continue'

$payload = [PSCustomObject]@{
    ok          = $false
    reason      = 'error'
    message     = ''
    lang        = ''
    imageWidth  = 0
    imageHeight = 0
    lines       = @()
}

function Write-Payload {
    param([PSCustomObject]$Data)
    $json = ConvertTo-Json -InputObject $Data -Depth 4 -Compress
    if ([string]::IsNullOrEmpty($json)) {
        $json = '{"ok":false,"reason":"error","message":"serialize failed","lines":[]}'
    }
    try {
        [System.IO.File]::WriteAllText($OutFile, $json, (New-Object System.Text.UTF8Encoding($false)))
    } catch { }
    Write-Output ("OCR_OK=" + $Data.ok)
    Write-Output ("OCR_REASON=" + $Data.reason)
    Write-Output ("OCR_LINES=" + $Data.lines.Count)
    Write-Output ("OCR_OUT=" + $OutFile)
}

# GetFileFromPathAsync requires an absolute path
try {
    $ImagePath = [System.IO.Path]::GetFullPath($ImagePath)
} catch { }

if (-not (Test-Path -LiteralPath $ImagePath)) {
    $payload.reason = 'no_image'
    $payload.message = 'image file not found: ' + $ImagePath
    Write-Payload -Data $payload
    exit 0
}

# ---- 1) Load WinRT types (OS built-in; failure means no OCR on this machine) ----
try {
    $null = [Windows.Media.Ocr.OcrEngine, Windows.Media, ContentType = WindowsRuntime]
    $null = [Windows.Graphics.Imaging.BitmapDecoder, Windows.Graphics, ContentType = WindowsRuntime]
    $null = [Windows.Graphics.Imaging.SoftwareBitmap, Windows.Graphics, ContentType = WindowsRuntime]
    $null = [Windows.Storage.StorageFile, Windows.Storage, ContentType = WindowsRuntime]
    $null = [Windows.Storage.FileAccessMode, Windows.Storage, ContentType = WindowsRuntime]
} catch {
    $payload.reason = 'no_winrt'
    $payload.message = $_.Exception.Message
    Write-Payload -Data $payload
    exit 0
}

try {
    Add-Type -AssemblyName System.Runtime.WindowsRuntime -ErrorAction Stop
} catch {
    $payload.reason = 'no_runtime_bridge'
    $payload.message = $_.Exception.Message
    Write-Payload -Data $payload
    exit 0
}

# ---- 2) WinRT async -> .NET Task await helper ----
$asTaskMethod = $null
try {
    $asTaskMethod = ([System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object {
            $_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and
            $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1'
        })[0]
} catch { }
if ($null -eq $asTaskMethod) {
    $payload.reason = 'no_await_bridge'
    $payload.message = 'System.WindowsRuntimeSystemExtensions.AsTask not found'
    Write-Payload -Data $payload
    exit 0
}

function Await($operation, $resultType) {
    $asTask = $asTaskMethod.MakeGenericMethod($resultType)
    $netTask = $asTask.Invoke($null, @($operation))
    try {
        $netTask.Wait(-1) | Out-Null
    } catch {
        # Unwrap the AggregateException so the caller reports the real WinRT error
        $inner = $_.Exception
        while ($inner.InnerException) { $inner = $inner.InnerException }
        throw ($inner.Message)
    }
    return $netTask.Result
}

# ---- 3) Pick an OCR engine ----
$engine = $null
try {
    if ($Language -ne '') {
        $langObj = New-Object Windows.Globalization.Language($Language)
        $engine = [Windows.Media.Ocr.OcrEngine]::TryCreateFromLanguage($langObj)
    }
    if ($null -eq $engine) {
        $engine = [Windows.Media.Ocr.OcrEngine]::TryCreateFromUserProfileLanguages()
    }
} catch { }
if ($null -eq $engine) {
    $payload.reason = 'no_engine'
    $payload.message = 'no OCR language pack available (install a Windows language OCR feature)'
    Write-Payload -Data $payload
    exit 0
}
$payload.lang = [string]$engine.RecognizerLanguage.LanguageTag

# ---- 4) Decode the image and run OCR ----
try {
    $storageFile = Await ([Windows.Storage.StorageFile]::GetFileFromPathAsync($ImagePath)) ([Windows.Storage.StorageFile])
    $stream = Await ($storageFile.OpenAsync([Windows.Storage.FileAccessMode]::Read)) ([Windows.Storage.Streams.IRandomAccessStream])
    $decoder = Await ([Windows.Graphics.Imaging.BitmapDecoder]::CreateAsync($stream)) ([Windows.Graphics.Imaging.BitmapDecoder])
    $softwareBitmap = Await ($decoder.GetSoftwareBitmapAsync()) ([Windows.Graphics.Imaging.SoftwareBitmap])
    $payload.imageWidth = [int]$decoder.PixelWidth
    $payload.imageHeight = [int]$decoder.PixelHeight

    $ocrResult = Await ($engine.RecognizeAsync($softwareBitmap)) ([Windows.Media.Ocr.OcrResult])
} catch {
    $payload.reason = 'ocr_failed'
    $payload.message = $_.Exception.Message
    Write-Payload -Data $payload
    exit 0
}

# ---- 5) Collect line-level text + bounding boxes (union of word rects) ----
$lines = @()
try {
    foreach ($line in $ocrResult.Lines) {
        if ($lines.Count -ge $MaxLines) { break }
        $text = [string]$line.Text
        if ([string]::IsNullOrWhiteSpace($text)) { continue }
        $minX = [double]::MaxValue
        $minY = [double]::MaxValue
        $maxX = [double]::MinValue
        $maxY = [double]::MinValue
        $hasRect = $false
        foreach ($word in $line.Words) {
            $r = $word.BoundingRect
            if ($r.Width -le 0 -or $r.Height -le 0) { continue }
            $hasRect = $true
            if ($r.X -lt $minX) { $minX = $r.X }
            if ($r.Y -lt $minY) { $minY = $r.Y }
            if (($r.X + $r.Width) -gt $maxX) { $maxX = $r.X + $r.Width }
            if (($r.Y + $r.Height) -gt $maxY) { $maxY = $r.Y + $r.Height }
        }
        if (-not $hasRect) { continue }
        $lines += [PSCustomObject]@{
            text = $text.Trim()
            x    = [int][Math]::Round($minX)
            y    = [int][Math]::Round($minY)
            w    = [int][Math]::Round($maxX - $minX)
            h    = [int][Math]::Round($maxY - $minY)
        }
    }
    $payload.ok = $true
    $payload.reason = ''
    $payload.lines = @($lines)
} catch {
    $payload.reason = 'postprocess_failed'
    $payload.message = $_.Exception.Message
}

Write-Payload -Data $payload
exit 0
