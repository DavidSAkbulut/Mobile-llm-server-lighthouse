# Builds every app icon from assets/emblem.jpg (the round ukiyo-e emblem on navy).
# Run from the repo root:  powershell -ExecutionPolicy Bypass -File assets\make-icons.ps1
Add-Type -AssemblyName System.Drawing
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$src = [System.Drawing.Bitmap]::FromFile((Join-Path $root 'assets\emblem.jpg'))

# The medallion: centre and outer radius in the 1024px source (outer cream ring included).
$cx = 512; $cy = 512; $r = 390

function New-Canvas([int]$size) {
    $bmp = New-Object System.Drawing.Bitmap $size, $size, ([System.Drawing.Imaging.PixelFormat]::Format32bppArgb)
    $g = [System.Drawing.Graphics]::FromImage($bmp)
    $g.InterpolationMode = 'HighQualityBicubic'; $g.SmoothingMode = 'AntiAlias'; $g.PixelOffsetMode = 'HighQuality'; $g.CompositingQuality = 'HighQuality'
    return $bmp, $g
}

# Round emblem with a transparent outside, the circle filling $diameter px centred in a $size canvas.
function Save-Round([int]$size, [int]$diameter, [string]$out, [string]$fill = $null) {
    $bmp, $g = New-Canvas $size
    if ($fill) { $g.Clear([System.Drawing.ColorTranslator]::FromHtml($fill)) } else { $g.Clear([System.Drawing.Color]::Transparent) }
    $off = ($size - $diameter) / 2
    $path = New-Object System.Drawing.Drawing2D.GraphicsPath
    $path.AddEllipse([single]$off, [single]$off, [single]$diameter, [single]$diameter)
    $g.SetClip($path)
    $srcRect = New-Object System.Drawing.RectangleF ($cx - $r), ($cy - $r), (2 * $r), (2 * $r)
    $dstRect = New-Object System.Drawing.RectangleF $off, $off, $diameter, $diameter
    $g.DrawImage($src, $dstRect, $srcRect, [System.Drawing.GraphicsUnit]::Pixel)
    $g.Dispose()
    New-Item -ItemType Directory -Force (Split-Path $out) | Out-Null
    $bmp.Save($out, [System.Drawing.Imaging.ImageFormat]::Png); $bmp.Dispose()
    Write-Output "wrote $out"
}

$navy = '#0F2B48'
$res = Join-Path $root 'android-app\app\src\main\res'

# Android adaptive icon foreground: 108dp canvas, circle kept inside the 66dp safe zone.
$densities = @{ 'mdpi' = 108; 'hdpi' = 162; 'xhdpi' = 216; 'xxhdpi' = 324; 'xxxhdpi' = 432 }
foreach ($d in $densities.Keys) {
    $px = $densities[$d]
    Save-Round $px ([int]($px * 68 / 108)) (Join-Path $res "mipmap-$d\ic_launcher_foreground.png")
}

# In-app header mark and Play Store / README image
Save-Round 192 192 (Join-Path $root 'android-app\core-design\src\main\res\drawable-nodpi\lighthouse_emblem.png')
Save-Round 512 512 (Join-Path $root 'assets\icon.png')
Save-Round 512 470 (Join-Path $root 'assets\icon-playstore.png') $navy

# WebGUI
Save-Round 64 64 (Join-Path $root 'webgui\public\favicon.png')
Save-Round 180 168 (Join-Path $root 'webgui\public\apple-touch-icon.png') $navy
Save-Round 256 256 (Join-Path $root 'webgui\public\emblem.png')

$src.Dispose()

