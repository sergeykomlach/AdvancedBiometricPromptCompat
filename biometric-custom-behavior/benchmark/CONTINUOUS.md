# Continuous typing study

The monitor is an experimental, in-memory supplemental signal for an already
authenticated session. No decision authenticates a user. Keep the existing
primary authentication and an accessible alternative. High rejection rates
make an automatic lock or challenge on each mismatch impractical.

## Data and calibration

Use the original [KeyRecs files](https://zenodo.org/records/7886743) by Tiago
Dias et al. and cite the [data article](https://doi.org/10.1016/j.dib.2023.109509).
The free-text exercise involved transcription on participants' own equipment.
It does not establish per-record physical keyboard type or Android accuracy.
Do not commit recordings. The driver checks both SHA-256 digests, uses
`fixed-text.csv` only for the same writer ordering as prior studies, ignores
both key columns of `free-text.csv` and reads single-key hold and consecutive
press durations in seconds. It restores press order with paired releases,
rounds to milliseconds and takes disjoint blocks of 50 within each session.

Split the 99 writers by a permutation with NumPy seed 57. The development
partition has 49 writers. One lacks enough data. The remaining 48 supply
186 genuine differences between sessions. No development writer appears
in the 50-writer evaluation. Earlier studies have used these public corpora.
No test writer contributes to the covariance matrix or the numeric cutoffs.

Each block yields 18 features. For log hold, press interval and release
interval measure mean, log standard deviation, lag-one correlation and
mean absolute change. Also count proportions of overlaps, short holds,
long holds, pauses, short nonnegative flights and equal adjacent holds.
The profile averages twelve windows. For development, take the first six
windows of each complete group of twelve in session two. Regularize the
standardized within-writer difference covariance with 0.2 times the identity,
then map its inverse back to the original units. The library contains only
the packed triangular factor of this population matrix. The squared distance
of two feature means is compared with a strict cutoff of 4.

A control scores only the first window in each six-window probe against
the same reference. The original control uses the common cutoff of 4.
A second control, added after inspecting the common-cutoff result, uses 7.
Both 4 and 7 are whole numbers below the respective minimum development
impostor distances of 4.9750 and 7.9199. The control is a short version of
this monitor. The fixed-phrase matcher requires the same text and cannot
serve as a direct comparator on arbitrary text.

## Held-out results

The cross-session comparison uses session one as the reference and session
two for testing. The within-session comparison uses the first twelve valid
windows of session two for enrollment and only later windows for testing.
Both comparisons include the same 50 owners. Their results overlap and
must not be pooled. Each comparison pairs exactly the same writers and
attempts for both controls and the longer observation.

| Protocol | Common-cutoff control FRR | Calibrated control FRR | Continuous FRR | Calibrated control FAR | Continuous FAR |
| --- | ---: | ---: | ---: | ---: | ---: |
| Cross-session | 408/408 | 407/408 | 387/408 (94.85%) | 1/19,992 | 0/19,992 |
| Within-session | 308/308 | 307/308 | 269/308 (87.34%) | 0/15,092 | 0/15,092 |

Compared with the separately calibrated control, FRR decreased for 13
and 24 owners respectively. Neither error count increased for any owner.
The common-cutoff control accepted no probes. Zero observed FAR is not a
guarantee. These are repeated, correlated trials and zero-effort impostors.
There is no evidence about targeted imitation or replay on a real device.

These are conditional matcher results. Of 5,650 complete cross-session
input blocks, 590 failed timing quality, including the 30-second limit.
Six additional blocks lacked timings. Within session two, 310 of 2,894
failed quality and one additional block lacked timings. Incomplete tails
are dropped. The offline study compares usable blocks. A live session stops
on invalid input or timeout, so real completion rates may be lower.

## Reproduction

Use JDK 21, Kotlin CLI, Python 3.11 and NumPy 1.26.4. Build from the repository
root. Keep the original files in a private directory outside the checkout.
The driver reads free-text data from a file or standard input and never writes samples.
Only the fit check sends derived features over a local subprocess pipe.

```powershell
$m = "biometric-custom-behavior"
$d = "$m/src/main/java/dev/skomlach/biometric/compat/engine/internal/behavior"
$dir = $env:BEHAVIOR_DATA
if (!$dir) { throw "Set BEHAVIOR_DATA first" }
$jar = "$dir/continuous.jar"
kotlinc.bat "$d/ContinuousTypingProfile.kt" "$m/benchmark/ContinuousTypingStudy.kt" -include-runtime -d $jar
if ($LASTEXITCODE) { throw "Compilation failed" }
foreach ($flag in "--fit", "--compare", "--within") {
    $options = if ($flag -ne "--compare") { $flag }
    python -B "$m/benchmark/continuous_typing.py" $jar "$dir/fixed-text.csv" "$dir/free-text.csv" @options
    if ($LASTEXITCODE) { throw "Study failed" }
}
```
