[CmdletBinding()]
param(
    [Parameter(Mandatory)] [string] $Deming,
    [Parameter(Mandatory)] [string] $Vitruvius,
    [Parameter(Mandatory)] [string] $Liskov,
    [Parameter(Mandatory)] [string] $FabricApi,
    [Parameter(Mandatory)] [string] $Malilib,
    [Parameter(Mandatory)] [string] $Litematica,
    [ValidateSet('Local', 'Share')] [string] $Suite = 'Local',
    [ValidateRange(1, 2000)] [int] $Limit = 2000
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
$mods = @($api, $liskovMod, (LocalMod $Vitruvius), (LocalMod $Malilib), (LocalMod $Litematica))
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
    $game + @{
        id = $Id
        account = @{ offline = @{ username = $Id } }
        mods = $mods
        ram_mb = 3072
        game_dir = $dir.FullName
        jvm_args = @("-Dvitruvius.uitest=$Role", "-Dvitruvius.uitest.limit=$Limit")
        test_rule = @{ log_pattern = @{ success_regex = $SuccessPattern; failure_regex = $failure } }
    }
}

if ($Suite -eq 'Local') {
    $job = @{
        name = 'vitruvius-ui-local'
        timeout_secs = 2400
        instances = @((Client 'VitUiLocal' 'local' "VITUI PASS local $Limit/$Limit"))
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

$spec = Join-Path $run.FullName 'job.json'
[IO.File]::WriteAllText($spec, ($job | ConvertTo-Json -Depth 10))
Write-Host "UI test profiles and client logs are in $($run.FullName)"
$result = & (Resolve-Path -LiteralPath $Deming).Path run submit --json $spec
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
$manifest = ($result -join "`n") | ConvertFrom-Json
Write-Host "Deming run $($manifest.run_id) $($manifest.status)"
$manifest.instances | Format-Table instance_id, state, reason -Wrap
if ($manifest.status -ne 'passed') { exit 1 }
