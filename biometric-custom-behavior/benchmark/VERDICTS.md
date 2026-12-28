# Behavior decision study

The [follow-up risk study](RISK.md) compares signature imitation
detection and personal keyboard risk against the same decisions.
Its stricter gate also counts each newly accepted other-writer probe.

Use this experiment only as additional evidence for a person who has already
authenticated by another method. Never use it to grant or extend access.
These are local, paired 1:1 comparisons. They do not measure device unlocks,
identification of an unknown person or a commercial competition ranking.

## Contract and decision

- P0. `BehaviorVerdict` distinguishes recognition, insufficient evidence
  and rejection. Unavailability ends the session separately. The existing
  boolean verifier accepts only recognition, after every applicable model
  veto, including both components of Combined. Existing enrollments, Android
  prompts, enum values and model schemas have not changed.
- P0. Compare the same eligible probes for every enrolled profile. Report
  failed registration and invalid trials separately. The effective FRR is
  (rejections + insufficient evidence) / eligible genuine attempts.
  Coverage is the fraction receiving a definite answer, separately for
  genuine, random and imitation trials. ROC AUC and nearest-crossing EER
  use the existing KVC metrics implementation. Thresholds are fixed before
  reporting. The score is for ranking, not a calibrated probability.
- P1. The dynamic signature candidate aligns shape, time, speed, change in
  speed and variable pressure along the same path. It needs support from
  two complete comparisons, including an original anchor. Pen and finger
  use separate limits. The new comparison cannot promote a failed verification.
- P1. Start with three consistent signatures. Add up to nine independently
  trusted samples before the first verification. A batch must agree with
  the original anchors and pass replay and tool checks. Only derived
  features and replay keys are added. There is no automatic adaptation.
- P1. Use a public prompt of 25–40 characters, typed exactly as requested.
  The challenge requires one paired press per character. It preserves the
  ordinary matcher. A second score trims the largest tenth of timing errors
  separately for dwell and inter-press intervals. The study also measures
  the cost of increasing the prompt length on real touch input.
- P2. `BehaviorRiskSession` accumulates completed checks from one stream.
  One miss is uncertain. A second consecutive miss requests a primary check.
  A match resets the pending miss. Partial words do not count as misses.
  Two- and four-block pooling are offline experiments only.
- P3. Reproduction, regression checks, security review and comparison with
  the previous assessment. No new policy is enabled for authentication.

The study requires a relative reduction of at least 20% in genuine misses,
no lost genuine matches and no increase in other-user matches **per
profile and attack type**. Counts include other-writer probes even for
profiles without genuine attempts. Missing eligible probes of a tested
attack type for any enrolled profile prevent a pass. A policy that fails remains diagnostic.
`recoverySuggested` never overrides a verdict. A model-bound challenge
uses only its enrolled policy and cannot extend the reference set.

## Use

```kotlin
// Public challenge, never a secret. Use the same verified input source.
val channel = BehaviorChannel.HARDWARE_KEYS
val prompt = "blue river beyond the hills"
val typing = BehaviorChallenge.enrollPhrase(prompt, channel, threeAttempts)
    ?: return requestPrimaryCheck()
typing.use {
    val verdict = it.observe(nextAttempt, channel)
    if (verdict != BehaviorVerdict.RECOGNIZED) return requestPrimaryCheck()
    // Only advisory evidence for the existing session.
}
```

```kotlin
val tool = HandwritingTool.STYLUS
val pen = BehaviorChallenge.enrollSignature(tool, firstThree)
    ?: return requestPrimaryCheck()
pen.use {
    // The host authenticates the same account independently before every batch.
    if (!it.addTrustedSession(tool, trustedLaterBatch)) return requestPrimaryCheck()
    val evidence = it.observe(nextSignature, BehaviorChannel.STYLUS)
    if (evidence != BehaviorVerdict.RECOGNIZED) return requestPrimaryCheck()
}
```

Run challenge processing off the UI thread. Use only a dedicated non-secret
input surface. The host owns capture authenticity, consent, device binding,
prompt equality, continuity of ownership and a bounded collection period.
Do not carry a challenge across owners or interruption. Recreate from trusted
inputs when necessary. No new persistent store is provided. Close after
use. A challenge accepts at most 64 probes, and a replay, channel change or
malformed attempt makes it unavailable.

```kotlin
val risk = BehaviorRiskSession()
val session = BehaviorMonitorMode.CONTINUOUS_TYPING.start(editor) { signal ->
    when (risk.observe(signal)) {
        BehaviorVerdict.RECOGNIZED -> recordSessionConsistency()
        BehaviorVerdict.INSUFFICIENT_DATA -> keepCollectingWithinBudget()
        BehaviorVerdict.REJECTED, null -> stopAndRequestPrimaryCheck()
    }
}
// Close both session and risk on stop, opt-out or loss of ownership.
```

For continuous writing use a separate risk session with
`risk.observe(profile.observe(word, tool))`. Keep the accessible primary
method and a stop action available throughout. Never force transcription,
announce every key or move focus to report progress. On exhaustion or
unavailability use the primary method. Do not automatically lock an account.

## Protocol

[SignEEG and MOBISIG](HANDWRITING.md) reserve six captures and use the existing
rolling enrollment to obtain three consistent references. MOBISIG uses
finger input, with the original adapter's inferred lifts. [SVC2004](INDEPENDENT-INK.md)
uses the first three as anchors. S11–20 are probes, S21–40 are imitations.
The later-session experiment reserves S11–13 **on both sides**, leaving
only S14–20 as genuine and random probes. Keep the initial profile if the
extra batch fails. The two SVC tasks share a protocol and are reported
separately. As in the earlier study, pressure is absent in this adapter.
PluColl uses the 30 development prompts with one profile per writer and
word. The baseline here is the signature matcher, not adaptive fixed words.

[BahriApp](https://github.com/animawkerie/BahriApp-Dataset) supplies
the 25-character English prompt. Order attempts by session ID, reconstruct
backspaces and spaces, require exact prompt equality and paired touch
times within 30 seconds. Only numeric time offsets pass to Kotlin.
Use the first three valid attempts and all later probes. Compare the first
10 characters with all 25 on the same attempts, requiring enrollment in
both arms. A prefix is a control, not an independent short-prompt capture.
Of 259 sessions for 86 writers, 145 were usable, 56 had usable input,
13 supplied later probes and 20 profiles enrolled in both arms.
All eligible later probes from other writers count toward FAR.

The separate [CMU and KeyRecs](PRACTICE.md) 30-key tests concatenate
three adjacent ten-key captures from the same session. The next first
press starts at the preceding final release. Keep session one for enrollment
and use disjoint triplets later. This is synthetic timing at the two joins.
Compare the ordinary 30-key rule with the additional trimmed score.
These are not measured single-phrase 30-key error rates.
The same 30-second capture limit applies to enrollment and probes.
On the KeyRecs proxy this excluded 12 additional genuine and 1,032
other attempts compared with quality checks alone. Overall, 69 genuine
and 6,891 other attempts were unavailable and excluded from both arms.

[Continuous KeyRecs](CONTINUOUS.md) uses the held 50 writers, twelve
50-key reference windows and six windows per check. Compare any previous
positive within the same budget against also testing the mean of adjacent
complete checks. Start every budget or every 300 keys. Include short tails.
The sliding variant additionally tries internal offsets every 50 keys
without changing the 1,200-key budget, group length or external starts.
Discard invalid windows for this offline protocol (590 excluded).
In a live session an invalid window stops observation. The shifted attempts
overlap and must not be added to the disjoint counts.

## Candidate results

Each FRR includes undecided genuine attempts. Higher FAR counts profiles
with additional false matches, reported separately for random and practiced
attacks. EER is for random probes unless indicated. The candidate columns
measure hypothetical recoveries, except the BahriApp row which compares
prompt lengths with the ordinary matcher.

| Protocol | Genuine misses before → after | Random accepted before → after | Imitations accepted before → after | Higher FAR random / imitation | EER before → after |
|---|---:|---:|---:|---:|---:|
| SignEEG | 470 → 461 / 556 | 0 → 0 / 37,268 | 0 → 0 / 899 | 0 / 0 | 4.13 → 4.04% |
| MOBISIG | 2,353 → 2,345 / 2,427 | 0 → 0 / 199,020 | 0 → 0 / 1,607 | 0 / 0 | 9.10 → 9.10% |
| SVC 1 | 186 → 144 / 223 | 0 → 0 / 8,586 | 8 → 44 / 439 | 0 / 7 | 5.34 → 5.34% |
| SVC 2 | 205 → 131 / 256 | 0 → 0 / 10,040 | 10 → 62 / 517 | 0 / 14 | 4.72 → 4.72% |
| SVC 1 control, S14–20 | 129 → 104 / 157 | 0 → 0 / 5,984 | 8 → 44 / 439 | 0 / 7 | 5.20 → 4.97% |
| SVC 2 control, S14–20 | 141 → 97 / 178 | 0 → 0 / 6,998 | 10 → 62 / 517 | 0 / 14 | 4.61 → 4.61% |
| SVC 1 later | 129 → 89 / 157 | 0 → 0 / 5,984 | 8 → 62 / 439 | 0 / 12 | 5.20 → 4.97% |
| SVC 2 later | 141 → 81 / 178 | 0 → 0 / 6,998 | 10 → 88 / 517 | 0 / 16 | 4.61 → 4.66% |
| PluColl | 448 → 233 / 746 | 56 → 384 / 16,800 | — | 180 / — | 15.81 → 12.86% |
| BahriApp 10 → 25 | 28 → 30 / 37 | 29 → 9 / 703 | — | 0 / — | 24.32 → 15.08% |
| CMU proxy | 4,922 → 4,920 / 5,600 | 2,649 → 2,672 / 280,000 | — | 12 / — | 26.29 → 26.29% |
| KeyRecs proxy | 2,696 → 2,696 / 2,801 | 684 → 684 / 274,555 | — | 0 / — | 29.52 → 29.52% |
| KeyRecs 600 | 198 → 185 / 217 | 0 → 0 / 10,633 | — | 0 / — | 10.99 → 10.73% |
| KeyRecs 600 shifted | 370 → 344 / 408 | 0 → 0 / 19,992 | — | 0 / — | 11.52 → 11.27% |
| KeyRecs 1,200 | 100 → 89 / 119 | 0 → 0 / 5,831 | — | 0 / — | 10.84 → 11.01% |
| KeyRecs 1,200 shifted | 348 → 311 / 408 | 0 → 0 / 19,992 | — | 0 / — | 10.78 → 10.73% |
| KeyRecs sliding | 100 → 85 / 119 | 0 → 1 / 5,831 | — | 1 / — | 10.84 → 10.86% |
| KeyRecs sliding shifted | 348 → 302 / 408 | 0 → 2 / 19,992 | — | 1 / — | 10.78 → 10.79% |

With just two ordinary checks and no pooling the new risk policy changed
no recognition decisions. Of 217 genuine attempts, 26 ended uncertain.
The 25-character touch comparison lost five former genuine matches despite
a better EER and improved two profiles. On SVC 1 and 2 respectively,
23/40 and 26/40 enrolled and 13 and 18 added the later batch.
Comparing just the dynamic candidate on S14–20 with and without the
additional trusted session isolates its contribution. It recovered 15
and 16 genuine attempts but accepted 18 and 26 more imitations. On SVC 2
the imitation EER was 41.69% → 38.68%. The low random EER does not imply
resistance to imitations. These corpora have been inspected during development.
Neither zero observed errors nor these operating points establish Android,
population or commercial parity.

### What the opt-in API actually returns

For a screened, non-replayed attempt with no model, a proposed recovery
only moves a negative result to insufficient evidence. Counts below include
those recoveries as undecided. They exclude failed acquisition. No row counts
an undecided trial as a successful verification.

| Genuine trials | Recognized | Insufficient | Rejected | Effective FRR |
|---|---:|---:|---:|---:|
| SignEEG | 86 | 311 | 159 | 84.53% |
| MOBISIG | 74 | 1,718 | 635 | 96.95% |
| SVC 1 | 37 | 143 | 43 | 83.41% |
| SVC 2 | 51 | 161 | 44 | 80.08% |
| PluColl | 298 | 392 | 56 | 60.05% |
| BahriApp 25 | 7 | 29 | 1 | 81.08% |
| CMU proxy | 678 | 4,846 | 76 | 87.89% |
| KeyRecs proxy | 105 | 2,176 | 520 | 96.25% |
| KeyRecs risk, two checks | 19 | 26 | 172 | 91.24% |

The [earlier paired open comparisons](INDEPENDENT-INK.md#paired-subset-with-the-second-project)
used the separate adaptive fixed-word mode. The 71.09% median FRR and
5.61% median imitation FAR of three controls on Task 2 provide context.
At 51.17% FRR the dynamic candidate accepted 11.99% of imitations.
At 80.08% FRR the retained signature rule accepted 1.93%. Neither
operating point establishes parity at matched FAR. The [Aalto study](KVC.md)
uses a different unit and corpus from KeyRecs. No new KVC submission,
commercial SDK comparison or Android field study was performed.

## Reproduce

Use Python 3.11 with NumPy, Kotlin CLI, Android SDK 36 and JDK 21. Keep
the archives private. Use the [existing ink inputs](INDEPENDENT-INK.md)
and put the [English touch CSV](https://raw.githubusercontent.com/animawkerie/BahriApp-Dataset/HEAD/Keystroke_Data_English.csv)
under the same directory as `Bahri-English.csv`. Also supply the public
[finger archive](https://www.ms.sapientia.ro/~manyi/mobisig/MOBISIG.ZIP)
as `MOBISIG.ZIP` in that directory. The driver checks the
digest. The other arguments are the directory containing `signatures.zip`
and `cmu.csv` from [the initial study](README.md), then the two
[KeyRecs files](CONTINUOUS.md). The free-text argument also accepts the
exact pinned local numeric cache. No archive is extracted by this driver.

```powershell
$m = "biometric-custom-behavior"
$d = "$m/src/main/java/dev/skomlach/biometric/compat/engine/internal/behavior"
$b = "$m/benchmark"
$ink = "$m/build/ink-study"
$files = "BehaviorMode","BehaviorModels","BehaviorSample","BehaviorMatcher","ExtendedEnrollment","HardwarePractice","RelativeRhythm","BehaviorReplayPolicy","BehaviorScorer","BehaviorSignatureMatcher","SignatureMotion","HandwritingProfile","PenTurns","FixedWordMotion","ContinuousTypingProfile","BehaviorVerdict","SignatureDynamics","SignatureImitationDetector","BehaviorChallenge" | ForEach-Object { "$d/$_.kt" }
kotlinc.bat $files "$b/Benchmark.kt" "$b/Comparison.kt" "$b/KeyboardStudy.kt" "$b/HandwritingStudy.kt" "$b/VerdictStudy.kt" -cp "$env:ANDROID_HOME/platforms/android-36/android.jar" -include-runtime -d "$ink/verdicts.jar"
if ($LASTEXITCODE) { exit $LASTEXITCODE }
python -B "$b/test_verdicts.py"
if ($LASTEXITCODE) { exit $LASTEXITCODE }
python -B -u "$b/verdicts.py" $ink $env:BEHAVIOR_DATA $env:KEYRECS_FIXED $env:KEYRECS_FREE
```

Use `--only` with a subset of `signeeg mobisig svc1 svc2 svc1-later svc2-later svc1-control svc2-control
plucoll cmu keyrecs bahri disjoint shifted pool-disjoint pool-shifted
long-disjoint long-shifted slide-disjoint slide-shifted`. A completed run prints per-study gates and
exits 1 if any selected policy failed its criterion. An exception or a
missing report is an incomplete run. The study excludes authentication
model inference. Separate model-veto and lifecycle tests exercise those
contracts with synthetic input.

For the local study the existing pinned inputs were selected as follows.
The independent, pooled and sliding typing checks were run in batches,
followed by the final challenge replay after unifying the screening rules.

```powershell
$env:BEHAVIOR_DATA = "build/local-qa/behavior-8d604179"
$env:KEYRECS_FIXED = "build/local-qa/behavior-four-8d604179/fixed-text.csv"
$env:KEYRECS_FREE = "build/local-qa/behavior-continuous-8d604179/timing-only.npz"
$env:PYTHONPATH = "$ink/sigstat/py"
python -B -u "$b/verdicts.py" $ink $env:BEHAVIOR_DATA $env:KEYRECS_FIXED $env:KEYRECS_FREE --only disjoint shifted
python -B -u "$b/verdicts.py" $ink $env:BEHAVIOR_DATA $env:KEYRECS_FIXED $env:KEYRECS_FREE --only pool-disjoint pool-shifted long-disjoint long-shifted slide-disjoint slide-shifted
python -B -u "$b/verdicts.py" $ink $env:BEHAVIOR_DATA $env:KEYRECS_FIXED $env:KEYRECS_FREE --only bahri svc1 svc2 svc1-control svc2-control svc1-later svc2-later signeeg cmu keyrecs plucoll mobisig
```

## Verification and review scope

The local debug checks used JBR 21, the existing Gradle cache and
the following commands from the checkout root. The study above used
the same JDK for the child JVMs. Set the environment paths in the
reproduction example before running the Python commands.

```powershell
.\gradlew.bat :biometric-custom-behavior:testDebugUnitTest --tests "*BehaviorVerdictTest" --tests "*BehaviorModelTest" --tests "*BehaviorMonitorModeTest" --tests "*HandwritingProfileTest" --console=plain --offline --max-workers=2
.\gradlew.bat :biometric-custom-behavior:testDebugUnitTest --tests "*BehaviorVerdictTest" --tests "*BehaviorModelTest" --console=plain --offline --max-workers=2
.\gradlew.bat :biometric-custom-behavior:testDebugUnitTest --tests "*BehaviorVerdictTest" --console=plain --offline --max-workers=2
git diff --check -- "$m/README.md" "$d/BehaviorMode.kt" "$d/BehaviorMatcher.kt"
```

There were 57 distinct passing JVM tests across those runs, including
ten in `BehaviorVerdictTest`, and seven Python tests. The narrower runs
followed changes to classifier lifetime and study input validation.
The other changed files were checked with
`git diff --no-index --check -- /dev/null <file>` individually because
they were untracked. No enrollment records or application assets were
generated. No APK, release build, connected test or accessibility
runtime check was run.

Local review covered `BehaviorMode.kt`, `BehaviorMatcher.kt`,
`BehaviorModels.kt`, `BehaviorChallenge.kt`, `SignatureDynamics.kt`,
`BehaviorVerdict.kt`, `BehaviorVerdictTest.kt`, the module README,
`VerdictStudy.kt`, `verdicts.py`, `test_verdicts.py` and this report.
Existing edits outside the decision study were left intact.

Android security checklist 2026-10-28, scoped to these changes.

- PASS (source and focused tests) for AS-08, AS-14, AS-17, AS-18 and
  AS-20. Checked legacy booleans, Combined and model vetoes, opt-in
  boundaries, redaction, invalid captures, replay, tool changes, batch
  rollback, close during classification and suppression of late results.
  The classifier no longer holds the challenge lock while running.
- OUT_OF_SCOPE for AS-01–07, AS-09–13, AS-15–16 and AS-19. No changes
  to packaging, keys, persistent storage, transport, permissions,
  IPC, UI, backup, integrity services, WebView, dependencies, server
  authority or external entry routes. Raw public data stays in the
  ignored local research directory. The host still owns primary
  authentication, consent, capture provenance and accessible fallback.
- Android field accuracy, assistive technology, independent sensor
  capture and a deployed model's FAR remain unverified.
