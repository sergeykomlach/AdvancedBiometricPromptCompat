# Hardware practice and local stylus alignment

The hardware results here describe the first personalized matcher. See
[accuracy by profile](PRACTICE.md) for the revised keyboard rules and current
regression checks. Rebuilding the JAR runs the revised matcher.

The provider remains **experimental and supplemental**. These are empirical
matcher errors on public data. They exclude failed enrollment, unusable input,
replay checks, cancellation, lockout and device capture failures. They do not
measure operational Android FRR or FAR. The [previous matcher](ACCURACY.md)
is the reference for every before/after comparison below.

## Results on identical trial populations

| Protocol | Before | Personal timing or local strokes | Personal timing with optional practice |
| --- | ---: | ---: | ---: |
| CMU genuine rejections / 17,850 | 16,361 (91.66%) | 16,195 (90.73%) | 16,067 (90.01%) |
| CMU random accepts / 892,500 | 12,921 (1.448%) | 10,596 (1.187%) | 10,577 (1.185%) |
| CMU sampled random accepts / 2,550 | 58 | 50 | 50 |
| SignEEG genuine rejections / 556 | 491 (88.31%) | 470 (84.53%) | n/a |
| SignEEG random accepts / 37,268 | 0 | 0 | n/a |
| SignEEG targeted imitations accepted / 899 | 0 | 0 | n/a |

CMU enrolled 51/51 owners. Only session 1 provides references. Verification
uses sessions 2–8. Seven owners needed a fourth sample and five changed their
reference set. The first three remain the default. With the new fixed protocol,
291 previously rejected genuine attempts passed and 125 previously accepted
ones failed. Sampled same-group impostor counts went from 5, 3, 0, 6 to
3, 3, 0, 5 for both modes. Improvements in aggregate do not imply the same
decision for every user or impostor.

SignEEG enrolled 64/70 writers with up to six attempts reserved. Unusable
inputs excluded 1,152/38,420 random pairs and 17/916 imitations as before.
The 21 additional genuine accepts came without losing a previous match.
With only the first three references, 29/70 enrolled, genuine rejections
fell from 299 to 291/339 and both random and imitation accepts stayed at
0/1,945 and 0/406 respectively.

Additional controls use one sampled probe per impostor pair.

| Enrollment | Genuine rejections before → after | Random accepts before → after |
| --- | ---: | ---: |
| CMU 4–6 | 14,764 → 14,590 / 17,850 | 69 → 61 / 2,550 |
| CMU 48–50 | 9,120 → 9,005 / 17,850 | 95 → 94 / 2,550 |
| MEU touch 1–3 | 1,103 → 1,103 / 2,688 | 268 → 268 / 3,080 |

## What changes the decision

* Only standalone hardware typing with ten keys and three references can use
  personal calibration. Compute log dwell and inter-press centers as medians.
  Estimate dwell noise as the mean absolute deviation from those centers. A
  profile with stable rhythm and noise at most 0.12 keeps the old scale.
  Otherwise scale the existing error budget by
  `clamp(0.94 + 0.5 * (pace - 1) - max(0, noise - 0.10), 0.85, 1.15)`,
  where pace is median log inter-press time minus median log dwell. The
  absolute rhythm cutoff of 0.45 for variable profiles is unchanged. The
  probe cannot alter its reference set or its personal scale.
* Optional practice first requires three valid, distinct and consistent
  attempts. At least five of nine inter-press intervals must vary by 125 ms
  or more. If the median log interval ratio from attempt two to three
  exceeds 0.10, request one additional valid sample, provided the last two
  are consistent. Reject repeats of any of the three. Use attempts 2–4
  only if consistent and their scale is no larger than for 1–3. Otherwise
  keep 1–3 when a valid fourth attempt would widen the scale. Invalid input
  never completes enrollment. Store exactly three references as before.
* For standalone stylus near misses, keep the 0.80 aggregate shape floor
  and existing first-pass decisions. With three references, require at least
  two whole references to pass both global and local checks. Require equal
  lift counts, a pause of at least 40 ms, log duration difference ≤0.16,
  velocity distance ≤0.35, mean pressure difference ≤0.08, pause fraction
  difference ≤0.05 and global cost ≤0.40. Normalize the entire trace, then
  resample each of 2–16 corresponding strokes at 16 arc-length positions.
  Align within a window of three using position, relative speed and pressure.
  Every stroke must cost ≤0.22 and the mean ≤0.12. This path can only restore
  the existing minimum score. Missing contact data and degenerate strokes
  cannot provide local evidence.
* Four- and five-reference profiles, other phrase lengths, touch keys,
  external text, finger, raw and Combined keep their earlier scoring paths.
  There is no storage migration. Existing eligible profiles can produce
  different scores. Model inputs and the optional veto contract are unchanged.

## Existing model pilot

Group 3 with the same frozen model files and cutoffs, evaluated offline through
the TensorFlow Lite interpreter. The CMU model accepted 61 → 113 genuine
attempts out of 4,200 after the deterministic check (118 with practice).
It accepted 1/132 random attempts in all three runs. SignEEG accepted
3 → 6 genuine attempts out of 141, 0/240 random attempts and 0/43 imitations.
MEU decisions were unchanged. No model was retrained or packaged.

## Reproduction and limits

Compile the matcher JAR and prepare the pinned corpora as in
[Reproduce](README.md#reproduce). From the repository root in PowerShell run

```powershell
python -B "$m/benchmark/verify_accuracy.py" $jar $dir
python -B "$m/benchmark/evaluate.py" $jar cmu "$dir/cmu.csv" --adaptive --all-pairs
```

The first command includes the second protocol. It checks enrollment and
practice counts, cohort sizes, exclusions and separate error ceilings.
The second command prints just the adaptive comparison. It uses the same
enrollment selection and scoring functions as Android.

Choices were explored on CMU groups 0–2 and checked on the full public
corpus during development. The comparisons reuse subjects and probes and
are correlated. Group 3 has been inspected previously. The small difference
between the two new false accept counts does not establish a general
advantage. Zero observed imitations accepted does not imply zero risk.
High rejection rates persist. Independent, consented Android sessions and
a separate unseen population are still needed before any release decision.
