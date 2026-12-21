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
& "$Jdk\bin\javac.exe" --release 25 -proc:none -cp "$out\classes;$cp" -d "$out\tests" tests/WorldChecks.java
if ($LASTEXITCODE) {throw 'World test compilation failed'}
$testPath=(Resolve-Path $out).Path
Push-Location $testPath
try {
    & "$Jdk\bin\java.exe" -ea:companion... -Xmx2G -XX:ActiveProcessorCount=4 -cp "tests;classes;$cp" companion.WorldChecks
    if ($LASTEXITCODE) { throw 'Minecraft world checks failed' }
} finally { Pop-Location }
