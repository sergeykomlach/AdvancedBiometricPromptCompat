$ErrorActionPreference = 'Stop'
$repoPath = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$fixturePath = Join-Path $PSScriptRoot 'publishing-fixture'
$wrapperPath = Join-Path $repoPath 'gradlew.bat'

function Test-PublishingScenario {
    param([string]$Task, [string[]]$ExtraArgs = @(), [string[]]$Uploads = @(),
          [bool]$Transfer = $false, [string]$FailureReason = '')
    $output = & $wrapperPath -p $fixturePath $Task --configure-on-demand --parallel --offline --console=plain @ExtraArgs 2>&1
    $exitCode = $LASTEXITCODE
    $lines = @($output | ForEach-Object { "$_" })
    $actualUploads = @($lines | Where-Object { $_ -match '^FIXTURE_UPLOAD:' } |
        ForEach-Object { $_.Substring('FIXTURE_UPLOAD:'.Length) } | Sort-Object)
    $actualSignings = @($lines | Where-Object { $_ -match '^FIXTURE_SIGN:' } |
        ForEach-Object { $_.Substring('FIXTURE_SIGN:'.Length) } | Sort-Object)
    $transfers = @($lines | Where-Object { $_ -eq 'FIXTURE_TRANSFER' })
    $candidateIndex = [Array]::IndexOf($lines, 'FIXTURE_VERIFIED_CANDIDATE')
    $expectedTransfers = if ($Transfer) { 1 } else { 0 }
    $expectFailure = $FailureReason.Length -gt 0
    $valid = (($exitCode -ne 0) -eq $expectFailure) -and
        (!$expectFailure -or ($lines -join "`n").Contains($FailureReason)) -and
        (($actualUploads -join ',') -eq (($Uploads | Sort-Object) -join ',')) -and
        (($actualSignings -join ',') -eq ($actualUploads -join ',')) -and
        ($transfers.Count -eq $expectedTransfers)
    if ($actualSignings.Count -gt 0) {
        $valid = $valid -and ($candidateIndex -ge 0) -and
            (@($lines[0..$candidateIndex] | Where-Object { $_ -match '^FIXTURE_SIGN:' }).Count -eq 0)
    }
    if ($Transfer -and $valid) {
        $transferIndex = [Array]::IndexOf($lines, 'FIXTURE_TRANSFER')
        $valid = @($lines | Select-Object -Skip ($transferIndex + 1) |
            Where-Object { $_ -match '^FIXTURE_UPLOAD:' }).Count -eq 0
    }
    if (-not $valid) {
        $output | ForEach-Object { Write-Host $_ }
        throw "Publishing scenario failed: $Task $ExtraArgs (exit=$exitCode)"
    }
    Write-Host "PASS: $Task $ExtraArgs (uploads=$($actualUploads -join ','), transfers=$($transfers.Count), expectedFailure=$expectFailure)"
}

$candidateArg = "-PreleaseCandidateRepository=$fixturePath"
$missingCandidate = 'Set -PreleaseCandidateRepository'
Test-PublishingScenario -Task publish -FailureReason $missingCandidate
Test-PublishingScenario -Task publishRelease -ExtraArgs '--continue' -FailureReason $missingCandidate
Test-PublishingScenario -Task ':alpha:publish' -FailureReason $missingCandidate
Test-PublishingScenario -Task publishRelease -ExtraArgs '--continue',$candidateArg,'-PrejectCandidate' -FailureReason 'Fixture candidate mismatch'
$batch = @('alpha', 'common', 'biometric-custom-behavior')
Test-PublishingScenario -Task publish -ExtraArgs $candidateArg -Uploads $batch -Transfer $true
Test-PublishingScenario -Task publishRelease -ExtraArgs $candidateArg -Uploads $batch -Transfer $true
Test-PublishingScenario -Task publish -ExtraArgs '--continue',$candidateArg,'-PfailModule=alpha' -Uploads $batch -FailureReason 'Intentional upload failure'
Test-PublishingScenario -Task ':alpha:publish' -ExtraArgs $candidateArg -Uploads alpha
Test-PublishingScenario -Task ':biometric-custom-behavior:publish' -ExtraArgs $candidateArg -Uploads biometric-custom-behavior
Test-PublishingScenario -Task ':app:publish'
Test-PublishingScenario -Task ':verifyPublishingCredentialResolution'
