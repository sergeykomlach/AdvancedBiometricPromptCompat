# Hardware typing accuracy by enrolled profile

These results predate the [practice correction and paired regression checks](PRACTICE.md).
The current verifier also checks genuine matches separately for each CMU profile.

Behavior remains **experimental and supplemental**. These are offline false
non-matches and zero-effort false matches on public CMU data. The matcher
was developed with access to this corpus, including the evaluation sessions.
These measurements do not estimate performance on unseen Android users.

## What went wrong

The [first personalized matcher](ADAPTIVE.md) allowed larger timing errors
when the gap between presses was long relative to key holds. With the first
three enrollment samples, 19 profiles received a scale above one. All 14
profiles with more false matches had that allowance and highly variable
intervals. They accounted for all 689 additional false matches (222 → 911).
Removing 3,014 matches elsewhere hid the increase in the pooled rate.
The same 14 regressed with optional practice. Replacing the first reference
could also shift the timing centers or change the scoring rule.

Simply capping the scale at one gave only 1,364 genuine matches, below
the [pre-personalization result](ACCURACY.md) of 1,489. The correction
therefore separates evidence about the timing pattern from overall speed.

## Paired comparison

Session 1 supplies enrollment samples. Sessions 2–8 supply 350 genuine
attempts and 50 × 350 other-user attempts per enrolled profile. All 51
enrolled and no probes were excluded. The last column counts profiles
with more false matches than before personalization.

| Matcher | Genuine rejections / 17,850 | Random accepts / 892,500 | Profiles worse / 51 |
| --- | ---: | ---: | ---: |
| Before personalization | 16,361 (91.66%) | 12,921 (1.448%) | — |
| Previous, first three | 16,195 (90.73%) | 10,596 (1.187%) | 14 |
| Current, first three | 16,100 (90.20%) | 9,152 (1.025%) | 0 |
| Previous, optional practice | 16,067 (90.01%) | 10,577 (1.185%) | 14 |
| Current, optional practice | 16,059 (89.97%) | 9,135 (1.024%) | 0 |

Compared with the previous personalization in each mode, 21 profiles had
fewer false matches and 30 had the same count. Individual decisions changed.
The fixed mode gained 1,563 random matches and lost 3,007. Practice gained
1,564 and lost 3,006. Even with a lower overall rejection rate, 13 profiles
had more genuine rejections in fixed mode and 14 with practice.

For the original 14 affected profiles, genuine matches out of 4,900 went
from 118 before personalization to 368 with the previous fixed matcher
and 120 now. With practice the counts were 118 → 502 → 167. No member of
this subset lost genuine matches relative to the original baseline, but
10 and 11 respectively lost matches relative to the previous personalization.
Most of the recovery in the overall rate comes from other profiles.

Additional paired checks on the same users with fixed references 4–6 and
48–50 also found no per-profile increase in exhaustive random matches.
Relative to the previous personalized matcher, random matches fell from
19,220 to 16,732 and from 31,491 to 27,562 respectively. Genuine rejections
fell from 14,590 to 14,585 and from 9,005 to 8,998. These windows reuse probes.

## Decision rules

Only standalone hardware typing with three ten-key references changes.
Existing eligible records use the revised scores without migration.
The stored references, public API, other sources, signature matcher and
optional model veto contract are unchanged.

* For highly variable intervals, keep the absolute rhythm bound and
  enrollment scale. Only allow a scale above one when the Pearson
  correlations of both log holds and log inter-press intervals with
  their respective enrollment centers are at least 0.90. A flat sequence
  cannot supply that evidence.
* Otherwise cap the scale at one. Estimate practice effects only when
  the geometric mean interval is at most 210 ms and the log interval
  centers have a standard deviation at least 0.25 above the mean absolute
  within-position deviation (at least 0.10). Use the weighted hold error
  and change in log speed to adjust the error by at most 0.060 down or
  0.045 up. These are empirical bounds. The Android code never uses CMU
  subject IDs or per-profile benchmark ceilings.
* Optional practice still requested seven fourth samples. Three replaced
  the oldest reference, down from five. Retain the original window if
  the change in median log interval ratios indicates continued slowdown
  or excessive recovery, changes the scoring rule or widens the scale.

## Regression checks

Prepare the pinned corpora and compile the Kotlin JAR as in
[Reproduce](README.md#reproduce). From the repository root run

```powershell
python -B "$m/benchmark/verify_accuracy.py" $jar $dir
```

The verifier checks both primary modes with `--all-pairs --check-owners`.
For each owner in sorted CMU order, the offline ceiling is the smaller
of the pre-personalization and previous personalized false match counts
for that mode. The verifier requires 17,500 valid other-user attempts
per owner, the full enrollment population, zero owners above their ceiling
and the previous pooled error limits. The additional enrollment windows
use sampled controls in this command. To inspect the primary reports alone run

```powershell
python -B "$m/benchmark/evaluate.py" $jar cmu "$dir/cmu.csv" --all-pairs --check-owners
python -B "$m/benchmark/evaluate.py" $jar cmu "$dir/cmu.csv" --adaptive --all-pairs --check-owners
```

The controls also cover MEU touch and SignEEG stylus. Synthetic tests in
`HardwareTimingTest` exercise flat holds, rearranged intervals, fourth-sample
selection and bounded practice adjustments. These checks cannot establish
operational FAR or FRR, targeted imitation resistance or release readiness.
