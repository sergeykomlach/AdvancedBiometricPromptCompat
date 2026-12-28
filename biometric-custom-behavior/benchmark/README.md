# Offline evaluation of Behavior

See [hardware accuracy by profile and regression checks](PRACTICE.md) and
[local stylus alignment](ADAPTIVE.md). Earlier hardware results there, the
[previous calibration](ACCURACY.md) and the original measurements below are
historical. Rebuilding the JAR runs the current matcher.

See the [model pilot and Android study](STUDY.md) for the separate rolling
enrollment protocol, short-phrase networks, targeted imitations and LiteRT checks.

The release decision remains **experimental, supplemental only**. This harness
runs the Android provider's Kotlin profile matcher and a small comparison model
outside the Android build. It prints aggregate counts. No network access,
training data, weights or additional dependencies are needed on a device.

The [handwriting study](HANDWRITING.md) compares the existing signature
matcher against fixed words and tests continuous evidence on different words.

## Reproduce

Use trusted originals. Store them in a private directory outside version control.
Biometric recordings can identify people. Do not attach them to bug reports,
publish them with a package or collect production samples for this experiment.

* [MEU-Mobile KSD](https://archive.ics.uci.edu/dataset/399/meu%2Bmobile%2Bksd)
  by Noor Al-Obaidi (2016), CC BY 4.0. Save the original
  [ZIP](https://archive.ics.uci.edu/static/public/399/meu%2Bmobile%2Bksd.zip) as `meu.zip`.
* [CMU benchmark](https://www.cs.cmu.edu/~keystroke/) by Killourhy and Maxion
  (2009). Save [the original CSV](https://www.cs.cmu.edu/~keystroke/DSL-StrongPasswordData.csv)
  as `cmu.csv` without changing line endings. Follow the authors' use and citation terms.
* [SignEEG v1.0](https://zenodo.org/records/8332198) by Mishra et al.,
  [data description](https://pmc.ncbi.nlm.nih.gov/articles/PMC11220021/),
  CC BY 4.0. Use the original ZIP or a ZIP retaining the 2,047 signature
  CSV entries with unchanged names, paths and bytes as `signatures.zip`.
  The reader verifies a digest over these entries and ignores EEG and images.

Run at repository root with PowerShell, JDK 21, Kotlin CLI 2.1.0, Android SDK 36
and Python 3.11. Set `BEHAVIOR_DATA` to the local directory above. The JAR must
be built from this checkout. Only the eleven library source files below are
needed. The Android JAR supplies compile-time types.

```powershell
$m = "biometric-custom-behavior"
$d = "$m/src/main/java/dev/skomlach/biometric/compat/engine/internal/behavior"
$files = "BehaviorMode","BehaviorModels","BehaviorSample","BehaviorMatcher","ExtendedEnrollment","HardwarePractice","RelativeRhythm","BehaviorReplayPolicy","BehaviorScorer","BehaviorSignatureMatcher","SignatureMotion" |
    ForEach-Object { "$d/$_.kt" }
$dir = $env:BEHAVIOR_DATA
if (!$dir) { throw "Set BEHAVIOR_DATA first" }
$jar = "$dir/behavior.jar"
kotlinc.bat $files "$m/benchmark/Benchmark.kt" "$m/benchmark/Comparison.kt" "$m/benchmark/KeyboardStudy.kt" -cp "$env:ANDROID_HOME/platforms/android-36/android.jar" -include-runtime -d $jar
if ($LASTEXITCODE) { throw "Compilation failed" }
foreach ($item in "meu.zip","cmu.csv","signatures.zip") {
    $dataset = if ($item -eq "signatures.zip") { "signeeg" } else { $item.Split('.')[0] }
    python -B "$m/benchmark/evaluate.py" $jar $dataset "$dir/$item"
    if ($LASTEXITCODE) { throw "Evaluation failed for $item" }
}
```

To compare optional keyboard enrollment policies on identical probes, see
[extended practice](PRACTICE.md). The CMU flags `--adaptive` and `--extended`
reserve four and six attempts respectively in session 1. Use one at a time.
The model training protocol keeps its existing enrollment policy.

For [paired keyboard diagnostics and multi-session comparisons](PRACTICE.md#paired-keyboard-studies),
also save the original `fixed-text.csv` from [KeyRecs](https://zenodo.org/records/7886743).
Only the offline studies use this additional file. The driver verifies its SHA-256.
See also [standalone keyboard alternatives](#standalone-keyboard-alternatives).
Use the same study harness and data in both JARs for a matcher comparison.

```powershell
python -B "$m/benchmark/test_keyboard_study.py"
python -B "$m/benchmark/keyboard_study.py" $jar cmu "$dir/cmu.csv"
python -B "$m/benchmark/keyboard_study.py" $jar keyrecs "$dir/fixed-text.csv"
```

Append `--baseline "$dir/baseline.jar"` to either study command to fail on
a change in screened trials or enrollment coverage, or any owner's increase
in genuine rejections or random accepts for the same strategy. Without it
the study is descriptive. The comparison of different enrollment strategies
within CMU is always descriptive. Use the Python entry point so that
anonymous trial counts and the screening mask stay in the local pipe.

## Protocol and results

* Reconstruct the ten printable key positions in milliseconds. Preserve elapsed
  time through omitted modifiers and drop Enter. CMU combines Shift with R.
  Use a placeholder phrase. No password text enters the matcher.
* Use the first three genuine attempts per owner. No enrollment retries.
  MEU uses subsequent rows, CMU uses sessions 2–8. For SignEEG sort numerically
  by repetition, remove 20 duplicate projected traces before enrollment,
  then use the remaining attempts. Retain pen contact, stroke IDs and relative
  milliseconds. Divide tablet coordinates by 10 and pressure by 32,767.
  These projections approximate Android input and lack device calibration.
* Require sample structure, quality, source and profile consistency. Use
  `BehaviorMatcher.score` and `matches` on each eligible profile. For every
  other subject use one genuine probe indexed by owner number modulo the
  number of that subject's probes. SignEEG owner numbers start at zero in
  first occurrence order after sorting. Score all available targeted imitations.
* FNMR counts rejected genuine probes. FMR counts accepted zero-effort
  impostors. Only enrolled owners and usable probes enter the denominators.
  Counts are pooled by attempt. Multiple attempts by one person are correlated.

| Corpus and source | Enrolled | FNMR | Zero-effort FMR | Accepted imitations |
| --- | ---: | ---: | ---: | ---: |
| MEU touch keys | 56/56 | 1,103/2,688 (41.03%) | 268/3,080 (8.70%) | unavailable |
| CMU hardware | 51/51 | 16,431/17,850 (92.05%) | 60/2,550 (2.35%) | unavailable |
| SignEEG stylus | 29/70 | 311/339 (91.74%) | 0/1,945 | 0/406 |

For SignEEG, 3 owners had unusable enrollment samples and 38 failed consistency.
Before matching, 56/2,001 zero-effort and 14/420 imitation probes failed input
checks. All genuine probes and both typing datasets passed probe screening.
Zero observed matches cannot establish a safe error rate. The same counts were
observed before and after the timing fix. Synthetic regressions separately
exercise the timing cases absent from these aggregate comparisons.

## Model comparison

Divide sorted subjects into four groups by round-robin after Kotlin shuffle
with seed 57. Each group serves once as test, the preceding group as validation
and the remaining two as training. Keep impostor pairs within a group. Evaluate
imitations only when the forger is also held out or has no genuine records.
Imitations never enter fitting or threshold selection. These constraints reduce
the number of impostors compared with the full evaluation above.

Compare the current rule, a different cutoff on the same score and a
class-balanced logistic regression fitted from scratch per fold. Features are
the matcher score and minimum and average distances to references for dwell
and inter-key times or shape, speed and log duration. Fit scaling on training
pairs only. For both alternatives choose the strict cutoff accepting at most
1% of validation impostors. This is an experimental operating point chosen for
comparison. The small validation groups cannot guarantee that rate on new users.

| Error on held-out groups | Current | Score cutoff only | Logistic regression |
| --- | ---: | ---: | ---: |
| MEU genuine rejected | 1,103/2,688 | 2,164/2,688 | 2,200/2,688 |
| MEU impostors accepted | 59/728 | 7/728 | 8/728 |
| CMU genuine rejected | 16,431/17,850 | 16,905/17,850 | 15,961/17,850 |
| CMU impostors accepted | 15/600 | 10/600 | 4/600 |
| Stylus genuine rejected | 311/339 | 64/339 | 10/339 |
| Stylus impostors accepted | 0/461 | 5/461 | 6/461 |
| Stylus imitations accepted | 0/92 | 6/92 | 13/92 |

The learned model accepted 8/20 imitations in one fold. Neither alternative
qualifies for deployment. The initial single split was extended to four
groups as a sensitivity check. MEU and SignEEG also informed earlier matcher
development. Treat these figures as exploratory, with no independent release
validation or calibrated probabilities.

## Standalone keyboard alternatives

The [earlier comparison](PRACTICE.md) showed that relaxing tempo checks can
also accept more other writers. The optional Android model can only veto
a match. Here three independent scorers replace the decision **in the
experiment only**. All keep the current extended enrollment and screening.
The Kotlin benchmark supplies retained positions, the screening mask and
baseline decisions to a local pipe. Do not redirect its internal transfer
modes to files. The Python driver reports aggregates and saves no model.

Use the [reproduction setup](#reproduce) above, a freshly built JAR with
`KeyboardStudy.kt`, the original CMU and KeyRecs files, and NumPy 1.26.4
in the offline Python environment. No TensorFlow dependency is needed here.

```powershell
python -B -m unittest discover -s "$m/benchmark" -p "test_keyboard*.py"
python -B "$m/benchmark/keyboard_alternatives.py" $jar "$dir/cmu.csv" "$dir/fixed-text.csv"
python -B "$m/benchmark/keyboard_alternatives.py" $jar "$dir/cmu.csv" "$dir/fixed-text.csv" --within
```

Use the first six attempts of session 1 as the enrollment budget. Test
only later sessions. Each attempt has ten holds and nine inter-press
intervals in milliseconds, transformed with log(1 + duration).

* **Ordinal** compares the ordering of all 45 hold pairs and 36 interval
  pairs. Each reference votes, with zero for ties.
* **Gaussian** estimates a joint distribution of mean enrollment timings
  and later timings, weighting each owner equally. Rank probes by their
  conditional versus population log likelihood.
* **Discriminant** learns a shared linear score for same-writer versus
  different-writer pairs from ten channel summaries including pace,
  centered shape and deviations outside the observed range. Both learned
  methods regularize covariance toward its diagonal.

### Cross-corpus results

Split the source roster by writer with seed 57. Use 63 KeyRecs writers
for fitting and 32 for calibration when testing CMU. In reverse use 34
and 17 CMU writers. A writer never supplies negative examples across the
fit/calibration boundary. Test all 51 CMU and 95 enrolled KeyRecs owners.
Keep usable probes from the four unenrolled KeyRecs writers as negatives.
These are public development data, previously inspected for other studies.

Freeze two global cutoffs on the source alone. **Pooled** permits at most
1% of calibration negatives. **Strict** takes the most restrictive cutoff
needed to stay within every calibration owner's baseline false accept count.
Reject ties at the cutoff. Neither rule guarantees the same error rates
on new writers. The two columns show FRR / FAR and the number of owners
whose FAR increased compared with the current matcher.

| Target and scorer | Pooled FRR / FAR | Higher FAR | Strict FRR / FAR | Higher FAR |
| --- | ---: | ---: | ---: | ---: |
| CMU current | 88.26% / 1.010% | – | 88.26% / 1.010% | – |
| CMU ordinal | 46.96% / 18.180% | 50 | 93.56% / 0.596% | 27 |
| CMU Gaussian | 74.10% / 8.492% | 47 | 98.66% / 0.025% | 6 |
| CMU discriminant | 88.55% / 0.779% | 25 | 99.33% / 0.021% | 1 |
| KeyRecs current | 97.61% / 0.350% | – | 97.61% / 0.350% | – |
| KeyRecs ordinal | 98.64% / 0.035% | 16 | 99.84% / 0.0003% | 1 |
| KeyRecs Gaussian | 83.83% / 4.532% | 89 | 98.85% / 0.052% | 16 |
| KeyRecs discriminant | 91.44% / 1.272% | 87 | 99.29% / 0.029% | 6 |

No replacement reduced overall FRR without increasing FAR for some owners.
The driver also checks individual FRR regressions and counts new false
accepts even when other false accepts disappear.

### What calibration could recover

The `hindsight only` rows use test labels **after** scoring to find the
most permissive threshold for each test owner under that owner's measured
false accept budget. This is an optimistic bound for these scores on these
trials. It cannot be used for a real decision.

| Best FRR at the same per-owner FAR limits | CMU | KeyRecs |
| --- | ---: | ---: |
| Ordinal | 94.44% | 98.31% |
| Gaussian | 96.31% | 98.44% |
| Discriminant | 86.45% | 96.57% |

Only the discriminant shows potential for a lower aggregate FRR on both.
Even with hindsight, it worsened FRR for 14 CMU and 10 KeyRecs owners.
At unchanged total false accept counts, it newly accepted 3,824 CMU and
1,478 KeyRecs negative trials the baseline rejected.

### Same-corpus control

With `--within`, hold out one third of eligible writers in each corpus,
including their probes as the only negatives for other test writers.
Compare fitting on the other corpus with fitting on the remaining local
writers, using the same outer test subset in both cases. Split local
development writers again for calibration. These are smaller, single-split
comparisons and use different denominators from the full test above.

| Test subset | Current FRR / FAR | Transferred discriminant, pooled | Local discriminant, pooled | Higher FAR locally |
| --- | ---: | ---: | ---: | ---: |
| CMU, 17 owners | 91.765% / 0.376% | 90.790% / 0.487% | 79.462% / 1.971% | 14 |
| KeyRecs, 32 owners | 96.172% / 0.481% | 91.277% / 1.982% | 92.783% / 1.693% | 22 |

Local calibration still produced owner regressions. With the strict cutoff,
local discriminant FRR rose to 96.319% on CMU and 98.525% on KeyRecs.
The experiment does not isolate phrase, hardware, enrollment practice and
training-set size as individual causes. Keep these scorers offline.

## Open implementations reviewed

* [TypeFormer](https://github.com/gstrag/TypeFormer) provides MIT-licensed code
  and lists pretrained weights. Its [published evaluation](https://arxiv.org/abs/2212.13075)
  uses five enrollment sessions of 50 keystrokes. Test a short fixed-phrase
  adaptation separately before considering conversion for Android.
* [TypeNet](https://github.com/BiDAlab/TypeNet) is a useful sequence baseline.
  The benchmark requires a separate agreement. Verify redistribution rights
  for any data and trained weights independently of the code license.
* [DsDTW](https://github.com/KAKAFEI123/DsDTW) learns local signature features
  before alignment. Its PyTorch/CUDA research pipeline would need mobile
  conversion and verified rights to weights. [FBU-DTW](https://github.com/SCUT-BIP-Lab/FBU-DTW-for-signature-verification)
  is a GPL-3.0 comparison project. [SigStat](https://github.com/sigstat/sigstat)
  is an MIT-licensed C# reference for signature evaluation. No third-party code
  or weights were imported.

## Remaining release evidence

Set acceptable enrollment, genuine rejection, false match and attack acceptance
limits for the intended use before testing on new participants. Collect
consented, multi-session Android captures across touch keys, hardware keys,
finger, stylus and real Combined sessions. Include users with varied motor
abilities, multiple devices, skilled imitation and replay. Keep an accessible
primary alternative. Report participant-level uncertainty and device-specific
failures. A classifier experiment cannot validate capture integrity, replay
defenses, lockout, presentation attack detection or on-device latency.
Follow [manual QA](../QA.md) and the [security contract](../../docs/security/behavior-production-security.md)
before any change to the provider's trust level.
