# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
# Run on Windows in a PowerShell STA session. Only accepts the supplied path-only artwork.
[CmdletBinding()]
param([string]$Project=(Split-Path -Parent $PSScriptRoot), [string]$Preview='')
$ErrorActionPreference='Stop'
foreach($lib in @('WindowsBase','PresentationCore','PresentationFramework')){
    [void][Reflection.Assembly]::LoadWithPartialName($lib)
}
$Project=(Resolve-Path -LiteralPath $Project).Path
if($Preview){[void][IO.Directory]::CreateDirectory($Preview)}
$blue=[Windows.Media.SolidColorBrush]::new([Windows.Media.Color]::FromRgb(21,89,218))
$blue.Freeze()
$white=[Windows.Media.Brushes]::White
function Read-Art([string]$name){
    [xml]$doc=[IO.File]::ReadAllText("$Project/artwork/C3-Soc-$name.svg")
    $p=$doc.svg.path
    if($doc.svg.title -cne 'Soc' -or $doc.svg.viewBox -ne '0 0 100 100' -or $p.Count -ne 11){throw "Unexpected art: $name"}
    for($i=0;$i -lt 11;$i++){
        $expected=if($i -ge 1 -and $i -le 7){'#1559DA'}else{'#FFFFFF'}
        if($p[$i].fill -ne $expected){throw "Unexpected palette: $name"}
    }
    return $p
}
$square=@(Read-Art 'square');$round=@(Read-Art 'round')
foreach($n in 1..10){if($square[$n].d -cne $round[$n].d){throw 'The faces must match.'}}
$shape=@($square|ForEach-Object{[Windows.Media.Geometry]::Parse($_.d)})
$mask=[Windows.Media.Geometry]::Parse($round[0].d)
# Even-odd paths: all three letters are transparent. The counter of the lower-case o remains filled.
$cut=[Windows.Media.Geometry]::Parse('F0 '+(($square[7..10]|ForEach-Object{$_.d}) -join ' '))
function Draw-Layer([int]$px,[string]$role,[string]$file){
    $visual=[Windows.Media.DrawingVisual]::new(); $ctx=$visual.RenderOpen()
    if($role -eq 'background'){
        $ctx.DrawRectangle($white,$null,[Windows.Rect]::new(0,0,$px,$px))
    } else {
        $adaptive=$role -in @('foreground','monochrome')
        $extent=if($adaptive){$px*2.0/3.0}else{[double]$px}
        $offset=($px-$extent)/2.0; $f=$extent/100.0
        $ctx.PushTransform([Windows.Media.MatrixTransform]::new($f,0,0,$f,$offset,$offset))
        if(!$adaptive){
            $clip=if($role -eq 'round'){$mask}else{$shape[0]}
            $ctx.DrawGeometry($white,$null,$clip)
            foreach($i in 1..7){$ctx.DrawGeometry($blue,$null,$shape[$i])}
            foreach($i in 8..10){$ctx.DrawGeometry($white,$null,$shape[$i])}
        }else{
            $brush=if($role -eq 'foreground'){$blue}else{$white}
            foreach($i in 1..6){$ctx.DrawGeometry($brush,$null,$shape[$i])}
            $ctx.DrawGeometry($brush,$null,$cut)
        }
        $ctx.Pop()
    }
    $ctx.Close()
    $bitmap=[Windows.Media.Imaging.RenderTargetBitmap]::new($px,$px,96,96,[Windows.Media.PixelFormats]::Pbgra32)
    $bitmap.Render($visual); $bitmap.Freeze()
    $stream=[IO.File]::Create($file)
    try{
        $enc=[Windows.Media.Imaging.PngBitmapEncoder]::new()
        $enc.Frames.Add([Windows.Media.Imaging.BitmapFrame]::Create($bitmap));$enc.Save($stream)
    }finally{$stream.Dispose()}
}
$dp=[ordered]@{'mdpi'=48;'hdpi'=72;'xhdpi'=96;'xxhdpi'=144;'xxxhdpi'=192}
foreach($density in $dp.Keys){
    $res="$Project/app/src/main/res/mipmap-$density"
    [void][IO.Directory]::CreateDirectory($res)
    $n=$dp[$density]; $size=$n*9/4
    Draw-Layer $n 'square' "$res/ic_launcher.png"
    Draw-Layer $n 'round' "$res/ic_launcher_round.png"
    Draw-Layer $size 'foreground' "$res/ic_fg.png"
    Draw-Layer $size 'background' "$res/ic_bg.png"
    Draw-Layer $size 'monochrome' "$res/ic_mono.png"
}
if($Preview){foreach($mode in @('square','round')){Draw-Layer 1024 $mode "$Preview/C3-Soc-$mode.png"}}
