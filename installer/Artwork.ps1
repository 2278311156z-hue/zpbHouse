[CmdletBinding()]
param([Parameter(Mandatory)][string]$OutputDirectory)

$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Drawing
$directory = (New-Item -ItemType Directory -Path $OutputDirectory -Force).FullName

# Artwork uses the standard WiX dialog and banner coordinates. Keep all text
# supplied by Windows Installer on a plain white background.
function Get-ArtColor([string]$hex) { [Drawing.ColorTranslator]::FromHtml('#' + $hex) }
function Get-ArtBrush([string]$hex) {
    if (!$palette.ContainsKey($hex)) { $palette[$hex] = [Drawing.SolidBrush]::new((Get-ArtColor $hex)) }
    $palette[$hex]
}
function Draw-ArtRect($color, $x, $y, $w, $h) {
    $g.FillRectangle((Get-ArtBrush $color), [float]$x, [float]$y, [float]$w, [float]$h)
}
function Draw-ArtOval($color, $x, $y, $w, $h) {
    $g.FillEllipse((Get-ArtBrush $color), [float]$x, [float]$y, [float]$w, [float]$h)
}
function Draw-ArtShape($color, [float[]]$xy) {
    $points = for ($i = 0; $i -lt $xy.Count; $i += 2) { [Drawing.PointF]::new($xy[$i],$xy[$i+1]) }
    $g.FillPolygon((Get-ArtBrush $color), [Drawing.PointF[]]$points)
}
function Draw-HouseMark($x, $y, [switch]$Outline) {
    $state = $g.Save()
    $g.TranslateTransform($x,$y)
    $box = [Drawing.Drawing2D.GraphicsPath]::new()
    $pen = [Drawing.Pen]::new([Drawing.Color]::White,2)
    try {
        $box.AddArc(1,1,16,16,180,90)
        $box.AddArc(23,1,16,16,270,90)
        $box.AddArc(23,23,16,16,0,90)
        $box.AddArc(1,23,16,16,90,90)
        $box.CloseFigure()
        if ($Outline) { $g.DrawPath($pen,$box) }
        else { $g.FillPath((Get-ArtBrush '2465ED'),$box) }
        Draw-ArtShape FFFFFF @(6,17,20,6,34,17,34,33,23,33,23,22,17,22,17,33,9,33,9,19,6,21)
        Draw-ArtShape B4D9FF @(20,6,20,12,6,23,6,17)
    } finally { $pen.Dispose(); $box.Dispose(); $g.Restore($state) }
}
function Draw-HouseBlock($x, $y, $levels, $side) {
    $state = $g.Save()
    $g.TranslateTransform($x,$y)
    $bottom = $levels * 16 + 13
    Draw-ArtShape $side @(-19,10,0,0,0,$bottom,-19,$bottom)
    Draw-ArtRect F8FCFF 0 0 52 $bottom
    for ($j = 0; $j -lt $levels; $j++) {
        $top = 16 * $j
        foreach ($left in -15,-8) { Draw-ArtRect C5E5FF $left ($top+12) 3.5 6 }
        foreach ($left in 3,19,35) {
            Draw-ArtRect '71B3FA' $left ($top+2) 14 11
            Draw-ArtRect 'A9D7FF' $left ($top+8) 14 5
            Draw-ArtRect E3F3FF ($left+6) ($top+2) 1 11
        }
        Draw-ArtRect '9CC4F3' 0 ($top+14) 52 2
        Draw-ArtRect DEEDFF -1 ($top+13) 54 1.5
    }
    Draw-ArtRect '3067B2' 19 ($bottom-10) 14 10
    Draw-ArtShape '184EA8' @(-21,8,-1,-2,54,-2,54,1,0,1,-21,11)
    $g.Restore($state)
}
function Draw-StreetTree($x, $y, $scale, $color) {
    $state = $g.Save()
    $g.TranslateTransform($x,$y)
    $g.ScaleTransform($scale,$scale)
    $tree = [Drawing.Drawing2D.GraphicsPath]::new()
    $pen = [Drawing.Pen]::new((Get-ArtColor '126970'),1.4)
    try {
        $tree.AddBezier(-9,-13,-10,-24,-4,-43,0,-43)
        $tree.AddBezier(0,-43,5,-43,10,-22,9,-13)
        $tree.AddBezier(9,-13,8,-4,-8,-4,-9,-13)
        $g.FillPath((Get-ArtBrush $color),$tree)
        $g.DrawLine($pen,0,0,0,-28)
        $g.DrawLine($pen,0,-15,-5,-21)
        $g.DrawLine($pen,0,-17,5,-24)
    } finally { $pen.Dispose(); $tree.Dispose(); $g.Restore($state) }
}
function Draw-HouseScene {
    $sky = [Drawing.Drawing2D.LinearGradientBrush]::new([Drawing.Point]::new(0,-1),
        [Drawing.Point]::new(0,239),(Get-ArtColor '144AC3'),(Get-ArtColor '91C8FF'))
    $title = [Drawing.Font]::new('Microsoft YaHei UI',28,[Drawing.FontStyle]::Bold,[Drawing.GraphicsUnit]::Pixel)
    $pen = [Drawing.Pen]::new((Get-ArtColor 'DBEEFF'),1.2)
    try {
        $g.FillRectangle($sky,0,0,164,312)
        Draw-HouseMark 29 27 -Outline
        $g.DrawString('栖居',$title,[Drawing.Brushes]::White,74,29)
        $pen.StartCap = $pen.EndCap = [Drawing.Drawing2D.LineCap]::Round
        $g.DrawBezier($pen,101,103,105,103,108,105,109,107)
        $g.DrawBezier($pen,109,107,110,104,112,102,116,101)
        $g.DrawBezier($pen,121,97,123,97,125,98,126,100)
        $g.DrawBezier($pen,126,100,127,98,128,96,131,96)
        Draw-ArtOval FFE5A0 92 132 58 58
        foreach ($block in @(@(-5,171),@(15,183),@(128,178),@(147,159))) {
            $x,$y = $block
            Draw-ArtRect '8AB7F4' $x $y 21 105
            for ($row = $y + 5; $row -lt 247; $row += 10) {
                foreach ($col in 3,10) { Draw-ArtRect C6E4FF ($x+$col) $row 4 6 }
            }
        }
        Draw-HouseBlock 42 133 7 '5083D8'
        Draw-HouseBlock 87 181 4 '356CC8'
        Draw-ArtOval '56AFB0' -27 231 85 68
        Draw-ArtOval '65C6BE' 119 229 92 86
        Draw-ArtOval '65C6BE' 18 251 70 30
        Draw-ArtRect '65C6BE' 0 258 164 54
        Draw-StreetTree 20 266 1.32 '35AB9D'
        Draw-StreetTree 37 269 0.76 '45C4B6'
        Draw-StreetTree 73 265 0.92 '3DB6AE'
        Draw-StreetTree 147 268 1.07 '339F97'
        Draw-ArtOval '347ADD' -48 268 196 101
        Draw-ArtOval '2364CD' 60 271 167 84
        Draw-ArtRect '2364CD' 0 286 164 26
        foreach ($n in 0..9) { Draw-ArtRect '84BAFF' ($n*18-4) 298 11 1.4 }
    } finally { $pen.Dispose(); $title.Dispose(); $sky.Dispose() }
}
function Write-WizardBitmap([string]$file, [int]$height, [scriptblock]$draw) {
    $format = [Drawing.Imaging.PixelFormat]::Format24bppRgb
    $canvas = [Drawing.Bitmap]::new(493*4,$height*4,$format)
    $bitmap = [Drawing.Bitmap]::new(493,$height,$format)
    $g = [Drawing.Graphics]::FromImage($canvas)
    $output = [Drawing.Graphics]::FromImage($bitmap)
    $palette = @{}
    try {
        $g.Clear([Drawing.Color]::White)
        $g.SmoothingMode = [Drawing.Drawing2D.SmoothingMode]::AntiAlias
        $g.TextRenderingHint = [Drawing.Text.TextRenderingHint]::AntiAliasGridFit
        $g.ScaleTransform(4,4)
        & $draw
        $output.Clear([Drawing.Color]::White)
        $output.InterpolationMode = [Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
        $output.PixelOffsetMode = [Drawing.Drawing2D.PixelOffsetMode]::Half
        if ($height -eq 312) { $output.SetClip([Drawing.Rectangle]::new(0,0,164,$height)) }
        $output.DrawImage($canvas,0,0,493,$height)
        $bitmap.Save((Join-Path $directory $file), [Drawing.Imaging.ImageFormat]::Bmp)
    } finally {
        foreach ($brush in $palette.Values) { $brush.Dispose() }
        $output.Dispose(); $g.Dispose(); $bitmap.Dispose(); $canvas.Dispose()
    }
}

Write-WizardBitmap 'dialog.bmp' 312 { Draw-HouseScene }
Write-WizardBitmap 'banner.bmp' 58 { Draw-HouseMark 439 9 }
