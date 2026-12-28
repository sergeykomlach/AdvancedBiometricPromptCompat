# Statistical profiles for continuous typing

The [enrollment-only stability study](STABILITY.md) compares personal
feature weights with Extended on the same probes.

This offline experiment compares variable-length typing runs and multiple
tempo modes without fitting a model. The public Android risk signal, input
collection, deadline, replay checks and authentication API stay unchanged.
A match never grants access.

## Design

Use the existing [Kotlin replay and source definitions](SEQUENTIAL.md)
and [CMU LASER session mapping](MULTISESSION.md). Check the JVM's decisions
and error counts for every enrolled writer. Reserve 600 reference presses
and compare identical groups of 300 new presses for every method. Every
probe is compared with every eligible owner in that protocol. The original
30 s limit applies per 50 presses. An invalid block is skipped in the
usable protocol and terminates that visit in the uninterrupted protocol.
The two subsets overlap. Do not pool them.

* **Runs.** Within a valid 50-key block, split at idle time of at least
  1,500 ms after the last held key is released. Overlapping presses do
  not create pauses. Accumulate runs of 5–50 presses. A run of length N
  supplies N−1 real transitions. Discard shorter fragments and never
  join runs or blocks. Apply the support floor after accumulation across
  the complete reference or probe. Require at least 294 of 588 possible
  reference transitions and 147 of 294 probe transitions. Missing evidence
  yields a nonmatch for that score and stays in the denominator.
* **Modes.** Each transition contributes the second hold, down-down time,
  signed flight and signed release interval. The median of four consecutive
  press intervals within its run sets the local tempo. Use the preceding
  interval, current interval and next two, shifting inward at either end.
  Fast is under 140 ms, medium is 140 to under 220 ms, slow is at least
  220 ms. These are fixed descriptive bands. Each profile stores three
  histograms per channel. Split each observation linearly between adjacent
  timing knots, clamping the extremes. No key or character enters the bins.
* **Distance.** Compare distributions by squared Hellinger distance.
  Normalize each channel over all bands and bins, weighting hold and
  flight twice as much as the other channels. The pooled distance sums
  out tempo before comparison. The multimodal distance averages the
  pooled distance and the joint tempo/timing distance with equal weight.
  It includes how frequently each mode occurs. No best-mode selection or
  reference updates take place.
* **Calibration.** Keep the existing KeyRecs 49-writer development split
  and the strict cutoff at 80% of the minimum other-writer distance across
  the usable within- and between-visit development comparisons. Only the
  50 other KeyRecs writers are evaluated. No LASER, MIT-CSXPD or Tappy
  records affect the cutoffs. All four datasets have been examined in
  earlier experiments. This is a regression comparison on public data.
* **Criterion.** Require fewer false rejections in that protocol and no
  increase in false acceptances for any individual owner. Also count
  newly accepted other-writer attempts even if another false acceptance
  disappears. Retain the original decision in the supplemental variants.

## Comparisons

| Name | Rule |
| --- | --- |
| Original | Current Kotlin monitor, original distance D < 4 |
| Union | Original or the existing sequential monitor |
| Pooled | Whole 50-key blocks with one distribution per channel |
| Runs | Variable runs with one distribution per channel |
| Modes | Whole blocks with separate local tempo distributions |
| Both | Variable runs and local tempo distributions |
| Guarded | Original or Both with D < 8 |
| Confirmed | Original or Guarded with sequential agreement |

The original replay labels describe sessions as defined by each source.
Tappy days are proxies. LASER free composition and transcription use
different sessions of the same task. The reference is always the earlier
session for between-session comparisons. Within a visit, reference and
probe windows are disjoint.
| Extended | Union or Guarded |

Guarded is the primary supplemental test. Extended and the comparison
using the same D < 8 guard for each representation were added **after**
the first results. All earlier results were reproduced with unchanged
cutoffs and trial counts. Extended permits a sequential match regardless
of D, just as Union does. Confirmed and Extended are the intersection and
union of the same two decision paths.

## Results

The development cutoffs were 0.00389524868911888 for Pooled and Runs,
and 0.008662890923252498 for Modes and Both. Each method was calibrated
separately. There was no evidence-floor exclusion on these paired trials.

* Guarded reduced false rejections in all eight usable comparisons and
  two of five uninterrupted comparisons. Across all 13 comparisons,
  **no candidate increased FAR for any owner or accepted a new
  other-writer probe**. Supplemental rules retain the original false
  acceptance on LASER transcription. The uninterrupted subset overlaps
  the usable set.
* Both as a standalone replacement usually rejected more genuine probes.
  For KeyRecs between visits it rejected 405/408 versus the original
  387/408. The improvement is specific to allowing additional matches.
* On LASER free composition the statistical path could score all 127
  genuine attempts. The previous [whole-block eligibility rule](MULTISESSION.md)
  allowed only six additional decisions. The extra evidence gave one
  additional genuine match under Guarded.
* With the same guard, Pooled performed better than Both within KeyRecs
  (261 vs 266 false rejections), while Modes performed better than Pooled
  within MIT-CSXPD (88 vs 92). Segmenting alone did not consistently
  improve the score. No single representation dominated.
* Extended reduced MIT-CSXPD within-visit rejections from 96/118 to
  87/118. The four additional matches from Union and the five from
  Guarded were disjoint. On other populations the extra acceptance path
  can raise FAR. The high remaining rejection rates and prior exposure
  to every corpus preclude a production-readiness claim.

G and I count genuine and other-writer probes. Each result is false
rejections / false acceptances. Divide by G and I respectively for rates.

### Usable windows

| Corpus | Visit | Owners | G | I | Original | Union | Pooled | Runs | Modes | Both | Guarded | Confirmed | Extended |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| KeyRecs | within | 50 | 308 | 15092 | 269/0 | 265/0 | 287/0 | 289/0 | 296/0 | 298/0 | 266/0 | 269/0 | 262/0 |
| KeyRecs | between | 50 | 408 | 19992 | 387/0 | 382/0 | 403/0 | 403/0 | 405/0 | 405/0 | 385/0 | 387/0 | 380/0 |
| LASER-Free | between | 20 | 127 | 2413 | 122/0 | 121/0 | 125/0 | 125/0 | 126/0 | 126/0 | 121/0 | 122/0 | 120/0 |
| LASER-Trans | between | 20 | 93 | 1767 | 90/1 | 90/1 | 89/0 | 90/0 | 91/0 | 91/0 | 89/1 | 90/1 | 89/1 |
| MIT-CSXPD | within | 43 | 118 | 4956 | 96/0 | 92/0 | 105/0 | 106/0 | 98/0 | 102/0 | 91/0 | 96/0 | 87/0 |
| MIT-CSXPD | between | 12 | 64 | 704 | 53/0 | 53/0 | 63/0 | 63/0 | 60/0 | 60/0 | 52/0 | 53/0 | 52/0 |
| Tappy | within | 12 | 20 | 220 | 19/0 | 19/0 | 13/0 | 13/0 | 16/0 | 18/0 | 18/0 | 19/0 | 18/0 |
| Tappy | between | 26 | 54 | 1350 | 54/0 | 54/0 | 51/0 | 51/0 | 51/0 | 51/0 | 52/0 | 54/0 | 52/0 |

### Uninterrupted windows

| Corpus | Visit | Owners | G | I | Original | Union | Pooled | Runs | Modes | Both | Guarded | Confirmed | Extended |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| KeyRecs | within | 15 | 65 | 910 | 56/0 | 54/0 | 61/0 | 61/0 | 63/0 | 63/0 | 55/0 | 56/0 | 53/0 |
| KeyRecs | between | 22 | 84 | 1764 | 82/0 | 82/0 | 84/0 | 84/0 | 84/0 | 84/0 | 82/0 | 82/0 | 82/0 |
| LASER-Free | between | 18 | 105 | 1785 | 100/0 | 99/0 | 103/0 | 103/0 | 105/0 | 105/0 | 100/0 | 100/0 | 99/0 |
| LASER-Trans | between | 19 | 84 | 1512 | 82/1 | 82/1 | 81/0 | 81/0 | 82/0 | 82/0 | 81/1 | 82/1 | 81/1 |
| MIT-CSXPD | within | 2 | 11 | 11 | 10/0 | 10/0 | 11/0 | 11/0 | 11/0 | 11/0 | 10/0 | 10/0 | 10/0 |

### Same guard for every statistical profile

Each column gives false rejections when adding just that score to the
original at D < 8. The last column counts individual owners with fewer
false rejections under Guarded (both) and Extended respectively.

| Corpus | Visit | Windows | Original | Pooled | Runs | Modes | Both | Owners improved |
| --- | --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| KeyRecs | within | usable | 269 | 261 | 262 | 264 | 266 | 3 / 6 |
| KeyRecs | between | usable | 387 | 383 | 383 | 385 | 385 | 2 / 7 |
| KeyRecs | within | uninterrupted | 56 | 55 | 55 | 55 | 55 | 1 / 2 |
| KeyRecs | between | uninterrupted | 82 | 82 | 82 | 82 | 82 | 0 / 0 |
| LASER-Free | between | usable | 122 | 121 | 121 | 121 | 121 | 1 / 2 |
| LASER-Free | between | uninterrupted | 100 | 99 | 99 | 100 | 100 | 0 / 1 |
| LASER-Trans | between | usable | 90 | 87 | 88 | 89 | 89 | 1 / 1 |
| LASER-Trans | between | uninterrupted | 82 | 80 | 80 | 81 | 81 | 1 / 1 |
| MIT-CSXPD | within | usable | 96 | 92 | 92 | 88 | 91 | 5 / 9 |
| MIT-CSXPD | between | usable | 53 | 53 | 53 | 52 | 52 | 1 / 1 |
| MIT-CSXPD | within | uninterrupted | 10 | 10 | 10 | 10 | 10 | 0 / 0 |
| Tappy | within | usable | 19 | 17 | 16 | 19 | 18 | 1 / 1 |
| Tappy | between | usable | 54 | 52 | 52 | 52 | 52 | 1 / 1 |

## Reproduce

Use Python 3.11, NumPy 1.26.4, Kotlin CLI and JDK 21. No TensorFlow,
neural model, Aalto data or 60-second jar is needed. Set `BEHAVIOR_DATA`
to a private directory outside the repository containing the original
[KeyRecs](https://zenodo.org/records/7886743) CSVs, the
[LASER archive](https://www.cs.cmu.edu/~keystroke/laser-2012/),
[MIT-CSXPD](https://physionet.org/content/nqmitcsxpd/1.0.0/) and
[Tappy](https://physionet.org/content/tappy/1.0.0/) ZIPs. Refer to the
linked protocol documents for attribution and recording limitations.
Do not commit data or log raw JVM pipes. Relative timings are sensitive.

```powershell
$m = "biometric-custom-behavior"
$b = "$m/benchmark"
$d = "$m/src/main/java/dev/skomlach/biometric/compat/engine/internal/behavior"
$dir = $env:BEHAVIOR_DATA
if (!$dir) { throw "Set BEHAVIOR_DATA first" }
$qa = Join-Path $dir "statistical-study"
New-Item -ItemType Directory -Path $qa -ErrorAction Stop
$env:TYPING_STUDY_JAR = "$qa/paired.jar"
kotlinc.bat "$d/ContinuousTypingProfile.kt" "$b/SequentialTypingStudy.kt" -include-runtime -d $env:TYPING_STUDY_JAR
if ($LASTEXITCODE) { throw "JVM driver compilation failed" }
$env:OPENBLAS_NUM_THREADS = "1"
python -B "$b/test_statistical_typing.py" -v
if ($LASTEXITCODE) { throw "Regression tests failed" }
python -B "$b/statistical_typing.py" $env:TYPING_STUDY_JAR `
    "$dir/fixed-text.csv" "$dir/free-text.csv" "$dir/DSL-Free-vs-Transcribed.zip" `
    "$dir/neuroQWERTY.zip" "$dir/Archived-Data.zip"
```

The reported run reused the verified 30 s JVM artifact and numeric KeyRecs
cache. Other archives were read in memory with the same digest-checked
loaders. Successful process exit only establishes that the evaluations
completed. Inspect the per-protocol results.
