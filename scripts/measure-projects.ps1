param([Parameter(Mandatory)][string]$Installation)
$ErrorActionPreference = 'Stop'
if (!$env:AGM_DEMOS -or !$env:AGM_CORPUS) { throw 'Set AGM_DEMOS and AGM_CORPUS first' }
$lib = Join-Path (Resolve-Path $Installation).Path 'lib/*'
$java = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin/java.exe' } else { (Get-Command java).Source }
$work = New-Item -ItemType Directory -Path "$PSScriptRoot/../build/measure-$([guid]::NewGuid())"
Write-Output "Samples: $($work.FullName)"
$sdna = Join-Path $env:AGM_DEMOS 'SDNA/sdna'
$flux = Join-Path $env:AGM_CORPUS 'fluxerator/src'
foreach ($name in 'SDNA','Fluxerator') {
    $dir = New-Item -ItemType Directory -Path (Join-Path $work.FullName $name)
    $manifest = @('format win32','features x87,mmx,sse,sse2,cmov,sse41,avx,avx2,bmi1,xsave,threednow','strict')
    if ($name -eq 'SDNA') {
        $source = $sdna
        $reference = 12702
        $modules = 'main.asm','4klang.asm'
        foreach ($line in Get-Content "$source/main.asm") {
            if ($line -match '^\s*extern\s+([^;]+)') {
                foreach ($symbol in $Matches[1].Split(',')) {
                    if ($symbol.Trim() -ne '_4klang_render@4') { $manifest += "import $($symbol.Trim())" }
                }
            }
        }
    } else {
        $source = $flux
        $reference = 5517
        $modules = '4klang.asm','minirocket.asm'
        Copy-Item "$env:AGM_CORPUS/minirocket.inc" $dir.FullName
    }
    Copy-Item "$source/4klang.inc" $dir.FullName
    foreach ($module in $modules) {
        Copy-Item "$source/$module" $dir.FullName
        $manifest += "module $module"
    }
    $manifest | Set-Content "$($dir.FullName)/project.agm" -Encoding ascii
    $samples = foreach ($i in 0..5) {
        $info = [Diagnostics.ProcessStartInfo]::new($java, "--enable-native-access=ALL-UNNAMED -Xmx1g -cp `"$lib`" org.dru.agm.asm.source.AsmCli --project project.agm --preview")
        $info.WorkingDirectory = $dir.FullName
        $info.UseShellExecute = $false
        $info.CreateNoWindow = $true
        $info.EnvironmentVariables.Remove('NASMENV')
        $info.RedirectStandardOutput = $true
        $timer = [Diagnostics.Stopwatch]::StartNew()
        $process = [Diagnostics.Process]::Start($info)
        try {
            $output = $process.StandardOutput.ReadToEndAsync()
            $peak = 0L
            while (!$process.WaitForExit(10)) {
                $process.Refresh()
                try { $peak = [Math]::Max($peak, $process.PeakWorkingSet64) }
                catch { if (!$process.HasExited) { throw } }
            }
            $timer.Stop()
            if ($process.ExitCode -ne 0 -or $output.Result -notmatch 'Total: (\d+) -> (\d+)' -or !$peak) {
                throw "Failed preview for $name"
            }
            if ($reference -ne [long]$Matches[1]) { throw "Unexpected source size for $name" }
            if ($i) {
                [pscustomobject]@{project=$name; run=$i; ms=$timer.ElapsedMilliseconds; peakBytes=$peak;
                    before=$Matches[1]; after=$Matches[2]}
            }
        } finally { $process.Dispose() }
    }
    $samples | Export-Csv "$($work.FullName)/$name.csv" -NoTypeInformation
    $samples | Format-Table
    "$name median ms $(($samples.ms | Sort-Object)[2]), median peak MiB $([Math]::Round(($samples.peakBytes | Sort-Object)[2] / 1MB, 1))"
}
