# Finger writing across trusted visits

The final advisory rule recovered 44 of 1,177 genuine misses in the local
MOBISIG replay. That is a **3.74% relative reduction**, below the 20%
target. No profile gained an accepted impostor or lost a genuine match.
The Android authentication decision stays unchanged. The numbers below
count a diagnostic recovery as if it were accepted to measure the risk.

## Host contract

Use one consenting, independently authenticated owner, one device, one
finger input channel and one repeated public mark, word or signature.
Keep the prompt under host control. There is no text recognition or
free-writing identification. Keep an accessible primary route available
without requiring drawing or precise movements. Never unlock, renew a
session, bypass a veto or impose a lockout from this evidence.

Use the same device and orientation across visits. Validate source,
hardware, event order, pointer count, lifts, timestamps, focus and
cancellation before sharing input. Supply the existing BehaviorPoint
pressure and size values for each measured point. Keep unavailable values
null. The host owns consent, primary authentication, device and account
binding. All work below runs on a worker thread.

```kotlin
// First visit, after primary authentication. Keep the token with this profile.
val owner = Any()
val profile = BehaviorChallenge.enrollFingerWriting(owner, firstThree)
    ?: return usePrimaryRoute()

// A later authenticated visit, before the first verification.
val added = profile.addTrustedFingerSession(owner, 1L, nextThree) {
    consumeFreshPrimaryGrantForThisOwnerAndVisit()
}
if (!added) {
    profile.close()
    return usePrimaryRoute()
}

// Verification on the same device. This example ends after one probe.
profile.use {
    val verdict = it.observe(freshSample, BehaviorChannel.FINGER) ?: return usePrimaryRoute()
    showAdvisoryResult(verdict, it.fingerRisk)
}
```

Keep the opaque owner token free of personal information or Android
contexts. The library compares it by identity. Discard the profile on
opt-out, interruption, context change or sign-out. Use increasing positive
serials. A failed confirmation spends its serial. A caller-provided
Boolean cannot prove a real primary authentication. Consume a fresh,
purpose-bound grant and recheck host ownership inside the callback.

Each visit contains exactly three independent captures. A later batch must
pass the existing quality, consistency, replay and original-anchor checks.
The entire batch is rejected on failure. Confirmation runs outside the
profile lock. A concurrent close or observation prevents the pending batch
from being committed. Verification seals enrollment. Up to two additional
visits are allowed. The ordinary enrollment API cannot bypass confirmation.
Replays use path, stroke order and relative timestamps even if sensor
values change. No new credential, stored template format, permission,
Android logger, input listener or network path was added.

## Comparison

- Use the shared 64-point path resampling and bounding-box normalization.
  Compare pressure and contact size relative to their own means along the
  path. The same banded alignment compares location, clock, speed and
  change in speed. Preserve stroke boundaries when computing velocity.
- Reject contact evidence if either channel is missing, has fewer than
  three distinct values, varies by less than 1% of its mean or changes
  only at lifts. The ordinary matcher can still return a verdict.
- Compare coefficients of variation and the existing time-domain velocity
  sequence to retain differences hidden by path resampling. Reject support
  if the absolute log duration ratio exceeds 0.25. Compare complete
  reference costs against the exploratory limit of 0.25.
- Require two supporting captures from the original visit and two from
  the same later visit. Missing or elevated imitation evidence prevents
  LOW. No optional model-bound result receives this diagnostic. An
  unmeasured profile or a single visit has no fingerRisk.
- Coordinate translation, uniform spatial scale, sensor gain and time
  origin invariance were tested on the contact metric. Real sensors can
  clip, quantize and distort the readings. The ordinary quality checks
  and existing imitation detector also respond to absolute pixel scale.
  Re-enroll on a new device. Cross-device performance is unverified.

## Paired public replays

The Kotlin study uses each enrolled profile's original three captures for
the baseline. It reuses the live comparison for each isolated probe. A
failed extra visit leaves the owner in the comparison. The first visit
still controls the ordinary verdict. Count all other writers, including
those unable to enroll. Check random and practiced attacks separately by
profile and fail on any new false acceptance, any lost genuine acceptance,
missing attack coverage or less than 20% relative FRR reduction. Invalid
captures have separate counts. All four final runs missed the FRR target.

| Protocol | Enrolled | Added visit | Genuine misses | Improved profiles | Random accepts, both | Imitation accepts, both |
|---|---:|---:|---:|---:|---:|---:|
| MOBISIG development | 25/27 | 11 | 292 → 290 / 299 | 2 | 0/7776 | 0/250 |
| MOBISIG held writers, repeat | 56/56 | 31 | 817 → 783 / 838 | 12 | 0/46090 | 0/1110 |
| MOBISIG all, visit 3 | 81/83 | 42 | 1177 → 1133 / 1213 | 14 | 0/99470 | 0/1607 |
| MMG finger letters | 194/210 | 0 | 534 → 534 / 652 | 0 | 150/5813 | unavailable |

### MOBISIG

The [MOBISIG authors](https://www.ms.sapientia.ro/~manyi/mobisig.html)
document three visits on a Nexus 9 with 15 genuine signatures each and
20 practiced attempts in total. Use the existing rolling selector on
captures 1–6 and attempt to add 16–18 atomically. Infer lifts with the
existing greater-than-100-ms gap rule. Keep 31–45 separate from both
enrollment visits. Enrollment confirmation is simulated locally.

For development use target IDs divisible by three, genuine 19–30 and
imitations 1–10. For the other 56 targets and the complete run, use
31–45 and all 20 imitations. The full run includes the 56, so do not
sum rows. These are target splits. Forger identities can overlap across
splits. This corpus has been used in earlier studies.

The first held-writer run exposed one new accepted imitation when either
the initial majority or a later majority with one initial anchor sufficed.
It reduced genuine misses from 817 to 732. The same imitation was accepted
with only the first visit. The final rule requires two separate majorities
at the same cost limit. This is a **retest after observing the failure**.
A fresh independent full-sensor validation is still needed.

| Alternative on all 81 profiles | Genuine misses / 1213 | Practiced accepts / 1607 |
|---|---:|---:|
| Ordinary matcher | 1177 | 0 |
| Initial experiment, permissive visits without imitation check | 960 | 5 |
| Initial experiment with imitation check | 1067 | 1 |
| Original visit alone with imitation check | 1089 | 1 |
| Two majorities without imitation check | 1106 | 0 |
| Two majorities with imitation check, retained | 1133 | 0 |

Only 42 profiles had a valid second visit. This yielded 629 genuine,
51,577 other-writer and 839 imitation comparisons with full evidence.
The remaining eligible trials stayed in the denominator. Unusable
genuine/random/imitation trials were 1/24/0 on development, 2/110/10
on the held writers and 2/160/13 on the full set. Zero observed errors
cannot establish zero future risk. The first experiment is historical.
The runner retains the original-visit and two-majority controls.

### MMG

The [Mixed Multistroke Gestures archive](https://depts.washington.edu/acelab/proj/dollar/ndollar.html)
is from Anthony and Wobbrock, *$N-Protractor: A Fast and Accurate
Multistroke Recognizer*, Graphics Interface 2012. Use only the finger
recordings of D, H, I, N, P, T and X. Pair the same letter and speed.
Ten writers × seven letters × three speeds give 210 potential profiles.
Each has six enrollment slots and four probes. There are no measured
changes in pressure (constant 128) and no contact size. Omit both.
Keep clock regressions as invalid attempts in their original slots.
124 genuine and 1,171 other-writer trials were ineligible. The ordinary
matcher accepted 150 other-writer attempts (2.58%). No new acceptance
occurred. This is independent evidence about fallback on real letters.
It cannot validate two-visit contact matching or resistance to imitation.

## Reproduction

From the repository root, use JBR 21, Android SDK 36, kotlinc and a
Python environment with NumPy. The commands use the existing public
MOBISIG archive and read the MMG ZIP into memory. Both are SHA-256
checked before parsing. No recordings ship. Exit code 1 after a complete
benchmark report indicates a missed research target. A traceback
indicates an execution failure.

<details>
<summary>Focused verification commands</summary>

```powershell
$m="biometric-custom-behavior"
$b="$m/benchmark"
$ink="$m/build/ink-study"
$p="java/dev/skomlach/biometric/compat/engine/internal/behavior"
$d="$m/src/main/$p"
$t="$m/src/test/$p"
$env:JAVA_HOME="$HOME/.jdks/jbr-21.0.11"
$env:Path="$env:JAVA_HOME/bin;$env:Path"
$env:PYTHONPATH="$ink/sigstat/py;$b"
.\gradlew.bat :biometric-custom-behavior:testDebugUnitTest --tests "*FingerWritingTest" --tests "*BehaviorVerdictTest" --tests "*BehaviorModelTest" --console=plain --offline --max-workers=2
.\gradlew.bat :biometric-custom-behavior:testDebugUnitTest --tests "*FingerWritingTest" --tests "*BehaviorVerdictTest" --console=plain --offline --max-workers=2
.\gradlew.bat :biometric-custom-behavior:testDebugUnitTest --tests "*FingerWritingTest.agreementWithTheFirstVisitCannotHideDifferentContactInTheSecondVisit" --console=plain --offline --max-workers=2
python -B "$b/test_finger.py"
python -B "$b/test_verdicts.py"
$files = "BehaviorMode","BehaviorModels","BehaviorSample","BehaviorMatcher","ExtendedEnrollment","HardwarePractice","RelativeRhythm","BehaviorReplayPolicy","BehaviorScorer","BehaviorSignatureMatcher","SignatureMotion","HandwritingProfile","PenTurns","FixedWordMotion","ContinuousTypingProfile","BehaviorVerdict","StylusSignatureProfile","SignatureImitationDetector","SignatureDynamics","BehaviorChallenge" | ForEach-Object { "$d/$_.kt" }
kotlinc.bat $files "$b/Benchmark.kt" "$b/Comparison.kt" "$b/KeyboardStudy.kt" "$b/HandwritingStudy.kt" "$b/VerdictStudy.kt" "$b/FingerStudy.kt" -cp "$env:ANDROID_HOME/platforms/android-36/android.jar" -include-runtime -d "$ink/finger.jar"
python -B -u "$b/finger.py" "$ink/finger.jar" dev "$ink/MOBISIG.ZIP"
python -B -u "$b/finger.py" "$ink/finger.jar" held "$ink/MOBISIG.ZIP"
python -B -u "$b/finger.py" "$ink/finger.jar" all "$ink/MOBISIG.ZIP"
@'
import io,subprocess,hashlib,zipfile
def fetch(url,limit=60000000):
 b=subprocess.check_output(['curl.exe','--proto','=https','--proto-redir','=https','-fsSL','--max-time','90','--max-filesize',str(limit),url])
 print(len(b),hashlib.sha256(b).hexdigest())
 return io.BytesIO(b)
from finger import evaluate
from pathlib import Path
jar = Path("biometric-custom-behavior/build/ink-study/finger.jar")
raw = fetch('https://depts.washington.edu/acelab/proj/dollar/mmg.zip',8296306)
raise SystemExit(0 if evaluate(jar,raw,"mmg") else 1)
'@ | python -B -u -
```

The JAR was rebuilt after relevant changes. The final focused tests
covered 37 distinct Kotlin and 19 Python cases across runs. With MMG on
disk the equivalent command is `python -B "$b/finger.py" "$ink/finger.jar" mmg $pathToMmg`.
</details>

<details>
<summary>Changed files and whitespace checks</summary>

```powershell
git diff --check -- "$m/README.md"
if ($LASTEXITCODE) { exit $LASTEXITCODE }
foreach ($file in "$d/BehaviorChallenge.kt","$d/SignatureDynamics.kt","$t/FingerWritingTest.kt","$b/handwriting.py","$b/verdicts.py","$b/FingerStudy.kt","$b/finger.py","$b/test_finger.py","$b/FINGER.md") {
    if (!(Test-Path -LiteralPath $file)) { throw "Missing file $file" }
    $issues = git diff --no-index --check -- /dev/null $file
    if ($issues -or $LASTEXITCODE -gt 1) { throw "$file $issues" }
}
Write-Output "Scoped diff OK"
exit 0
```

</details>

## Local review

- AS-08 and AS-20. Checked owner binding, one-use serials, atomic batches,
  closure during confirmation, unchanged three-way verdicts, replay,
  finite lifetime, session sealing and model vetoes. Fixed the experimental
  one-visit acceptance regression and separated new visits from the
  ordinary dynamic score.
- AS-14 and AS-17. No editor or gesture interception, Android logging,
  storage or upload. Public measurements and anonymized per-trial outputs
  stay in the local evaluation processes. Only aggregates appear here.
- AS-18. Reviewed capture limits, time ordering, optional channels,
  archive checks, role separation and the per-profile comparison.
- AS-01–07, AS-09–13, AS-15–16 and AS-19 are outside the changed boundaries.
  No packaging, key, network client, IPC, dependency or UI change.
- Accessibility review covered the voluntary input contract and primary
  alternative. No new controls, focus changes or gestures. No physical
  hardware, TalkBack, APK, R8, full-suite or external review was performed.
