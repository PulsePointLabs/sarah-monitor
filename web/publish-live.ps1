# Publishes web/live/index.html to the repo's gh-pages branch (GitHub Pages serves it at
# https://pulsepointlabs.github.io/Sarah-Monitor/live/). Needs the gh CLI signed in with push rights.
# The page holds no secrets: it only reads the public, read-only /live node of the Realtime Database.
$ErrorActionPreference = 'Stop'
$repo = 'PulsePointLabs/Sarah-Monitor'
$html = [IO.File]::ReadAllText((Join-Path $PSScriptRoot 'live\index.html'))
$b64 = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($html))
$tmp = New-TemporaryFile
@{ content = $b64; encoding = 'base64' } | ConvertTo-Json -Compress | Set-Content -NoNewline $tmp
$blob = (gh api "repos/$repo/git/blobs" --input $tmp | ConvertFrom-Json).sha
$tree = @{ tree = @(
    @{ path = 'live/index.html'; mode = '100644'; type = 'blob'; sha = $blob },
    @{ path = '.nojekyll'; mode = '100644'; type = 'blob'; content = '' }
) }
$tree | ConvertTo-Json -Depth 5 -Compress | Set-Content -NoNewline $tmp
$treeSha = (gh api "repos/$repo/git/trees" --input $tmp | ConvertFrom-Json).sha
$parent = $null
try { $parent = (gh api "repos/$repo/git/ref/heads/gh-pages" 2>$null | ConvertFrom-Json).object.sha } catch {}
$commit = @{ message = 'Live page'; tree = $treeSha }
if ($parent) { $commit.parents = @($parent) }
$commit | ConvertTo-Json -Compress | Set-Content -NoNewline $tmp
$commitSha = (gh api "repos/$repo/git/commits" --input $tmp | ConvertFrom-Json).sha
if ($parent) { gh api -X PATCH "repos/$repo/git/refs/heads/gh-pages" -f sha=$commitSha -F force=true | Out-Null }
else { gh api "repos/$repo/git/refs" -f ref=refs/heads/gh-pages -f sha=$commitSha | Out-Null }
Remove-Item $tmp
# Turn Pages on the first time (no-op error afterwards).
try { gh api "repos/$repo/pages" -X POST -f 'source[branch]=gh-pages' -f 'source[path]=/' 2>$null | Out-Null } catch {}
"Published $commitSha"
