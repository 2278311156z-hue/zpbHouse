[CmdletBinding()]
param([switch]$CheckBinaries, [switch]$Preview)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Drawing
$Root = Split-Path -Parent $PSScriptRoot
$Cache = Join-Path $Root '.cache'
$Sizes = @(16, 20, 24, 32, 40, 48, 64, 96, 128, 256)

function Assert-HouseArtwork([Drawing.Bitmap]$Picture, [bool]$Server) {
    $size = $Picture.Width
    if ($Picture.Height -ne $size -or $Picture.GetPixel(0,0).A -gt 70) { throw "Missing transparency at $size px" }
    $sample = if ($Server) { 16 } else { 13 }
    $tile = $Picture.GetPixel([int]($size / 2), [int]($size * $sample / 32))
    if ($Server) {
        if ($tile.G -lt 100 -or $tile.R -gt 45 -or $tile.B -gt $tile.G + 12) { throw "Missing teal tile at $size px" }
        foreach ($y in 10,22) {
            $unit = $Picture.GetPixel([int]($size * 13 / 32), [int]($size * $y / 32))
            if ($unit.R -lt 210 -or $unit.G -lt 210 -or $unit.B -lt 210) { throw "Missing server bay at $size px" }
        }
    } elseif ($tile.B -lt 165 -or $tile.G -gt $tile.B - 40) {
        throw "Missing blue tile at $size px"
    }
}

if ($Preview) {
    $sheet = [Drawing.Bitmap]::new(644,310)
    $canvas = [Drawing.Graphics]::FromImage($sheet)
    $canvas.Clear([Drawing.Color]::FromArgb(245,247,251))
}
try {
    foreach ($server in $false,$true) {
        $base = if ($server) { 'QijuServer' } else { 'Qiju' }
        $file = Join-Path $Cache "$base.ico"
        $reader = [IO.BinaryReader]::new([IO.File]::OpenRead($file))
        try {
            if ($reader.ReadUInt16() -ne 0 -or $reader.ReadUInt16() -ne 1 -or $reader.ReadUInt16() -ne $Sizes.Count) {
                throw "Invalid ICO directory: $base"
            }
            $x = 16
            for ($i = 0; $i -lt $Sizes.Count; $i++) {
                $size = $Sizes[$i]
                $reader.BaseStream.Position = 6 + 16 * $i
                $width = $reader.ReadByte()
                $height = $reader.ReadByte()
                $null = $reader.ReadUInt32()
                $depth = $reader.ReadUInt16()
                $length = $reader.ReadUInt32()
                $offset = $reader.ReadUInt32()
                if ($depth -ne 32 -or $width -ne ($size % 256) -or $width -ne $height) {
                    throw "Invalid $base frame $size"
                }
                $reader.BaseStream.Position = $offset
                $entry = $reader.ReadBytes($length)
                $stream = [IO.MemoryStream]::new($entry)
                $picture = [Drawing.Bitmap]::new($stream)
                try {
                    if ($picture.Width -ne $size) { throw "Wrong size in $base frame $size" }
                    Assert-HouseArtwork $picture $server
                    if ($Preview -and $size -le 128) {
                        $canvas.DrawImageUnscaled($picture, $x, [int](78 + [int]$server * 154 - $size / 2))
                        $x += $size + 15
                    }
                } finally { $picture.Dispose(); $stream.Dispose() }
                if ($size -eq 128 -and [Convert]::ToBase64String($entry) -cne
                    [Convert]::ToBase64String([IO.File]::ReadAllBytes("$Cache\$base.png"))) {
                    throw "The header for $base is different from the ICO."
                }
            }
        } finally { $reader.Dispose() }
        if ($CheckBinaries) {
            $name = if ($server) { 'HouseServer' } else { 'HouseClient' }
            $exe = if ($server) { '栖居房屋管理服务端.exe' } else { '栖居房屋管理系统.exe' }
            $path = Join-Path $Root "dist\$name\$exe"
            # Extract the shell icon without executing the application.
            $icon = [Drawing.Icon]::ExtractAssociatedIcon($path)
            $picture = $icon.ToBitmap()
            try { Assert-HouseArtwork $picture $server } finally { $picture.Dispose(); $icon.Dispose() }
        }
    }
    if ($Preview) { $sheet.Save("$Cache\desktop-icons.png", [Drawing.Imaging.ImageFormat]::Png) }
} finally {
    if ($Preview) { $canvas.Dispose(); $sheet.Dispose() }
}
Write-Output "Verified desktop icons, 10 sizes each. Shell resources tested: $CheckBinaries."
