# Text-independent writer verification

This experiment asks whether a second, learned measure of writing style
can recover rejected continuous stylus attempts without increasing false
matches for any enrolled writer. This is one-to-one verification, separate
from OCR, identification of an unknown writer, fixed-word challenges,
stored signatures and Android authentication. The host supplies word
boundaries. No new API installs an authentication factor.

**Research only.** The model suggested new false matches on two profiles.
`HandwritingProfile.observe` preserves the statistical match decision.
A proposed recovery still returns `RECHECK` and sets the short-lived
`writerRecoverySuggested` diagnostic. The study variant can request a
second window when the ordinary profile would have stopped at one.
The original enrollment methods do not enable this behavior.

## Protocol

* [PluColl](https://zenodo.org/records/7894283), UNIPEN/NICI/HP,
  Schomaker et al. Use the dated [fixed and additional splits](WORD-CHALLENGE.md#paired-data).
  Of the 24 original writers in pinned archive order, use the first 12
  for training on 180 prompts across all eligible sets and the next 12
  for calibration only. Reserve all 17 additional writers for testing
  across days, using the full 210-prompt vocabulary. These writers have
  appeared in earlier fixed-word experiments. Writer IDs are checked for
  disjointness before scoring. Writer labels define training groups
  and evaluation pairs. Inference receives neither text nor identities.
* In both PluColl evaluation splits take 12 distinct prompts from each of
  the first three references, in order, for a total of 36. Use the remaining
  vocabulary on each later day in disjoint 24-word attempts. No enrollment
  prompt occurs in a probe. A probe word can recur on a different day.
* [UNIPEN Train-R01/V07](https://zenodo.org/records/1195803), category 6,
  Guyon, Schomaker, Plamondon, Liberman and Janet, ICPR 1994. Use as an
  external test only. The timed series have different tablet resolutions.
  Preserve archive and word order, group by the supplied writer key, reject
  duplicate keys and keep only the first occurrence of each case-folded word
  per writer. Read inclusive, zero-based stream ranges. Preserve internal air
  time at 100 Hz, remove air positions and convert to five units/mm.
  The primary protocol reserves the first 36 words for enrollment and
  the remaining complete groups of 24 for probes. No later input can
  replace a failed reference.
  These are within-record tests on isolated words. There is no verified
  day separation or global person identifier across archives.
* The 1000 dpi series had zero valid enrollments under that protocol.
  As a follow-up, reserve the first 60 words in both UNIPEN series,
  take the first 36 individually valid words within that pool, and start
  the test suffix only after word 60. The three windows must still pass
  enrollment together. The follow-up reuses writers and some probes.
  Keep the results separate. The model and numerical thresholds are fixed.
* After the initial two series failed the per-profile gate, add a
  separate transfer test with the same frozen model on a third UNIPEN
  series of words in text (50 points/mm or 1270 dpi, nominal 100 Hz from the
  structured metadata, 105 Hz in the descriptive notes). Empty pen
  markers do not consume stream indices here. Omit partial strokes, non-contiguous ranges
  and words without whole pen-down endpoints. Before scoring, require at
  least 108 distinct complete words, enough for 60 enrollment slots and
  two 24-word attempts before quality checks. Evaluate both protocols.
  Do not interpret the text series as another independent archive.
* In each series apply Kotlin capture checks and deduplicate with the
  production fingerprint across each writer's split before windowing.
  Keep complete pairs of valid windows and count unusable captures.
  Enrollment requires three valid 12-word windows with sufficient timed
  turns and the original style consistency. Other writers' attempts stay
  in the FAR comparison even when their own enrollment fails.
  Compare the same attempts within each group at a maximum of 24 words,
  stopping at the first terminal decision. No retries. No targeted
  multi-word imitation traces are available. A lower FRR with this
  protocol cannot be compared directly to FRR on a fixed prompt.

## Model and decision

Kotlin aggregates soft counts for 12 × 12 incoming and outgoing directions
and 12 × 8 incoming direction and log speed bins. Both histograms use
pen-down observations separated by 20–30 ms and square-root frequencies.
Only unordered statistics reach the encoder. During training, project
onto 64 principal axes and whiten the covariance of residuals about
each writer's own mean, with a ridge equal to the mean eigenvalue.
This is supervised linear metric learning. It supports writers absent
from training and requires no per-account weight updates.

Calibration used the Euclidean distance from the mean of two probe
embeddings to the mean of three enrollment embeddings. Scale by the
smaller of the 90th percentile genuine calibration distance and 80% of
the smallest other-writer calibration distance. The resulting single
float32 affine layer has input `[1,240]`, output `[1,64]` and a distance
limit of one. Freeze the model before evaluating the test writers.
In training runs check the TensorFlow Lite CPU output against the NumPy
projection on every evaluated window with an absolute tolerance of 0.0001.
Frozen replays use only the verified model bytes.

The standalone embedding is a diagnostic only. The hybrid preserves
the existing first-decision [PenTurns](HANDWRITING-PARITY.md) matches.
Each of two independent windows must also have median style distance
at most 1.25 and median combined motion cost at most 0.25 to qualify for
a recovery. Require each embedding individually to be within one unit
of the same enrollment center, plus a legacy style or motion vote on
at least one window. Never average two probe errors before deciding.
An extra window requested only for ML cannot independently retry the
original decision. No probe changes a reference. Scoring uses
the same Kotlin decision code as the Android profile with the actual
desktop LiteRT outputs supplied from the local pipe. Kotlin checks that
every terminal match is identical with and without the study encoder.
Python tests the proposal separately and fails on any lost genuine
match, missing paired coverage or extra false match for any profile.

## Pilot and correction

The projection used 885 training windows from 12 writers. The calibration
group of 12 had 102 genuine and 1,122 random attempts. The cutoff was
4.8056 before scaling. The first version measured only the distance
of the two-window mean to the profile. It recovered 19 genuine attempts
on calibration and added no false matches there. The maximum absolute
error between desktop LiteRT and NumPy was under 0.000003 on the initial
calibration, PluColl test and 500 dpi primary runs.

| Original rule | Enrolled | Genuine PenTurns → hybrid | Random PenTurns → hybrid | Profiles with more false matches |
| --- | ---: | ---: | ---: | ---: |
| PluColl, additional writers | 17/17 | 162 → 204 / 238 | 5 → 5 / 3,808 | 0 |
| UNIPEN 500 dpi, first 36 | 8/14 | 92 → 103 / 107 | 3 → 3 / 1,301 | 0 |
| UNIPEN 500 dpi, reserve 60 | 13/14 | 121 → 134 / 154 | 5 → 7 / 1,952 | 1 |
| UNIPEN 1000 dpi, first 36 | 0/18 | unavailable | unavailable | unavailable |
| UNIPEN 1000 dpi, reserve 60 | 16/18 | 19 → 22 / 33 | 5 → 14 / 543 | 3 |

Reject the averaged-probe rule. Opposite errors could cancel in its mean.
The correction tests two individual distances at the unchanged threshold
and adds the original-support requirement. There is no retraining,
per-writer cutoff or post-hoc exclusion of failing writers. Treat the two
initial UNIPEN series and PluColl as development evidence after this change.

## Frozen model with separate window checks

UNIPEN rows show tablet resolution in dpi and the enrollment pool size.
The genuine column lists PenTurns, standalone embedding and the hybrid
proposal on the same attempts. Exclusions count unusable or duplicate
captures before grouping. The profile column counts writers with more
genuine matches and writers with more false matches under the proposal.
No writer lost a genuine match under that proposal.

| Series | Enrolled | Excluded | Genuine baseline / ML / hybrid | FRR baseline → hybrid | Random baseline → hybrid | Random ML | Profiles +g / +r |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| PluColl additional | 17/17 | 0 | 162 / 134 / 171 of 238 | 31.93% → 28.15% | 5 → 5 / 3808 | 0 | 6 / 0 |
| UNIPEN 500 / 60 | 13/14 | 200 | 121 / 104 / 124 of 154 | 21.43% → 19.48% | 5 → 5 / 1952 | 0 | 2 / 0 |
| UNIPEN 500 / 36 | 8/14 | 200 | 92 / 83 / 97 of 107 | 14.02% → 9.35% | 3 → 3 / 1301 | 0 | 3 / 0 |
| UNIPEN 1000 / 36 | 0/18 | 336 | unavailable | unavailable | unavailable | unavailable | unavailable |
| UNIPEN 1000 / 60 | 16/18 | 336 | 19 / 14 / 19 of 33 | 42.42% → 42.42% | 5 → 7 / 543 | 7 | 0 / 2 |
| UNIPEN 1270 / 60 | 13/13 | 31 | 11 / 9 / 11 of 29 | 62.07% → 62.07% | 2 → 2 / 348 | 0 | 0 / 0 |
| UNIPEN 1270 / 36 | 4/13 | 31 | 5 / 5 / 5 of 13 | 61.54% → 61.54% | 1 → 1 / 155 | 0 | 0 / 0 |

The two-window check eliminated the 500 dpi regression, but two out of
16 enrolled 1000 dpi writers still gained a random match. The standalone
model increased false matches for three profiles on this split and lost
genuine matches for ten PluColl test writers. A pooled comparison would
obscure that distinction. The hybrid gained nine genuine matches across
six PluColl profiles. The later text series provided 13 eligible writers
out of 35 before enrollment, with no observed improvement. This does
not establish transfer to arbitrary text, Android devices or other
surfaces. The suggested recoveries must remain diagnostic only.

Do not sum enrollment budgets. They share writers, and part of the input
used for testing the first split belongs to the enrollment pool of the
second. The stricter follow-up had no new multi-session corpus. The
number of writers and attempts is small, especially for 1000 dpi.
These are observed rates conditional on enrollment. They are not population bounds.

## Reproduce locally

Use the existing pinned PluColl archive and
[UNIPEN Train-R01/V07](https://zenodo.org/records/1195803/files/unipen-CDROM-train_r01_v07.tgz?download=1)
in the ignored study directory. Both archive SHA-256 values are checked
before parsing. Use Python 3.11, Kotlin CLI, a JDK and Android SDK 36.
Keep the archives, model and transient outputs private. The output model
path must be unused. Never load an untrusted model.

```powershell
$m = "biometric-custom-behavior"
$b = "$m/benchmark"
$d = "$m/src/main/java/dev/skomlach/biometric/compat/engine/internal/behavior"
$ink = "$m/build/ink-study"
$envDir = "$ink/writer-env"
$py = "$envDir/Scripts/python.exe"
if (!(Test-Path $py)) {
    python -m venv $envDir
    & $py -m pip install --only-binary=:all: --disable-pip-version-check --retries 1 --progress-bar off tensorflow==2.20.0 numpy==1.26.4
}
$jar="$ink/writer-shadow.jar"
$files = "BehaviorMode","BehaviorModels","BehaviorSample","BehaviorMatcher","ExtendedEnrollment","HardwarePractice","RelativeRhythm","BehaviorReplayPolicy","BehaviorScorer","BehaviorSignatureMatcher","SignatureMotion","HandwritingProfile","PenTurns","FixedWordMotion" | ForEach-Object { "$d/$_.kt" }
kotlinc.bat $files "$b/Benchmark.kt" "$b/Comparison.kt" "$b/KeyboardStudy.kt" "$b/HandwritingStudy.kt" "$b/WriterStudy.kt" -cp "$env:ANDROID_HOME/platforms/android-36/android.jar" -include-runtime -d $jar
if ($LASTEXITCODE) { throw "Compilation failed" }
& $py -B "$b/test_writer.py"
if ($LASTEXITCODE) { throw "Study tests failed" }
.\gradlew.bat :biometric-custom-behavior:testDebugUnitTest --tests "*HandwritingProfileTest" --tests "*BehaviorModelTest" --tests "*MultiStrokeSignatureTest" :biometric-custom-behavior-litert:compileDebugKotlin --offline --console=plain
if ($LASTEXITCODE) { throw "Android checks failed" }
$env:TF_NUM_INTRAOP_THREADS="2"
$env:TF_NUM_INTEROP_THREADS="1"
& $py -B -u "$b/writer_study.py" "$ink/writer-shadow.jar" "$ink/plucoll-2001.tgz" "$ink/unipen-CDROM-train_r01_v07.tgz" "$ink/new-writer.tflite"
```

The training command intentionally checks the hypothetical hybrid
decision. A nonzero exit for a per-profile regression is a failed
promotion gate even when every runtime result equals its baseline.
The writer study is local. No remote inference, test-time optimization,
publication, device capture, Android native execution or template changes
are part of this command.

The original trained artifact used to measure transfer is
`writer.tflite`, 62,512 bytes, SHA-256
`ef84ea8faf33f3cd79cbd8ad311bd627a78d69a58e5cd9e866e49aa86db32df2`.
It is local to this study and is not a library asset. Fresh conversions
can differ in bytes. The final harness retains double precision in the
statistical branch, with float32 inputs for the LiteRT runtime. To repeat
the evaluation with the exact frozen model from this run, use the same
variables and compiled study jar, then run the following commands.

```powershell
$env:TF_NUM_INTRAOP_THREADS="2"
$env:TF_NUM_INTEROP_THREADS="1"
& $py -B -u "$b/writer_study.py" "$ink/writer-shadow.jar" "$ink/plucoll-2001.tgz" "$ink/unipen-CDROM-train_r01_v07.tgz" "$ink/writer.tflite" --external-only
& $py -B -u -c "import sys;sys.path.insert(0,'$b')
from pathlib import Path
from writer_study import verify, PLUCOLL, plucoll_groups, continuous, windows, infer, evaluate
ink = Path('biometric-custom-behavior/build/ink-study')
archive = ink / 'plucoll-2001.tgz'
jar = ink / 'writer-shadow.jar'
model = ink / 'writer.tflite'
verify(archive, PLUCOLL)
verify(model, 'ef84ea8faf33f3cd79cbd8ad311bd627a78d69a58e5cd9e866e49aa86db32df2')
held = plucoll_groups(archive, 'additional')
assert len(held) == 17
rows = windows(jar, {owner: continuous(prompts) for owner, prompts in held.items()})
if not evaluate(jar, rows, infer(model.read_bytes(), rows)):
    raise SystemExit('Per-profile regression')
"
```

The first Kotlin run had one invalid fixture. It requested a rejection
despite supplying a perfect statistical match. The separate command below
passed with a borderline fixture. The public declaration check requires
the prior study's local `sequence.jar`. It is a focused compatibility
check and does not establish full binary compatibility.

```powershell
.\gradlew.bat :biometric-custom-behavior:testDebugUnitTest --tests "*HandwritingProfileTest" --tests "*BehaviorModelTest" --tests "*MultiStrokeSignatureTest" --offline --console=plain
$types='HandwritingMode','HandwritingProfile','HandwritingTool','HandwritingSignal','FixedWordChallenge','BehaviorModels','BehaviorChannel' | ForEach-Object {"dev.skomlach.biometric.compat.engine.internal.behavior.$_"}
$previous = javap -public -s -classpath "$ink/sequence.jar" $types
if ($LASTEXITCODE) {exit $LASTEXITCODE}
$current = javap -public -s -classpath "$m/build/tmp/kotlin-classes/debug" $types
if ($LASTEXITCODE) {exit $LASTEXITCODE}
$prior = $previous | Where-Object { $_ -match '^  public ' -and $_ -notmatch 'DefaultConstructorMarker|access\$|\$main' }
$missing = $prior | Where-Object { $_ -cnotin $current }
if ($missing) {throw "Missing public surface $missing"}
"Previously available public declarations preserved: $($prior.Count)"
```
