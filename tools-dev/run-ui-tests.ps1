[CmdletBinding()]
param(
    [Parameter(Mandatory)] [string] $Deming,
    [Parameter(Mandatory)] [string] $Vitruvius,
    [Parameter(Mandatory)] [string] $Liskov,
    [Parameter(Mandatory)] [string] $FabricApi,
    [string] $Malilib,
    [string] $Litematica,
    [ValidateSet('Standalone', 'Compatibility')] [string] $Profile = 'Standalone',
    [ValidateSet('Local', 'Share', 'Workspaces', 'Advanced', 'Recovery', 'Splines')] [string] $Suite = 'Local',
    [ValidateRange(1, 2000)] [int] $Limit = 2000,
    [switch] $Screenshots,
    [ValidateSet('default', 'opengl', 'vulkan')] [string] $Backend = 'default',
    [ValidateRange(0, 7680)] [int] $Width = 0,
    [ValidateRange(0, 4320)] [int] $Height = 0,
    [ValidateRange(0.5, 4)] [double] $UiScale = 1
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$run = New-Item -ItemType Directory -Force (Join-Path $root "tmp/ui-tests/$([guid]::NewGuid().ToString('N'))")
$settings = ConvertFrom-StringData ((Get-Content (Join-Path $root 'gradle.properties') | Where-Object { $_ -match '^\w+_version=' }) -join "`n")

function LocalMod([string] $Path) {
    @{ local_path = (Resolve-Path -LiteralPath $Path).Path }
}

$api = LocalMod $FabricApi
$liskovMod = LocalMod $Liskov
$mods = @($api, $liskovMod, (LocalMod $Vitruvius))
if ($Profile -eq 'Compatibility') {
    if (!$Malilib -or !$Litematica) { throw 'Compatibility requires both -Malilib and -Litematica.' }
    $mods += @((LocalMod $Malilib), (LocalMod $Litematica))
} elseif ($Malilib -or $Litematica) {
    throw 'Select -Profile Compatibility when providing optional mods.'
}
$game = @{
    mc_version = $settings.minecraft_version
    loader = 'fabric'
    loader_version = $settings.loader_version
}
$failure = 'VITUI FAIL|Mixin apply failed|InjectionError|ImGui host disabled|NoClassDefFoundError|Incompatible mods|editor UI failed|editor UI disabled'

function Client([string] $Id, [string] $Role, [string] $SuccessPattern) {
    $dir = New-Item -ItemType Directory (Join-Path $run.FullName $Id)
    @'
pauseOnLostFocus:false
maxFps:120
enableVsync:false
inactivityFpsLimit:"minimized"
fullscreen:false
renderDistance:3
simulationDistance:5
'@ | Set-Content -Encoding Ascii (Join-Path $dir.FullName 'options.txt')
    if ($Width -gt 0 -and $Height -gt 0) {
        Add-Content -Encoding Ascii (Join-Path $dir.FullName 'options.txt') @("overrideWidth:$Width", "overrideHeight:$Height")
    }
    $arguments = @("-Dvitruvius.uitest=$Role", "-Dvitruvius.uitest.limit=$Limit")
    if ($Screenshots) { $arguments += @('-Dvitruvius.uitest.screenshots=true', '-Djava.awt.headless=false') }
    $liskovRoot = New-Item -ItemType Directory -Force (Join-Path $dir.FullName 'liskov')
    @{ uiScale = $UiScale } | ConvertTo-Json | Set-Content -Encoding Ascii (Join-Path $liskovRoot.FullName 'liskov.json')
    $program = @()
    if ($Backend -ne 'default') { $program += @('--graphicsBackend', $Backend.ToUpperInvariant()) }
    $game + @{
        id = $Id
        account = @{ offline = @{ username = $Id } }
        mods = $mods
        ram_mb = 3072
        game_dir = $dir.FullName
        jvm_args = $arguments
        game_args = $program
        test_rule = @{ log_pattern = @{ success_regex = $SuccessPattern; failure_regex = $failure } }
    }
}

if ($Suite -eq 'Local') {
    $job = @{
        name = 'vitruvius-ui-local'
        timeout_secs = 2400
        instances = @((Client 'VitUiLocal' 'local' "VITUI PASS local $Limit/$Limit"))
    }
} elseif ($Suite -eq 'Workspaces') {
    $job = @{
        name = 'vitruvius-ui-workspaces'
        timeout_secs = 420
        instances = @((Client 'VitUiWorkspaces' 'workspaces' 'VITUI PASS workspaces'))
    }
} elseif ($Suite -eq 'Advanced') {
    $job = @{
        name = 'vitruvius-ui-advanced'
        timeout_secs = 420
        instances = @((Client 'VitUiAdvanced' 'advanced' 'VITUI PASS advanced'))
    }
} elseif ($Suite -eq 'Splines') {
    $job = @{
        name = 'vitruvius-ui-splines'
        timeout_secs = 420
        instances = @((Client 'VitUiSplines' 'splines' 'VITUI PASS splines'))
    }
} elseif ($Suite -eq 'Recovery') {
    $job = @{
        name = 'vitruvius-ui-recovery-write'
        timeout_secs = 300
        instances = @((Client 'VitUiRecovery' 'recoveryWrite' 'VITUI PASS recoveryWrite'))
    }
} else {
    $job = @{
        name = 'vitruvius-ui-share'
        timeout_secs = 600
        instances = @(
            (Client 'VitUiPublisher' 'publish' 'VITUI PASS publish')
            (Client 'VitUiReader' 'receive' 'VITUI PASS receive')
        )
        server = $game + @{
            mods = @($api, $liskovMod)
            online_mode = $false
            auto_connect_clients = $true
            ready_pattern = 'Done \('
            ram_mb = 2048
            server_properties = @{
                'level-type' = 'minecraft:flat'
                'generate-structures' = 'false'
                'spawn-protection' = '0'
                'enforce-secure-profile' = 'false'
                'white-list' = 'false'
                'pause-when-empty-seconds' = '0'
                'view-distance' = '3'
                'simulation-distance' = '3'
                gamemode = 'creative'
            }
        }
    }
}

function Submit-UiRun([hashtable] $Job, [string] $File) {
    $spec = Join-Path $run.FullName $File
    [IO.File]::WriteAllText($spec, ($Job | ConvertTo-Json -Depth 10))
    $result = & (Resolve-Path -LiteralPath $Deming).Path run submit --json $spec
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    $manifest = ($result -join "`n") | ConvertFrom-Json
    Write-Host "Deming run $($manifest.run_id) $($manifest.status)"
    $manifest.instances | Format-Table instance_id, state, reason -Wrap
    if ($manifest.status -ne 'passed') { exit 1 }
}

Write-Host "UI test profiles and client logs are in $($run.FullName)"
Submit-UiRun $job 'job.json'
if ($Suite -eq 'Recovery') {
    $job.name = 'vitruvius-ui-recovery-read'
    $job.instances[0].jvm_args = @('-Dvitruvius.uitest=recoveryRead')
    $job.instances[0].test_rule.log_pattern.success_regex = 'VITUI PASS recoveryRead'
    Submit-UiRun $job 'restart.json'
}
