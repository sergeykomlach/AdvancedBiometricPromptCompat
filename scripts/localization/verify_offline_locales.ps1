param(
    [string]$RepoRoot = (Get-Location).Path,
    [string[]]$Modules = @(
        "app",
        "common",
        "biometric",
        "biometric-custom-behavior",
        "biometric-custom-face-tf",
        "biometric-custom-voice",
        "biometric-sherpa-onnx",
        "biometric-zkfinger"
    )
)

$expectedLocaleDirs = @(
    "values-en",
    "values-de",
    "values-fr",
    "values-es",
    "values-b+es+419",
    "values-it",
    "values-nl",
    "values-ru",
    "values-uk",
    "values-zh-rCN",
    "values-zh-rTW",
    "values-ja",
    "values-ko",
    "values-id",
    "values-vi",
    "values-pt-rBR",
    "values-hi",
    "values-ar",
    "values-tr"
)

function Get-StringNodes([string]$path) {
    [xml]$xml = Get-Content -LiteralPath $path
    return @($xml.resources.string)
}

function Get-PlaceholderSet([string]$value) {
    if ([string]::IsNullOrEmpty($value)) {
        return @()
    }
    $tokens = @([regex]::Matches($value, '%(?:\d+\$)?[sd]') | ForEach-Object { $_.Value })
    # Explicit argument indices allow translations to reorder words. Preserve types and duplicates.
    if ($tokens.Count -gt 1 -and !($tokens -cmatch '^%[sd]$')) {
        return $tokens | Sort-Object -CaseSensitive
    }
    return $tokens
}

$errors = New-Object System.Collections.Generic.List[string]

foreach ($module in $Modules) {
    $files = @("strings.xml")
    if ($module -eq "biometric") { $files += "trust_policy_strings.xml" }
    $locales = $expectedLocaleDirs
    if ($module -ne "app") { $locales += "values-pl", "values-cs" }

    foreach ($file in $files) {
        $baseFile = Join-Path $RepoRoot "$module\src\main\res\values\$file"
        if (-not (Test-Path -LiteralPath $baseFile)) {
            $errors.Add("Missing base strings file: $baseFile")
            continue
        }
        $baseNodes = Get-StringNodes $baseFile
        foreach ($localeDir in $locales) {
            $folder = if ($localeDir -eq "values-id" -and $module -ne "app") {
                "values-in"
            } else { $localeDir }
            $localeFile = Join-Path $RepoRoot "$module\src\main\res\$folder\$file"
            if (-not (Test-Path -LiteralPath $localeFile)) {
                $errors.Add("Missing locale file: $localeFile")
                continue
            }
            $byName = [System.Collections.Generic.Dictionary[string,string]]::new([StringComparer]::Ordinal)
            foreach ($node in (Get-StringNodes $localeFile)) {
                if ($byName.ContainsKey($node.name)) {
                    $errors.Add("Duplicate key '$($node.name)' in $localeFile")
                    continue
                }
                $byName.Add($node.name, $node.InnerText)
            }
            foreach ($node in $baseNodes) {
                $key = $node.name
                if (-not $byName.ContainsKey($key)) {
                    $errors.Add("Missing key '$key' in $localeFile")
                    continue
                }
                $value = $byName[$key]
                $null = $byName.Remove($key)
                if ([string]::IsNullOrWhiteSpace($value) -and ![string]::IsNullOrWhiteSpace($node.InnerText)) {
                    $errors.Add("Empty translation for '$key' in $localeFile")
                }
                $expected = @(Get-PlaceholderSet $node.InnerText)
                $actual = @(Get-PlaceholderSet $value)
                if (($expected -join '|') -cne ($actual -join '|')) {
                    $errors.Add("Placeholder mismatch for key '$key' in $localeFile")
                }
            }
            if ($byName.Count -gt 0) {
                $errors.Add("$localeFile has extra keys: $($byName.Keys -join ', ')")
            }
        }
    }
}

if ($errors.Count -gt 0) {
    $errors | ForEach-Object { Write-Error $_ }
    exit 1
}

Write-Host "Offline locale verification passed."
