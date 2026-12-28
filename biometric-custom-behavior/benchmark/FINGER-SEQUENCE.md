# Finger sequences and different prompts

The three experimental diagnostics missed the 20% relative FRR reduction
target. No candidate in the final replay added a false acceptance on any
observed profile, including shifted starts. The high rejection rates,
earlier false matches, repeated use of these corpora and small number of
independent writers preclude an access-control recommendation.

## Host contract

Keep the [existing finger enrollment and capture contract](FINGER.md).
Call on a worker thread for one consenting, independently authenticated
owner, device, surface and session. Bind the same public mark for repeated
captures. The host must detect pointer or device changes and discard the
session on interruption, opt-out, sign-out or loss of focus. Offer a primary
alternative at every step without requiring drawing. Keep the normal matcher
and any bound model authoritative. Never grant access, suppress a model veto,
extend a session or impose lockout using any diagnostic.

```kotlin
// Use a fresh profile prepared with enrollFingerWriting and addTrustedFingerSession.
// Capture the second observation only if the user chooses to continue.
profile.use {
    val first = it.observeFingerSequence(sample, BehaviorChannel.FINGER)
        ?: return usePrimaryRoute()
    if (it.awaitingFingerConfirmation) {
        val second = captureAnotherMark() ?: return usePrimaryRoute()
        val result = it.observeFingerSequence(second, BehaviorChannel.FINGER)
            ?: return usePrimaryRoute()
        showAdvisoryResult(result, it.fingerRisk)
    } else {
        showAdvisoryResult(first, it.fingerRisk)
    }
}
```

- **Personal contact**. For each trusted later triple, compare all nine
  pairs with the original triple. Estimate variability from median velocity
  distance and absolute log ratios of pressure and area coefficients of
  variation. Scale by 0.20, 0.30 and 0.30 respectively. Invert the capped
  dispersions, normalize to mean one and shrink halfway toward equal
  weights. Reuse the joint alignment, hard tempo limit and separate
  majority within each visit. The single-capture diagnostic
  `personalFingerRecoverySuggested` uses the original 0.25 limit.
- **Sequential confirmation**. Only an unrecognized, measured, unbound
  and uncertain contact result without elevated or missing imitation
  evidence can start a pair. A pending pair returns `INSUFFICIENT_DATA`.
  Both captures must agree with the original visit and the same later
  visit. Each personal cost must be below 0.36, the mean below 0.325 and
  either one cost below 0.25 or both imitation risks low.
  `fingerSequenceRecoverySuggested` records support separately from the
  verdict. An ordinary observation drops pending evidence. Invalid input,
  replay or tool changes terminate the profile. Close an interrupted pair.
  Neither verification nor a model callback enrolls a new reference.
- **Different prompts**. Use
  `HandwritingMode.CONTINUOUS_HANDWRITING.enrollWithFingerStyle(words, HandwritingTool.FINGER)`
  with 36 trusted, separately segmented words. Feed new words with
  `observe(points, HandwritingTool.FINGER)` and stop on a terminal signal.
  At most two 12-word windows are needed. Ordinary consistency ends early.
  A first miss may return `COLLECTING`. A suggested recovery still yields
  `RECHECK`. Read `fingerStyleRecoverySuggested` before the next word.
  Both windows must support at least two of the same three references.
  Compare aggregate pace, bend, contact fraction and height with RMS at
  most 0.55 in the existing feature units. Compare relative speed and
  turning across 12 stroke phases with mean squared Hellinger distance
  bounded by the enrollment median and 0.24 squared. Missing motion gives
  no extra vote. There is no OCR, prompt string or retained word path in
  the continuous profile. The profile keeps aggregate statistics and
  bounded in-memory path fingerprints. Changing contact readings alone
  cannot turn a replay into a new capture.

## Measured results

Count a diagnostic suggestion as a hypothetical acceptance to expose
its risk. Actual authentication has no new success path. The repeated-mark
control includes both ordinary recognition and the previous two-visit
`fingerRisk == LOW` suggestion. Compare one attempt with one attempt,
and pairs against the same two attempts with either old success retained.
Pair results isolate the new joint rule. They do not also add the single
personal diagnostic. The continuous control uses the existing finger
profile over the same 24 inputs. Every eligible genuine attempt without
a match counts as a miss, including insufficient data. The check fails
on any newly accepted attack, lost genuine acceptance, missing required
attack coverage or less than 20% relative reduction. Count other writers
even when they failed enrollment. Never sum overlapping protocols.

| Corpus and budget | Profiles | Genuine misses before → after | Improved profiles | Other-writer accepts in both | Practiced accepts in both |
|---|---:|---:|---:|---:|---:|
| MOBISIG personal, one | 81/83 | 1133 → 1118 / 1213 | 10 | 0/99470 | 0/1607 |
| MOBISIG pair | 81/83 | 512 → 509 / 565 | 3 | 0/46334 | 0/651 |
| MOBISIG shifted pair | 81/83 | 506 → 501 / 565 | 3 | 0/46334 | 0/637 |
| MMG same letter, one | 194/210 | 534 → 534 / 652 | 0 | 150/5813 | unavailable |
| MMG same letter, pair | 194/210 | 196 → 196 / 286 | 0 | 120/2494 | unavailable |
| MMG same letter, shifted | 194/210 | 92 → 92 / 134 | 0 | 59/1144 | unavailable |
| MMG different letters | 10/10 | 27 → 27 / 27 | 0 | 1/243 | unavailable |
| PluColl different words, retest | 24/24 | 18 → 16 / 31 | 2 | 0/713 | unavailable |
| PluColl additional words | 24/24 | 37 → 37 / 62 | 0 | 0/1426 | unavailable |

- [MOBISIG](https://www.ms.sapientia.ro/~manyi/mobisig.html) supplies
  finger signatures with pressure, contact area and three visits on
  Nexus 9. Use the previous 1–6 reference selector, 16–18 trusted batch
  (42 complete additions) and 31–45 genuine tests. Keep all 20 imitations
  for singles. Group pairs within the same target, actual writer and visit
  (1–10 or 11–20). Start at positions 1,3,… and separately 2,4,…
  without padding short tails. Invalid genuine/random/imitation counts
  were 2/160/13 for singles and 2/160/9 per pair protocol. Uniform weights
  with the final confirmation rule improved zero profiles. The personal
  single rule achieved a 1.32% relative reduction, the two pair protocols
  0.59% and 0.99%.
- [MMG](https://depts.washington.edu/acelab/proj/dollar/ndollar.html)
  supplies ten finger writers, seven letters and three speed instructions.
  Pressure 128 is constant and contact size is absent. Preserve invalid
  slots for same-letter tests. Invalid genuine/random counts were
  124/1171, 102/998 and 60/602 respectively. For different letters,
  screen individual captures before allocating windows. Of 2100 records,
  353 failed timing or quality, 739 were outside the enrollment budget
  or in short tails. Cycle through letter/speed cells for 36 D/H/I/N
  enrollment examples and disjoint 24-example P/T/X attempts. This is a
  different-content proxy with constructed windows of isolated glyphs.
- [PluColl](https://zenodo.org/records/7894283) supplies real words
  captured by pen. Only the offline test feeds their geometry and timing
  to the finger rule to check transfer. Use 36 enrollment words across
  sets 1–3, then different words on later days in sets 5–6. The second
  list adds 48 distinct words per available set using the same authors.
  Both arms had zero invalid attempts. The 11.11% relative reduction on
  the first list did not repeat on the additional list.

### Earlier failures and limits

The initial pair rule without strong corroboration accepted 1 additional
practiced pair and 2 additional shifted pairs. A broad motion and style
rule recovered 4 of 27 MMG attempts but accepted 41 new PluColl attacks
on 17 profiles. A per-axis range check still added 2 on 2 profiles.
These variants were rejected. The final numbers are local regression
replays after these observations. The additional PluColl word list was
first run for this change after freezing the style rule. The datasets have
been used in earlier work. Only MOBISIG tests the complete contact rule.
A second independent full-sensor dataset, genuine free words written by
finger, Android capture validation and cross-device testing remain open.

## Verification from the repository root

Tests use the existing offline JBR 21 and NumPy setup. The first combined
test run exposed synthetic inputs outside the intended branch. The final
focused runs passed 36 handwriting tests and 41 challenge/model tests.
The Python command passed 31 tests. The benchmark processes completed and
returned 1 for the failed research threshold on every protocol. The jar
is a local JVM test artifact. Do not ship recordings or the test jar.

```powershell
$m="biometric-custom-behavior"
$b="$m/benchmark"
$ink="$m/build/ink-study"
$p="java/dev/skomlach/biometric/compat/engine/internal/behavior"
$d="$m/src/main/$p"
$t="$m/src/test/$p"
$env:JAVA_HOME="$HOME/.jdks/jbr-21.0.11"
$env:Path="$env:JAVA_HOME/bin;$env:Path"
.\gradlew.bat :biometric-custom-behavior:testDebugUnitTest --tests "*FingerWritingTest" --tests "*BehaviorVerdictTest" --tests "*BehaviorModelTest" --tests "*HandwritingProfileTest" --console=plain --offline --max-workers=2
.\gradlew.bat :biometric-custom-behavior:testDebugUnitTest --tests "*HandwritingProfileTest" --console=plain --offline --max-workers=2
.\gradlew.bat :biometric-custom-behavior:testDebugUnitTest --tests "*FingerWritingTest" --tests "*BehaviorVerdictTest" --tests "*BehaviorModelTest" --console=plain --offline --max-workers=2
$env:PYTHONPATH="$ink/sigstat/py;$b";python -B -m unittest test_finger_sequence test_handwriting test_finger test_verdicts
$files = "BehaviorMode","BehaviorModels","BehaviorSample","BehaviorMatcher","ExtendedEnrollment","HardwarePractice","RelativeRhythm","BehaviorReplayPolicy","BehaviorScorer","BehaviorSignatureMatcher","SignatureMotion","HandwritingProfile","PenTurns","FixedWordMotion","ContinuousTypingProfile","BehaviorVerdict","StylusSignatureProfile","SignatureImitationDetector","SignatureDynamics","BehaviorChallenge","FingerDistinctiveness","FingerPopulationProfile" | ForEach-Object { "$d/$_.kt" }
kotlinc.bat $files "$b/Benchmark.kt" "$b/Comparison.kt" "$b/KeyboardStudy.kt" "$b/HandwritingStudy.kt" "$b/VerdictStudy.kt" "$b/FingerSequenceStudy.kt" "$b/DistinctivenessStudy.kt" -cp "$env:ANDROID_HOME/platforms/android-36/android.jar" -include-runtime -d "$ink/finger-sequence.jar"
python -B -u "$b/finger_sequence.py" "$ink/finger-sequence.jar" mobisig "$ink/MOBISIG.ZIP"
python -B -u "$b/finger_sequence.py" "$ink/finger-sequence.jar" plucoll "$ink/plucoll-2001.tgz"
python -B -u "$b/finger_sequence.py" "$ink/finger-sequence.jar" plucoll-transfer "$ink/plucoll-2001.tgz"
```

MMG was read over HTTPS in memory, once per protocol with the last
argument set to `"mmg"` and `"mmg-fixed"` respectively.

```powershell
@'
import io,subprocess,hashlib,zipfile
def fetch(url,limit=60000000):
 b=subprocess.check_output(['curl.exe','--proto','=https','--proto-redir','=https','-fsSL','--max-time','90','--max-filesize',str(limit),url])
 print(len(b),hashlib.sha256(b).hexdigest())
 return io.BytesIO(b)
from finger_sequence import evaluate
from pathlib import Path
jar = Path("biometric-custom-behavior/build/ink-study/finger-sequence.jar")
raw = fetch('https://depts.washington.edu/acelab/proj/dollar/mmg.zip',8296306)
raise SystemExit(0 if evaluate(jar,raw,"mmg") else 1)
'@ | python -B -u -
```

### Files and whitespace checks

The same file list covers the implementation, tests, study and documentation.
The root guidance records the repeated-attempt comparison rule.

```powershell
git -c core.whitespace=cr-at-eol diff --check -- AGENTS.md
if ($LASTEXITCODE) { exit $LASTEXITCODE }
git diff --check -- "$m/README.md" "$d/BehaviorReplayPolicy.kt"
if ($LASTEXITCODE) { exit $LASTEXITCODE }
foreach ($file in "$d/BehaviorChallenge.kt","$d/SignatureDynamics.kt","$d/HandwritingProfile.kt","$d/PenTurns.kt","$t/FingerWritingTest.kt","$t/HandwritingProfileTest.kt","$b/handwriting.py","$b/FingerSequenceStudy.kt","$b/finger_sequence.py","$b/test_finger_sequence.py","$b/FINGER-SEQUENCE.md") {
    if (!(Test-Path -LiteralPath $file)) { throw "Missing file $file" }
    $issues = git diff --no-index --check -- /dev/null $file
    if ($issues -or $LASTEXITCODE -gt 1) { throw "$file $issues" }
}
Write-Output "Scoped diff OK"
exit 0
```
