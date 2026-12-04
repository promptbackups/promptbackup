<#
.SYNOPSIS
    Renders the PromptBackup mark (SVG) to the PNG icons the Chrome extension and the web app need.
.DESCRIPTION
    Source: src/main/resources/static/favicon.svg, the 64x64 mark (logo.svg is the 300x64 mark + wordmark).
    Uses headless Chrome with its own temporary profile, so a running Chrome is not touched.
    Chrome guidance: the 128 px icon keeps ~16 px of transparent padding.
.EXAMPLE
    powershell -ExecutionPolicy Bypass -File scripts\render-icons.ps1
#>
param(
    [string]$Chrome = 'C:\Program Files\Google\Chrome\Application\chrome.exe'
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$static = Join-Path $root 'src\main\resources\static'
$work = Join-Path ([IO.Path]::GetTempPath()) ("pb-icons-" + [guid]::NewGuid().ToString('n'))
New-Item -ItemType Directory -Path $work | Out-Null

# name, source svg, canvas px, padding px (transparent margin around the tile)
$targets = @(
    @{ Out = 'chrome-extension\icons\icon16.png';  Svg = 'favicon.svg'; Size = 16;  Pad = 0 },
    @{ Out = 'chrome-extension\icons\icon32.png';  Svg = 'favicon.svg'; Size = 32;  Pad = 0 },
    @{ Out = 'chrome-extension\icons\icon48.png';  Svg = 'favicon.svg';    Size = 48;  Pad = 2 },
    @{ Out = 'chrome-extension\icons\icon128.png'; Svg = 'favicon.svg';    Size = 128; Pad = 16 },
    @{ Out = 'src\main\resources\static\apple-touch-icon.png'; Svg = 'favicon.svg'; Size = 180; Pad = 0 }
)

try {
    foreach ($t in $targets) {
        $svgUrl = ([Uri](Join-Path $static $t.Svg)).AbsoluteUri
        $inner = $t.Size - 2 * $t.Pad
        $html = Join-Path $work 'page.html'
        Set-Content -Path $html -Encoding utf8 -Value @"
<!doctype html><html><head><style>html,body{margin:0;background:transparent}
img{display:block;position:absolute;left:$($t.Pad)px;top:$($t.Pad)px;width:${inner}px;height:${inner}px}</style></head>
<body><img src="$svgUrl"></body></html>
"@
        $png = Join-Path $work 'shot.png'
        if (Test-Path $png) { Remove-Item $png }
        $args = @('--headless=new', '--disable-gpu', '--hide-scrollbars', '--force-device-scale-factor=1',
            "--user-data-dir=$work\profile", '--default-background-color=00000000',
            "--window-size=$($t.Size),$($t.Size)", "--screenshot=$png", ([Uri]$html).AbsoluteUri)
        $proc = Start-Process -FilePath $Chrome -ArgumentList $args -Wait -PassThru -WindowStyle Hidden
        if (-not (Test-Path $png)) { throw "Chrome did not render $($t.Out) (exit $($proc.ExitCode))" }
        Copy-Item $png (Join-Path $root $t.Out) -Force
        Write-Host "rendered $($t.Out) ($($t.Size) px)"
    }
} finally {
    Remove-Item -Recurse -Force $work -ErrorAction SilentlyContinue
}
