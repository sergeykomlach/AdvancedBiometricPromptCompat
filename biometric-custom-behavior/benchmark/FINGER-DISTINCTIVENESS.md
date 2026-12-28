# Finger handwriting distinctiveness

This optional assessment asks whether the owner's samples resemble writing by
other people in a specific comparison group. [Repeatability](FINGER-SUITABILITY.md)
asks a different question about the owner's consistency. Neither establishes
identity, protection against practiced imitation or a population FAR.

## Host usage

Call off the main thread after consent and primary authentication. Supply only
trusted enrollment captures and licensed or independently consented comparison
samples. Keep comparable tasks, surfaces and segmentation. Never use live probes
or silently pool other accounts. The host must ensure that writer indices refer
to different people within this call. Use ephemeral indices, without account IDs.
Keep the input unchanged during the call and release it afterward. The library
provides no comparison data, remote calls or persistent storage. Discard the
result on cancellation, opt-out, interruption or owner change. Always offer
a primary route, without requiring another drawing.

```kotlin
// marks contains three independent trusted captures of one mark.
// otherMarks groups three captures per independent writer.
val owner = FingerWritingBatch(0, marks)
val group = otherMarks.mapIndexed { i, samples -> FingerWritingBatch(i + 1, samples) }
val distinctiveness = FingerDistinctiveness.assessMark(owner, group)
```

For different words use `FingerDistinctiveness.assessStyle(owner, group)` with
36 segmented words from the owner and 24 from each other writer. The two methods
accept 4–64 other writers. These bounds limit work and exclude very small
comparisons. They convey no statistical confidence level. The result describes
the supplied sample only. Do not authorize, lock out or relax a threshold on
its basis.

| Result | Interpretation |
|---|---|
| `INSUFFICIENT_DATA` | Missing, incomplete, invalid or reused input, unavailable enrollment, or model-bound mark |
| `OVERLAP` | At least one other writer would pass the ordinary comparator |
| `NEAR_MATCH` | No match, but at least one close mark or two-window style suggestion |
| `SEPARATED_IN_SAMPLE` | No match or near match was observed in this group |

The assessment uses isolated in-memory profiles. A repeated path remains a
duplicate after changing only the clock origin or contact readings. A repeated
mark has one extra tolerance of separation below the existing 0.905 floor.
A score from approximately 0.81 to below the floor is close. The style study
restarts with each writer, checks motion in both windows and uses the existing
style diagnostic. Incomplete evidence takes precedence over a result from
other writers. The public API leaves the live matcher, optional veto,
enrollment, retry budget and stored credentials unchanged.

## Offline experiment

Use the [same public sources and capture budgets](FINGER-SUITABILITY.md#public-data-and-evaluation).
These are regression corpora examined in earlier work. A held-out writer here
is unseen by this target's assessment. The datasets are not novel benchmarks.

For each target and prompt, sort writer indices and take the next half of
the other writers cyclically, rounding down. Reserve all actors who supplied
practiced imitations of this target for testing. Only enrollment samples can
enter the group. Use the first three usable marks or first 24 screened words
per assigned writer. Writers short of the quota remain outside the held-out
set. The main analysis tests other writers outside this group. The full
comparison adds disjoint probes of the assigned writers. Both retain all
eligible genuine attempts and the same practiced forgeries. No test outcome
selects a comparison writer or an enrollment sample.

- For fixed marks, use the original triple as the control. If it is not
  repeatable, assess the first later repeatable triple within the same six
  enrollment slots. Freeze the choice before a later visit or test probe.
  The experimental arm keeps the ordinary decision and also counts hits of
  a second triple only if both triples are separated from the comparison group.
  The initial policy screened only the second triple. The Kotlin runner
  emits that comparison. Python checks the original enrollment status on
  the exact same trials to evaluate the stricter policy. This second policy
  was proposed after observing an extra false match in the first replay.
  Both arms see the same one or two test marks. Test disjoint pairs and
  shifted pairs separately, within one writer, target and visit.
- For continuous writing, count the existing two-window suggestion as a
  hypothetical recovery only for a separated original enrollment. Each
  arm receives the same 24 inputs with ordinary early recognition preserved.
  Isolated glyphs serve as a proxy. PluColl is a pen transfer test.
- Every added match on an other-writer attempt or a practiced forgery fails
  the check, including for profiles with no eligible genuine pair. Test the
  held-out and full sets separately. Require at least 20% relative FRR
  reduction and no lost recognition. Missing required attack coverage
  also fails. The library never activates these hypothetical recoveries.

## Results

The first policy restored 15 single-digit matches but added a false acceptance
for one writer–digit profile (7 → 8 of 283). The same profile also regressed
on shifted pairs (6 → 7 of 131). Its original assessment was a near match.
Checking both triples retained the genuine gains and eliminated both observed
regressions. This comparison is exploratory. The thresholds stayed fixed, but
the policy changed on these data. Confirm on an independent corpus before
considering any change to access decisions.

### Original enrollment assessment

| Dataset | Enrolled / attempted | Separated | Near | Overlap | Insufficient |
|---|---:|---:|---:|---:|---:|
| digits | 17/20 | 2 | 0 | 1 | 14 |
| digits-fixed | 199/200 | 73 | 106 | 2 | 18 |
| mobisig | 81/83 | 79 | 2 | 0 | 0 |
| mmg | 10/10 | 0 | 0 | 0 | 10 |
| mmg-fixed | 194/210 | 7 | 97 | 19 | 71 |
| plucoll | 24/24 | 24 | 0 | 0 | 0 |
| plucoll-transfer | 24/24 | 24 | 0 | 0 | 0 |

On fixed digits, the 73 separated original profiles had zero false matches
in 10,556 held-out attempts. The 106 near-match profiles had 27/15,453.
One of the 73 separated profiles still accepted a different recording from
a comparison writer (1/20,066 on the full set). Neither the label nor a zero
count proves that an individual writer is unique.

### Paired verification with both triples screened

The denominators are eligible trials. The held-out and full FAR columns
give false acceptances over trials, identical in the two arms. The full
column includes the held-out column. Counts of improved profiles refer to
the FRR comparison within that row. Invalid counts are genuine and all
other-writer attempts. Do not combine rows with overlapping trials.

| Dataset and protocol | Misses before → after / eligible | Improved profiles | Held-out FAR | Full FAR | Invalid |
|---|---:|---:|---:|---:|---:|
| digits style | 821 → 821 / 831 | 0 | 3/8263 | 63/15694 | 9/262 |
| digits-fixed single | 2802 → 2787 / 2904 | 6 | 27/28993 | 39/55046 | 81/1669 |
| digits-fixed pair | 1259 → 1247 / 1337 | 5 | 21/13341 | 32/25326 | 56/1141 |
| digits-fixed shift | 1257 → 1244 / 1340 | 6 | 25/13363 | 37/25365 | 53/1102 |
| mobisig single | 1177 → 1168 / 1213 | 3 | 0/49732 | 0/99470 | 2/160 |
| mobisig pair | 538 → 532 / 565 | 2 | 0/23164 | 0/46334 | 2/160 |
| mobisig shift | 536 → 529 / 565 | 3 | 0/23164 | 0/46334 | 2/160 |
| mmg style | 27 → 27 / 27 | 0 | 1/135 | 1/243 | 0/0 |
| mmg-fixed single | 534 → 534 / 652 | 0 | 81/3226 | 150/5813 | 124/1171 |
| mmg-fixed pair | 196 → 196 / 286 | 0 | 69/1383 | 120/2494 | 102/998 |
| mmg-fixed shift | 92 → 92 / 134 | 0 | 31/632 | 59/1144 | 60/602 |
| plucoll style | 18 → 16 / 31 | 2 | 0/372 | 0/713 | 0/0 |
| plucoll-transfer style | 37 → 37 / 62 | 0 | 0/744 | 0/1426 | 0/0 |

No new false acceptance or lost genuine recognition occurred on any
tested profile under the stricter policy. MOBISIG had 0/1,607 practiced
acceptances on single attempts, 0/651 on pairs and 0/637 on shifted pairs.
The respective invalid imitation counts were 13, 9 and 9. Other datasets
do not supply this attack class. Only 8 of the 29 repeatable alternatives
on digits, 10 of 10 on signatures and 0 of 11 on MMG passed both checks.
The 9 additional MOBISIG singles came from three profiles. All 10 alternative
triples already passed the first policy there. Those gains reflect adding
a second triple and preserving existing successes. They cannot be attributed
to the distinctiveness check alone.

The continuous digit and letter tests supplied insufficient evidence for
14/17 and 10/10 profiles respectively. The two pen-data recoveries on
PluColl did not repeat on the additional list. There is no demonstrated
improvement for real continuous finger-written words. Every protocol
missed the existing relative FRR goal. No variant is enabled for authentication.

## Reproduction

Use the [existing setup and archives](FINGER-SUITABILITY.md#verification)
from the repository root. Keep recordings and the study jar local. The
source, Kotlin runner and Python aggregator must be from the same checkout.
The CLI reports the comparison before returning 1 for an unmet research
goal. The optional assessment requires no new dependency or Android permission.

```powershell
$m="biometric-custom-behavior"
$b="$m/benchmark"
$ink="$m/build/ink-study"
$d="$m/src/main/java/dev/skomlach/biometric/compat/engine/internal/behavior"
$env:JAVA_HOME="$HOME/.jdks/jbr-21.0.11";$env:Path="$env:JAVA_HOME/bin;$env:Path";
.\gradlew.bat :biometric-custom-behavior:testDebugUnitTest --tests "*FingerDistinctivenessTest" --tests "*FingerWritingTest" --tests "*HandwritingProfileTest" --tests "*BehaviorModelTest" --console=plain --offline --max-workers=2
$env:PYTHONPATH="$ink/sigstat/py;$b";python -B -m unittest test_finger_distinctiveness test_finger_sequence test_finger_suitability test_verdicts
$files = "BehaviorMode","BehaviorModels","BehaviorSample","BehaviorMatcher","ExtendedEnrollment","HardwarePractice","RelativeRhythm","BehaviorReplayPolicy","BehaviorScorer","BehaviorSignatureMatcher","SignatureMotion","HandwritingProfile","PenTurns","FixedWordMotion","ContinuousTypingProfile","BehaviorVerdict","StylusSignatureProfile","SignatureImitationDetector","SignatureDynamics","BehaviorChallenge","FingerDistinctiveness","FingerPopulationProfile" | ForEach-Object { "$d/$_.kt" }
kotlinc.bat $files "$b/Benchmark.kt" "$b/Comparison.kt" "$b/KeyboardStudy.kt" "$b/HandwritingStudy.kt" "$b/VerdictStudy.kt" "$b/FingerSequenceStudy.kt" "$b/DistinctivenessStudy.kt" -cp "$env:ANDROID_HOME/platforms/android-36/android.jar" -include-runtime -d "$ink/finger-distinctiveness.jar"
$jar="$ink/finger-distinctiveness.jar"
python -B -u "$b/finger_sequence.py" $jar mobisig "$ink/MOBISIG.ZIP" --distinctiveness
foreach ($name in "mmg","mmg-fixed","digits","digits-fixed") {
    $archive=$name.Split('-')[0]
    python -B -u "$b/finger_sequence.py" $jar $name "$ink/$archive.zip" --distinctiveness
}
foreach ($name in "plucoll","plucoll-transfer") {
    python -B -u "$b/finger_sequence.py" $jar $name "$ink/plucoll-2001.tgz" --distinctiveness
}
```
