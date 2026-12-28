# Timing rhythm and likelihood ratios

Offline supplements to the [duration study](DURATION.md). All decisions
use numeric timing aggregates. There is no text feature, model fitting,
profile persistence or Android API change. The JVM selects the same
windows, visits, owners and external probes used for the previous control.

## Three representations

1. **Absolute** retains the four existing timing distributions jointly
   with tempo (39 bins per channel).
2. **Relative** measures the last press interval and last hold divided
   by the median of four local press intervals. A third channel measures
   acceleration as the difference between the last two intervals divided
   by their sum. Skip a sample with a zero denominator. The three fixed
   grids have nine bins each. Multiplying positive timings in a run by
   one factor preserves these ratios.
3. **Micro** counts directed transitions between adjacent overlapping
   motifs of the same length. For three keys, use the number of overlaps
   between adjacent presses and releases. For four, use the position
   of the longest press interval (first in case of ties). For five,
   compare the last two intervals' sum with the first two. A ratio below
   3/4 indicates acceleration, above 4/3 indicates deceleration. Both
   boundaries are steady. Each of the three channels has nine ordered
   pairs of states.

Use the previous idle boundary of 1,500 ms. No motif, transition or
ratio crosses a pause or 50-key window. Require at least half the
possible observations of the shortest channel in each new family,
per 600-key enrollment or 300-key probe. Missing evidence stays missing
when combining visits or extending a probe. Each approved enrollment
visit contributes equal mass. Smooth each distribution with 1% uniform
mass after pooling.

## Scores and separation

The methods are additive. Retain all matches of the calibrated duration
control at **the same length**, and any earlier success of that method.
Each extra match needs valid enrollment and at least one enrolled
visit with mean original Kotlin distance strictly below 8 over the
whole prefix. None of the probe data can modify the reference.

* **Relative** and **Micro** compare their own distributions using the
  mean squared Hellinger distance across channels.
* **LLR** compares the existing absolute distributions with an anonymous
  background. **Micro LLR** uses only motif transitions. For a probe
  distribution Q, owner P and population B the score is the average of
  log(P/B) under Q, averaged across channels. Internally use its negative,
  KL(Q‖P) − KL(Q‖B), to keep all comparisons lower-is-closer. This is
  a per-observation statistic. Overlapping motifs are dependent.
* **Fusion** (primary) uses all three representations with equal weights.
  Divide the sum of their mean KL(Q‖P) values by the sum of their mean
  KL(Q‖B) values. A zero or near-zero denominator prevents an extra match.

Keep the previous KeyRecs split of 49 development and 50 held-out writers.
For the new background take the first 16 eligible development writers by
anonymous numeric index, using only their visit-1 enrollment. Average
their distributions equally. Exclude all 16 on **both** the profile and
probe axes when determining **new** cutoffs. Earlier control thresholds
retain their original development split. No background author is in
the held-out cohort.

Calibrate each length on complete rolling prefixes of the remaining
development writers in the usable within- and between-visit protocols.
Use the stricter cutoff across these protocols. For distances use 80%
of the closest other-writer score, capped at 0.8. For LLR require more
than 1.25 times the largest nonnegative other-writer LLR, or a strictly
positive LLR when all are negative. Equality never adds a match.

## Evaluation

The primary comparison is disjoint starts at up to 1,200 presses.
Short tails retain the most recent decision. Also evaluate starts
reaching all four blocks (complete), every 300-key starting position
(rolling), and the uninterrupted subsets. Preserve external probes
even for profiles with no long genuine probe. A pass requires fewer
false rejections and no profile with more false acceptances, on
identical trials. An improvement in one row is insufficient to clear
a method across datasets.

Use one prior visit for [KeyRecs](https://zenodo.org/records/7886743)
and three for [CMU LASER](https://www.cs.cmu.edu/~keystroke/laser-2012/)
and [Tappy](https://physionet.org/content/tappy/1.0.0/). These last two
include held-out KeyRecs impostor probes. Tappy days approximate sessions.
The additional [MIT-CSXPD](https://physionet.org/content/nqmitcsxpd/1.0.0/)
transfer check uses only writers with a separate earlier enrollment and
the same frozen rules. It was added after the first development results.
Do not sum overlapping protocols.

## Results up to 1,200 presses

G and I count genuine and other-writer trials. The remaining numeric
columns give false rejections. On all evaluation rows below, all methods
had zero false acceptances and retained the earlier genuine matches.

| Corpus | Starts | Owners | G | I | Control | Relative | Micro | LLR | Micro LLR | Fusion |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| KeyRecs | disjoint | 50 | 119 | 5831 | 107 | 107 | 107 | 105 | 107 | 101 |
| KeyRecs uninterrupted | disjoint | 22 | 32 | 672 | 31 | 31 | 31 | 31 | 31 | 29 |
| LASER | disjoint | 20 | 34 | 3026 | 29 | 29 | 29 | 28 | 29 | 27 |
| LASER uninterrupted | disjoint | 17 | 26 | 960 | 23 | 23 | 23 | 22 | 23 | 21 |
| Tappy | disjoint | 7 | 10 | 893 | 6 | 6 | 6 | 6 | 6 | 6 |
| MIT | disjoint | 12 | 19 | 209 | 16 | 16 | 16 | 16 | 16 | 14 |

**LLR** on the original absolute features recovered two genuine KeyRecs
attempts from one profile and one LASER attempt from one profile in
the primary comparison. None of the disjoint MIT or Tappy attempts
improved with LLR. No profile gained a false acceptance from this
supplement on the development or evaluation checks. The absolute
rejection rates remain high.

**Fusion** recovered more genuine attempts but failed the development
FAR check described below. Keep it as an experimental comparison only.
Relative and both motif methods added no disjoint matches at this
horizon. These results do not establish a benefit for motifs alone.

### Shifted starts and coverage

| Corpus | Starts | Owners | G | I | Control | Relative | Micro | LLR | Micro LLR | Fusion |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| KeyRecs | complete | 50 | 89 | 4361 | 78 | 78 | 78 | 76 | 78 | 73 |
| KeyRecs | rolling | 50 | 408 | 19992 | 364 | 364 | 364 | 358 | 364 | 341 |
| KeyRecs uninterrupted | complete | 22 | 12 | 252 | 11 | 11 | 11 | 11 | 11 | 11 |
| KeyRecs uninterrupted | rolling | 22 | 84 | 1764 | 80 | 80 | 80 | 79 | 80 | 77 |
| LASER | complete | 20 | 23 | 2217 | 19 | 19 | 19 | 18 | 19 | 18 |
| LASER | rolling | 20 | 110 | 10250 | 97 | 97 | 97 | 96 | 97 | 88 |
| LASER uninterrupted | complete | 17 | 18 | 492 | 16 | 16 | 16 | 15 | 16 | 15 |
| LASER uninterrupted | rolling | 17 | 85 | 2788 | 76 | 76 | 76 | 75 | 76 | 71 |
| Tappy | complete | 7 | 5 | 653 | 3 | 3 | 3 | 3 | 3 | 3 |
| Tappy | rolling | 7 | 25 | 3006 | 16 | 15 | 16 | 16 | 16 | 13 |
| MIT | complete | 12 | 10 | 110 | 7 | 7 | 7 | 7 | 7 | 5 |
| MIT | rolling | 12 | 64 | 704 | 52 | 52 | 52 | 52 | 52 | 45 |

Relative recovered one rolling Tappy attempt. Micro and Micro LLR did
not improve the rolling evaluation at 1,200 presses. Tappy and MIT lacked
a sufficient uninterrupted between-visit cohort. All these observations
are conditional on window quality and the earlier enrollment filters.

### Development regression

Keep the full development diagnostics separate from the threshold-fitting
subset. On rolling KeyRecs between-visit starts, Fusion increased false
acceptances from 1 to 2 in 18,659 other-writer trials. One profile was
affected. The new error was already present at 300 presses and remained
at later checkpoints. The probe writer contributed an enrollment to
the background, the claimed owner did not. This pair was excluded from
new cutoff fitting. The regression was absent on disjoint starts. Dropping
the background writers from the diagnostic would hide it.

At 1,200 presses the calibrated duration control rejected 362/397 genuine
rolling development probes, Fusion rejected 344/397 and LLR 361/397.
LLR kept the existing single false acceptance. No threshold was adjusted
in response to these results.

## Reproduce

Follow the [duration study setup](DURATION.md#reproduce). Use the
30-second JVM driver, Python 3.11, NumPy 1.26.4 and the original public
inputs. Omit the optional MIT argument to run the initial comparison.
The evaluator accepts local inputs only.

```powershell
python -B "$b/test_rhythm_typing.py" -v
if ($LASTEXITCODE) { throw "Rhythm regression failed" }
python -B "$b/rhythm_typing.py" $env:TYPING_STUDY_JAR `
    "$dir/fixed-text.csv" "$dir/free-text.csv" "$dir/DSL-Free-vs-Transcribed.zip" `
    "$dir/Archived-Data.zip" --mit "$dir/neuroQWERTY.zip"
```

The output gives presses, control false rejections and control false
acceptances, then one field per candidate in table order. Each field
lists false rejections, false acceptances, profiles with fewer and more
rejections, profiles with more false acceptances, newly accepted
other-writer probes, the external subset of those, lost genuine matches
and the local pass flag. Inspect all rows including development. A
successful process exit does not indicate safety for authentication.

The [cross-calibrated Fusion study](FUSION.md) revisits the missing
calibration pairs and tests whether the genuine gains survive.
