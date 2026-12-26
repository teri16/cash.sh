$ErrorActionPreference = 'Stop'
$toolsRoot = Join-Path $HOME 'cash-sh-tools'
if (Test-Path "$toolsRoot\jdk\bin\java.exe") {
    $env:JAVA_HOME = "$toolsRoot\jdk"
    $env:GRADLE_USER_HOME = "$toolsRoot\gradle"
}
if (Test-Path "$toolsRoot\sdk\platforms\android-35") {
    $env:ANDROID_HOME = "$toolsRoot\sdk"
}
Push-Location $PSScriptRoot
try {
    & .\gradlew.bat assembleDebug testDebugUnitTest --console=plain
    if ($LASTEXITCODE -ne 0) { throw "Build or tests failed: $LASTEXITCODE" }
} finally {
    Pop-Location
}
