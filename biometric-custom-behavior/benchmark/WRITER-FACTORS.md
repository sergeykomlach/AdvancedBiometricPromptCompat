# Continuous handwriting factor study

**Decision.** Keep these candidates offline. Requiring agreement after
removing any one calibration writer preserved every profile's measured
FAR on BDSHWA. Across 23 overlapping splits relative FRR fell 11.76%,
below the 20% target. On OUHD-L the best candidate with no FAR increase
recovered two of 269 genuine rejections.

All changes are offline in the Behavior benchmark. The Android API, stored
profiles, enrollment and authentication decisions are unchanged. No weights
or recordings are packaged. These are paired 1:1 comparisons against
other writers. There are no skilled imitations or device unlocks.

## Common controls

The JVM pipe runs the project's capture, duplicate filter, enrollment,
WordWindow, PenTurns and ContinuousEvidence. It returns the original indices
of selected fragments, then decisions keyed by reference, actor and attempt.
Sensor experiments use exactly those indices. No later valid fragment can
replace a missing fragment when changing a probe condition. Writers without
an enrollment remain eligible as impostors. FRR and FAR below are conditional
on the protocol's eligibility. A trial is one complete pair of 12-fragment
windows even if the original rule decided on the first window.

The experimental recovery preserves each original acceptance. Require at
least 20% fewer genuine rejections relative to baseline, no genuine losses,
no additional false acceptances for any profile, and both kinds of trial
for every scored profile. Check the development subset, the disjoint subset
and the full matrix including cross-partition impostors. The development
and full results include calibration writers. These checks are exploratory.
Neither cohort is an untouched final test after earlier analyses and multiple
candidate comparisons.

## Script and language

[Ahmed et al., BDSHWA v1, Mendeley Data](https://doi.org/10.17632/99t9jhvksv.1),
[CC BY 4.0](https://creativecommons.org/licenses/by/4.0/).
Use the pinned original ZIP inside Download All. Only raw sentence CSVs
are read. No participant names, prompts, transcriptions or demographics
enter the feature vectors. Use the recorded timestamps rounded to elapsed
milliseconds. The dataset describes a Wacom Cintiq 22 and a nominal 100 Hz
rate. The timestamps vary, so we do not synthesize a regular clock.

Of 29 participants, exclude three with ambiguous or incomplete task sets
and three with a stroke counter regression or insufficient strokes.
Require exactly five English and five Bengali sentences per person.
Use 20 whole-stroke fragments per sentence, the first three sentences per
script for 36 eligible reference fragments, the final two for a disjoint
24-fragment attempt. The same 23 people can enroll and probe in both
scripts. The paired comparison uses the same people and task type.
Script, language, prompt and task order vary together. This cannot isolate
a purely linguistic cause.

| Enrollment → probe | Genuine rejected | Other writers accepted |
|---|---:|---:|
| English → English | 19/23 | 2/506 |
| English → Bengali | 23/23 | 0/506 |
| Bengali → Bengali | 20/23 | 2/506 |
| Bengali → English | 23/23 | 0/506 |

## Segmentation and simulated device changes

Use [OUHD-L v1.0, Hussain et al.](https://doi.org/10.5281/zenodo.20642162)
under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/), with
the [earlier 12-fragment protocol](TEMPORAL-WRITER.md#external-corpus).
The replay reproduced the prior 265 enrollments and 98,050 comparisons
from 370 attempts. Keep enrollment fixed and change one probe property.
The controlled conditions below include no learned model.

| Probe condition | Genuine rejected | Other writers accepted | Profiles with higher FAR |
|---|---:|---:|---:|
| Original | 269/274 | 32/97,776 | — |
| Recut at long pauses | 270/274 | 13/97,776 | 4 |
| Both coordinate axes doubled | 274/274 | 0/97,776 | 0 |
| Correct known 2× scale | 269/274 | 32/97,776 | 0 |
| Original on sampling-compatible pairs | 209/213 | 23/76,107 | — |
| Thin to 10 ms on the same pairs | 210/213 | 15/76,107 | 3 |

* In each disjoint pair of adjacent eligible fragments of one line, try
  moving their boundary to the longest inter-stroke pause. Keep the old cut
  if the new one violates capture quality. This changed 2,266 cuts without
  losing or adding ink. Two genuine attempts recovered and three were lost.
* The coordinate intervention changes measured speed and height in the
  statistical profile. Divide by the known factor before capture to check
  exact round-trip recovery on each trial. This control assumes the scale is known.
  It does not estimate unknown DPI.
* For the sampling intervention keep the two endpoints of each stroke
  and interior points separated by at least 10 ms. Preserve real times.
  Missing quality after thinning excluded 61 genuine and 21,669 other-writer
  trials. Only compare the remaining paired subset. Dropped trials count
  as unavailable, never as correct rejections.

These interventions isolate two properties of the digitizer. The public
data do not establish the effect of a physical tablet swap for the same
writers. The two corpora also differ in subject populations and tasks.

## Candidate recovery

Use the first 104 OUHD-L writers in manifest order for development.
For each BDSHWA reference language, fit using that language alone for
the first 10 paired participants in archive order. Keep the remaining
13 people outside fitting in both languages. Use recorded pressure
and tilt only in the offline study. The current Android BehaviorPoint
does not carry the two tilt channels.

Compute motion summaries over two pen-down sample lags (5 and 10 for
OUHD-L, 2 and 4 for BDSHWA). Speed uses elapsed time. No differences
span a lift or a fragment boundary. For the distance candidates whiten
within-writer variation in enrollment with ridge 0.15 and weight the axes
with between-center variance above one. Both probe windows must clear
70% of the nearest development impostor's squared distance.

The second method estimates a Gaussian same-writer versus population
log likelihood ratio on the whitened axes. Include sensor means conditioned
on movement direction. Estimate correlations on development writers only.
Require the weaker of the two windows to exceed the larger of zero and
the strongest development impostor score by at least two log units.
Freeze this rule across probe languages. A separate paired-language
experiment gives the baseline both same-language attempts (either may
succeed). To recover a rejection require both language-specific likelihood
votes for the same writer, actor and attempt. This doubles the evidence
budget to 72 reference and 48 probe fragments.

### OUHD-L results

| Additional evidence | Held genuine accepted | Held other accepted | All genuine accepted | All other accepted | All profiles with higher FAR |
|---|---:|---:|---:|---:|---:|
| Baseline | 4/191 | 6/44,337 | 5/274 | 32/97,776 | — |
| Motion | 5/191 | 6/44,337 | 7/274 | 33/97,776 | 1 |
| Motion and pressure | 9/191 | 7/44,337 | 13/274 | 33/97,776 | 1 |
| Motion, pressure and tilt | 5/191 | 6/44,337 | 6/274 | 32/97,776 | 0 |
| Likelihood ratio with all sensors | 6/191 | 6/44,337 | 7/274 | 32/97,776 | 0 |

The motion-only regression appeared when including cross-partition
impostors. The likelihood candidate reduced full FRR from 98.18% to
97.45%. Only two genuine attempts scored higher than every other-writer
attempt on that axis. This retrospective ranking is diagnostic only.

### Bilingual results

| Condition | Held genuine accepted | Held other accepted | All genuine accepted | All other accepted | All profiles with higher FAR |
|---|---:|---:|---:|---:|---:|
| English → English | 2 → 7 / 13 | 0 → 2 / 156 | 4 → 16 / 23 | 2 → 7 / 506 | 4 |
| English → Bengali | 0 → 0 / 13 | 0 → 1 / 156 | 0 → 0 / 23 | 0 → 1 / 506 | 1 |
| Bengali → English | 0 → 2 / 13 | 0 → 4 / 156 | 0 → 4 / 23 | 0 → 7 / 506 | 3 |
| Bengali → Bengali | 3 → 10 / 13 | 1 → 5 / 156 | 3 → 18 / 23 | 2 → 6 / 506 | 4 |
| Both same-language attempts | 4 → 6 / 13 | 1 → 1 / 156 | 6 → 13 / 23 | 4 → 4 / 506 | 0 |

The single-language results prompted the two-language experiment, so the
13 participants were held out from calibration but had already contributed
to the study design. Relative FRR fell 22.22% (9 rejects to 7) for those
participants and 41.18% (17 to 10) for all 23. There is just one paired
attempt per person. These numbers do not establish a population guarantee.

### Sensitivity to calibration writers

Rotate the 10-person development block in archive order through all 23
starting positions, wrapping at the end. Refit, recalibrate and score the
remaining 13 people against each other each time. The initial split is
included. Each person contributes the same paired attempt 13 times.
These 299 genuine trials come from 23 people. The 3,588 impostor trials
also reuse actor pairs.

| Paired policy | Genuine rejects | FRR | Other accepted | FAR | Profiles with higher FAR | Splits meeting both criteria |
|---|---:|---:|---:|---:|---:|---:|
| Original, either script | 221/299 | 73.91% | 35/3,588 | 0.9755% | — | — |
| Both likelihood votes | 127/299 | 42.47% | 37/3,588 | 1.0312% | 2 | 20/23 |
| Both votes stable under every deletion | 195/299 | 65.22% | 35/3,588 | 0.9755% | 0 | 4/23 |

The plain two-vote rule produced two new false matches in two rotations.
For the stability check require both full-fit votes plus both votes in
every fit omitting one development participant. No evaluation subject
enters any of these fits. Thresholds are recalibrated using only each
remaining group of nine. This additional condition prevented both errors.
It recovered between zero and three genuine attempts per rotation and
helped seven distinct writers. On the initial held group the stabilized
rule reduced rejects from 9 to 8 and kept 1/156 other acceptances. On
all 23 writers in that initial split it reduced rejects from 17 to 13,
with 4/506 other acceptances. The stability criterion was designed after
seeing the first rotations. It needs independent replication.

### Review and verification

The CLI study compiled and all 31 scoped tests passed with the JVM pipe
enabled. Both corpus commands completed scoring and returned status 1
because the candidates failed the promotion criteria. No change to Android
inputs, prompts, storage, bundled assets or public interfaces is proposed.
The review checked the pinned archives, in-memory processing, separation
of fit and evaluation, paired trial coverage and the lack of any Android
authorization path. A real device change, later sessions, accessibility
of a two-script prompt and deliberate imitations remain untested.

## Reproduce locally

Use the existing [Python and Kotlin setup](WRITER-EMBEDDING.md#reproduce-locally),
the public OUHD-L archive and BDSHWA v1 **Download All** saved as
`bdshwa-all.zip`. The inner archive is pinned by name, length and SHA-256.
Read in memory without extracting files. No private Android captures are
required. Reuse the local research environment and keep both archives in
the ignored study directory. The Python tests exercise the actual JVM pipe
when `WRITER_FACTORS_JAR` is set.

```powershell
$m="biometric-custom-behavior"
$l="$m-litert"
$b="$m/benchmark"
$ink="$m/build/ink-study"
$p="java/dev/skomlach/biometric/compat/engine/internal/behavior"
$d="$m/src/main/$p"
$t="$m/src/test/$p"
$jar="$ink/writer-factors.jar"
$files = "BehaviorMode","BehaviorModels","BehaviorSample","BehaviorMatcher","ExtendedEnrollment","HardwarePractice","RelativeRhythm","BehaviorReplayPolicy","BehaviorScorer","BehaviorSignatureMatcher","SignatureMotion","HandwritingProfile","PenTurns","FixedWordMotion" | ForEach-Object { "$d/$_.kt" }
kotlinc.bat $files "$b/Benchmark.kt" "$b/Comparison.kt" "$b/KeyboardStudy.kt" "$b/HandwritingStudy.kt" "$b/WriterFactors.kt" -cp "$env:ANDROID_HOME/platforms/android-36/android.jar" -include-runtime -d $jar
$envDir="$ink/writer-env"
$py="$envDir/Scripts/python.exe"
$env:TF_NUM_INTRAOP_THREADS="2"
$env:TF_NUM_INTEROP_THREADS="1"
$env:TF_ENABLE_ONEDNN_OPTS="0"
$env:OPENBLAS_NUM_THREADS="1"
$env:TF_CPP_MIN_LOG_LEVEL='2'
$env:WRITER_FACTORS_JAR="$ink/writer-factors.jar"
& $py -B -m unittest discover -s "$b" -p "test*writer.py"
& $py -B -u "$b/bilingual_writer.py" "$ink/writer-factors.jar" "$ink/bdshwa-all.zip"
& $py -B -u -c "import sys;sys.path.insert(0,'$b')
from pathlib import Path
from ouhd_writer import documents
archive = Path('$ink/ouhdl_v1.0_core.tar.gz')
writers = dict(documents(archive, sensors=True))
from writer_factors import study
study(Path('$ink/writer-factors.jar'), writers)"
```

The final inline command is also available as
`& $py -B -u "$b/writer_factors.py" "$jar" "$ink/ouhdl_v1.0_core.tar.gz"`.
Read each report even when the command exits with status 1. A failed
promotion check after a complete report is separate from a parse, shape
or coverage failure.

Local source and ignored-output checks used the following commands.
The workspace includes existing untracked benchmark sources.

```powershell
$changed=@("$b/WriterFactors.kt","$b/bilingual_writer.py","$b/writer_factors.py","$b/ouhd_writer.py","$b/test_factor_writer.py","$b/test_temporal_writer.py","$b/WRITER-FACTORS.md")
git diff --check -- $changed
if ($LASTEXITCODE) {throw 'Tracked diff failed'}
foreach ($f in $changed) {
 $issue = git -c core.autocrlf=false -c core.whitespace=cr-at-eol diff --no-index --check -- /dev/null "$f" 2>&1
 if ($LASTEXITCODE -gt 1 -or $issue){throw "$f $issue"}
}
git status --short -- $changed
git check-ignore "$ink/bdshwa-all.zip" "$ink/writer-factors.jar"
```
