#Requires -Version 7.3
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string] $Destination,
    [switch] $VendorSdks,
    [ValidateSet('debug','release')][string] $Variant = 'debug',
    [switch] $Probe
)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
$root = (Resolve-Path "$PSScriptRoot/../..").Path.Replace('\','/')
$base = "$root/build/mobile-$Variant"
$candidate = (Get-Content -LiteralPath "$base/current.txt" -Raw).Trim()
if ($candidate -cnotmatch '^candidate-[a-f0-9-]{36}$') { throw 'Invalid mobile repository' }
$version = (Get-Content -LiteralPath "$base/$candidate/candidate-integrity.json" -Raw | ConvertFrom-Json).version
$modules = 'face,voice,behavior'
if ($VendorSdks) { $modules += ',sherpa,zkfinger' }
# Portable hosts use the package defaults. Only the test repository knows the checkout.
$settings = @"

mobileTestRoot=$root
mobileTestVersion=$version
mobileArtifactVariant=$Variant
advancedBiometricProviders=$modules
"@
if ($VendorSdks) {
    $settings += "`nadvancedBiometricRoot=$root`nadvancedBiometricVersion=$version"
}

# Refuse to overwrite existing apps. Generate from clean upstream templates.
$dest = (New-Item -ItemType Directory -Path $Destination).FullName
function Update-Template([string] $Path, [hashtable] $Replacements) {
    $source = Get-Content -LiteralPath $Path -Raw
    foreach ($key in $Replacements.Keys) {
        if (!$source.Contains($key)) { throw "Unexpected template in $Path. Missing $key" }
        $source = $source.Replace($key, $Replacements[$key])
    }
    Set-Content -LiteralPath $Path -Value $source
}

Push-Location $dest
try {
    flutter create --empty --no-pub --platforms android --org dev.skomlach.qa --project-name biocheck fl
    $fl = "$dest/fl/android"
    $plugin = "$root/bindings/flutter"
    $pubspec = Get-Content "$plugin/example/pubspec.yaml" -Raw
    Set-Content fl/pubspec.yaml ($pubspec.Replace('path: ../', ('path: ' + ($plugin | ConvertTo-Json -Compress))))
    $dart = if ($Probe) { "$PSScriptRoot/probe.dart" } else { "$plugin/example/lib/main.dart" }
    Copy-Item -LiteralPath $dart -Destination fl/lib/main.dart
    $activity = "$fl/app/src/main/kotlin/dev/skomlach/qa/biocheck/MainActivity.kt"
    Update-Template $activity @{ 'FlutterActivity' = 'FlutterFragmentActivity' }
    Update-Template "$fl/app/build.gradle.kts" @{
        'compileSdk = flutter.compileSdkVersion' = 'compileSdk { version = release(36) { minorApiLevel = 1 } }'
        'ndkVersion = flutter.ndkVersion' = 'ndkVersion = "28.2.13676358"'
    }
    $props = Get-Content "$fl/gradle.properties" | Where-Object { $_ -notmatch '^android\.(newDsl|builtInKotlin)=' }
    Set-Content "$fl/gradle.properties" $props
    Add-Content "$fl/gradle.properties" $settings
    Add-Content "$fl/build.gradle.kts" "apply(from = file(`"$root/app/src/mobile/repositories.gradle`"))"
    if ($VendorSdks) {
        Add-Content "$fl/app/build.gradle.kts" '
apply(from = rootProject.file(providers.gradleProperty("advancedBiometricRoot").get() + "/bindings/android/providers.gradle"))'
    }
    $template = npm pack @react-native-community/template@0.82.1 --ignore-scripts --silent --prefer-offline
    tar -xf $template package/template
    $app = "$dest/package/template"
    $rn = "$app/android"
    $package = npm pack "$root/bindings/react-native" --ignore-scripts --silent
    $manifest = Get-Content "$app/package.json" -Raw | ConvertFrom-Json -AsHashtable
    $manifest.dependencies['react-native-advanced-biometric-prompt'] = "file:../../$package"
    Set-Content "$app/package.json" ($manifest | ConvertTo-Json -Depth 20)
    $tsx = if ($Probe) { "$PSScriptRoot/Probe.tsx" } else { "$root/bindings/react-native/example/App.tsx" }
    Copy-Item -LiteralPath $tsx -Destination "$app/App.tsx"
    Update-Template "$rn/build.gradle" @{
        '27.1.12297006' = '27.2.12479018'
        '2.1.20' = '2.3.21'
        'com.android.tools.build:gradle"' = 'com.android.tools.build:gradle:8.13.2"'
        'org.jetbrains.kotlin:kotlin-gradle-plugin"' = 'org.jetbrains.kotlin:kotlin-gradle-plugin:2.3.21"'
    }
    Update-Template "$rn/app/build.gradle" @{
        'applicationId "com.helloworld"' = 'applicationId "dev.skomlach.qa.biocheckrn"'
        'compileSdk rootProject.ext.compileSdkVersion' = 'compileSdk { version = release(36) { it.minorApiLevel = 1 } }'
    }
    Update-Template "$rn/app/src/main/java/com/helloworld/MainApplication.kt" @{
        'context = applicationContext,' = 'context = applicationContext, useDevSupport = false,'
    }
    Add-Content "$rn/gradle.properties" $settings
    Add-Content "$rn/build.gradle" "apply from: '$root/app/src/mobile/repositories.gradle'"
    Add-Content "$rn/app/build.gradle" "`nandroid.buildTypes.release.minifyEnabled = true"
    if ($VendorSdks) {
        Add-Content "$rn/app/build.gradle" '
apply from: rootProject.file(providers.gradleProperty("advancedBiometricRoot").get() + "/bindings/android/providers.gradle")'
    }
    New-Item -ItemType Directory -Path "$rn/app/src/main/assets" -Force | Out-Null
    if ($Probe) {
        $probeBody = Get-Content "$PSScriptRoot/ProviderProbe.kt.txt" -Raw
        Add-Content $activity ("{`n" + $probeBody + "`n}")
        Update-Template "$rn/app/src/main/java/com/helloworld/MainActivity.kt" @{
            'class MainActivity : ReactActivity() {' = "class MainActivity : ReactActivity() {`n$probeBody"
        }
    }
} finally {
    Pop-Location
}
