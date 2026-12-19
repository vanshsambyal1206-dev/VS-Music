# Merging an upstream update (VS Music)

Every upstream release is a tag named `mochy-<version>`. This is the whole procedure for taking one,
keeping VS branding, and getting it onto the phone.

Two ways: **one command** (does everything, commits automatically) or **step by step** (you read the
diff before anything is committed).

---

## One command

```powershell
cd C:\Users\vansh\OneDrive\Desktop\VS\VS-Music

# 1. what is new? (read-only, fetches tags)
powershell -ExecutionPolicy Bypass -File tools\vs-sync.ps1 -Check

# 2. merge + brand + verify + push
powershell -ExecutionPolicy Bypass -File tools\vs-sync.ps1 -NoInstall -Push
```

Then on the phone: **VS Music → Settings → Update**.

`-NoInstall` matters: a local build carries bare `versionCode 83`, while the phone runs a CI build
(`83 × 100000 + run`, ≈ 8.3 million). Android refuses the local one as a downgrade — the installable
APK is always the one CI publishes. The script now detects that case and skips the install instead
of failing.

What the script does, in order:

1. Refuses to run if a merge is already in progress or the tree is dirty.
2. `git fetch upstream --tags`, picks the newest `mochy-*` tag.
3. `git merge --no-commit --no-ff <tag>`.
4. For each conflicted file: takes upstream's whole file, then re-applies `tools/vs-delta.patch`
   to it with `git apply --3way` — so VS's changes come back without re-resolving them by hand.
5. Runs `tools/vs-brand.ps1` (string branding, idempotent).
6. Guards: `applicationId` + `.profileable` suffix unchanged, no conflict markers.
7. Commits the merge, regenerates `tools/vs-delta.patch` against the new tag, commits that.
8. Builds `arm64FossProfileable`, checks the APK's package id and signing cert, archives it to
   `..\APKs\`.
9. With `-Push`: `git push origin main` → CI stamps the version and publishes the release.

It **commits automatically**. If you want to inspect before committing, use the manual path.

---

## Manual runbook

### 0. Preflight

```powershell
cd C:\Users\vansh\OneDrive\Desktop\VS\VS-Music
git status                                  # must be clean — commit or stash first
git switch -c merge/mochy-10.4.0            # optional safety branch, delete later
```

### 1. Fetch and choose the tag

```powershell
git fetch upstream --tags --prune
git tag -l 'mochy-*' --sort=-v:refname | Select-Object -First 3
$TAG = 'mochy-10.4.0'                       # newest one from the list
git log --oneline "HEAD..$TAG"              # what is actually coming in
```

### 2. Merge without committing

```powershell
git merge --no-commit --no-ff $TAG
git diff --name-only --diff-filter=U        # conflicted files
```

No output → no conflicts, skip to step 4.

### 3. Resolve each conflict: upstream file + VS delta

```powershell
git checkout $TAG -- <file>
git apply --3way tools/vs-delta.patch --include=<file>
git add <file>
```

- A clean apply is already staged (`--3way` implies `--index`).
- If it prints *"patch does not apply"*, it left `<<<<<<<` markers in that file: open it, keep the
  VS intent (both sides are shown), then `git add <file>`.
- Never edit `vs-delta.patch` by hand — it is regenerated in step 5.

Repeat per file. Check nothing is left unresolved:

```powershell
git diff --diff-filter=U                    # must be empty
```

### 4. Branding pass + the files that always need a human

```powershell
powershell -ExecutionPolicy Bypass -File tools\vs-brand.ps1            # -Check to preview only
git grep -n -E '^(<<<<<<<|>>>>>>>)' -- '*.kt' '*.kts' '*.xml'          # must print nothing
git grep -n 'com\.mochy\.' -- '*.kt' '*.kts' '*.xml'                   # single-y leak — must print nothing
```

Then eyeball these, because upstream keeps touching them:

| File | Must stay |
|---|---|
| `app/src/main/res/values/settings_language.xml` | if upstream changed `playback_run_in_background`, keep the fork wording: "Some phones stop the music when you swipe VS Music away…" |
| `app/src/main/res/xml/shortcuts.xml` | `targetPackage` = `com.mochyy.mochymusic` (upstream uses one `y`) |
| `.github/workflows/release.yml` | the fork's rolling single-APK `VS build`, not upstream's tag-triggered matrix build |
| `app/build.gradle.kts` | `applicationId = "com.mochyy.mochymusic"`, `.profileable` suffix intact; `versionCode`/`versionName` bumped by upstream |
| `app/src/main/res/values/social_strings.xml` | Mochy's real server/Discord names stay as-is (the brand script protects them on purpose) |

Compile check before committing:

```powershell
.\gradlew.bat :app:compileArm64FossDebugKotlin
```

### 5. Commit and refresh the delta patch

```powershell
git commit --no-edit

git diff --binary --output=tools/vs-delta.patch $TAG HEAD -- . ':(exclude)app/src/main/res/values/**' ':(exclude)tools/**'
git add tools/vs-delta.patch
git commit -m "tools: refresh VS delta against $TAG"
```

Why the exclusions: `values/**` strings are owned by `vs-brand.ps1`, and `tools/**` is excluded so
the patch never contains itself. Everything else — app id, branding in Kotlin, updater, CI, manifest,
shortcuts — is carried by the patch.

### 6. Publish

```powershell
git push origin main
```

CI **VS build** runs ~7–9 min, stamps `versionCode = 83 × 100000 + run_number`, verifies package and
certificate, and replaces release `latest` with a single `VS-Music-arm64.apk`. Phone: Settings → Update.

---

## Rules that keep it painless

- **Only `main` builds.** Never merge from or push `fix/portrait-cold-start`.
- **The patch is the memory of every VS change.** If a conflict keeps coming back, it means the fix
  was never captured in the patch — resolve it once, refresh the patch (step 5), and it won't recur.
- **Don't "fix" the protected names.** `mochy.fun`, `Mochy's Bar`, the socials/Listen 2gather strings
  describe Mochy's real infrastructure. Renaming them to "VS Music's server" would be a false claim.
- **Rollback is free before push:** `git merge --abort` while merging, `git reset --hard HEAD~1` after
  the merge commit. Nothing leaves the machine until `git push`.

## If it breaks

| Symptom | Fix |
|---|---|
| `git apply` leaves conflict markers | resolve by hand, `git add <file>`, continue |
| `A merge is already in progress` | finish it (`git add -A; git commit`) or `git merge --abort` |
| Script says "VS delta did not apply cleanly" | the merge is still in progress with markers — fix, `git add -A; git commit`, then re-run with `-NoBuild` |
| CI red on `VS build` | run `:app:compileArm64FossDebugKotlin` locally first; fix and push again |
| `adb install` refuses (downgrade) | expected for local builds — install the CI release instead |
| Phone shows no update | release `latest` must have a higher `build#`; Settings → Update re-checks |
