# Practice effects on a physical keyboard

This provider remains experimental. These offline matcher errors cannot establish
operational Android error rates or resistance to targeted imitation. CMU owners,
probes and registration windows were inspected during development.

## Paired keyboard studies

### Relative rhythm and per-position reliability

For ten-key hardware profiles, the existing practice check first tests the
absolute timing regime, variability, hold stability and separation of key
presses. The original path still accepts correlations of at least 0.80
for holds and 0.90 for intervals as evidence for a limited tempo adjustment.
For the additional path require at least 0.75 and 0.85 respectively, plus
weighted shape errors at most 0.14 and 0.25. These are empirical CMU bounds.

For each channel separately, subtract the mean of the log durations from
each position. Compare the probe shape with the centered per-position
medians. Weight each absolute difference by `1 / (0.12 + range)`, where the
range uses only the three individually centered references at that position.
A variable position contributes less. This can qualify the existing tempo
credit of at most ln(1.5). The absolute dwell penalty, final score floor,
model-bound decisions, enrollment policy and persisted format are unchanged.

CMU session 1 enrollment, identical sessions 2–8 for verification, 51 owners.
All 17,850 genuine and 892,500 other-user comparisons were usable per policy.
The gains below are concentrated in the same single owner. The other 50,
including the five still unresolved after early acceleration, did not improve.
No owner's random match count increased.

| Enrollment | Genuine rejects before | Genuine rejects after | Random accepts before and after |
| --- | ---: | ---: | ---: |
| Standard | 15,895 | 15,889 (89.01%) | 9,064 |
| Adaptive | 15,834 | 15,818 (88.62%) | 9,047 |
| Extended | 15,770 | 15,754 (88.26%) | 9,011 |

### Session separation

The [offline study](README.md#reproduce) compares four strategies, reserving
sessions 1–3 for enrollment and testing only on sessions 4–8. The stable
strategy minimizes the sum of absolute channel shifts and weighted shape
errors across the eight triples formed from the first two attempts per
session, one per session. It uses the earliest triple in a tie and only
considers triples passing the usual enrollment checks.

Three owners failed enrollment using the first attempt from each session.
All rows below use the same 48 eligible owners and the same probes, including
probes from the other three as non-owners. Each row has 12,000 genuine and
600,000 other-user comparisons. The last column compares strategies under
the current matcher. Comparing each row with its own pre-change matcher
gave zero increases in either error count per owner.

| Three enrollment attempts | Genuine rejects | Random accepts | Owners with higher FAR vs first |
| --- | ---: | ---: | ---: |
| First three of session 1 | 10,844 (90.37%) | 5,992 (0.999%) | 0 |
| First from each session | 10,101 (84.18%) | 7,306 (1.218%) | 24 |
| First two of session 1 and first of session 3 | 10,359 (86.33%) | 6,764 (1.127%) | 20 |
| Most stable triple | 9,413 (78.44%) | 11,966 (1.994%) | 26 |

All three alternatives increased random matches for some owners, so they
remain offline experiments. No partial enrollments are persisted or resumed.

### KeyRecs and error diagnostics

[KeyRecs](https://zenodo.org/records/7886743) was evaluated after choosing
the matcher bounds. [Dias et al.](https://doi.org/10.1016/j.dib.2023.109509)
describe participants using their own equipment. The fixed-text file has no
per-record confirmation of physical keyboard type. The driver reads only
fixed-text timings and trial keys, discards the identifiers and reconstructs
ten keys from single-key DU and consecutive DD in seconds.

The pinned file has 19,772 records for 99 owners. Reserve up to six attempts
from session 1 for extended enrollment. Four owners failed enrollment.
Of 9,894 session 2 probes, 9,760 passed screening. Among the 95 enrolled
owners, 9,137 of 9,361 genuine probes were rejected (97.61%) and 3,216 of
917,839 other-user probes were accepted (0.3504%). Neither count changed
for any enrolled owner. This study showed no independent accuracy gain.

Below are mean absolute errors in log units on misclassified trials.
Shift measures the change of the channel mean relative to the template.
Shape measures the remaining weighted error after centering. The mean interval
errors exceed the hold errors even after removing the overall pace difference.
On both datasets other users who were accepted had smaller interval errors
than genuine users who were rejected. A large tempo allowance alone cannot
reliably separate them.

| Dataset and errors | Hold shift | Interval shift | Hold shape | Interval shape |
| --- | ---: | ---: | ---: | ---: |
| CMU first, genuine rejects | 0.1306 | 0.5251 | 0.1705 | 0.3995 |
| CMU first, random accepts | 0.0735 | 0.1901 | 0.1465 | 0.2551 |
| KeyRecs, genuine rejects | 0.1404 | 0.6642 | 0.1685 | 0.5561 |
| KeyRecs, random accepts | 0.0687 | 0.1869 | 0.1172 | 0.2694 |

The earlier CMU comparisons below document previous revisions.

## Early acceleration in the remaining seven profiles

The previous extended policy required a geometric mean inter-press interval
above 400 ms in **all three** initial attempts. Each of these seven owners
had at least one faster attempt. Three also had hold agreement below 0.30.
Two began at 466 and 504 ms respectively, crossed below 400 ms on the second
attempt and stayed there. The mean duration of a hold varied little even as
their pace changed.

We scored every chronological choice of three out of the first six attempts
against the same 350 genuine and 17,500 other-user probes per owner. All 140
triples passed consistency. The table shows how many choices reduced genuine
rejections without increasing random matches, and the **smallest** change in
random matches among all choices that improved genuine acceptance. Rows are
in benchmark order within the group. This diagnostic uses verification
outcomes and is never part of enrollment.

| Profile | Earlier genuine / random matches | Qualifying triples out of 20 | Minimum random change | New genuine / random matches |
| --- | ---: | ---: | ---: | ---: |
| A | 5 / 10 | 0 | +28 | 5 / 10 |
| B | 0 / 1 | 0 | +426 | 0 / 1 |
| C | 1 / 23 | 3 | −13 | 10 / 10 |
| D | 0 / 0 | 4 | 0 | 6 / 0 |
| E | 27 / 20 | 0 | +27 | 27 / 20 |
| F | 1 / 0 | 0 | +2 | 1 / 0 |
| G | 0 / 1 | 0 | +112 | 0 / 1 |

The five unchanged profiles had no qualifying choice with this matcher
and this six-attempt budget. For C, retaining attempts 1, 2 and 6 added
nine genuine matches. Three new and 16 former random matches changed
decisions. For D, retaining attempts 4–6 added six genuine matches with
no random matches. No genuine match was lost.

| Same probes, same 51 owners | Previous extended policy | Current extended policy |
| --- | ---: | ---: |
| Seven, genuine rejected | 2,416/2,450 (98.61%) | 2,401/2,450 (98.00%) |
| Seven, random accepted | 55/122,500 (0.0449%) | 42/122,500 (0.0343%) |
| All, genuine rejected | 15,785/17,850 (88.43%) | 15,770/17,850 (88.35%) |
| All, random accepted | 9,024/892,500 (1.0111%) | 9,011/892,500 (1.0096%) |

### Enrollment rule

This additional branch applies only to unbound ten-key physical typing
with `enableExtendedAdaptiveEnrollment()`. The first attempt must exceed
400 ms on the geometric mean interval. Each subsequent attempt must be
at or below 400 ms and faster by more than 0.20 in log time relative to
the first attempt. The initial rhythm must be variable, with the weaker
hold or interval agreement in [0.30, 0.80). Each key must be released
before the next press. The range of mean log hold times across all
attempts must stay within 0.10. If practice no longer supports this
pattern, finish with the ordinary three- or four-attempt decision.

Both agreements must reach 0.30 for the practice triple and the selected
references. Prefer the practice triple when it retains variable rhythm.
Otherwise keep the first two attempts spanning the initial acceleration
and test the sixth with them. Only accept a consistent variable-rhythm
selection with a strictly lower calibration scale and a positive change
in mean log pace of at most 0.45 relative to the ordinary selection.
A smaller scale alone does not guarantee fewer false matches.

On session 1 the new policy required three attempts for 39 owners, four
for five and six for seven. That is 26 extra captures beyond fixed enrollment,
up from 20. Only the two owners above changed references. The standard,
four-attempt and model-bound enrollment policies remain unchanged.

A separate stress check compared both implementations across all 45 starts
in each of the eight sessions. They completed the same 18,326 of 18,360
owner/window combinations. The number of attempts changed in nine cases,
but only the two primary cases changed references. The windows overlap,
so these data provide very little evidence of generalization.

## Earlier extended practice for the remaining 11 profiles

The comparator is the **previous optional fourth attempt**, with the
separated-rhythm rule described below. Both modes use the same 51 owners,
350 genuine probes and 17,500 random other-user probes per owner. Only
session 1 supplies enrollment attempts. Sessions 2–8 are used for scoring.

| Profiles and metric | Up to four | Up to six |
| --- | ---: | ---: |
| Remaining 11, genuine rejected | 3,800/3,850 (98.70%) | 3,751/3,850 (97.43%) |
| Remaining 11, random accepted | 94/192,500 (0.0488%) | 71/192,500 (0.0369%) |
| All 51, genuine rejected | 15,834/17,850 (88.71%) | 15,785/17,850 (88.43%) |
| All 51, random accepted | 9,047/892,500 (1.0137%) | 9,024/892,500 (1.0111%) |

Four of the 11 gained 1, 30, 16 and 2 genuine matches respectively.
Their random counts changed from 38 to 15, 0 to 0, 1 to 1 and 0 to 0.
The other seven and the 40 outside the group were unchanged. Counts per
owner can conceal changes to individual decisions. In total 52 genuine
attempts became accepted and 3 became rejected. For other-user attempts
the corresponding numbers were 8 and 31.

### Original rule for three slow attempts

A binding must opt in with `enableExtendedAdaptiveEnrollment()`. The
default and `enableAdaptiveEnrollment()` retain their original contracts.
A preinstalled hardware model uses the earlier policy. The extended
decision uses only the current enrollment, with no owner identifiers or
verification feedback. Neither stored profiles nor matching thresholds
change.

* Start from the ordinary three- or four-attempt decision. This branch
  covers ten physical keys with variable rhythm, no overlap
  and a geometric mean inter-press interval above 400 ms in **each**
  initial attempt. The weaker mean pairwise correlation of log holds and
  log inter-press intervals must be at least 0.30 and below 0.60.
* Check new attempts against prior timings and the latest pair. Never
  request another attempt from a pair that cannot pass consistency.
  In that case retain the ordinary selection. A duplicate cannot advance
  progress. Restart or cancellation discards the partial enrollment.
* Require a repeatable acceleration within the allowed range. If initially
  weak holds stabilize and both correlations reach 0.80, consider the
  last three. Otherwise keep the second and third originals as anchors
  and test the sixth with them. The anchored change must capture between
  half and all of the observed acceleration. Keep the ordinary selection
  if consistency, rhythm or calibration checks fail. Blindly using attempts
  4–6 added 46 and 3 random matches for two of the four improved owners.
* Save only three references. On the primary CMU split 41 people needed
  three valid captures, five needed four and five needed six. This required
  20 extra captures beyond fixed enrollment, compared with seven previously.

### Reproducing the current results

Build the JAR as described in [the benchmark guide](README.md). Run
`verify_accuracy.py` to check all three CMU policies against owner-specific
genuine minima and random maxima, including the size of each trial set.
For the two practice protocols alone, run the following commands.

```powershell
python -B "$m/benchmark/evaluate.py" $jar cmu "$dir/cmu.csv" --adaptive --all-pairs --check-owners
python -B "$m/benchmark/evaluate.py" $jar cmu "$dir/cmu.csv" --extended --all-pairs --check-owners
```

### Earlier stress check

The earlier paired stress check moved the first capture through positions
1–45 in session 1. Three of the 2,295 owner/window combinations had an
inconsistent initial triple under both policies. The other 2,292 completed
under both. Only five changed references, four at start 1 and one at
start 8. None had more random matches or fewer genuine matches. The windows
overlap and reuse verification probes. They are a sensitivity check, not
independent observations.

The bounds were developed on CMU. A measured reduction in random matches
does not guarantee the same outcome for new users or devices. The remaining
seven showed no benefit under this rule. Use independent, consented sessions
before considering a change to the default.

## Follow-up on the 12 profiles without a gain

We kept the same participants, session split and probes as in the earlier
comparison below. In the fixed protocol, the median ratio of probe intervals
to enrollment was 0.534 (median log ratio per probe, then across probes).
Nine profiles lacked repeatable holds under the earlier rule. One had a
typical interval at or below 300 ms. Another had repeatable holds **and**
pauses, so the holds did not dominate. On the last profile all 334 genuine
attempts that reached the accelerated branch failed its dispersion check.

Giving all 12 a log tempo cap of 0.35 in a diagnostic simulation raised
random matches from 104 to 474 and worsened 11 profiles. Even keeping the
earlier accelerated branch intact raised the count to 364.

| Population and enrollment | Previous rejections | Current rejections | Random matches in both versions |
| --- | ---: | ---: | ---: |
| 12 fixed | 4,113/4,200 (97.93%) | 4,095/4,200 (97.50%) | 104/210,000 |
| 12 with practice | 4,066/4,200 (96.81%) | 4,028/4,200 (95.90%) | 101/210,000 |
| All fixed | 15,913/17,850 (89.15%) | 15,895/17,850 (89.05%) | 9,064/892,500 |
| All with practice | 15,872/17,850 (88.92%) | 15,834/17,850 (88.71%) | 9,047/892,500 |

One profile accounts for all 18 and 38 recovered attempts respectively,
across six and seven verification sessions. Eleven remain unchanged. In
each protocol no previously accepted genuine attempt was lost and no
individual other-user decision changed. The two protocols share probes.
Their gains cannot be added together.

### Separated presses

Only unbound variable-rhythm hardware profiles with three ten-key references
can use this correction. The earlier dwell-dominant branch keeps its veto.
All calculations use the existing log timings in milliseconds.

* Require a geometric mean template interval above 300 ms through 450 ms,
  interval log standard deviation at least 0.65 and mean pairwise hold
  correlation at least 0.60. Every enrollment interval must exceed every
  enrollment hold. The three mean log holds must span at most 0.10.
* Require mean log intervals to shorten by more than 0.45 through ln(2)
  and mean log holds to shorten by more than zero through 0.20. Probe hold
  log standard deviation must reach 0.20. Each key must be released before
  the next press, with a geometric mean interval-to-hold ratio of at least
  three across the nine transitions. The last hold has no following interval.
* Require template correlations of at least 0.80 for holds and 0.90 for
  intervals. Cap the existing median timing correction at ln(1.5), without
  extra error scale credit. Keep the absolute rhythm guard and joint score.
  Missing evidence leaves the small correction in place.

The bounds were selected on CMU, including overlapping and nonconsecutive
enrollment selections. This is a narrow development result with a high
risk of overfitting. In a paired JVM sweep of the 48 consecutive windows,
2,445 of 2,448 combinations enrolled in both versions. Two combinations
gained genuine matches. None lost genuine matches or gained random matches.

An additional local stress test screened all 999,600 session-one combinations
(51 owners × 19,600 unordered triples, kept in chronological order) using
necessary enrollment conditions for the new branch. The two JVM versions
replayed every probe on the 789 potentially affected triples. Seven triples
from two owners gained 131 genuine matches in total, counting repeated
probes across triples. No genuine acceptance was lost and no random attempt
became accepted. This stress test is separate from the automated regression
protocol below. See `SeparatedRhythmTest` for synthetic inputs.

## Earlier comparison with the [previous matcher](OWNERS.md)

Enrollment uses the first three samples in CMU session 1. Optional practice
can replace one sample with the fourth. As before, 7 owners needed a fourth
sample and 3 changed their reference set. All 51 owners enrolled. Sessions
2–8 supply 350 genuine and 17,500 other-user attempts per profile, with no
excluded probes.

| Mode | Genuine rejections / 17,850 | Random matches / 892,500 |
| --- | ---: | ---: |
| Previous fixed | 16,100 (90.20%) | 9,152 (1.025%) |
| First practice adjustment, fixed | 15,913 (89.15%) | 9,064 (1.016%) |
| Previous with practice | 16,059 (89.97%) | 9,135 (1.024%) |
| First adjustment with practice | 15,872 (88.92%) | 9,047 (1.014%) |

In both modes 4 owners gained genuine matches and 47 were unchanged. The
same 4 owners had fewer random matches. No profile gained random matches.
These comparisons concern counts per owner. In each mode
223 genuine attempts changed from reject to accept and 36 in the opposite
direction. Among other-user attempts the corresponding counts were 100
and 188.

The 14 profiles where the first personalization had raised false matches
contributed 125 of the 187 additional genuine matches. Their random
matches fell from 222 to 211 with fixed enrollment and from 219 to 208
with optional practice. Two owners gained
111 and 14 respectively. The other 12 did not improve. Out of 4,900 genuine
attempts, fixed enrollment accepted 120 → 245 (FRR 97.55% → 95.00%).
Optional practice accepted 167 → 292 (FRR 96.59% → 94.04%). A high
rejection rate persists even where the number of matches doubled.

### Timing evidence for the first adjustment

The median within-probe log ratio of inter-press times to enrollment
centers was around −0.62 in that group, corresponding to about 46% shorter
intervals. The earlier variable-rhythm adjustment allowed a reduction of
only about 10%. Increasing that allowance for everyone raised false matches.
The first adjustment used the existing scoring path with two bounded changes
for standalone hardware typing with three ten-key samples and no enrolled model.

* For variable rhythm with geometric mean enrollment intervals over 300 ms,
  consider a larger speed change only after mean log intervals fall by more
  than 0.45. Mean pairwise enrollment correlation of log holds must reach
  0.70 and exceed that of intervals by at least 0.20. Each reference must
  have log interval standard deviation at most 0.70 with a range across
  references of at most 0.15. Otherwise keep the previous tempo cap.
  In this regime the probe needs hold correlation of at least 0.75,
  mean log hold drift at most 0.10 in magnitude, positive interval
  correlation and interval standard deviation at most two thirds of the
  enrollment root mean square of those deviations. Reject a failed check.
  Cap the median tempo correction at a factor of two, keep the absolute
  rhythm guard and disable extra scale credit.
* For the other rhythm model, extend the existing practice adjustment
  to intervals above 210 ms through 300 ms only with compact, nonconstant
  enrollment holds (log standard deviation at most 0.10) and nonconstant
  probe holds. Retain the existing interval structure and noise requirements.
  Use 180 ms as the tempo reference and cap positive speed credit at 0.02.
  The overall adjustment still ranges from −0.045 to 0.060.

These empirical bounds use no subject IDs or corpus statistics at runtime.
The input source, enrollment procedure, stored records and model feature
format are unchanged. Existing eligible profiles can score differently.

### Profiles with a model

The same scoring implementation selects the previous timing calibration
when the record has a model policy. The offline training pipe uses that
calibration too. An initial experiment applying the new rules before
the frozen CMU veto increased random matches for three profiles, even
though the overall deterministic count had fallen. Keeping the model's
candidate population fixed avoids this effect. Every enrolled model still
has to approve its deterministic candidate. The new FRR gains apply only
to profiles without a model policy.

## Regression protocol

Prepare the pinned public files and build the JAR from the current sources
as described in [Reproduce](README.md#reproduce). Run from the repository root

```powershell
python -B "$m/benchmark/verify_accuracy.py" $jar $dir
```

The fixed, adaptive and extended protocols check minimum genuine matches
and maximum random matches for every profile in sorted owner order. Limits
are fixed offline counts for the current implementation. Neither a smaller
trial population nor improvement on another profile can offset a regression.
The harness prints aggregate regression counts only. The same command also
checks sampled windows 4–6 and 48–50, SignEEG and MEU-Mobile.

For the first adjustment, a paired JVM audit slid the three references through all 48
consecutive windows in session 1. Of 2,448 owner/window combinations,
2,445 passed the same enrollment checks in both versions. The other
three were excluded in both. Across the 2,445 valid combinations no
owner/window gained random matches or lost genuine matches. The windows
share owners and probes. They were also used in development. This audit
is separate from the automated checks above.

`HardwarePracticeTest` exercises synthetic rhythm changes, inconsistent
enrollment, unsupported inputs and a model veto. `ExtendedEnrollmentTest`
and `EarlyAccelerationTest` cover bounded practice, reference selection,
early termination and fallback. The provider still needs independent,
consented sessions before any production decision.
