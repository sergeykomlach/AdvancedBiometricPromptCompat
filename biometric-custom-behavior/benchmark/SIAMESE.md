# Siamese continuous typing experiment

For the separate Aalto training and natural pause experiment, see
[Aalto training and pause-aware continuous typing](AALTO.md).

Keep the existing monitor and deadline. The timing-only network failed the
joint FRR and FAR criterion in every comparison over usable windows.

## Scope and decision rule

This is a CPU-only offline experiment. No model is bundled with Android and
the runtime remains on the 30-second limit. Neither typing mode grants access.
The question is whether a timing-only representation can reduce the false
rejection rate (FRR) **without increasing the false acceptance rate (FAR)
for any enrolled writer** against `start()`. A lower pooled FAR alone fails
this check. Comparisons use equal numbers of genuine and other-writer
attempts between algorithms for each owner. The output includes the same
per-owner changes against `startSequential()`.

The original [continuous typing study](CONTINUOUS.md) and the
[sequential study](SEQUENTIAL.md) describe the source files, licenses,
session approximations and eligibility limits. The benchmark reuses those
loaders and the actual Kotlin matcher. The new JVM pipe returns row indices
and error counts to its local Python caller. The model receives only relative
timing intervals. Do not log the pipes, store raw inputs in the checkout
or treat timing data as anonymous by nature.

## Protocol fixed before evaluation

* Use the existing 49-writer development split from
  [KeyRecs](https://doi.org/10.1016/j.dib.2023.109509). Permute those sorted
  identities with NumPy seed 57 into 32 training and 17 calibration writers.
  Exclude a training writer if either visit has fewer than six usable blocks.
  No window of a calibration or test writer contributes to gradient updates.
* A window covers 50 presses. Each of 49 adjacent pairs contributes log
  hold time of the second key, log press interval, signed transformed
  release interval and signed transformed flight time. No absolute times,
  text, character identity, device identifiers or clinical labels enter
  the embedding.
* Compare two visits with a shared 1-D convolutional encoder. Use three
  convolution layers, pool their outputs and project to 32 values. At
  each of 200 Adam updates take six distinct windows per visit per writer.
  Average the six vectors, normalize and minimize cross-entropy in both
  directions over the cosine similarity matrix at temperature 0.1. The
  diagonal contains same-writer pairs. Other writers in the batch supply
  the negatives. This is a small experiment in metric learning inspired by
  [TypeNet](https://arxiv.org/abs/2101.05570), with different inputs and
  architecture.
* For each reference size, set the strict cosine distance cutoff to 80%
  of the smallest non-owner distance across both calibration protocols
  at 30 seconds. This is a heuristic margin. Keep the same encoder and
  cutoffs at 60 seconds and across all evaluation corpora.
* Compare the existing 600-key control, the 300-key sequential control and
  embeddings of the first 300 or 600 keys. Each probe has 300 new keys.
  For within-visit comparisons reserve the same first 600 keys even for
  the short reference. Between visits use the first visit for enrollment.
  The Kotlin driver selects exactly the same probe windows for every
  method. A separate acquisition check uses the earliest possible probe
  for each size. Those first decisions are not paired.
* `usable` skips quality failures for a conditional comparison.
  `uninterrupted` stops at the first invalid block, independently per
  visit. Incomplete trailing windows do not count. Each deadline selects
  its own cohort and windows. Comparisons of the two timeouts describe
  coverage, not paired changes in matcher accuracy. The setting applies
  to 50 keys, not a whole session.
* The 50 evaluation writers from KeyRecs and the external
  [MIT-CSXPD](https://physionet.org/content/nqmitcsxpd/1.0.0/) and
  [Tappy](https://physionet.org/content/tappy/1.0.0/) records were not used
  to fit this network or pick its thresholds. These corpora were studied
  before, so this is not a blind prospective validation. See the earlier
  study for attribution to Giancardo et al., Adams and PhysioNet. A Tappy
  day can span multiple applications, its release times are approximate
  and its first qualifying day can contain long gaps. Protocols overlap
  and should not be pooled.

## Outcomes

31 of the 32 training writers had enough usable data in both visits.
Calibration covered 226 genuine and 3,616 other-writer trials across both
protocols per reference size. The frozen thresholds were 0.010704161707477233
for 300 keys and 0.007994917145923708 for 600. The 5,120-parameter encoder
weight digest was `92a9103c7dde48ff434844d12be7a282f1648719eee4d8cc5fd73f8ab91e7180`.

### Paired comparisons over usable windows

G and I are the numbers of genuine and other-writer probes. The two controls
show false rejections only because both had zero false accepts in every row.
Each neural column gives false rejections / false accepts. The final column
counts owners with increased FAR, for the 300 / 600 key neural references.
Divide false rejections by G and false accepts by I to obtain the rates.

| Corpus | Seconds | Visits | Writers | G | I | Original | Sequential | Neural 300 | Neural 600 | FAR up |
| --- | ---: | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| KeyRecs | 30 | within | 50 | 308 | 15092 | 269 | 295 | 293 / 0 | 296 / 0 | 0 / 0 |
| KeyRecs | 30 | between | 50 | 408 | 19992 | 387 | 399 | 396 / 0 | 395 / 0 | 0 / 0 |
| KeyRecs | 60 | within | 50 | 326 | 15974 | 282 | 313 | 313 / 0 | 312 / 0 | 0 / 0 |
| KeyRecs | 60 | between | 50 | 426 | 20874 | 409 | 423 | 413 / 0 | 413 / 0 | 0 / 0 |
| MIT-CSXPD | 30 | within | 43 | 118 | 4956 | 96 | 109 | 101 / 1 | 102 / 1 | 1 / 1 |
| MIT-CSXPD | 30 | between | 12 | 64 | 704 | 53 | 62 | 61 / 0 | 62 / 0 | 0 / 0 |
| MIT-CSXPD | 60 | within | 61 | 167 | 10020 | 139 | 157 | 145 / 10 | 138 / 7 | 8 / 5 |
| MIT-CSXPD | 60 | between | 27 | 119 | 3094 | 105 | 116 | 99 / 12 | 102 / 9 | 6 / 4 |
| Tappy | 30 | within | 12 | 20 | 220 | 19 | 20 | 15 / 3 | 18 / 1 | 3 / 1 |
| Tappy | 30 | between | 26 | 54 | 1350 | 54 | 54 | 45 / 8 | 46 / 4 | 6 / 3 |
| Tappy | 60 | within | 42 | 74 | 3034 | 69 | 73 | 62 / 12 | 62 / 2 | 8 / 2 |
| Tappy | 60 | between | 51 | 144 | 7200 | 143 | 144 | 115 / 21 | 120 / 20 | 15 / 15 |

None of these 24 paired comparisons passed both criteria. On KeyRecs, a
300-key neural reference reduced false rejections relative to the sequential
control at 30 seconds, but did worse than the original. Some external
protocols showed fewer false rejections at a cost in false accepts. Zero
observed false accepts is not a guarantee about future typing or imitation.

### Coverage from the beginning of the last visit

The first two counts in each row are evaluable first probes with 300 or
600 enrollment keys followed by 300 new keys. They require all 12 or 18
blocks to be usable from the start. The last two counts are neural matches
among those probes. These are timing checks only. Android event provenance,
focus and lifecycle may further restrict acquisition.

| Corpus | Seconds | Usable blocks | Writers | Eligible 300 | Eligible 600 | Matches 300 | Matches 600 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| KeyRecs | 30 | 5060/5656 | 50 | 25 | 15 | 1 | 0 |
| KeyRecs | 60 | 5267/5656 | 50 | 30 | 22 | 1 | 1 |
| MIT-CSXPD | 30 | 1893/3194 | 85 | 4 | 2 | 0 | 0 |
| MIT-CSXPD | 60 | 2801/3194 | 85 | 15 | 12 | 5 | 5 |
| Tappy | 30 | 1618/6556 | 126 | 0 | 0 | 0 | 0 |
| Tappy | 60 | 3132/6556 | 126 | 2 | 2 | 1 | 0 |

With the original reference size, 60 seconds raised first-probe coverage
from 15 to 22 writers on KeyRecs, 2 to 12 on MIT-CSXPD and 0 to 2 on
Tappy. This warrants a separate acquisition study. A live timeout change
would also affect how long an incomplete window remains active.

In the smaller uninterrupted subsets the neural approaches occasionally
won. On KeyRecs between visits at 30 seconds, the 300-key variant rejected
80/84 instead of 82/84 with zero false accepts in 1,764 other-writer
trials. On MIT-CSXPD within visits at 60 seconds the 600-key variant
rejected 22/30 instead of 24/30, with zero false accepts in 330 trials.
The changes did not hold across the broader comparisons.

### Ranking diagnostic after evaluation

For each protocol the `separated` count is the number of genuine probes
strictly closer than **every** other-writer comparison. This is an optimistic
upper bound on correct matches at zero observed false matches using one
global cutoff for that protocol. Ties do not count. It uses test labels
only after measurement and does not choose an operating threshold.
A second run adding this count reproduced the same weight digest, thresholds
and all original scores reported above.

| Corpus | Seconds | Visits | Genuine | Correct original | Upper bound 300 | Upper bound 600 |
| --- | ---: | --- | ---: | ---: | ---: | ---: |
| KeyRecs | 30 | within | 308 | 39 | 26 | 49 |
| KeyRecs | 30 | between | 408 | 21 | 22 | 32 |
| KeyRecs | 60 | within | 326 | 44 | 29 | 28 |
| KeyRecs | 60 | between | 426 | 17 | 23 | 34 |
| MIT-CSXPD | 30 | within | 118 | 22 | 11 | 11 |
| MIT-CSXPD | 30 | between | 64 | 11 | 32 | 32 |
| MIT-CSXPD | 60 | within | 167 | 28 | 10 | 14 |
| MIT-CSXPD | 60 | between | 119 | 14 | 6 | 3 |
| Tappy | 30 | within | 20 | 1 | 2 | 2 |
| Tappy | 30 | between | 54 | 0 | 0 | 1 |
| Tappy | 60 | within | 74 | 5 | 4 | 12 |
| Tappy | 60 | between | 144 | 1 | 2 | 6 |

For MIT-CSXPD within visits at 30 seconds, even this retrospective bound
is 11 of 118 for either reference size. The original recognized 22 with
no false matches. A different global threshold alone cannot close this
gap. The more favorable rankings on some other subsets do not establish
a transferable threshold.

## Reproduce

Use JDK 21, Kotlin CLI, Python 3.11, NumPy 1.26.4 and TensorFlow 2.20.0.
Start at the repository root. Set `BEHAVIOR_DATA` to a private directory
outside the checkout with the original KeyRecs CSVs and the PhysioNet
archives. Choose an unused output folder. The second jar changes only the
timeout in an isolated copy. The driver checks each jar's timeout before
using its results. The pins on the source files are checked by the loaders.

```powershell
$m = "biometric-custom-behavior"
$b = "$m/benchmark"
$d = "$m/src/main/java/dev/skomlach/biometric/compat/engine/internal/behavior"
$dir = $env:BEHAVIOR_DATA
if (!$dir) { throw "Set BEHAVIOR_DATA first" }
$qa = Join-Path $dir "siamese-study"
New-Item -ItemType Directory -Path $qa -ErrorAction Stop
$src = Get-Content -Raw "$d/ContinuousTypingProfile.kt"
$line = "const val WINDOW_MS = 30_000L"
if ([regex]::Matches($src,$line).Count -ne 1) { throw "Unexpected limit" }
$alt = "$qa/Offline60.kt"
$src.Replace($line, "const val WINDOW_MS = 60_000L") | Set-Content -NoNewline -Encoding utf8 $alt
kotlinc.bat "$d/ContinuousTypingProfile.kt" "$b/SequentialTypingStudy.kt" -include-runtime -d "$qa/30.jar"
if($LASTEXITCODE){exit $LASTEXITCODE}
kotlinc.bat $alt "$b/SequentialTypingStudy.kt" -include-runtime -d "$qa/60.jar"
if($LASTEXITCODE){exit $LASTEXITCODE}
$env:SIAMESE_STUDY_JARS="$qa/30.jar;$qa/60.jar"
$env:TF_NUM_INTRAOP_THREADS="2"
$env:TF_NUM_INTEROP_THREADS="1"
$env:OPENBLAS_NUM_THREADS="1"
$env:CUDA_VISIBLE_DEVICES="-1"
python -B "$b/test_siamese_typing.py"
if ($LASTEXITCODE) { throw "Tests failed" }
python -B "$b/siamese_typing.py" "$qa/30.jar" "$qa/60.jar" `
    "$dir/fixed-text.csv" "$dir/free-text.csv" "$dir/neuroQWERTY.zip" "$dir/Archived-Data.zip"
```

Keep the training weight digest and thresholds with the output. Numeric
reproducibility may depend on CPU, compiler and library versions. The driver
reports `pass` per protocol. A completed run can have failed comparisons.
The script never exports the trained weights.
