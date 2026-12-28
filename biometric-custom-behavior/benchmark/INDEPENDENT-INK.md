# Independent evaluation of fixed handwriting

Keep the current default. Only the first SVC2004 task showed a gain for the
existing opt-in Kotlin rule on independent data. All three additional genuine
matches came from one profile. No evaluated replacement met the per-profile
false match constraint across the datasets.

## Protocol

Test 1:1 writer verification with a stylus. Freeze the Kotlin rules from the
[fixed word experiment](HANDWRITING-PARITY.md#adaptive-fixed-words). Use three
enrollment captures, one probe at a time, no retries and no updates. Compare
the same enrolled profiles and the same eligible probes across algorithms.
Enrollment is conditional on Kotlin accepting the first three samples.
This favors profiles Kotlin can support. The study cannot rank standalone
enrollment success across implementations.

- **[UCI PenDigits](https://archive.ics.uci.edu/dataset/81/pen+based+recognition+of+handwritten+digits)**
  by E. Alpaydin and F. Alimoglu (CC BY 4.0). Use the original UNIPEN traces
  sampled every 100 ms. Retain only single strokes because inter-stroke gaps
  are unknown. Keep 5,564/7,494 development traces and 2,744/3,498 test traces.
  Use the first three in sample index order per writer and digit, then every
  remaining eligible attempt at that digit. Keep 30 development and 14 test
  writers separate. No session dates. This is a control for short handwriting.
  The adaptive rule requires multiple strokes.
- **[SVC2004](https://cse.hkust.edu.hk/svc2004/download.html)** by Yeung et al.
  Use the public data for noncommercial research only. Keep the two tasks
  separate. The [collection protocol](https://cse.hkust.edu.hk/svc2004/instructions.pdf)
  has two sessions at least a week apart. Use numbering as the session proxy
  since individual dates are unavailable. Use S1–3 as references, S11–20 as
  genuine probes and every other writer's S11–20 as random probes. S21–40
  are practiced imitations of the target. This is a three-reference transfer
  test on signatures. The competition used five references. Retain pen-down
  coordinates (low button bit) and elapsed time including lifts. Ignore
  pressure and orientation in Task 2. Reject decreasing timestamps. Preserve
  empty slots on invalid input.
- **[PluColl](https://doi.org/10.5281/zenodo.7894283)** provides actual repeated
  words. Reuse the 30 development prompts, 24 writers and dates from the
  previous experiment as a control. These writers have already been studied.
  We still lack an independent corpus with repeated identical words, known
  pen timing and different days. [MSDS](https://github.com/HCIILAB/MSDS)
  requires separate access and [BRUSH](https://github.com/brownvc/decoupled-style-descriptors)
  lacks point timestamps.

Reject probes outside Kotlin's stylus quality checks or 1–30,000 ms duration
for all methods. Among enrolled profiles this excluded 7 genuine, 384 random
and 21 imitation trials on Task 1, and 4, 100 and 3 on Task 2. Include eligible
probes from other writers even if their own enrollment failed. Keep any
fourth reference and recovered profile outside the paired comparison.

## Implementations

- Kotlin runs `HandwritingMode.HANDWRITING.enroll` and `enrollAdaptive`,
  then `observe` on the same points. Only `CONSISTENT` counts as a match.
  Extra matches must still fail the existing model-bound matcher check.
  This exercises the score flag only. No model inference or authentication
  happens in this benchmark.
- [SigStat 0.2.5](https://www.nuget.org/packages/SigStat/0.2.5)
  ([source](https://github.com/sigstat/sigstat), MIT). Use the upstream
  `Verifier.Train` and `Verifier.Test` with the library's `ZNormalization`
  on X, Y and elapsed time separately. Run `DtwClassifier` and
  `OneClassNearestNeighborClassifier` with their default classifier parameters.
  Accept scores of 0.5 or higher. Both verifiers receive only pen-down points.
  Timing retains gaps. The channel selection and normalization are ours.
- [Himanshu Kumar's verifier](https://github.com/Himanshu6611/Digital-Signature-Verification-System/blob/8cf8b1ba82e75b0f6f826156a982d928485f629f/code.py)
  (MIT). Use the original `extract_features_from_strokes` and `compare_features`,
  the upstream 0.5 pressure fallback and 0.75 similarity threshold. Its UI
  stores one reference. We run the complete matcher once per reference and
  require two of three votes. This aggregation belongs to the benchmark.
  No GUI or template storage is used.

Only matching pipelines run locally. No external dependency is added to Android.
The earlier Kotlin feature approximations and the 1:N writer identification
system are outside this comparison.

## Paired results

FRR is the fraction of eligible genuine probes rejected. Random and imitation
columns give false matches over eligible trials, separately. The last two
columns count profiles with increased FAR relative to default Kotlin.
All methods in a dataset share the same claim and probe indices.

| Corpus | Method | Genuine matches | FRR | Random | Imitation | Higher random | Higher imitation |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| SVC 1 | Kotlin | 38/223 | 82.96% | 0/8,586 | 11/439 | — | — |
| | Kotlin adaptive | 41/223 | 81.61% | 0/8,586 | 11/439 | 0 | 0 |
| | SigStat DTW | 103/223 | 53.81% | 111/8,586 | 45/439 | 1 | 7 |
| | SigStat OC-JKNN | 62/223 | 72.20% | 0/8,586 | 6/439 | 0 | 3 |
| SVC 2 | Kotlin and adaptive | 62/256 | 75.78% | 0/10,040 | 12/517 | 0 | 0 |
| | SigStat DTW | 74/256 | 71.09% | 55/10,040 | 29/517 | 1 | 4 |
| | SigStat OC-JKNN | 36/256 | 85.94% | 0/10,040 | 4/517 | 0 | 2 |
| PenDigits test | Kotlin and adaptive | 594/2,235 | 73.42% | 140/26,747 | — | 0 | — |
| | SigStat DTW | 1,352/2,235 | 39.51% | 3,346/26,747 | — | 75 | — |
| | SigStat OC-JKNN | 954/2,235 | 57.32% | 1,709/26,747 | — | 69 | — |
| PluColl development | Kotlin | 305/746 | 59.12% | 56/16,800 | — | — | — |
| | Kotlin adaptive | 314/746 | 57.91% | 56/16,800 | — | 0 | — |
| | SigStat DTW | 542/746 | 27.35% | 1,225/16,800 | — | 166 | — |
| | SigStat OC-JKNN | 410/746 | 45.04% | 296/16,800 | — | 84 | — |

PenDigits development had 201/300 initial profiles. Both Kotlin versions
matched 905/4,170 genuine and 972/112,050 random probes. DTW matched 2,639
and 20,737. OC-JKNN matched 1,936 and 12,597. No adaptive profile lost
genuine matches or increased either false count in any run.

| Corpus | Enrolled on three | Requested fourth | Recovered | Recovered genuine | Recovered random | Recovered imitation |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| SVC 1 | 23/40 | 2 | 1 | 0/9 | 0/374 | 0/15 |
| SVC 2 | 26/40 | 2 | 2 | 0/20 | 0/772 | 0/40 |
| PenDigits test | 109/140 | 0 | 0 | — | — | — |
| PluColl development | 566/720 | 7 | 2 | 0/2 | 0/60 | — |

### Paired subset with the second project

To bound the cost of the Python DTW, keep all genuine and targeted trials
and one other eligible writer per profile, the next numeric ID cyclically.
Rerun every method on that same selection. Only random denominators change.
The table shows **genuine / random / imitation matches**. A dash indicates
that imitation probes are unavailable.

| Corpus | Trial counts | Kotlin | Adaptive | SigStat DTW | SigStat OC-JKNN | Kumar, two votes |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| SVC 1 | 223 / 226 / 439 | 38 / 0 / 11 | 41 / 0 / 11 | 103 / 10 / 45 | 62 / 0 / 6 | 118 / 0 / 122 |
| SVC 2 | 256 / 257 / 517 | 62 / 0 / 12 | 62 / 0 / 12 | 74 / 0 / 29 | 36 / 0 / 4 | 131 / 0 / 109 |
| PenDigits test | 2,235 / 2,277 / — | 594 / 3 / — | 594 / 3 / — | 1,352 / 239 / — | 954 / 118 / — | 611 / 27 / — |
| PluColl development | 746 / 714 / — | 305 / 1 / — | 314 / 1 / — | 542 / 60 / — | 410 / 12 / — | 632 / 162 / — |

Kumar increased imitation FAR on 16 and 17 profiles for SVC 1 and 2.
Random FAR rose on 12 PenDigits and 136 PluColl profiles.

### Exploratory checks

After measuring the native methods, we tested retaining every adaptive
acceptance and additionally accepting an attempt when DTW scored at least
0.75 and OC-JKNN scored 1.0 on that attempt. This added one genuine match
on PluColl and none on either SVC task. On PenDigits it added 16 genuine
matches and 53 random matches across seven affected false-match profiles.
Reject this combination. Neither the combination nor the external classifiers
are used to authenticate in the library.

We also computed an optimistic upper bound for **one global cutoff per
method and corpus** using the full trials. If a profile previously had b
false matches of a given kind, a score-only rule has to reject that kind's
(b+1)th highest impostor score, including ties. Take the largest such
blocked score across profiles and kinds. Count genuine scores strictly
above it. This uses test labels in hindsight only to diagnose the limit
of rethresholding. No threshold is fitted for deployment. This bound ignores
the additional requirement to preserve genuine matches in each profile.

| Corpus | Adaptive genuine matches | SigStat DTW ceiling | SigStat OC-JKNN ceiling |
| --- | ---: | ---: | ---: |
| SVC 1 | 41 | 11 | 0 |
| SVC 2 | 62 | 10 | 0 |
| PenDigits test | 594 | 5 | 0 |
| PluColl development | 314 | 2 | 0 |

For OC-JKNN the binary votes tie at the highest value, so even a single
over-budget positive can force rejection of all probes. This result applies
only to the selected features and pipeline. Never infer zero deployment
risk from finite samples, or treat these datasets as fresh holdouts again.

## Reproduce

Use PowerShell from the repository root with Python 3.11+ including Tk,
Kotlin CLI, JDK, Android SDK 36, .NET 9 SDK and gzip supporting Unix compress.
Keep all archives outside source control. The local runners check original
archive digests. The pinned Python reference runs as code in worker processes.
Inspect its source before running. Setup requires the following files under
`biometric-custom-behavior/build/ink-study`.

- [pendigits.zip](https://archive.ics.uci.edu/static/public/81/pen+based+recognition+of+handwritten+digits.zip)
- [Task1.zip](https://cse.hkust.edu.hk/svc2004/Task1.zip) and
  [Task2.zip](https://cse.hkust.edu.hk/svc2004/Task2.zip) for research only
- [plucoll-2001.tgz](https://zenodo.org/records/7894283)
- [sigstat.0.2.5.nupkg](https://api.nuget.org/v3-flatcontainer/sigstat/0.2.5/sigstat.0.2.5.nupkg)
  from NuGet for the local package source
- [sigstat/kumar.py](https://raw.githubusercontent.com/Himanshu6611/Digital-Signature-Verification-System/8cf8b1ba82e75b0f6f826156a982d928485f629f/code.py)
  with unmodified line endings

### Build and test the runners

```powershell
$m = "biometric-custom-behavior"
$b = "$m/benchmark"
$d = "$m/src/main/java/dev/skomlach/biometric/compat/engine/internal/behavior"
$ink = "$m/build/ink-study"
$jar="$ink/independent.jar"
$files = "BehaviorMode","BehaviorModels","BehaviorSample","BehaviorMatcher","ExtendedEnrollment","HardwarePractice","RelativeRhythm","BehaviorReplayPolicy","BehaviorScorer","BehaviorSignatureMatcher","SignatureMotion","HandwritingProfile","PenTurns","FixedWordMotion" | ForEach-Object { "$d/$_.kt" }
kotlinc.bat $files "$b/Benchmark.kt" "$b/Comparison.kt" "$b/KeyboardStudy.kt" "$b/HandwritingStudy.kt" "$b/IndependentInk.kt" -cp "$env:ANDROID_HOME/platforms/android-36/android.jar" -include-runtime -d $jar
if ($LASTEXITCODE) {exit $LASTEXITCODE}
python -B "$b/test_handwriting.py"
python -B "$b/test_independent_ink.py"
$env:DOTNET_CLI_TELEMETRY_OPTOUT = "1"
$env:DOTNET_NOLOGO = "1"
$project = "$b/sigstat/InkReference.csproj"
$out = "$ink/sigstat"
dotnet restore $project --artifacts-path $out --source https://api.nuget.org/v3/index.json --source (Resolve-Path $ink).Path --verbosity quiet
dotnet build $project --artifacts-path $out --no-restore --verbosity quiet
Get-FileHash "$ink/sigstat/bin/InkReference/debug/SigStat.Common.dll"
python -B -m pip install --disable-pip-version-check --no-cache-dir --no-compile --only-binary=:all: --no-deps --target "$ink/sigstat/py" numpy==2.2.6
```

Verify the built SigStat.Common.dll SHA-256 matches
`353530bf4ff0fee3af53a2b433fbc815d6b3572cbd0f5af505fe27e6fe7eca5e`.
Stop at any failure.

### Run local comparisons

```powershell
python -B "$b/independent_ink.py" "$ink/independent.jar" "$ink/sigstat/bin/InkReference/debug/InkReference.dll" "$ink/pendigits.zip" --gzip "C:/Program Files/Git/usr/bin/gzip.exe" --partition tra
python -B "$b/independent_ink.py" "$ink/independent.jar" "$ink/sigstat/bin/InkReference/debug/InkReference.dll" "$ink/pendigits.zip" --gzip "C:/Program Files/Git/usr/bin/gzip.exe" --partition tes
python -B "$b/independent_ink.py" "$ink/independent.jar" "$ink/sigstat/bin/InkReference/debug/InkReference.dll" "$ink/Task1.zip"
python -B "$b/independent_ink.py" "$ink/independent.jar" "$ink/sigstat/bin/InkReference/debug/InkReference.dll" "$ink/Task2.zip"
python -B "$b/independent_ink.py" "$ink/independent.jar" "$ink/sigstat/bin/InkReference/debug/InkReference.dll" "$ink/plucoll-2001.tgz"
$env:OPENBLAS_NUM_THREADS = "1"
$env:PYTHONPATH = (Resolve-Path "$ink/sigstat/py").Path
python -B "$b/independent_ink.py" "$ink/independent.jar" "$ink/sigstat/bin/InkReference/debug/InkReference.dll" "$ink/pendigits.zip" --gzip "C:/Program Files/Git/usr/bin/gzip.exe" --partition tes --kumar "$ink/sigstat/kumar.py"
python -B "$b/independent_ink.py" "$ink/independent.jar" "$ink/sigstat/bin/InkReference/debug/InkReference.dll" "$ink/Task1.zip" --kumar "$ink/sigstat/kumar.py"
python -B "$b/independent_ink.py" "$ink/independent.jar" "$ink/sigstat/bin/InkReference/debug/InkReference.dll" "$ink/Task2.zip" --kumar "$ink/sigstat/kumar.py"
python -B "$b/independent_ink.py" "$ink/independent.jar" "$ink/sigstat/bin/InkReference/debug/InkReference.dll" "$ink/plucoll-2001.tgz" --kumar "$ink/sigstat/kumar.py"
```

`g` counts genuine matches, `r` random matches and `f` imitation matches.
The four profile counts are more genuine matches, fewer genuine matches,
more random matches and more imitation matches, in that order. The runner
fails on a Kotlin regression. A successful exit can also mean a tie.
External results and exploratory checks are diagnostics. The development
partition of PenDigits was run before the exploratory checks were added.
No raw traces or per-writer results need to be saved.
