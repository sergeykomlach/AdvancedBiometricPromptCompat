# Enrollment-only feature stability

This optional, model-free extension to the [statistical typing study](STATISTICAL.md)
compares a personalized profile with **Extended**, the previous combination
of the two Kotlin monitors and a fixed-weight statistical supplement.
No Android API, session, authentication policy or deadline changes here.
All cutoffs and scores refer to the offline experiment.

## What varies by owner

Reuse the same twelve 50-key reference blocks, six-block probes, 1,500 ms
idle threshold and 5–50-key runs. Four channels describe hold, press, flight
and release times. Each has a pooled distribution and a joint distribution
with the local tempo band. This gives eight nonnegative contributions
to the squared Hellinger distance. Previous weights are (2, 1, 2, 1) / 12
in each representation.

1. Split the owner's twelve reference blocks into six versus six, alternating
   groups of one, two, three and six blocks. Each split covers all blocks
   without overlap. The last split measures drift over time. The four splits
   reuse the same enrollment and are not independent observations.
2. For each of the eight features take the median squared Hellinger distance
   between the two halves across the four splits. A smaller distance means
   greater repeatability **during enrollment**. This does not establish
   distinctiveness or stability across sessions.
3. Add 1/294 to each drift, the reciprocal of the possible transitions in
   a half. Divide the median of those eight smoothed values by each smoothed
   drift. Clamp each multiplier to [0.5, 2], multiply the prior weights
   and normalize to sum to one. The bounds apply before normalization.
4. If any half has fewer than 147 transitions, retain the fixed weights.
   The full reference and probe still require 294 and 147 transitions
   respectively. A missing comparison cannot add a match.
5. Apply the claimed owner's weights unchanged to all probes, including
   other writers. No other writer or probe contributes to those weights.
   Only the global score cutoff uses the KeyRecs development partition.

## Control and criteria

Use the existing strict calibration at 80% of the closest non-owner distance
across both usable development protocols. The fixed-weight cutoff is
0.008662890923252512 and the personalized cutoff is 0.006727612293197533.
Changing the order of floating-point operations for shared per-feature
distances affects the last digits of the previous cutoffs.

Every rule retains the two Kotlin monitors' union. Only the statistical
path requires the original distance D < 8. All decisions use strict
score comparisons. The candidates below are compared directly to Extended
on identical genuine and other-writer probes per owner.

| Rule | Statistical evidence beyond the Kotlin union |
| --- | --- |
| Extended | Fixed weights, fixed cutoff |
| Replace | Individual weights, personalized cutoff |
| Preserve (primary) | Keep every Extended match and also allow Replace |
| Prior limit | Individual weights, fixed cutoff |
| Limit only | Fixed weights, personalized cutoff |

A pass requires strictly fewer false rejections and no increase in false
acceptances for any owner. Also count newly accepted other-writer probes
even if another false acceptance disappears. `preserve` cannot lose a
previously accepted genuine probe but can introduce false matches. The
other rules isolate effects of changing the weighting and cutoff.

## Comparisons

**Preserve** reduced false rejections on the three usable within-visit
comparisons. KeyRecs went from 85.06% to 84.09%, MIT-CSXPD from 73.73%
to 71.19% and Tappy from 90% to 85%. No owner gained a false acceptance
or lost a genuine match. Between visits and on the uninterrupted subsets
there was no improvement. Keep the implementation offline.

Replacing the old profile can hide losses. On MIT-CSXPD within a visit
Replace gained three genuine matches and lost three others. Preserve
kept the gains. With the lower cutoff alone the result was 90 false
rejections instead of 87. These observations do not prove that the
personal weighting is optimal or that a larger acceptance region is safe.

### Development check

The 49 development writers provided 48 paired owners. Prior limit is
**disqualified** even though it appears favorable on the evaluation data.
In the between-visit calibration comparison, the closest other-writer
personalized score was 0.008409515366496916. It passed the fixed cutoff
and the original distance guard. This introduced one new false acceptance
for one owner, taking Extended's 1/18,659 to 2/18,659. With the calibrated
cutoff Preserve retained 1/18,659 and reduced false rejections from 375
to 374 out of 397. Within a visit Preserve retained 0/14,147, reducing
false rejections from 258 to 257 out of 301. These calibration figures
are separate from the evaluation below.

### Public evaluation

G and I count genuine and other-writer probes. Each cell gives false
rejections / false acceptances. Across these evaluation rows, none of
the four alternatives introduced new false acceptances relative to
Extended. LASER transcription retains an earlier false match. Uninterrupted
subsets overlap usable comparisons. Do not pool rows. All previous
control counts were reproduced. This is a regression comparison on
previously studied corpora, without a new independent population.

### Usable windows

| Corpus | Visit | Owners | G | I | Extended | Replace | Preserve | Prior limit | Limit only | Owners improved by Preserve |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| KeyRecs | within | 50 | 308 | 15092 | 262/0 | 260/0 | 259/0 | 230/0 | 265/0 | 3 |
| KeyRecs | between | 50 | 408 | 19992 | 380/0 | 381/0 | 380/0 | 366/0 | 382/0 | 0 |
| LASER-Free | between | 20 | 127 | 2413 | 120/0 | 121/0 | 120/0 | 113/0 | 121/0 | 0 |
| LASER-Trans | between | 20 | 93 | 1767 | 89/1 | 89/1 | 89/1 | 84/1 | 90/1 | 0 |
| MIT-CSXPD | within | 43 | 118 | 4956 | 87/0 | 87/0 | 84/0 | 78/0 | 90/0 | 2 |
| MIT-CSXPD | between | 12 | 64 | 704 | 52/0 | 53/0 | 52/0 | 51/0 | 53/0 | 0 |
| Tappy | within | 12 | 20 | 220 | 18/0 | 17/0 | 17/0 | 16/0 | 19/0 | 1 |
| Tappy | between | 26 | 54 | 1350 | 52/0 | 52/0 | 52/0 | 52/0 | 52/0 | 0 |

### Uninterrupted windows

| Corpus | Visit | Owners | G | I | Extended | Replace | Preserve | Prior limit | Limit only | Owners improved by Preserve |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| KeyRecs | within | 15 | 65 | 910 | 53/0 | 53/0 | 53/0 | 47/0 | 54/0 | 0 |
| KeyRecs | between | 22 | 84 | 1764 | 82/0 | 82/0 | 82/0 | 79/0 | 82/0 | 0 |
| LASER-Free | between | 18 | 105 | 1785 | 99/0 | 99/0 | 99/0 | 92/0 | 99/0 | 0 |
| LASER-Trans | between | 19 | 84 | 1512 | 81/1 | 81/1 | 81/1 | 78/1 | 82/1 | 0 |
| MIT-CSXPD | within | 2 | 11 | 11 | 10/0 | 10/0 | 10/0 | 10/0 | 10/0 | 0 |

## Reproduce

Use the JVM and dataset setup in [STATISTICAL.md](STATISTICAL.md#reproduce)
with [KeyRecs](https://zenodo.org/records/7886743),
[CMU LASER](https://www.cs.cmu.edu/~keystroke/laser-2012/),
[MIT-CSXPD](https://physionet.org/content/nqmitcsxpd/1.0.0/) and
[Tappy](https://physionet.org/content/tappy/1.0.0/). See the linked
studies for attribution, visit definitions, input filtering and limitations.
Preserve the original archives privately. No event-level output or model
file is needed. From the repository root using Python 3.11 and NumPy 1.26.4, run the following commands.

```powershell
python -B "$b/test_feature_stability.py" -v
if ($LASTEXITCODE) { throw "Stability regression failed" }
python -B "$b/test_statistical_typing.py" -v
if ($LASTEXITCODE) { throw "Fixed profile regression failed" }
python -B "$b/statistical_typing.py" --stability $env:TYPING_STUDY_JAR `
    "$dir/fixed-text.csv" "$dir/free-text.csv" "$dir/DSL-Free-vs-Transcribed.zip" `
    "$dir/neuroQWERTY.zip" "$dir/Archived-Data.zip"
```

The default invocation retains the previous report. With `--stability`,
ordinary lines still compare with Kotlin. Read the `vs Extended` lines
for the incremental effects. A row's pass flag only concerns that row.
Check the development FAR warnings and all other protocols separately.

See [trusted multi-session enrollment](TRUSTED.md) for the follow-up
using two or three prior visits and a separate fourth visit.
