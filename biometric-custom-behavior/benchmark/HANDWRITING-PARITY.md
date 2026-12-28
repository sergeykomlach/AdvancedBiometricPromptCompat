# Writer verification comparison and improvement plan

The goal is to verify the enrolled writer of a word or a sequence of words.
A better text transcriber need not be a better verifier. Keep the existing
prompt, stored credentials and model veto separate from these advisory signals.

## What counts as an improvement

Use the same writer, references, eligible probes and retry budget for both
sides. Compare genuine matches, random matches and (where available)
targeted imitations **for each profile** before aggregating. More genuine
matches are useful only if no profile loses genuine matches or gains false
accepts. Track failed enrollment independently. Lack of observed errors
on a small corpus is not a bound on deployment risk.

## Open reference methods

- [SigStat DtwClassifier](https://github.com/sigstat/sigstat/blob/b053591f986a7976eec92c8b80dabf1edd10ad16/src/SigStat.Common/PipelineItems/Classifiers/DTWClassifier.cs)
  and [exact DTW](https://github.com/sigstat/sigstat/blob/b053591f986a7976eec92c8b80dabf1edd10ad16/src/SigStat.Common/Algorithms/Distances/DtwImplementations.cs),
  MIT. The Kotlin benchmark uses an unrestricted Manhattan alignment of
  64 normalized XY points from the existing resampler. The threshold is
  the mean of the nonzero off-diagonal training distances plus one sample
  standard deviation, counting both directions. A mean probe distance at
  or below this threshold corresponds to confidence at least 0.5. The
  comparison uses our preprocessing and owner selection. Four synthetic
  confidence values were checked with the upstream C# Train, Test and
  ExactDtwWikipedia method bodies in isolation with local data adapters.
  See the [separate evaluation](INDEPENDENT-INK.md) for results using
  both full SigStat verifier pipelines on the development prompts.
- [Dwivedi, Gupta, Venugopal and Sundaram, ICFHR 2016](https://github.com/isht7/writer-identification-hist-sparse)
  and [feature code](https://github.com/isht7/writer-identification-hist-sparse/blob/master/feat_HOGS.m),
  MIT, feature file blob `fa985524421d937efd031d60ea697fc7d8c2756f`.
  We use ten direction bins for centered position and each of two
  successive five-point derivatives, weighted by magnitude and normalized
  by channel. We use atan2, including for vertical vectors. The benchmark
  averages over complete pen-down runs of at
  least nine points and compares the resulting histograms with RMS distance.
  This is a descriptor baseline adapted to 1:1 verification. The original
  substroke segmentation, sparse coding, trained SVM and 1:N ranking are
  outside this comparison.

No third-party runtime, trained weights or transcriptions enter the Android
library. No official leaderboard results or cross-corpus rankings are implied.

## Data and protocol

Use [PluColl](https://doi.org/10.5281/zenodo.7894283) and the
[original inclusion rules](HANDWRITING.md#protocol). The 24 qualifying
writers have complete sets 1–3 and at least one later set (5 or 6).
Enrollment and test days are separated.

- **Fixed text.** Compare the same three references and the same word
  for each writer. Report the original twenty prompts together and the
  ten previously unused vocabulary indices 191, 193, …, 209 separately.
  Results are conditional on the existing enrollment checks. The new
  words do not constitute new writers.
- **Continuous text.** Enroll on 36 words. Each trial contains up to two
  12-word windows. For the first decision, stop on the first consistency
  signal or recheck. Also report the earlier study's budget allowing one
  retry after a recheck. The host should honor rechecks immediately.
  The reference uses all 24 words at once. Report the full cohort and comparisons
  strictly within the last 12 eligible writers in pinned archive order.
  The first 12 determined the new motion threshold. Earlier work already
  used the entire corpus for the original matcher.
- **Comparable false matches.** For each reference, also show the best
  global distance cutoff that uses no more than the existing pooled
  false accepts. Exclude the entire tie at the first over-budget value.
  This retrospective cutoff uses test labels, favors the reference and
  is never installed in the matcher. The reference can regress for an
  individual even at the same pooled count.

## Additional continuous evidence

For each sample, look for a point 20–30 ms earlier and another 20–30 ms
later within the same stroke. Skip stationary pairs. Distribute one vote
over the four neighboring cells of a circular 12 by 12 histogram of
incoming and outgoing directions. At least 240 votes per 12-word window
are required. Store the square roots of the relative frequencies.

Combine the Hellinger distance between two histograms and 0.1 times the
existing style distance with a Euclidean norm. The cost must be at most
0.14 against at least two of three enrolled windows, twice in succession.
An isolated style vote cannot confirm a motion vote. The existing strong
and confirmed style decisions still work. Missing movement evidence
cannot contribute a motion vote. Only the opt-in continuous stylus path
uses this rule.

In the first 12 writers, median genuine cost was 0.1455 over 42 trials.
The nearest random match cost was 0.1598 over 462 trials. We took a 10%
margin below the latter and rounded down to 0.14 before evaluating the
remaining writers. This margin is an experimental choice.

## PluColl results

For continuous handwriting, FRR is the fraction of genuine trials without
a match. Lower is better. The same 12 control writers are included in the
full cohort. Do not combine rows across the two groups.

| Writers and policy | Existing FRR | Histogram FRR | With pen turns FRR | False matches per method |
| --- | ---: | ---: | ---: | ---: |
| Control, first decision | 29/51 (56.86%) | 26/51 (50.98%) | 21/51 (41.18%) | 0/561 |
| All, first decision | 56/93 (60.22%) | 52/93 (55.91%) | 44/93 (47.31%) | 0/2,139 |
| Control, one retry | 28/51 (54.90%) | 26/51 (50.98%) | 21/51 (41.18%) | 0/561 |
| All, one retry | 55/93 (59.14%) | 52/93 (55.91%) | 44/93 (47.31%) | 0/2,139 |

At the first decision six control writers improved and eight improved
across the full cohort. With one retry the counts were five and seven.
None had more false matches or rejections. All 24 could enroll.
These trials use separately captured words from a single tablet corpus.
They do not measure natural line segmentation, targeted imitation, mobile
finger input, or performance on a new device.

For fixed text, the Android rule is unchanged. Counts below are matches
among **genuine / random** trials. Each writer and prompt form a profile.

| Prompts | Enrolled | Trial totals | Existing | SigStat rule, default | SigStat rule, matched false count |
| --- | ---: | ---: | ---: | ---: | ---: |
| Previous 20 | 378/480 | 497 / 11,221 | 200 / 43 | 363 / 1,099 | 39 / 43 |
| New 10 | 188/240 | 249 / 5,579 | 105 / 13 | 172 / 751 | 25 / 13 |

On the ten new prompts the default DTW rule accepted more genuine attempts
but also more random attempts on 87 profiles. Even after matching the pooled
false count, five profiles had more false matches. Keep the current fixed
rule. Its FRR of 57.83% and 52 unsuccessful enrollments on the new prompts
still leave substantial room for improvement.

## Adaptive fixed words

The optional fixed-word protocol uses the same 24 writers. The **30**
previously studied prompts are development data. The remaining **180**
are a separate fixed-prompt evaluation. They appeared in earlier continuous
writing experiments. There are no new writers or targeted imitations here.

1. Start from sets 1–3. Compare both public APIs on exactly the same
   usable words from later dates in sets 5 and 6, including attempts from
   writers whose own enrollment failed. A profile is a writer/prompt pair.
   Both methods must enroll exactly the same profiles on the first three
   samples. A per-profile increase in false matches or genuine rejections
   fails the run. Also check the unchanged model-bound signature decision
   on each additional match.
2. On a failed triple, only a distinct, quality-checked, consistent pair
   with supporting stroke evidence can justify a fourth capture. Select
   the lowest-cost qualifying pair before using the fourth sample.
   Set 4 must be dated no earlier than the last enrollment day and strictly
   before every probe. It is available for 16 writers. Never borrow a probe
   for enrollment. The completed triple must still pass the original
   consistency checks. All four fingerprints remain blocked for replay.
3. For recovered profiles require two complete stroke votes on every
   probe. Report their matches separately and require zero random matches.
   They have no successful three-sample baseline. The first three samples
   of a stable profile retain all previous decisions.

**Stroke evidence.** Each of 2–16 corresponding strokes needs strictly
increasing time and nonzero motion. Run the existing velocity DTW on each
stroke independently. Do not interpolate across lifts. For each reference
require a whole-word similarity of at least 0.75. The base cost is shape
dissimilarity plus 0.06 times the existing style distance and 0.15 times
mean absolute log stroke duration ratio. Add 0.45 times mean velocity
distance and, separately, 0.12 times mean absolute log pause ratio after
adding 20 ms to each gap. Both limits must hold on the same two references.

For previously rejected attempts on the 30 development prompts, 160 genuine
and 1,237 random attempts had two usable motion comparisons. The minimum
second-best random costs were 0.2617 with velocity, 0.1584 with pauses
and 0.2813 with both. Freeze the velocity limit at 0.21 and joint limit
at 0.24 before running the 180 other prompts. Pauses alone cannot vote.

### Fixed-word results

| Prompts | Initial enrollments | Genuine matches before → after | FRR before → after | Random matches both times | Improved profiles |
| --- | ---: | ---: | ---: | ---: | ---: |
| 30 development | 566/720 | 305 → 314 / 746 | 59.12% → 57.91% | 56/16,800 | 8 |
| 180 evaluation | 3,558/4,320 | 1,833 → 1,862 / 4,658 | 60.65% → 60.03% | 230/105,640 | 28 |

No enrolled profile had more false matches or genuine rejections.
The improvement on the evaluation prompts is 0.62 percentage points.
The model-bound signature check still rejected every newly matched probe.
This check covers the shared signature score with the model flag enabled.
It does not run inference or authorize an operation.

| Prompts | Fourth word requested | Available | Recovered profiles | Genuine matches | Random matches |
| --- | ---: | ---: | ---: | ---: | ---: |
| 30 development | 7 | 4 | 2 | 0/2 | 0/60 |
| 180 evaluation | 46 | 27 | 23 | 2/23 | 0/690 |

The evaluation requested one additional word on 1.06% of attempted
enrollments. The other 19 requests had no qualifying fourth session.
Enrollment increased from 82.36% to 82.89%, but 21 of 23 recovered
profiles rejected their only genuine probe. Keep this option experimental.
Successful registration is a poor proxy for later verification here.
Neither the 30 nor the 180 prompts are a fresh holdout for future changes.

Before settling on this policy we tried selecting any consistent pair
on the development prompts. With the original verification rule that
recovered 70 profiles, with 9 genuine matches and 0/2,100 random matches.
Requiring equal stroke counts and timed strokes with the two-vote
verification rule recovered 33, with 2 genuine matches and 0/990 random
matches. Requiring the pair to support itself before asking for another
word reduced requests from 74 to 7 in that second experiment. The final
rule trades recovery for lower writing burden. These variants were only
compared on development data.

## Roadmap

1. **Completed locally.** Establish paired controls, compare both modes at
   matched false counts and evaluate the opt-in pen direction rule.
2. **Completed locally.** The [fixed-word experiment](#adaptive-fixed-words)
   separates failed enrollments from genuine rejections and compares
   per-stroke velocity alignment and pen-up duration, inspired by
   [stroke-based verification](https://www.sciencedirect.com/science/article/pii/S0031320311002676).
   Keep measuring how often the extra word leads to a successful later match.
3. **Independent comparison.** The [local study](INDEPENDENT-INK.md)
   compares complete open-source verifiers on SVC2004, PenDigits and the
   original PluColl development prompts. Keep the current default. Only
   one independent signature profile improved. Validation on repeated
   words from new writers on different days remains open.
4. **Android validation before changing defaults.** Test real line
   segmentation, short and long pauses, sampling rates, stylus models and
   finger input in separately consented sessions. Measure how long users
   wait for a decision. Keep an accessible primary route and independent
   reauthentication.

## Reproduce

Use the variable definitions and Kotlin compilation command in the
[offline instructions](HANDWRITING.md#reproduce), then run the following
from the repository root. The Python adapter verifies the
original archive digest. Only aggregate counts and development quantiles
are printed.

```powershell
python -B "$b/test_handwriting.py"
python -B "$b/handwriting.py" $jar plucoll "$env:BEHAVIOR_DATA/plucoll-2001.tgz" --study development
python -B "$b/handwriting.py" $jar plucoll "$env:BEHAVIOR_DATA/plucoll-2001.tgz" --study parity
python -B "$b/handwriting.py" $jar plucoll "$env:BEHAVIOR_DATA/plucoll-2001.tgz" --study fixed-development
python -B "$b/handwriting.py" $jar plucoll "$env:BEHAVIOR_DATA/plucoll-2001.tgz" --study fixed
.\gradlew.bat :biometric-custom-behavior:testDebugUnitTest --tests "*HandwritingProfileTest" --tests "*MultiStrokeSignatureTest" --console=plain --offline
```
