# Sequential typing study

The 300-key experimental monitor reaches its baseline earlier. **It did not
reduce false rejections at unchanged observed false acceptance.** Keep the
original monitor as the default. Neither monitor authorizes access.

The [Siamese follow-up](SIAMESE.md) compares both controls with a shared
neural encoder and checks the effect of a longer per-window deadline.

## Algorithm

`BehaviorMonitorMode.CONTINUOUS_TYPING.startSequential()` takes six valid
50-key windows to create a frozen reference. The control `start()` takes
twelve. They share capture, input and session checks, feature extraction,
replay screening and cleanup. Neither reads editor contents. The candidate adds
only counts of hold, press-to-press, press-after-release and release-to-release
durations in fixed millisecond bins. Negative intervals retain overlap information.

Every verification group has six new windows. At prefix length i, compare the
means of the original 18 features with the existing regularized squared distance
D. For each histogram bin take the squared difference between the square roots
of the mean counts per window plus 0.1. Weight hold and flight bins twice.
The prefix cost is the sum of these terms plus D / 4. Accumulate i² times that
cost. At or above 11 × (1² + … + 6²), emit one early RECHECK and consume the
rest of the group without opening a new attempt. Costs are nonnegative. The
overlapping prefixes are correlated, so the sum is a score, not a probability.
Never issue CONSISTENT before the end. The final version also requires D < 4
on the entire group. The shorter reference can still change D. An unchanged
cutoff does not guarantee an unchanged false acceptance rate.

## Protocol

The development split from the [original KeyRecs study](CONTINUOUS.md)
was used to explore 150 and 300 reference presses, timing bins, prefix
weights and cutoffs. The 300-key reference was more stable. We used 11,
below the smallest development impostor score of about 11.44 with this
configuration. There is no per-user threshold or online template update.

Use the first visit for enrollment and the second visit for cross-visit
checks. For within-visit tests use the last or sole visit, reserving the
first 12 windows for the control. The candidate uses only the first six.
Both see exactly the same subsequent, disjoint 300-key probes. For each
reference compare the owner's probes and every other eligible writer's
probes. An early rejection counts once. Fail the comparison if pooled
FRR does not fall or FAR increases for even one owner. Protocols overlap
and must not be pooled. Only ordinary non-owner typing was tested.

* [KeyRecs](https://zenodo.org/records/7886743), Tiago Dias et al.,
  [data article](https://doi.org/10.1016/j.dib.2023.109509). Reused
  training and evaluation partitions. The latter is a regression check.
* [MIT-CSXPD v1.0.0](https://physionet.org/content/nqmitcsxpd/1.0.0/),
  [Giancardo et al.](https://doi.org/10.1038/srep34468). Use the visit
  mapping only. Keep single printable labels and space, retaining just the
  time pairs sorted by press. No clinical variables are used. In the first
  independent check, the candidate without the final veto reduced within-visit
  false rejects from 96 to 87 out of 118 but introduced 3 false matches
  in 4,956 comparisons across two owners. KeyRecs also gained one false
  match per protocol. This prompted the extra veto. MIT-CSXPD is therefore
  a regression set for the final rule.
* [Tappy v1.0.0](https://physionet.org/content/tappy/1.0.0/),
  [Adams](https://doi.org/10.1371/journal.pone.0188226). Independent
  check after freezing the veto. Only Archived-Data.zip is used. Take
  the first two dates with at least 900 usable records per writer, up to
  1,800 per date. A day is a proxy for a visit and may span applications.
  We treated the logged time as approximate release time and subtracted
  hold duration, then sorted by press. In a format check this matched
  recorded press intervals within 5 ms in 298,238 of 420,903 adjacent
  samples, versus 47,726 when treating it as press time. This approximation,
  omissions and pauses limit comparability. 2,634 malformed or unassigned
  rows encountered during selection were skipped. Of 266 writer keys, 126
  had at least one qualifying day and 97 had two.

Both external datasets are from [PhysioNet](https://doi.org/10.1038/s44360-026-00096-z),
under the [Open Data Commons Attribution License](https://opendatacommons.org/licenses/by/1-0/).
Use the published originals. No recordings are distributed here.

## Final paired results

Only complete windows that passed quality checks are used in this table.
The offline comparison skips invalid windows. Real monitoring stops at the
first such window. FRR counts genuine rejections. FAR counts false matches.
The last three columns count owners.

| Corpus | Protocol | Paired | Control FRR | Sequential FRR | FAR for each | FRR down | FRR up | FAR up |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| KeyRecs evaluation | Within | 50/50 | 269/308 | 295/308 | 0/15,092 | 2 | 20 | 0 |
| KeyRecs evaluation | Between | 50/50 | 387/408 | 399/408 | 0/19,992 | 3 | 10 | 0 |
| MIT-CSXPD | Within | 43/85 | 96/118 | 109/118 | 0/4,956 | 3 | 14 | 0 |
| MIT-CSXPD | Between | 12/31 | 53/64 | 62/64 | 0/704 | 0 | 7 | 0 |
| Tappy | Within day | 12/126 | 19/20 | 20/20 | 0/220 | 0 | 1 | 0 |
| Tappy | Between days | 26/97 | 54/54 | 54/54 | 0/1,350 | 0 | 0 | 0 |

All six comparisons failed the joint requirement. In particular the Tappy
candidate rejected every scorable genuine attempt. Zero observed false
matches provide little evidence when virtually everyone is rejected.

## Uninterrupted acquisition

Here both monitors start at the first complete block in the last visit or
day, without skipping invalid blocks. Decisions count RECHECK too. The
first probes can differ, so these are coverage counts, not paired error rates.

| Corpus | Invalid windows across visits | Enrolled control → sequential | First decision | First CONSISTENT |
| --- | ---: | ---: | ---: | ---: |
| KeyRecs evaluation | 596/5,656 | 25 → 34 of 50 | 15 → 26 | 3 → 0 |
| MIT-CSXPD | 1,301/3,194 | 4 → 6 of 85 | 2 → 4 | 0 → 0 |
| Tappy qualifying days | 4,938/6,556 | 0 → 0 of 126 | 0 → 0 | 0 → 0 |

No Tappy writer supported an uninterrupted paired check. The offline
study cannot test Android input provenance, focus, actual hardware,
consent, or behavior after a device switch. Do not use either signal
for automatic lockout, unlocking, or session extension.

## Reproduction

Use JDK 21, Kotlin CLI, Python 3.11 and NumPy 1.26.4 for KeyRecs.
Set BEHAVIOR_DATA to a private directory outside the repository containing
the two published archives and original KeyRecs CSVs. Only aggregate results
are printed. The driver verifies the source files and reads archives in
memory without extracting them. The Kotlin study directly uses the Android
profile. Its output reports failed performance comparisons as data.

```powershell
$m = "biometric-custom-behavior"
$d = "$m/src/main/java/dev/skomlach/biometric/compat/engine/internal/behavior"
$b = "$m/benchmark"
$dir = $env:BEHAVIOR_DATA
if (!$dir) { throw "Set BEHAVIOR_DATA first" }
$jar = "$dir/sequential.jar"
kotlinc.bat "$d/ContinuousTypingProfile.kt" "$b/SequentialTypingStudy.kt" -include-runtime -d $jar
if ($LASTEXITCODE) { throw "Compilation failed" }
python -B "$b/test_sequential_typing.py"
python -B "$b/sequential_typing.py" $jar --keyrecs "$dir/fixed-text.csv" "$dir/free-text.csv" --development
python -B "$b/sequential_typing.py" $jar --keyrecs "$dir/fixed-text.csv" "$dir/free-text.csv"
python -B "$b/sequential_typing.py" $jar --mit "$dir/neuroQWERTY.zip"
python -B "$b/sequential_typing.py" $jar --tappy "$dir/Archived-Data.zip"
```
