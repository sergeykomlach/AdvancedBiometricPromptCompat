# Previous Behavior matching accuracy

See [hardware accuracy by profile](PRACTICE.md) and [local stylus alignment](ADAPTIVE.md)
for the current results. The measurements below predate those changes.

The provider stays experimental and supplemental. These are offline matcher
errors among enrolled owners and eligible probes. They exclude failure to enroll,
lockout, cancellation, replay screening and Android input rejection. Operational
FRR and FAR still need independent Android sessions.

## Paired comparison

The baseline is the pre-calibration matcher with rolling enrollment. Keep the same
three references, probe order and eligibility for both algorithms. The
[public data setup](README.md#reproduce) checks corpus digests. Use CMU sessions
2–8 after enrolling in session 1. For SignEEG reserve six genuine samples and
keep the first three consistent references. Score every remaining eligible
genuine probe against its owner and every other enrolled owner, plus all eligible
targeted imitations. Count errors by attempt.

| Corpus and error | Before | After | Eligible attempts |
| --- | ---: | ---: | ---: |
| CMU hardware false rejections | 16,431 (92.05%) | 16,361 (91.66%) | 17,850 |
| CMU hardware false accepts | 13,307 (1.49%) | 12,921 (1.45%) | 892,500 |
| SignEEG stylus false rejections | 514 (92.45%) | 491 (88.31%) | 556 |
| SignEEG random false accepts | 0 | 0 | 37,268 |
| SignEEG targeted imitations accepted | 0 | 0 | 899 |

All 51 CMU owners enrolled. SignEEG enrolled 64/70. Input checks excluded
1,152 of 38,420 random pairs and 17 of 916 imitations, unchanged. The same
probes occur in multiple pairs. Counts are correlated. Lower pooled false
acceptance does not guarantee unchanged decisions on individual impostors or
new populations. Zero observed accepts cannot establish a zero error rate.

On CMU, 98 previously rejected genuine attempts now pass and 28 previously
accepted attempts now fail. Within the four original subject groups, the sampled
impostor counts changed from 5, 4, 0, 6 to 5, 3, 0, 6. The deterministic results
below use the [original sampled protocol](README.md#protocol-and-results) with
one other-writer probe per pair, excluding enrollment retries.

| Enrollment attempts | Genuine rejects before → after | Random accepts before → after |
| --- | ---: | ---: |
| CMU 1–3 | 16,431 → 16,361 / 17,850 | 60 → 58 / 2,550 |
| CMU 4–6 | 14,934 → 14,764 / 17,850 | 72 → 69 / 2,550 |
| CMU 48–50 | 9,117 → 9,120 / 17,850 | 95 → 95 / 2,550 |
| SignEEG 1–3 | 311 → 299 / 339 | 0 → 0 / 1,945 |
| MEU touch 1–3 | 1,103 → 1,103 / 2,688 | 268 → 268 / 3,080 |

The final CMU row for practiced enrollment has three additional rejections.
Using later attempts alone also increases random matches relative to early
enrollment. The Android flow still requests three consistent samples.

## Diagnosis and decision rules

* On CMU development groups 0–2, the median inter-press time relative to
  enrollment fell to 71% in session 2 and 60% in session 8. Dwell ratios were
  105% and 108%. Equal treatment of absolute log timing errors penalized
  practice. Applying a correction to every hardware profile hurt practiced
  enrollment, increasing rejections to 12,170/17,850 for attempts 48–50.
* Restrict calibration to three-reference, ten-key physical typing. At least
  five of nine inter-press intervals must vary by 125 ms across enrollment.
  Use the same 20 ms minimum as the existing log timing features. Limit the
  median speedup correction to 0.10 log units. Leave slowdowns and dwell
  uncorrected. Reject residual rhythm error above 0.45. Combine mean absolute
  log dwell error and the existing weighted rhythm error in a 2:1 ratio.
  Map a combined error of 0.205 to the existing acceptance floor. These limits
  were selected empirically on development groups. The probe cannot change
  the choice of calibration or the profile.
* In 415 eligible genuine SignEEG trials from development groups 0–2, 207
  missed the 0.80 shape floor. Only 15 reached 0.905 on shape alone. The
  previous aggregate contact cost limit of 0.25 was stricter than the
  per-reference limit of 0.30. Just 26 met that aggregate bound. Counts overlap.
  The new rule retains the shape floor, the two-vote requirement, compatible
  lifts, measured pressure and duration checks. For a three-reference stylus
  profile, two individual references must each satisfy velocity distance ≤0.31,
  mean pressure difference ≤0.08 and pause fraction difference ≤0.05 before
  the aggregate cost may use the per-reference limit. This can only restore
  the existing minimum score.
* Touch keys, finger, Combined, raw, external text, other phrase lengths and
  four- or five-reference profiles retain their prior paths. No stored data,
  public API, ML features, model weights or model cutoffs change. Both v3 and
  v4 read the measured source from the profile. A v4 model can still veto.

The [pilot](STUDY.md) used a separate within-group protocol. Replaying its
group 3 using the original weights and identical feature rows yields the
following accepted attempts. These corpora have already informed development.
Group 3 is a comparison against the previous pilot, not a blind release test.

| Trial | Deterministic before → after | With existing veto before → after |
| --- | ---: | ---: |
| CMU genuine | 171 → 181 / 4,200 | 56 → 61 / 4,200 |
| CMU random | 6 → 6 / 132 | 1 → 1 / 132 |
| SignEEG genuine | 14 → 18 / 141 | 3 → 3 / 141 |
| SignEEG random | 0 → 0 / 240 | 0 → 0 / 240 |
| SignEEG imitation | 0 → 0 / 43 | 0 → 0 / 43 |

## Regression checks

Compile the JAR as in [Reproduce](README.md#reproduce). Keep the data private.
Run the following from the repository root using the same PowerShell variables.

```powershell
python -B "$m/benchmark/verify_accuracy.py" $jar $dir
```

The command checks enrollment totals, eligible and excluded trial counts, and
separate limits on genuine, random and imitation errors. For individual reports,
use `--all-pairs` or `--cmu-start 4` with `evaluate.py`. Run the synthetic Android
unit tests in `BehaviorCalibrationTest` without public recordings.
