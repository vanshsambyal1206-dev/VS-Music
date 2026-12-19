<#
VS Music — branding pass for app/src/main/res/values/*.xml

Rewrites user-facing "Mochy"/"mochy" to "VS Music" in the default English strings,
while leaving alone anything that is a real name, path or token:

  * the upstream project and its author  (Mochy Music, mochy-music, mochydh)
  * the Discord community                (Mochy's Bar)
  * Mochy's real servers                 (mochy.fun, "Mochy's server", the socials and
                                          listen 2gather strings that name them)
  * on-disk folder names                 (Mochy Backups, Music/Mochy, mochy-preserve, "a Mochy folder")
  * module file formats                  (.mochypck, mochyymodule, mochy://)
  * credit strings                       (wrapped_special_thanks, visit_mochy)

Run it after every upstream merge, then read `git diff` before building.
It is idempotent: a second run changes nothing.

  powershell -ExecutionPolicy Bypass -File tools/vs-brand.ps1
  powershell -ExecutionPolicy Bypass -File tools/vs-brand.ps1 -Check   # report only, exit 1 if work remains
#>
param(
    [string]$Repo = (Split-Path -Parent $PSScriptRoot),
    [switch]$Check
)

$ErrorActionPreference = 'Stop'
$valuesDir = Join-Path $Repo 'app/src/main/res/values'
if (-not (Test-Path $valuesDir)) { throw "No values folder at $valuesDir" }

# substrings that must survive untouched, matched case-insensitively
$protect = @(
    'Mochy Music',
    'mochy-music',
    "Mochy's Bar",
    "Mochy\'s Bar",
    ('Mochy' + [char]0x2019 + 's Bar'),
    'Mochy Backups',
    'Music/Mochy',
    'mochy-preserve',
    'mochy.fun',
    'mochydh',
    'mochyymodule',
    '.mochypck',
    'mochy://',
    'Mochy folder',
    "mochy's discord",
    "mochy\'s discord"
)

# strings whose whole value is credit or a link back upstream
$skipNames = @(
    'wrapped_special_thanks',
    'visit_mochy',
    'developer_name'
)

# socials / listen 2gather talk about Mochy's own server and Discord, which really exist and
# really do block unofficial builds. Renaming them to "VS Music's server" would claim a server
# this fork does not run, so they keep the upstream name, like "Mochy's Bar" does.
$skipNames += @(
    'socials_connecting',
    'socials_offline',
    'socials_server_failed',
    'socials_fork_title',
    'socials_unofficial',
    'social_follow',
    'social_delete_body',
    'playlist_stop_failed',
    'together_footer',
    'together_not_member',
    'together_official_only_short',
    'together_unofficial_app',
    'together_signed_out'
)

# added upstream in 10.3.2: user search talks to Mochy Socials (mochy.fun), and the playlist
# share links are mochy.fun/playlist/<id>. Same rule as above - the names are real infrastructure.
$skipNames += @(
    'search_category_users',
    'search_users_empty',
    'search_users_min_chars',
    'search_users_sign_in',
    'copy_mochy_playlist_link',
    'mochy_playlist_link_copied',
    'playlist_share_link_failed',
    'playlist_sharing_link'
)

# strings whose wording is not a plain rename
$special = @{
    'mochy_music_version' = 'VS Music version %1$s'
    'mochy_music_title'   = 'VS Music'
}

$wordPattern = [regex]'(?i)\bmochy\b'

# display brands written as one camel-case word, which \bmochy\b cannot reach
$phrases = @(
    @{ From = 'mochyEqualizer'; To = 'VS Music Equalizer' }
)

function Convert-Text([string]$text, [string]$name) {
    if ($name -and $skipNames -contains $name) { return $text }
    if ($name -and $special.ContainsKey($name)) { return $special[$name] }

    # park protected substrings behind placeholders no word boundary can touch
    $stash = @{}
    $i = 0
    foreach ($p in $protect) {
        $needle = [regex]::Escape($p)
        if ($text -match "(?i)$needle") {
            $key = [char](0xE000 + $i)
            $text = [regex]::Replace($text, "(?i)$needle", { param($m) $stash[$key] = $m.Value; $key }.GetNewClosure())
            $i++
        }
    }

    $text = $wordPattern.Replace($text, 'VS Music')

    foreach ($p in $phrases) {
        if ($text -match "(?i)$([regex]::Escape($p.From))") {
            $text = [regex]::Replace($text, "(?i)$([regex]::Escape($p.From))", $p.To)
        }
    }

    foreach ($k in $stash.Keys) { $text = $text.Replace([string]$k, $stash[$k]) }
    return $text
}

$changed = New-Object System.Collections.Generic.List[string]
$utf8 = New-Object System.Text.UTF8Encoding($false)

foreach ($file in Get-ChildItem $valuesDir -Filter *.xml) {
    $raw = [System.IO.File]::ReadAllText($file.FullName)

    $new = [regex]::Replace($raw, '(?s)(<string\s+name="([^"]+)"[^>]*>)(.*?)(</string>)', {
            param($m)
            $value = Convert-Text $m.Groups[3].Value $m.Groups[2].Value
            if ($value -ne $m.Groups[3].Value) { $script:changed.Add(("{0} :: {1}" -f $file.Name, $m.Groups[2].Value)) }
            $m.Groups[1].Value + $value + $m.Groups[4].Value
        })

    # <item> rows inside <string-array>, no name to skip on
    $new = [regex]::Replace($new, '(?s)(<item>)(.*?)(</item>)', {
            param($m)
            $value = Convert-Text $m.Groups[2].Value $null
            if ($value -ne $m.Groups[2].Value) { $script:changed.Add(("{0} :: <item>" -f $file.Name)) }
            $m.Groups[1].Value + $value + $m.Groups[3].Value
        })

    if ($new -ne $raw) {
        if (-not $Check) { [System.IO.File]::WriteAllText($file.FullName, $new, $utf8) }
    }
}

if ($changed.Count -eq 0) {
    Write-Output 'Branding: already clean.'
    exit 0
}

Write-Output ("Branding: {0} string(s) {1}" -f $changed.Count, $(if ($Check) { 'still need VS Music' } else { 'renamed' }))
$changed | Sort-Object -Unique | ForEach-Object { Write-Output ("  " + $_) }
if ($Check) { exit 1 }
