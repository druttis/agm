param([string]$Archive)
$ErrorActionPreference = 'Stop'
if (!$Archive) {
    $version = (Select-String -Path "$PSScriptRoot/../build.gradle.kts" -Pattern '^version = "([^"]+)"').Matches[0].Groups[1].Value
    $Archive = "$PSScriptRoot/../build/distributions/agm-$version.zip"
}
$Archive = (Resolve-Path $Archive).Path
$name = [IO.Path]::GetFileNameWithoutExtension($Archive)
$temp = (Resolve-Path -LiteralPath ([IO.Path]::GetTempPath())).Path
$root = Join-Path $temp ("AGM test " + [guid]::NewGuid())
New-Item -ItemType Directory -Path $root | Out-Null
try {
    Expand-Archive -LiteralPath $Archive -DestinationPath $root
    $homeDir = Join-Path $root $name
    if (!(Test-Path -LiteralPath $homeDir -PathType Container)) { throw "Missing distribution directory: $name" }
    $files = Get-ChildItem $homeDir -Recurse -File
    $expected = @('bin/agm','bin/agm.bat',"lib/$name.jar",'lib/z3-turnkey-4.14.1.jar',
        'lib/turnkey-support-1.0.0.jar','lib/jspecify-1.0.0.jar','README.md','INSTRUCTIONS.md',
        'LICENSE','CHANGELOG.md','THIRD-PARTY.md','licenses/Z3.txt','licenses/TurnKey.txt','licenses/JSpecify.txt',
        'examples/optimize.asm','examples/include/copies.inc','examples/project/demo.agm',
        'examples/project/main.asm','examples/project/helper.asm')
    $actual = $files | ForEach-Object { $_.FullName.Substring($homeDir.Length + 1).Replace('\','/') }
    $difference = Compare-Object $expected $actual -CaseSensitive
    if ($difference) { throw "Distribution contents differ: $($difference | Out-String)" }
    foreach ($license in 'LICENSE','licenses/Z3.txt','licenses/TurnKey.txt','licenses/JSpecify.txt') {
        if ((Get-FileHash "$homeDir/$license").Hash -ne (Get-FileHash "$PSScriptRoot/../$license").Hash) {
            throw "Changed license text: $license"
        }
    }
    $jar = [IO.Compression.ZipFile]::OpenRead("$homeDir/lib/$name.jar")
    try {
        $stream = $jar.GetEntry('META-INF/LICENSE').Open()
        try {
            if ((Get-FileHash -InputStream $stream).Hash -ne (Get-FileHash "$homeDir/LICENSE").Hash) {
                throw 'AGM JAR license mismatch'
            }
        } finally { $stream.Dispose() }
    } finally { $jar.Dispose() }
    $oldPath = $env:Path
    $oldClasspath = $env:CLASSPATH
    $java = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin' } else { Split-Path (Get-Command java).Source }
    $nasm = if ($env:NASM_EXE) { $env:NASM_EXE } else { (Get-Command nasm).Source }
    Push-Location $homeDir
    try {
        $env:Path = "$java;$(Split-Path $nasm);$env:SystemRoot\System32;$env:SystemRoot"
        $env:CLASSPATH = ''
        $source = 'examples/optimize.asm'
        $hash = (Get-FileHash $source).Hash
        $options = @($source, '-I', 'examples/include', '-D', 'FAST=1', '--output-mode', 'expanded', '--goal', 'size', '--strict')
        $preview = & ./bin/agm.bat @options --preview
        $preview
        if ($LASTEXITCODE -ne 0 -or !($preview -match 'PROVED') -or !($preview -match 'payload bytes 13 -> 8,') -or
                (Test-Path examples/optimize.optimized.asm)) {
            throw 'Preview failed or wrote an output'
        }
        & ./bin/agm.bat @options -o result.asm
        if ($LASTEXITCODE -ne 0 -or !(Test-Path result.asm) -or (Get-FileHash $source).Hash -ne $hash) {
            throw 'Save failed or input changed'
        }
        & $nasm -Werror -f win32 result.asm -o result.obj
        if ($LASTEXITCODE -ne 0 -or (Get-Item result.obj).Length -eq 0) { throw 'Assembly failed' }
        $project = @('--project', 'examples/project/demo.agm')
        $batch = & ./bin/agm.bat @project --preview
        if ($LASTEXITCODE -ne 0 -or !($batch -match 'Total: 14 -> 12') -or (Test-Path result-project)) {
            throw 'Project preview failed'
        }
        & ./bin/agm.bat @project -o result-project
        if ($LASTEXITCODE -ne 0) { throw 'Project save failed' }
        Copy-Item "$PSScriptRoot/ProjectSmoke.java" .
        & javac -cp 'lib/*' ProjectSmoke.java
        if ($LASTEXITCODE -ne 0) { throw 'API compilation failed' }
        & java --enable-native-access=ALL-UNNAMED -cp '.;lib/*' ProjectSmoke
        if ($LASTEXITCODE -ne 0) { throw 'API smoke test failed' }
    Write-Output "Distribution verified: $name"
    } finally {
        $env:Path = $oldPath
        $env:CLASSPATH = $oldClasspath
        Pop-Location
    }
} finally {
    $folder = Get-Item -LiteralPath $root -Force
    if ($folder.FullName -ne $root -or $folder.Name -notmatch '^AGM test [0-9a-f-]{36}$' -or
            ($folder.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
        throw "Unexpected test directory: $root"
    }
    Remove-Item -LiteralPath $root -Recurse -Force
}
