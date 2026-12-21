param([string]$Profile='iris-fabric-loader-0.20.1-26.1.2',
      [string]$GameDir="$env:APPDATA\.minecraft",
      [string]$Jdk='C:\Program Files\Java\jdk-27.0.1.0.3')
$ErrorActionPreference='Stop'
Set-Location $PSScriptRoot
$base="$GameDir\versions\$Profile\$Profile"
$libs = foreach ($lib in (Get-Content "$base.json" -Raw | ConvertFrom-Json).libraries) {
    $group,$name,$version,$classifier = $lib.name.Split(':')
    if ($classifier) { continue }
    $path="$GameDir\libraries\$($group.Replace('.','\'))\$name\$version\$name-$version.jar"
    if (Test-Path -LiteralPath $path) { $path }
}
$cp="$base.jar;" + ($libs -join ';')
$out="build\$([guid]::NewGuid())"
New-Item -ItemType Directory -Force "$out\classes","$out\tests" | Out-Null
& "$Jdk\bin\javac.exe" --release 25 -encoding UTF-8 -proc:none -cp $cp -d "$out\classes" (Get-ChildItem src -Filter '*.java').FullName
if ($LASTEXITCODE) { throw 'Compilation failed' }
& "$Jdk\bin\javac.exe" --release 25 -proc:none -cp "$out\classes;$cp" -d "$out\tests" tests/Checks.java tests/MindChecks.java
if ($LASTEXITCODE) { throw 'Test compilation failed' }
& "$Jdk\bin\java.exe" -ea -cp "$out\tests;$out\classes;resources;$cp" companion.Checks
if ($LASTEXITCODE) { throw 'Checks failed' }
& "$Jdk\bin\jar.exe" cf build/companion-nim.jar -C "$out\classes" . -C resources .
if ($LASTEXITCODE) { throw 'Packaging failed' }
Write-Output 'Built build/companion-nim.jar'

