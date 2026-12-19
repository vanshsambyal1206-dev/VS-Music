<#
VS Music — one-command upstream sync.

Brings this fork up to the newest Mochy Music release, keeps the VS branding,
rebuilds the signed arm64 profileable APK and installs it over the app on the
phone (app data, library and settings survive because the package id and
signing key never change).

The phone's real VS Music is the "profileable" build type, not the plain
release one: com.mochyy.mochymusic.profileable.  Installing anywhere else
updates a different app and leaves VS untouched, so the package id is checked
against the built APK's manifest before anything is pushed to the phone.

The installable build is the one CI publishes: the workflow stamps
versionCode = 83 x 100000 + run number, which is always far above a local
build's bare 83.  A local build is for verification only, so when the phone
already runs a newer CI build the script skips the install and points you at
Settings > Update instead of failing on a downgrade.

    powershell -ExecutionPolicy Bypass -File tools/vs-sync.ps1            # full run
    powershell -ExecutionPolicy Bypass -File tools/vs-sync.ps1 -Check     # what is new?
    powershell -ExecutionPolicy Bypass -File tools/vs-sync.ps1 -NoInstall # build only
    powershell -ExecutionPolicy Bypass -File tools/vs-sync.ps1 -Push      # also push main

How it stays repeatable
-----------------------
tools/vs-delta.patch holds everything VS changes on top of the upstream tag
(branding, app id, store-off switch, update-sheet gating).  On the next
release the conflicted files are reset to upstream and that patch is
re-applied with a 3-way merge, so VS never hand-resolves the same conflict
twice.  tools/vs-brand.ps1 then re-runs the string branding as a safety net
and is idempotent.

After a successful sync the script refreshes vs-delta.patch against the tag
it just merged, so the next run starts from the new baseline.
#>
param(
    [switch]$Check,
    [switch]$NoInstall,
    [switch]$NoBuild,
    [switch]$Push,
    [string]$Tag
)

$ErrorActionPreference = 'Stop'
$Repo = Split-Path -Parent $PSScriptRoot
Set-Location $Repo

$BaseId       = 'com.mochyy.mochymusic'
$ExpectedId   = 'com.mochyy.mochymusic.profileable'
$ExpectedCert = 'A486F8535A6FAFEE0BDE7C64972E77231711BE0F3573AA4DAEEA529A80CE7DE3'
$Variant      = 'arm64FossProfileable'
$ApkPath      = 'app/build/outputs/apk/arm64Foss/profileable/app-arm64-foss-profileable.apk'
$Patch        = Join-Path $PSScriptRoot 'vs-delta.patch'
$BrandScript  = Join-Path $PSScriptRoot 'vs-brand.ps1'

function Step([string]$m) { Write-Host ''; Write-Host "== $m" -ForegroundColor Cyan }
function Ok([string]$m)   { Write-Host "   $m" -ForegroundColor Green }
function Warn([string]$m) { Write-Host "   $m" -ForegroundColor Yellow }
function Fail([string]$m) { Write-Host "   $m" -ForegroundColor Red; exit 1 }

function GradleValue([string]$name) {
    $m = Select-String -Path 'app/build.gradle.kts' -Pattern ("{0}\s*=\s*`"([^`"]+)`"" -f [regex]::Escape($name))
    if ($m) { return $m.Matches[0].Groups[1].Value }
    $m = Select-String -Path 'app/build.gradle.kts' -Pattern ("{0}\s*=\s*([^\s/]+)" -f [regex]::Escape($name))
    if ($m) { return $m.Matches[0].Groups[1].Value }
    return $null
}

# ---------------------------------------------------------------- preflight
if (Test-Path (Join-Path $Repo '.git/MERGE_HEAD')) {
    Fail 'A merge is already in progress. Finish it (git commit) or abort it (git merge --abort) first.'
}

$dirty = @(git status --porcelain)
if ($dirty.Count -gt 0 -and -not $Check) {
    Warn 'Working tree has uncommitted changes:'
    $dirty | Select-Object -First 10 | ForEach-Object { Write-Host "     $_" }
    Fail 'Commit or stash them first, then run again.'
}

# ------------------------------------------------------------------- fetch
Step 'Fetching upstream'
$remotes = @(git remote)
if ($remotes -notcontains 'upstream') {
    Fail 'No "upstream" remote. Add it: git remote add upstream https://github.com/realidkroo/Mochy-Music.git'
}
git fetch upstream --tags --prune
if ($LASTEXITCODE -ne 0) { Fail 'git fetch failed. Check the upstream remote.' }
Ok 'upstream fetched'

if (-not $Tag) {
    $tags = @(git tag -l 'mochy-*' '--sort=-v:refname')
    if ($tags.Count -eq 0) { Fail 'No mochy-* tags found after fetch.' }
    $Tag = $tags[0]
}
Ok "target tag: $Tag"

$current = GradleValue 'versionName'
$code    = GradleValue 'versionCode'
Ok "current tree: $current (code $code)"

git merge-base --is-ancestor $Tag HEAD 2>$null
$merged = ($LASTEXITCODE -eq 0)

if ($merged) {
    Ok "already contains $Tag — nothing to merge."
    if ($Check) { exit 0 }
} elseif ($Check) {
    $behind = git rev-list --count "HEAD..$Tag"
    $ahead  = git rev-list --count "$Tag..HEAD"
    Warn "would merge ${Tag}: $behind upstream commit(s), $ahead local commit(s)"
    if (Test-Path $Patch) { Ok 'vs-delta.patch present — conflicts can be re-applied automatically.' }
    else { Warn 'no vs-delta.patch — only the string branding pass can be automated.' }
    exit 0
} else {
    # --------------------------------------------------------------- merge
    Step "Merging $Tag"
    git merge --no-commit --no-ff $Tag
    if (-not (Test-Path (Join-Path $Repo '.git/MERGE_HEAD'))) {
        Fail 'git merge did not start (see the message above). Nothing was changed.'
    }
    $conflicts = @(git diff --name-only --diff-filter=U)
    if ($conflicts.Count -gt 0) {
        Warn "$($conflicts.Count) conflicted file(s) — taking upstream whole-file:"
        $conflicts | ForEach-Object { Write-Host "     $_" }
        $takeArgs = @('checkout', $Tag, '--') + $conflicts
        & git @takeArgs
        if ($LASTEXITCODE -ne 0) { Fail 'Could not take upstream copies of the conflicted files.' }

        if (Test-Path $Patch) {
            Step 'Re-applying the VS delta to those files'
            $applyArgs = @('apply', '--3way', $Patch)
            foreach ($c in $conflicts) { $applyArgs += "--include=$c" }
            & git @applyArgs
            if ($LASTEXITCODE -ne 0) {
                Fail 'VS delta did not apply cleanly. Fix the files above, then: git add -A; git commit'
            }
            Ok 'VS delta re-applied'
        } else {
            Warn 'No vs-delta.patch yet: upstream won over the conflicted files.'
            Warn 'Review the diff before committing; run once with -NoBuild to inspect.'
        }
    } else {
        Ok 'merged without conflicts'
    }
}

# ---------------------------------------------------------------- branding
Step 'Branding pass (display strings only)'
& powershell -NoProfile -ExecutionPolicy Bypass -File $BrandScript
if ($LASTEXITCODE -ne 0) { Fail 'Branding pass reported work left (or failed).' }

# ------------------------------------------------------------------ guards
Step 'Guards'
$gradleText = Get-Content 'app/build.gradle.kts' -Raw
if ($gradleText -notmatch ('applicationId\s*=\s*"' + [regex]::Escape($BaseId) + '"')) {
    Fail "applicationId drifted from $BaseId — installing would orphan the app's data."
}
if ($gradleText -notmatch 'applicationIdSuffix\s*=\s*"\.profileable"') {
    Fail 'The profileable build type no longer has applicationIdSuffix ".profileable" — the phone install would change identity.'
}
Ok "applicationId is $BaseId (profileable -> $ExpectedId)"

$markers = @(git grep -n -E '^(<<<<<<<|>>>>>>>)' -- '*.kt' '*.kts' '*.xml' 2>$null)
if ($markers.Count -gt 0) {
    $markers | ForEach-Object { Write-Host "     $_" }
    Fail 'Conflict markers are still in the source.'
}
Ok 'no conflict markers'

$newCode = GradleValue 'versionCode'
if ($code -and $newCode -and [int]$newCode -le [int]$code -and $merged -eq $false) {
    Warn "new versionCode ($newCode) is not higher than the old one ($code)."
}

# ------------------------------------------------------------------ commit
if (-not $merged) {
    Step 'Committing the merge'
    git add -A
    if ($LASTEXITCODE -ne 0) { Fail 'git add failed.' }
    git commit --no-edit
    if ($LASTEXITCODE -ne 0) { Fail 'git commit failed.' }
    Ok 'merge committed locally (not pushed)'
}

# ------------------------------------------------------- refresh delta patch
if (-not $merged) {
    Step 'Refreshing tools/vs-delta.patch'
    git diff --binary --output=$Patch $Tag HEAD -- . ':(exclude)app/src/main/res/values/**' ':(exclude)tools/**'
    if ($LASTEXITCODE -ne 0) { Fail 'Could not write vs-delta.patch.' }
    git add tools/vs-delta.patch
    git commit -m "tools: refresh VS delta against $Tag"
    if ($LASTEXITCODE -ne 0) { Fail 'Could not commit the refreshed delta patch.' }
    Ok 'delta patch now starts from ' + $Tag
}

# ------------------------------------------------------------------- build
$apk = $ApkPath
if (-not $NoBuild) {
    Step "Building $Variant"
    .\gradlew.bat (":app:assemble$Variant") --console=plain
    if ($LASTEXITCODE -ne 0) { Fail 'Gradle build failed.' }
    if (-not (Test-Path $apk)) { Fail "APK not found at $apk" }
    Ok 'APK built'

    Step 'Checking the APK identity'
    $bt = Get-ChildItem (Join-Path $env:LOCALAPPDATA 'Android\Sdk\build-tools') -Directory -ErrorAction SilentlyContinue |
        Sort-Object { [version]($_.Name -replace '[^0-9\.].*$', '') } -ErrorAction SilentlyContinue |
        Select-Object -Last 1
    $aapt = if ($bt) { Join-Path $bt.FullName 'aapt2.exe' } else { $null }
    if (-not $aapt -or -not (Test-Path $aapt)) {
        Warn 'aapt2 not found — skipping the manifest package check.'
    } else {
        $badging = (& $aapt dump badging $apk 2>&1) -join "`n"
        if ($badging -notmatch ('package: name=''' + [regex]::Escape($ExpectedId) + '''')) {
            $actual = if ($badging -match "package: name='([^']+)'") { $matches[1] } else { 'unknown' }
            Fail "APK package is $actual, not $ExpectedId. Installing it would update the wrong app."
        }
        Ok "APK package is $ExpectedId"
    }

    Step 'Checking the signing key'
    $keytool = (Get-Command keytool -ErrorAction SilentlyContinue).Source
    if (-not $keytool -and $env:JAVA_HOME) {
        $cand = Join-Path $env:JAVA_HOME 'bin\keytool.exe'
        if (Test-Path $cand) { $keytool = $cand }
    }
    if (-not $keytool) { Fail 'keytool not found. Set JAVA_HOME or add the JDK bin folder to PATH.' }
    $kt = (& $keytool -printcert -jarfile $apk) -join "`n"
    if ($kt -notmatch 'SHA256:\s*([0-9A-Fa-f:]+)') { Fail 'Could not read the APK certificate.' }
    $digest = $matches[1].Replace(':', '').ToUpper()
    if ($digest -ne $ExpectedCert) {
        Fail "APK is signed with $digest, not the installed app's key ($ExpectedCert). 'adb install -r' would fail."
    }
    Ok ("signature matches the installed app (" + $digest.Substring(0, 16) + '...)')

    $version = GradleValue 'versionName'
    $semver  = ($version -split '\s+')[0] -replace '[^0-9A-Za-z\.\-]', ''
    $archiveDir = Join-Path (Split-Path -Parent $Repo) 'APKs'
    if (-not (Test-Path $archiveDir)) { New-Item -ItemType Directory -Path $archiveDir -Force | Out-Null }
    $archive = Join-Path $archiveDir ("VS-Music-{0}-arm64-profileable.apk" -f $semver)
    Copy-Item $apk $archive -Force
    Ok "archived: $archive"
}

# ----------------------------------------------------------------- install
if (-not $NoInstall -and -not $NoBuild) {
    $adb = Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'
    if (-not (Test-Path $adb)) {
        $adb = (Get-Command adb -ErrorAction SilentlyContinue).Source
    }
    if (-not $adb) { Warn 'adb not found — skipping install.' }
    else {
        $devices = @(& $adb devices | Select-String 'device$')
        if ($devices.Count -eq 0) { Warn 'No phone connected — skipping install.' }
        else {
            $present = @(& $adb shell pm list packages $ExpectedId | Select-String ([regex]::Escape('package:' + $ExpectedId) + '$'))
            if ($present.Count -eq 0) {
                Fail "$ExpectedId is not installed on the phone. Refusing to install a brand-new app by accident."
            }

            # CI stamps versionCode = 83 x 100000 + run number, so a local build sits far below
            # what the phone already runs. Android refuses that as a downgrade - not an error,
            # just the wrong install path: the installable APK is the one CI publishes.
            $apkCode = if ($badging -match "versionCode='(\d+)'") { [int]$matches[1] } else { $null }
            $dumpsys = (& $adb shell dumpsys package $ExpectedId) -join "`n"
            $installedCode = if ($dumpsys -match 'versionCode=(\d+)') { [int]$matches[1] } else { $null }
            if ($apkCode -and $installedCode -and $apkCode -le $installedCode) {
                Warn "phone already runs build#$installedCode; this local build is #$apkCode (CI stamps the installable one)."
                Warn 'Skipping the install. After pushing, update in VS Music > Settings > Update.'
            } else {
                Step "Installing over $ExpectedId"
                & $adb install -r $apk
                if ($LASTEXITCODE -ne 0) { Fail 'adb install failed. Unlock the phone and check the USB prompt.' }
                $installed = (& $adb shell dumpsys package $ExpectedId | Select-String 'versionName|versionCode') -join ' '
                Ok "installed: $installed"
                & $adb shell monkey -p $ExpectedId -c android.intent.category.LAUNCHER 1 | Out-Null
                Ok 'launched'
            }
        }
    }
}

# -------------------------------------------------------------------- push
if ($Push) {
    Step 'Pushing to origin'
    git push origin main
    if ($LASTEXITCODE -ne 0) { Fail 'git push failed.' }
    Ok 'pushed'
}

Step 'Done'
Ok "VS Music is on $Tag"
if (-not $NoBuild) { Ok "APK: $apk" }
