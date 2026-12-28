# Stylus evidence and trusted typing visits

These are opt-in diagnostics for an independently authenticated owner.
No additional match counted in this study turns into a successful authentication.
Keep the primary route available without gestures or typing. The error rates
are too high for granting access, hard lockouts or automatic session renewal.

## Pen capture

For the same consenting writer, stylus, device, display rotation and signing
surface, take three trusted reference signatures. Use
[Android stylus axes](https://developer.android.com/develop/ui/views/touch-and-input/stylus-input/advanced-stylus-features)
in radians. Feed validated single-pointer contact events in order. For each
DOWN or MOVE, append the entire result of `StylusPoint.fromEvent(event, strokeId)`
once. The batch already includes historical points. Only increment the stroke ID
when a new stroke starts. The host must validate event origin and device,
handle lifts, reject cancellation and discard the entire capture on a missing
batch. Never retain a MotionEvent across dispatch. Drop partial input on
interruption, rotation, focus loss, change of tool or consent withdrawal.

```kotlin
// Worker thread. The host has independently verified ownership and capture integrity.
val profile = StylusSignatureProfile.enroll(trustedSignatures) ?: return usePrimaryRoute()
profile.use {
    val verdict = it.observe(freshSignature) ?: return usePrimaryRoute()
    showAdvisoryResult(verdict, it.sensorRisk)
}
```

Each point retains the original BehaviorPoint. No stored template, prompt
bundle or existing constructor changed. The helper requires reported motion
ranges for pressure, tilt and orientation. Enrollment and observation reject
constant pressure, missing axes, invalid angles and replay. Never invent a
bearing for finger input. A pen that reports a valid vertical orientation
has no meaningful horizontal bearing.

For tilt t from the normal and azimuth a, represent direction as
`(sin(t) cos(a), sin(t) sin(a), cos(t))`. Compare the length of the difference
of these vectors together with the pressure difference in four dimensions.
This handles the wrap at ±π. Sample up to 32 points at equal acquisition
quantiles, align with banded DTW (radius five, widened for unequal lengths)
and take the median cost over three anchors. The exploratory cutoffs are
LOW below 0.12 and ELEVATED at or above 0.24. Neither is a probability.
A recovery suggestion requires an independent dynamic match, low sensor cost
and available motion evidence below ELEVATED. For model-bound signatures
the model retains its veto and no sensor suggestion is produced.

### Signature experiment

The [SVC 2004 files](https://cse.hkust.edu.hk/svc2004/download.html)
are for noncommercial research. The [collection protocol](https://cse.hkust.edu.hk/svc2004/instructions.pdf)
defines pen contact, azimuth, altitude, pressure and recording order.
Interpret Wacom angles as tenths of degrees based on the observed ranges,
convert altitude to tilt and normalize pressure by 1023. These units are
an adapter assumption. Scores compare within-device recordings only.
Use captures 1–3 as anchors, 11–20 for genuine or other-writer probes and
21–40 for practiced imitations. Each trial starts from frozen enrollment.
This is a paired local protocol. The official competition has different rules.

The control is the existing pressure-aware matcher. In the ablation the
same temporal alignment uses only pressure, setting the angular cost to
zero in the offline pipe. All other checks are identical. Both experiments
count a suggested recovery as a hypothetical extra match.

| Data | Enrolled | Baseline FRR | Pressure DTW | Pressure + angles | Random FAR in each arm | Imitation FAR in each arm |
|---|---:|---:|---:|---:|---:|---:|
| Task 2 | 24/40 | 173/236 (73.31%) | 163/236 (69.07%) | 169/236 (71.61%) | 0/9268 | 3/477 (0.63%) |
| Separate sample | 3/5 | 25/30 (83.33%) | 25/30 | 25/30 | 0/120 | 0/57 |

No lost genuine matches and no newly accepted false trials in either
arm. Pressure DTW helped four Task 2 profiles and angles plus pressure
helped two. On these probes each extra orientation requirement can only
increase the joint distance. It suppressed six recoveries without removing
any of the existing false matches. Compare separately with the
[previous switch from no pressure to pressure](RISK.md#does-measured-pen-pressure-help)
which changed the accepted imitations. That change is outside this baseline.

Ineligible genuine/random/imitation trials were 4/92/3 for Task 2 and
0/0/3 for the sample. The sample is a different public archive with 200
recordings and no exact XY duplicates found against the main sets.
Writer independence and a different sensor platform are unconfirmed.
Three enrolled writers cannot establish generalization. A second independent
hardware corpus with all three sensors and skilled imitations remains needed.

## Trusted keyboard visits

Create one opaque token per owner and keyboard context. Keep it in the host
and pass the same object by identity. Avoid account names, activities and
views as tokens. Keep the profile only in memory across visits. Close both
the monitor and the profile at opt-out, account switch, sign-out or device
replacement. The Android input device ID is a local guard and may be reused
after reconnect. The host owns hardware change detection across visits.

```kotlin
val ownerToken = Any()
val trusted = TrustedTypingProfile(ownerToken)

// At BASELINE_READY on each fresh standard ContinuousTypingSession.
// The host supplies a new positive increasing serial and a one-use grant.
val saved = session.saveTrustedVisit(trusted, ownerToken, serial) {
    consumeFreshPrimaryGrantForThisVisit()
}
session.close()
if (!saved) return usePrimaryRoute()

// In a later independently authenticated session, after two or three saves,
// before forwarding any events to a new standard monitor.
if (!monitor.useTrustedProfile(trusted, ownerToken)) return usePrimaryRoute()
```

Authenticate separately for each visit. The synchronous main-thread
callback must consume an already issued, purpose-bound primary grant
without blocking. The library cannot verify a host's assertion. A failed
confirmation spends the serial and the candidate. A partial next window
or held keys prevent a save. The monitor rechecks session, field, consent
environment and keyboard after the callback. Enrollment uses twelve
nonrepeated 50-key windows per visit. It retains only means, risk weights
and replay hashes. Overlapping visits and duplicate means are rejected.
Closing the collecting monitor leaves an independent snapshot. Closing the
profile drops all visits, clears the numeric buffers and invalidates bound
monitors. Keep forwarding normal events without consuming them.

The first successful attachment freezes enrollment. The first visit still
determines CONSISTENT using the original squared distance D < 4. Every 300
qualifying keys, keep the first visit's LOW result. Otherwise require at
least two visits with D < 8 and either D < 4 to their centroid or a LOW
personal result on a supporting visit. Only unanimous elevated evidence
returns ELEVATED. Other cases remain UNCERTAIN. Never use a probe to
refresh a profile. Sequential monitoring and saved credentials are unchanged.

### Between-session experiment

Compare one visit with two or three on the same enrolled owners and
identical probes. Both sides count CONSISTENT or a LOW personal signal as
a hypothetical match. The Kotlin replay asserts equality of the actual
monitor signals and stops on invalid or repeated verification windows
after screening. It simulates host confirmation and one device, since the
datasets cannot establish host authentication or Android provenance.

Use [CMU LASER](https://www.cs.cmu.edu/~keystroke/laser-2012/) visits
1–2 or 1–3 for enrollment and visit 4 for testing across task types.
For [Tappy](https://physionet.org/content/tappy/1.0.0/), use qualifying days
1–4 or 5–8 separately, always holding out the fourth day of the block.
Calendar days are proxies for visits. Use the existing screening rules
including up to 1800 recorded events per day and 900 minimum. Of 266
writers, 78 had four qualifying days and 61 had eight. The parser skipped
4142 malformed or unassigned rows. Screening excluded 14, 6918 and 5698
50-key windows respectively. These are conditional rates on usable data.
Screening can join windows separated by invalid input. Live monitoring
ends on invalid input and may have lower coverage.

Use the first twelve valid windows of each enrollment visit. Anyone unable
to enroll still contributes their fourth-visit attempts against other owners.
An enrolled owner with no usable genuine attempt remains in the FAR check.
Also run each condition with held-out [KeyRecs](https://zenodo.org/records/7886743)
session-two timing data from 50 other writers as external impostors only.
This excludes another 310 unusable windows. No character text enters the
Android monitor or Kotlin replay.

The first error count is single-visit FRR and the second is multi-visit FRR.
A plus after the key budget means shifted starts every 300 keys.
Unmarked runs are disjoint. Keep shorter final attempts with at least one
full 300-key check. An attempt matches if any complete check matches.
Reset adjacent evidence at every attempt. **All false counts stayed zero**
in both arms with and without the extra writers. The last two trial counts
are denominators. The mixed one already includes the local trials.
There were no lost genuine matches.

| Corpus | Visits | Up to keys | Enrolled | Genuine misses | Improved owners | Local other | With KeyRecs | Gate |
|---|---:|---:|---:|---:|---:|---:|---:|---|
| LASER | 2 | 300 | 20/20 | 106 → 103 / 110 | 3 | 2090 | 10250 | no |
| LASER | 2 | 600 | 20/20 | 55 → 51 / 59 | 4 | 1121 | 5461 | no |
| LASER | 2 | 600+ | 20/20 | 103 → 96 / 110 | 4 | 2090 | 10250 | no |
| LASER | 2 | 1200 | 20/20 | 30 → 27 / 34 | 3 | 646 | 3026 | no |
| LASER | 2 | 1200+ | 20/20 | 98 → 91 / 110 | 4 | 2090 | 10250 | no |
| LASER | 3 | 300 | 20/20 | 106 → 99 / 110 | 7 | 2090 | 10250 | no |
| LASER | 3 | 600 | 20/20 | 55 → 48 / 59 | 7 | 1121 | 5461 | no |
| LASER | 3 | 600+ | 20/20 | 103 → 91 / 110 | 7 | 2090 | 10250 | no |
| LASER | 3 | 1200 | 20/20 | 30 → 25 / 34 | 5 | 646 | 3026 | no |
| LASER | 3 | 1200+ | 20/20 | 98 → 87 / 110 | 6 | 2090 | 10250 | no |
| Tappy first | 2 | 300 | 13/78 | 31 → 30 / 33 | 1 | 1046 | 6350 | no |
| Tappy first | 2 | 600 | 13/78 | 18 → 17 / 20 | 1 | 682 | 3503 | no |
| Tappy first | 2 | 600+ | 13/78 | 29 → 27 / 33 | 1 | 1046 | 6350 | no |
| Tappy first | 2 | 1200 | 13/78 | 12 → 11 / 14 | 1 | 558 | 2105 | no |
| Tappy first | 2 | 1200+ | 13/78 | 25 → 24 / 33 | 1 | 1046 | 6350 | no |
| Tappy first | 3 | 300 | 7/78 | 23 → 19 / 25 | 2 | 556 | 3412 | no |
| Tappy first | 3 | 600 | 7/78 | 13 → 9 / 15 | 2 | 363 | 1882 | yes |
| Tappy first | 3 | 600+ | 7/78 | 21 → 15 / 25 | 2 | 556 | 3412 | yes |
| Tappy first | 3 | 1200 | 7/78 | 8 → 5 / 10 | 2 | 298 | 1131 | yes |
| Tappy first | 3 | 1200+ | 7/78 | 17 → 11 / 25 | 2 | 556 | 3412 | yes |
| Tappy later | 2 | 300 | 9/61 | 18 → 18 / 19 | 0 | 467 | 4139 | no |
| Tappy later | 2 | 600 | 9/61 | 11 → 10 / 12 | 1 | 330 | 2283 | no |
| Tappy later | 2 | 600+ | 9/61 | 17 → 16 / 19 | 1 | 467 | 4139 | no |
| Tappy later | 2 | 1200 | 9/61 | 7 → 6 / 8 | 1 | 280 | 1351 | no |
| Tappy later | 2 | 1200+ | 9/61 | 16 → 15 / 19 | 1 | 467 | 4139 | no |
| Tappy later | 3 | 300 | 7/61 | 14 → 14 / 15 | 0 | 363 | 3219 | no |
| Tappy later | 3 | 600 | 7/61 | 8 → 7 / 9 | 1 | 257 | 1776 | no |
| Tappy later | 3 | 600+ | 7/61 | 13 → 12 / 15 | 1 | 363 | 3219 | no |
| Tappy later | 3 | 1200 | 7/61 | 5 → 4 / 6 | 1 | 218 | 1051 | yes |
| Tappy later | 3 | 1200+ | 7/61 | 12 → 11 / 15 | 1 | 363 | 3219 | no |

The gate requires ≥20% relative reduction in genuine misses, no lost
genuine match, no newly accepted trial of either attack type and attack
coverage for every enrolled profile. Each comparison uses one result
pair per owner and trial. No averaging over profiles can hide an increase.
The gate failed overall. Several Tappy conditions passed on tiny cohorts.
The later 300-key test did not improve. Keyboard profiles had no targeted
imitation trials. Reused people, overlapping starts and nested budgets
make the rows dependent. Do not sum them or interpret zero observed
acceptances as a bound on future FAR. LASER and the early Tappy days had
already appeared in previous studies. Later days provide a temporal check.
These public corpora are independent of each other, with no claim of a
blind prospective evaluation.

## Finger writing

Keep `HandwritingTool.FINGER` separate. On [MOBISIG](https://doi.org/10.1155/2018/3127042)
select three consistent references from 1–6 using the existing rolling
matcher. Hold out 7–15 as a separate early control and reuse the existing
practiced attempts. For 81/83 enrolled, the [motion risk rule](RISK.md)
left 612/728 genuine misses (84.07%), 0/59698 random and 0/1607 practiced
matches. Ineligible counts were 1/80/13. The 191 uncertain genuine trials
are included as misses. A dynamic check alone suggested six recoveries,
none of which had LOW imitation risk. This is a finger signature test.
It cannot establish results on arbitrary handwriting.

The pressure and contact size changed within each of the 5395 traces
including the later genuine recordings. 5364 had at least five different
size levels. This supports a follow-up study of within-stroke contact
changes alongside stroke timing, lifts, speed and turns. Test each channel
separately against motion alone. Treat a missing or flat channel as
unavailable. Require a separate multi-session, multi-device evaluation
for fixed words and free writing before changing decisions.

## Reproduction and local review

Changed only `biometric-custom-behavior` and its local benchmark. The file
list appears in the scoped whitespace check below. Use the repository root,
JBR 21, kotlinc, Android SDK 36, Python 3.11+ with NumPy and the existing
pinned public archives. The helpers check hashes before processing data.
No study data or binaries are distributed.

### Focused checks


```powershell
$m="biometric-custom-behavior"
$l="$m-litert"
$b="$m/benchmark"
$ink="$m/build/ink-study"
$p="java/dev/skomlach/biometric/compat/engine/internal/behavior"
$d="$m/src/main/$p"
$t="$m/src/test/$p"
$qa="build/local-qa"
$data="$qa/behavior-8d604179"
$four="$qa/behavior-four-8d604179"
$env:JAVA_HOME="$HOME/.jdks/jbr-21.0.11"
$env:Path="$env:JAVA_HOME/bin;$env:Path"
.\gradlew.bat :biometric-custom-behavior:testDebugUnitTest --tests "*BehaviorVerdictTest" --tests "*BehaviorModelTest" --tests "*BehaviorMonitorModeTest" --tests "*ContinuousTypingProfileTest" --tests "*SequentialTypingTest" --console=plain --offline --max-workers=2
.\gradlew.bat :biometric-custom-behavior:testDebugUnitTest --tests "*BehaviorVerdictTest" --tests "*BehaviorInputDeviceTest" --tests "*BehaviorMonitorModeTest" --tests "*ContinuousTypingProfileTest" --console=plain --offline --max-workers=2
.\gradlew.bat :biometric-custom-behavior:testDebugUnitTest --tests "*BehaviorInputDeviceTest.stylusRequiresAdvertisedAxesAndKeepsTheHistoryOfEachPoint" --console=plain --offline --max-workers=2
.\gradlew.bat :biometric-custom-behavior:testDebugUnitTest --tests "*BehaviorVerdictTest.aSensorSuggestionNeedsMotionSupportAndAnIndependentDynamicMatch" --console=plain --offline --max-workers=2
$env:PYTHONPATH="$ink/sigstat/py";python -B "$b/test_independent_ink.py";if ($LASTEXITCODE){exit $LASTEXITCODE};$env:PYTHONPATH="$ink/sigstat/py"; python -B "$b/test_verdicts.py"
$files = "BehaviorMode","BehaviorModels","BehaviorSample","BehaviorMatcher","ExtendedEnrollment","HardwarePractice","RelativeRhythm","BehaviorReplayPolicy","BehaviorScorer","BehaviorSignatureMatcher","SignatureMotion","HandwritingProfile","PenTurns","FixedWordMotion","ContinuousTypingProfile","BehaviorVerdict","StylusSignatureProfile","SignatureImitationDetector","SignatureDynamics","BehaviorChallenge" | ForEach-Object { "$d/$_.kt" }
kotlinc.bat $files "$b/Benchmark.kt" "$b/Comparison.kt" "$b/KeyboardStudy.kt" "$b/HandwritingStudy.kt" "$b/VerdictStudy.kt" "$b/EvidenceStudy.kt" -cp "$env:ANDROID_HOME/platforms/android-36/android.jar" -include-runtime -d "$ink/evidence.jar"
```

Initial runs exposed a mistaken assumption that a synthetic control would
match and a missing mock device and axis table in the Robolectric fixture.
After fixture corrections the affected tests passed. Across the focused
runs 67 distinct Kotlin test cases and 27 Python cases passed. The JVM
study compiled with the same matcher sources. No app assembly, release,
R8, instrumented or physical device runs were performed.

For local copies use the combined entry point below. Substitute the paths
of the SVC sample, LASER and Tappy releases. Exit status 1 after all rows
are printed means the research target was missed. A traceback means an
input or runtime error.

```powershell
$env:PYTHONPATH="$ink/sigstat/py;$b"
python -B -u "$b/evidence.py" "$ink/evidence.jar" $ink --sample $sample --finger --keys $laser $tappy "$four/fixed-text.csv" "$qa/behavior-continuous-8d604179/timing-only.npz"
```

For these runs the three smaller entry points were invoked separately so
the remote archives could stay in memory. Each emitted aggregate counts
and exited with status 1 for the unmet target. The finger metadata check
completed successfully.

<details>
<summary>Executed benchmark and metadata commands</summary>

```powershell
$env:JAVA_HOME="$HOME/.jdks/jbr-21.0.11";$env:Path="$env:JAVA_HOME/bin;$env:Path";$env:PYTHONPATH="$ink/sigstat/py;$b"; @'
import subprocess, io
from pathlib import Path
from evidence import stylus, sessions, finger_control
root=Path("biometric-custom-behavior/build/ink-study")
jar=root/"evidence.jar"
def fetch(url,size):
 return io.BytesIO(subprocess.check_output(["curl.exe","--proto","=https","--proto-redir","=https","-fsSL","--max-time","180","--max-filesize",str(size),url]))
sample=fetch("https://cse.hkust.edu.hk/svc2004/data/sample.zip",572355)
with (root/"Task2.zip").open("rb") as source:
 ok=stylus(jar,source)
ok &= stylus(jar,sample,True)
raise SystemExit(0 if ok else 1)
'@ | python -B -u -

$env:JAVA_HOME="$HOME/.jdks/jbr-21.0.11";$env:Path="$env:JAVA_HOME/bin;$env:Path";$env:PYTHONPATH="$ink/sigstat/py;$b"; @'
import subprocess, io
from pathlib import Path
from evidence import stylus, sessions, finger_control
root=Path("biometric-custom-behavior/build/ink-study")
jar=root/"evidence.jar"
def fetch(url,size):
 return io.BytesIO(subprocess.check_output(["curl.exe","--proto","=https","--proto-redir","=https","-fsSL","--max-time","180","--max-filesize",str(size),url]))
laser=fetch("https://www.cs.cmu.edu/~keystroke/laser-2012/DSL-Free-vs-Transcribed.zip",2422995)
tappy=fetch("https://physionet.org/files/tappy/1.0.0/Archived-Data.zip",89176394)
ok=sessions(jar,laser,tappy,Path("build/local-qa/behavior-four-8d604179/fixed-text.csv"),Path("build/local-qa/behavior-continuous-8d604179/timing-only.npz"))
raise SystemExit(0 if ok else 1)
'@ | python -B -u -

$env:JAVA_HOME="$HOME/.jdks/jbr-21.0.11";$env:Path="$env:JAVA_HOME/bin;$env:Path";$env:PYTHONPATH="$ink/sigstat/py;$b"; @'
import subprocess, io
from pathlib import Path
from evidence import stylus, sessions, finger_control
root=Path("biometric-custom-behavior/build/ink-study")
jar=root/"evidence.jar"
def fetch(url,size):
 return io.BytesIO(subprocess.check_output(["curl.exe","--proto","=https","--proto-redir","=https","-fsSL","--max-time","180","--max-filesize",str(size),url]))
raise SystemExit(0 if finger_control(jar,root/"MOBISIG.ZIP") else 1)
'@ | python -B -u -

$env:PYTHONPATH="$ink/sigstat/py;$b"; @'
from pathlib import Path
from zipfile import ZipFile
from collections import Counter
from handwriting import mobile,MOBISIG
import hashlib, math
path=Path("biometric-custom-behavior/build/ink-study/MOBISIG.ZIP")
with path.open("rb") as source:
 assert hashlib.file_digest(source,'sha256').hexdigest()==MOBISIG
for early in (True,False):
 stats=Counter()
 for owner,_,role,points in mobile(path,early=early):
  if not early and role!='probe': continue
  p=[row[4] for row in points]
  s=[row[5] for row in points]
  assert all(math.isfinite(v) for v in p+s)
  stats[role,'count']+=1
  stats[role,'pressure changes']+=int(len(set(p))>1)
  stats[role,'contact size changes']+=int(len(set(s))>1)
  stats[role,'at least 5 size levels']+=int(len(set(s))>=5)
  stats[role,'pressure equals size']+=int(p==s)
 print(early,stats)
'@ | python -B -
```

</details>

<details>
<summary>Scoped diff checks including new files</summary>

```powershell
git diff --check -- "$m/README.md"
if ($LASTEXITCODE) { exit $LASTEXITCODE }
foreach ($file in "$d/StylusSignatureProfile.kt","$d/ContinuousTypingProfile.kt","$d/BehaviorMonitorMode.kt","$t/BehaviorVerdictTest.kt","$t/BehaviorInputDeviceTest.kt","$t/BehaviorMonitorModeTest.kt","$t/ContinuousTypingProfileTest.kt","$b/VerdictStudy.kt","$b/verdicts.py","$b/test_verdicts.py","$b/independent_ink.py","$b/test_independent_ink.py","$b/handwriting.py","$b/EvidenceStudy.kt","$b/evidence.py","$b/EVIDENCE.md") {
    if (!(Test-Path -LiteralPath $file)) { throw "Missing file $file" }
    $issues = git diff --no-index --check -- /dev/null $file
    if ($issues -or $LASTEXITCODE -gt 1) { throw "$file $issues" }
}
Write-Output "Scoped diff OK"
exit 0
```

</details>

### Review scope

Local review covered the two new opt-in APIs, the existing monitor and
challenge, contact capture and scoring, callback ownership, enrollment
isolation, benchmark adapters and test expectations. Model rejection
remained authoritative. The replay now counts owners without any valid
enrollment windows as skipped and keeps their attacks. This increased
the Tappy cohort denominators by five and three. No paired decision changed.

- AS-08 and AS-20. Checked owner and keyboard binding, single-use grants,
  withdrawal during confirmation, replay, bounded buffers and closure.
- AS-14 and AS-17. Checked the non-secret editor, no new Android
  permissions, persistence, text listeners, identifiers in logs or network
  uploads. Hosts still own consent and trusted event provenance.
- AS-18. Checked axis availability and range, finite samples, chronology,
  digest checks, separation of actors, visits and probe windows.
- AS-01–07, AS-09–13, AS-15–16 and AS-19 have no changed boundary.
  No changes to packaging, IPC, cryptography, storage, backend, WebView
  or UI screens.
- Accessibility review covered unchanged focus and keyboard dispatch.
  Opt-out and primary authentication must work without precise movement,
  stylus or hardware keys. Hardware calibration, user consent flows and
  screen-reader interactions need device verification.
