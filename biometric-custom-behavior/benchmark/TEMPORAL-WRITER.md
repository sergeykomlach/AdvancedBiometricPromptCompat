# Temporal writer verification on unseen handwriting

This experiment measures one-to-one verification of continuous stylus
input. It operates alongside [the earlier study](WRITER-EMBEDDING.md).
No model file is part of a library or app. The existing statistical
decision stays authoritative even when the model suggests a recovery.

## External result

**Do not promote this model.** On OUHD-L the proposed combination
recovered 36 genuine attempts across 36 profiles and introduced 223
additional false matches across 96 profiles. Relative FRR fell by 13.38%,
below the 20% target. FAR rose almost eightfold. No threshold was fitted
to these results. The external command exited with status 1 on the gate
after scoring all 98,050 pairs. The actual shadow API preserved the
baseline acceptance decision on every pair.

| Rule | Genuine rejects / attempts | FRR | Other writers accepted / attempts | FAR | Profiles with higher FAR |
|---|---:|---:|---:|---:|---:|
| PenTurns | 269 / 274 | 98.18% | 32 / 97,776 | 0.0327% | — |
| Temporal model alone | 6 / 274 | 2.19% | 73,290 / 97,776 | 74.9570% | 265 |
| Hypothetical hybrid | 233 / 274 | 85.04% | 255 / 97,776 | 0.2608% | 96 |

Of 311 writers, 271 had a full sheet. The baseline enrolled 265 of
those 271 (97.79%). The study excluded 2,634 invalid or duplicate
fragments before windowing. In total 308 writers supplied 370 complete
attempts. Every enrolled profile was compared against every attempt.
Genuine trials are sparse, with only one or two per profile.

The calibrated model by itself placed about three quarters of other
writers' attempts inside the enrollment radius. Most of the hybrid's
rejection of other writers therefore comes from the statistical checks.
The severe failure of PenTurns on genuine attempts is also specific to
this protocol. The script, sensor, sampling rate and proxy word boundaries
changed together. The test cannot isolate a single cause or estimate
error rates on word-segmented Android captures.

## Prespecified transfer test

Compare the same eligible enrollment and probe windows using the original
Kotlin PenTurns decision and a hypothetical recovery on RECHECK. Require
at least 20% fewer genuine rejects relative to baseline, no lost genuine
matches and no increase in false matches for **any** enrolled profile.
FAR uses other writers. The corpus has no skilled imitations. A profile
without both kinds of trial cannot pass. A model-only result is diagnostic.
The Kotlin scorer also asserts that enabling the diagnostic never changes
the statistical acceptance decision for any pair.

The 20% cutoff is a practical effect size chosen for this study. Repeated
trials share writers. A small observed change or zero additional errors
would not establish a population guarantee.

### Enrollment and training

* [PluColl](https://zenodo.org/records/7894283), Schomaker, UNIPEN/NICI/HP.
  Use the 24 original writers and the 180-prompt split. Keep captures in
  set order, then prompt order. Train on the first 16 writers in archive
  order. Calibrate on the remaining eight using the existing disjoint
  prompt and later-day protocol.
* [UNIPEN Train-R01/V07](https://zenodo.org/records/1195803), Guyon et al.,
  category 6, HPP series at 500 and 1000 dpi. Train on the first 8 and
  12 writers respectively, calibrate on the final six of each series.
  Use the first 60 distinct words for calibration enrollment and start
  disjoint probes after word 60, as in the prior experiment. The archives
  are related historically and lack a shared global identity key. Treat
  them both as development material. OUHD-L is separate.
* Only trusted complete windows enter the trainer. Writer groups are local
  to each corpus. Each step draws two different windows per writer. The
  positive pair shares the writer, negatives share only the corpus. No
  text, pressure, labels or tablet identifiers enter the encoder.

The Kotlin extractor linearly interpolates 14 time positions on each
pen-down stroke with at least five samples and positive duration. Thirteen
displacements give 12 successive turns. Per phase it pools 12 direction,
six log relative speed and six signed turn bins, with interpolated counts
and square-root normalization. Every phase needs three observations.
Time is relative to stroke duration and speed to mean stroke displacement.
Uniform coordinate scaling, including an isotropic DPI change, cancels.
This cannot reconstruct undersampled strokes or correct sensor noise.
The statistical quality checks and existing timing bounds still apply.

Two shared 1D convolution layers (32 channels each, kernel 3, ReLU) run
over the 12 phases. Mean and max pooling followed by projection gives
64 normalized outputs. Optimize symmetric contrastive loss for 240 Adam
steps with seed 20261228 and temperature 0.08. Normalize channels using
training statistics only. Each calibration trial uses the larger distance
of two probe embeddings to the enrollment center. Take the smaller of
the 90th percentile genuine distance and 90% of the smallest other-writer
distance in each corpus, then the minimum across corpora. Bake that
radius into the output scale. Both windows must independently pass the
unit radius as well as the existing statistical requirements.

| Development series | Training windows | Calibrated profiles | Radius | Genuine accepted before → proposed | Other accepted before → proposed |
|---|---:|---:|---:|---:|---:|
| PluColl | 1,185 | 8/8 | 0.6381133 | 45 → 47 / 66 | 0 → 0 / 462 |
| UNIPEN 500 | 251 | 5/6 | 0.6759781 | 47 → 48 / 56 | 1 → 1 / 264 |
| UNIPEN 1000 | 128 | 6/6 | 0.7649588 | 7 → 8 / 11 | 1 → 1 / 55 |

The local LiteRT model is 41,820 bytes. The largest absolute difference
from TensorFlow on the calibration windows was below 0.00000033.
The radius and artifact were frozen before external scoring.

### External corpus

[Online Urdu Handwriting Dataset – Lines v1.0](https://doi.org/10.5281/zenodo.20642162),
Ali Hussain, Rafay Ahmad, Momina Moetesum, Adnan Ul-Hasan and Faisal Shafait
(2026), [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/).
The [public mirror](https://huggingface.co/datasets/saad2002/ouhd-l-online-urdu-nastaliq-handwriting)
compresses the core tar. The decompressed SHA-256 matched the Zenodo
manifest, `d2cdf97bd9ba4ed645ed5bcdd85be0412036113fe7d791bd7518dec5465278ae`.
All three manifests are external to training and calibration. Use the
writer key and ordered lines of a single board. The first import stopped
before scoring because the local board index in filenames restarts across
series. Only 50 filename indices exist. Both the global manifest ID and
the pair of series and local index map uniquely to 311 writers. Reject
any disagreement or duplicate line. No transcriptions, images,
demographics or identifiers are saved by the study.

The release has lines, so the transfer task uses fragments as word proxies.
Keep original coordinates and timestamps (nominal 500 Hz). Omit hover
positions. Break at lifts, stroke changes and gaps over 100 ms. Divide
each line into 12 groups at whole-stroke boundaries nearest twelfths
of cumulative contact sample count. Preserve internal elapsed time.
For each full eight-line sheet reserve the first four lines, take the
first 36 valid fragments within them, and use the last four lines for
disjoint attempts of 24 valid fragments. Apply the existing capture and
duplicate checks before windowing. Keep complete attempts from partial
sheets and failed enrollments as other-writer probes. These are different
lines on one sheet. This measures transfer to an unseen collection,
device and script. It cannot demonstrate performance across days or
after a particular person switches devices.

## Reproduction

Use the [existing local environment](WRITER-EMBEDDING.md#reproduce-locally)
with Python 3.11, NumPy 1.26.4, TensorFlow 2.20.0, the Kotlin CLI and
Android SDK 36. Run in PowerShell at the repository root. The three
archives and the previous jar are local research inputs. The trainer
requires a new output path. If another conversion differs bytewise,
freeze its digest before any external evaluation and report it separately.

```powershell
$m="biometric-custom-behavior"
$l="$m-litert"
$b="$m/benchmark"
$ink="$m/build/ink-study"
$p="java/dev/skomlach/biometric/compat/engine/internal/behavior"
$d="$m/src/main/$p"
$t="$m/src/test/$p"
$jar="$ink/writer-siamese.jar"
$files = "BehaviorMode","BehaviorModels","BehaviorSample","BehaviorMatcher","ExtendedEnrollment","HardwarePractice","RelativeRhythm","BehaviorReplayPolicy","BehaviorScorer","BehaviorSignatureMatcher","SignatureMotion","HandwritingProfile","PenTurns","FixedWordMotion" | ForEach-Object { "$d/$_.kt" }
kotlinc.bat $files "$b/Benchmark.kt" "$b/Comparison.kt" "$b/KeyboardStudy.kt" "$b/HandwritingStudy.kt" "$b/WriterStudy.kt" -cp "$env:ANDROID_HOME/platforms/android-36/android.jar" -include-runtime -d $jar
$envDir="$ink/writer-env"
$py="$envDir/Scripts/python.exe"
$env:TF_NUM_INTRAOP_THREADS="2"
$env:TF_NUM_INTEROP_THREADS="1"
$env:TF_ENABLE_ONEDNN_OPTS="0"
$env:OPENBLAS_NUM_THREADS="1"
$env:TF_CPP_MIN_LOG_LEVEL='2'
& $py -B -u "$b/siamese_writer.py" "$ink/writer-siamese.jar" "$ink/plucoll-2001.tgz" "$ink/unipen-CDROM-train_r01_v07.tgz" "$ink/siamese.tflite"
& $py -B -u "$b/ouhd_writer.py" "$ink/writer-siamese.jar" "$ink/ouhdl_v1.0_core.tar.gz" "$ink/siamese.tflite" f5bc68ffffed86e1ac02c39598195f4c8647e9e2d79b845b7ad1dc68ca7c331d
& $py -B -m unittest discover -s "$b" -p "test*writer.py"
.\gradlew.bat :biometric-custom-behavior:testDebugUnitTest --tests "*HandwritingProfileTest" --tests "*BehaviorModelTest" --tests "*MultiStrokeSignatureTest" :biometric-custom-behavior-litert:compileDebugKotlin --offline --console=plain
```

The first Gradle invocation compiled both modules and exposed a new
fixture that already satisfied PenTurns. After fixing the fixture, the
focused command below passed all 52 tests. The prior jar covers 41 public
declarations across the named classes. This comparison is narrower than a
full ABI or Android runtime check.

```powershell
.\gradlew.bat :biometric-custom-behavior:testDebugUnitTest --tests "*HandwritingProfileTest" --tests "*BehaviorModelTest" --tests "*MultiStrokeSignatureTest" --offline --console=plain
$types='HandwritingMode','HandwritingProfile','HandwritingTool','HandwritingSignal','WriterEmbedding','WriterEmbedding$Companion','BehaviorModels','BehaviorChannel'
foreach($name in $types) {
 $type="dev.skomlach.biometric.compat.engine.internal.behavior.$name"
 $previous = javap -public -s -classpath "$ink/writer-shadow.jar" $type
 if ($LASTEXITCODE) {exit $LASTEXITCODE}
 $current = javap -public -s -classpath "$m/build/tmp/kotlin-classes/debug" $type
 if ($LASTEXITCODE) {exit $LASTEXITCODE}
 $prior = @($previous | Where-Object { $_ -match '^  public ' -and $_ -notmatch 'DefaultConstructorMarker|access\$|\$main' })
 $missing = $prior | Where-Object { $_ -cnotin $current }
 if ($missing) {throw "Missing public surface $missing"}
 "$name preserved: $($prior.Count)"
}
```

An additional synthetic comparison against the previous jar produced
identical bytes for all 10 legacy feature windows and identical outcomes
for four paired trials. The two local study jars used for this comparison
had SHA-256 `bacf29658b308d68172828b2a0af14f2c64a745cdd3243ca11cf697ff26cd8d6`
and `df16f72466b2c4c335489901edf0cf006fc48268de1b75e1026edf99b9e9b31a`.
JAR timestamps may differ on recompilation.

```powershell
@'
from pathlib import Path
import math, sys
sys.path.insert(0, 'biometric-custom-behavior/benchmark')
from writer_study import windows, evaluate, np
ink = Path('biometric-custom-behavior/build/ink-study')
def sample(n, cycles):
    return [(i*2.5, math.sin(i*math.pi*cycles/60)*(40+n%4)+math.sin(i*math.pi/30)*n/40, i*10, int(i>=60)) for i in range(121)]
writers = {i: ([sample(n,c) for n in range(36)], [sample(n,c) for n in range(36,60)]) for i,c in enumerate([3,5])}
def run(name):
    jar = ink/name
    rows = windows(jar, writers)
    trials = []
    evaluate(jar,rows,np.stack([v[8:72] for i,k,v in rows]),collect=trials)
    return [(i,k,v.tobytes()) for i,k,v in rows],trials
old = run('writer-shadow.jar')
new = run('writer-siamese.jar')
assert old == new and len(new[0]) == 10 and len(new[1]) == 4
print('Legacy features and trial outcomes identical')
'@ | & $py -B -
$changed=@("$d/PenTurns.kt","$d/HandwritingProfile.kt","$t/HandwritingProfileTest.kt","biometric-custom-behavior-litert/src/main/java/dev/skomlach/biometric/behavior/litert/BehaviorLiteRt.kt","$b/WriterStudy.kt","$b/writer_study.py","$b/siamese_writer.py","$b/ouhd_writer.py","$b/test_temporal_writer.py","$b/TEMPORAL-WRITER.md","$m/README.md")
git diff --check -- $changed
if ($LASTEXITCODE) {throw 'Tracked diff failed'}
foreach ($f in $changed) {
 $issue = git -c core.autocrlf=false -c core.whitespace=cr-at-eol diff --no-index --check -- /dev/null "$f" 2>&1
 if ($LASTEXITCODE -gt 1 -or $issue){throw "$f $issue"}
}
git status --short -- $changed
git check-ignore "$ink/siamese.tflite" "$ink/writer-siamese.jar" "$ink/ouhdl_v1.0_core.tar.gz"
```
