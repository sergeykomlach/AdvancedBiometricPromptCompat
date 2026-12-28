# Finger profile suitability at enrollment

Use `fingerSuitability` for feedback on repeatability only. Neither rejecting
profiles nor choosing a later triple met the accuracy goal across corpora.
The API changes no enrollment or verification decision. There is no new
stored field, model invocation, telemetry or automatic retry.

## Using the result

Follow the [capture and consent requirements](FINGER-SEQUENCE.md#host-contract).
Use a worker thread, a single authenticated owner, device and surface, and
only trusted enrollment input. Keep primary authentication available at
every step, including when enrollment fails. Example for a repeated mark
with a dedicated opaque owner token and three fresh captures.

```kotlin
val status = BehaviorChallenge.enrollFingerWriting(ownerToken, marks)?.use { profile ->
    profile.fingerSuitability
}
```

For different prompts, use
`HandwritingMode.CONTINUOUS_HANDWRITING.enrollWithFingerStyle(words, HandwritingTool.FINGER)`
and read the same property before closing the profile.

- `REPEATABLE` means the trusted samples agree under the checks below.
  Another person can still produce a similar trace.
- `UNSTABLE` means measured samples disagree. Allow the user to stop or
  elect a fresh independently trusted capture.
- `INSUFFICIENT_DATA` means motion evidence is missing or too sparse.
  Changing the matching threshold cannot restore missing measurements.
- `null` means no assessment is available. This includes a failed enrollment
  in the example, other entry points, a bound signature model, a pending
  trusted-visit grant, and a closed profile. Never treat any value as an
  authentication result, evidence of fraud, or a reason for lockout.

For a repeated mark, reuse the imitation detector's enrollment motion check
including at least 12 timed pen-down intervals per sample. At least two of
the three distinct pairs must each meet the shape floor (0.905), motion
distance limit (0.28) and absolute log duration ratio limit (0.16).
The scales come from the existing matcher. A successful additional trusted
visit can downgrade repeatability if motion is incomplete or fewer than
two of its three captures pass the original matcher. An unsuccessful grant
leaves the assessment unchanged. A later visit cannot erase earlier
instability. Ordinary observations never update enrollment.

For continuous finger input, require dynamics in each of three 12-word
windows. Use the same support rule as the style comparison on the three
pairwise style distances. The median must be at most 0.55 and the maximum
at most 1.0. Do not use the values to override a recheck.

## Public data and evaluation

These are local regression replays of previously examined public data.
The result does not establish generalization to new devices, people or
natural finger-written prose. Thresholds stayed fixed across corpora.
The ordinary comparator uses `legacy` for fixed marks and `CONSISTENT`
for continuous attempts. It excludes the hypothetical contact recoveries
included in the [previous experiment](FINGER-SEQUENCE.md#measured-results).
Only eligible attempts contribute to FRR or FAR. Count every eligible
non-recognition of a genuine attempt as a miss. Preserve other-writer
attempts even for writers who could not enroll and for targets with no
eligible genuine pair. Check new false accepts as well as profile totals.
Use the same probes for both arms within each comparison. Never add
overlapping protocols or count writer–prompt profiles as different people.

- [MOBISIG](https://www.ms.sapientia.ro/~manyi/mobisig.html) has finger
  signatures with pressure and area across three visits. Use captures 1–6
  for the initial triple, 16–18 for a trusted visit (42 original profiles
  accepted it), and 31–45 for testing. Keep practiced imitations separate
  from other writers and group by target, writer and visit before pairing.
- [Digit traces](https://github.com/maanAlbalkhi/finger_trace_biometric_auth_via_nn/tree/d077cc4cb2b378c83e9584c14a2ef5da3a5f7c2c)
  from [20 contributors](https://arxiv.org/abs/2511.11235) supply 40,000
  primary records. Exclude other fingers and alternate devices. Preserve
  force without inventing contact area or trusted visit labels. Use the
  first six and last 15 per writer and digit for fixed trials. For style
  use digits 0–3 for 36 enrollment examples and 4–9 for disjoint 24-example
  probes, cycling through screened glyphs. This is a mixed-device proxy.
- [MMG](https://depts.washington.edu/acelab/proj/dollar/ndollar.html)
  contributes ten finger writers, seven letters and three speed conditions.
  Preserve fixed slots and split different letters into D/H/I/N and P/T/X.
  Both glyph sets simulate changes in content with isolated characters.
- [PluColl](https://zenodo.org/records/7894283) supplies words written
  using a pen. Use it only as a transfer check. Reuse the two disjoint
  test lists and common enrollment from the previous study. Both lists
  contain the same writers.

## Assessment and fallback

The advisory API leaves every decision unchanged. To measure the cost of a
mandatory filter, the routed arm permits a biometric match only if the
original matcher recognized a `REPEATABLE` profile. Sending someone to the
primary route counts as no biometric success. We did not measure success
on the primary route. This filter can only preserve or increase misses
on the original cohort. Lower conditional FRR alone can reflect selection.

| Corpus | Enrolled / attempted | Repeatable | Unstable | Insufficient |
|---|---:|---:|---:|---:|
| digits | 17/20 | 13 | 4 | 0 |
| digits-fixed | 199/200 | 10 | 189 | 0 |
| mobisig | 81/83 | 3 | 78 | 0 |
| mmg | 10/10 | 3 | 1 | 6 |
| mmg-fixed | 194/210 | 12 | 161 | 21 |
| plucoll | 24/24 | 13 | 11 | 0 |
| plucoll-transfer | 24/24 | 13 | 11 | 0 |

Entries are errors over eligible trials. The retained columns include only
repeatable profiles. Invalid counts are genuine / other writer / imitation
where available. Pairs start at 1, 3, … and shifted pairs at 2, 4, …

| Corpus and attempt | Misses original → routed | Retained misses | Other accepts original → routed | Retained other accepts | Invalid |
|---|---:|---:|---:|---:|---:|
| digits style | 821 → 821 / 831 | 628/638 | 63 → 63 / 15694 | 63/11999 | 9/262 |
| digits-fixed single | 2802 → 2887 / 2904 | 120/137 | 39 → 19 / 55046 | 19/2778 | 81/1669 |
| digits-fixed pair | 1259 → 1324 / 1337 | 50/63 | 32 → 14 / 25326 | 14/1279 | 56/1141 |
| digits-fixed shift | 1257 → 1325 / 1340 | 48/63 | 37 → 18 / 25365 | 18/1283 | 53/1102 |
| mobisig single | 1177 → 1208 / 1213 | 40/45 | 0 → 0 / 99470 | 0/3684 | 2/160/13 |
| mobisig pair | 538 → 562 / 565 | 18/21 | 0 → 0 / 46334 | 0/1716 | 2/160/9 |
| mobisig shift | 536 → 561 / 565 | 17/21 | 0 → 0 / 46334 | 0/1716 | 2/160/9 |
| mmg style | 27 → 27 / 27 | 8/8 | 1 → 0 / 243 | 0/73 | 0/0 |
| mmg-fixed single | 534 → 636 / 652 | 26/42 | 150 → 29 / 5813 | 29/362 | 124/1171 |
| mmg-fixed pair | 196 → 275 / 286 | 8/19 | 120 → 22 / 2494 | 22/160 | 102/998 |
| mmg-fixed shift | 92 → 128 / 134 | 5/11 | 59 → 13 / 1144 | 13/75 | 60/602 |
| plucoll style | 18 → 20 / 31 | 7/18 | 0 → 0 / 713 | 0/385 | 0/0 |
| plucoll-transfer style | 37 → 42 / 62 | 16/36 | 0 → 0 / 1426 | 0/770 | 0/0 |

No routed profile gained a false acceptance. On different digits all 63
false acceptances occurred on three repeatable profiles. Other-writer FAR
was 63/15,694 overall and 63/11,999 among retained writers. A reproducible
style can still be shared by many writers.

## Offline reference reselection

Test a possible accuracy improvement separately. Before a later visit or
any probe, keep a repeatable first triple. Otherwise choose the first
repeatable consecutive triple ending later within the same six enrollment
slots. Keep the original if none qualifies. Each candidate must pass the
ordinary enrollment checks. Test one frozen profile per arm, with no union
of decisions. The later visit can supply diagnostic evidence only. The
library does not replace references.

For pairs, a valid first success in either arm keeps the trial even when
the second capture is invalid. This adds two shifted other-writer trials
on digits and one genuine pair on MMG compared with the routing study.
The paired arms always share their denominator.

| Corpus and attempt | Replaced | Genuine misses before → after | Recovered / lost | Profiles improving FRR | Other accepts before → after | New other accepts | Profiles with higher FAR |
|---|---:|---:|---:|---:|---:|---:|---:|
| digits-fixed single | 29/199 | 2802 → 2777 / 2904 | 29/4 | 11 | 39 → 47 / 55046 | 11 | 3 |
| digits-fixed pair | 29/199 | 1259 → 1239 / 1337 | 22/2 | 10 | 32 → 37 / 25326 | 7 | 3 |
| digits-fixed shift | 29/199 | 1257 → 1238 / 1340 | 22/3 | 11 | 37 → 44 / 25367 | 10 | 3 |
| mobisig single | 10/81 | 1177 → 1169 / 1213 | 9/1 | 3 | 0 → 0 / 99470 | 0 | 0 |
| mobisig pair | 10/81 | 538 → 532 / 565 | 6/0 | 2 | 0 → 0 / 46334 | 0 | 0 |
| mobisig shift | 10/81 | 536 → 530 / 565 | 7/1 | 2 | 0 → 0 / 46334 | 0 | 0 |
| mmg-fixed single | 11/194 | 534 → 529 / 652 | 5/0 | 4 | 150 → 145 / 5813 | 2 | 1 |
| mmg-fixed pair | 11/194 | 197 → 192 / 287 | 5/0 | 4 | 120 → 118 / 2494 | 2 | 1 |
| mmg-fixed shift | 11/194 | 92 → 90 / 134 | 2/0 | 2 | 59 → 57 / 1144 | 0 | 0 |

MOBISIG had zero practiced acceptances in both studies and every arm,
with 1,607 singles, 651 pairs and 637 shifted pairs. The retained subsets
had 60, 24 and 24 attempts respectively. Other corpora lack practiced
imitations. Zero observed acceptances cannot establish a zero population FAR.

The single-mark MMG total fell from 150 to 145 false accepts while one
profile rose from 0/26 to 1/26. Another profile fell from 2/31 to 1/31
but accepted a previously rejected attempt. The three fixed-digit increases
were 0→3/285, 2→7/215 and 1→3/285. No variant met the existing 20%
relative FRR reduction requirement with complete attack coverage, no lost
genuine matches and no new false acceptances. Keep reselection offline.

## Verification

A local review reproduced a false repeatability assessment for a trace
with only one measured interval. The regression now expects insufficient
data. The first five JVM classes passed 91 tests before that regression
was added. The final four affected classes passed 55, alongside the 37
unchanged handwriting tests. Python covered 36 distinct tests across the
focused runs, including nine sequence and suitability tests in the last run.
The final local replay jar had SHA-256
`b6486a122b44d8ccb51c0ef4a04864f8885b79d038d304e67f6f60fd6ddfc7df`.
Rebuilding a jar can change archive metadata.

Run from the repository root with JBR 21, Kotlin, Android 36 and the
existing benchmark Python environment. The isolated one-method command
below exposed the sparse-input failure before the fix.

```powershell
$m="biometric-custom-behavior"
$b="$m/benchmark"
$ink="$m/build/ink-study"
$p="java/dev/skomlach/biometric/compat/engine/internal/behavior"
$d="$m/src/main/$p"
$t="$m/src/test/$p"
$env:JAVA_HOME="$HOME/.jdks/jbr-21.0.11"
$env:Path="$env:JAVA_HOME/bin;$env:Path"
.\gradlew.bat :biometric-custom-behavior:testDebugUnitTest --tests "*FingerWritingTest" --tests "*BehaviorVerdictTest" --tests "*BehaviorModelTest" --tests "*HandwritingProfileTest" --tests "*MultiStrokeSignatureTest" --console=plain --offline --max-workers=2
.\gradlew.bat :biometric-custom-behavior:testDebugUnitTest --tests "*FingerWritingTest.oneTimedIntervalCannotEstablishRepeatableMotion" --console=plain --offline --max-workers=2
.\gradlew.bat :biometric-custom-behavior:testDebugUnitTest --tests "*FingerWritingTest" --tests "*BehaviorVerdictTest" --tests "*BehaviorModelTest" --tests "*MultiStrokeSignatureTest" --console=plain --offline --max-workers=2
$env:PYTHONPATH="$ink/sigstat/py;$b";python -B -m unittest test_finger_suitability
$env:PYTHONPATH="$ink/sigstat/py;$b";python -B -m unittest test_finger_sequence test_handwriting test_finger test_verdicts test_finger_suitability
$env:PYTHONPATH="$ink/sigstat/py;$b";python -B -m unittest test_finger_suitability test_finger_sequence
$files = "BehaviorMode","BehaviorModels","BehaviorSample","BehaviorMatcher","ExtendedEnrollment","HardwarePractice","RelativeRhythm","BehaviorReplayPolicy","BehaviorScorer","BehaviorSignatureMatcher","SignatureMotion","HandwritingProfile","PenTurns","FixedWordMotion","ContinuousTypingProfile","BehaviorVerdict","StylusSignatureProfile","SignatureImitationDetector","SignatureDynamics","BehaviorChallenge","FingerDistinctiveness","FingerPopulationProfile" | ForEach-Object { "$d/$_.kt" }
kotlinc.bat $files "$b/Benchmark.kt" "$b/Comparison.kt" "$b/KeyboardStudy.kt" "$b/HandwritingStudy.kt" "$b/VerdictStudy.kt" "$b/FingerSequenceStudy.kt" "$b/DistinctivenessStudy.kt" -cp "$env:ANDROID_HOME/platforms/android-36/android.jar" -include-runtime -d "$ink/finger-suitability.jar"
```

Use pinned archives accessible to the tester. The Python driver verifies
each archive digest. The [digit archive](https://codeload.github.com/maanAlbalkhi/finger_trace_biometric_auth_via_nn/zip/d077cc4cb2b378c83e9584c14a2ef5da3a5f7c2c)
and [MMG archive](https://depts.washington.edu/acelab/proj/dollar/mmg.zip)
were read in memory. The equivalent CLI below uses local archive paths.
The study returns false (CLI exit 1) when an accuracy goal fails. That
outcome is expected for every protocol in this report.

```powershell
$jar="$ink/finger-suitability.jar"
foreach ($mode in "--suitability","--reselect") {
    python -B -u "$b/finger_sequence.py" $jar mobisig "$ink/MOBISIG.ZIP" $mode
    python -B -u "$b/finger_sequence.py" $jar digits-fixed "$ink/digits.zip" $mode
    python -B -u "$b/finger_sequence.py" $jar mmg-fixed "$ink/mmg.zip" $mode
}
python -B -u "$b/finger_sequence.py" $jar digits "$ink/digits.zip" --suitability
python -B -u "$b/finger_sequence.py" $jar mmg "$ink/mmg.zip" --suitability
foreach ($protocol in "plucoll","plucoll-transfer") {
    python -B -u "$b/finger_sequence.py" $jar $protocol "$ink/plucoll-2001.tgz" --suitability
}
```

### Files and whitespace

```powershell
git -c core.whitespace=cr-at-eol diff --check -- AGENTS.md
if ($LASTEXITCODE) { exit $LASTEXITCODE }
git diff --check -- "$m/README.md" "$d/BehaviorSignatureMatcher.kt"
if ($LASTEXITCODE) { exit $LASTEXITCODE }
foreach ($file in "$d/BehaviorChallenge.kt","$d/SignatureImitationDetector.kt","$d/HandwritingProfile.kt","$d/PenTurns.kt","$t/FingerWritingTest.kt","$t/HandwritingProfileTest.kt","$b/verdicts.py","$b/FingerSequenceStudy.kt","$b/finger_sequence.py","$b/finger_suitability.py","$b/test_finger_suitability.py","$b/FINGER-SUITABILITY.md") {
    if (!(Test-Path -LiteralPath $file)) { throw "Missing file $file" }
    $issues = git diff --no-index --check -- /dev/null $file
    if ($issues -or $LASTEXITCODE -gt 1) { throw "$file $issues" }
}
Write-Output "Scoped diff OK"
exit 0
```
