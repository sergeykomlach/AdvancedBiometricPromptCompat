# Fusion with independent background groups

This is an offline follow-up to [timing rhythm](RHYTHM.md). The question
is whether the extra genuine matches of the original Fusion survive
when the calibration covers the previously missed other-writer pairs.
All features come from timing histograms. No model, text, health labels
or persistent profiles are used. Android authentication is unchanged.

## Protocol

Reuse the [duration control](DURATION.md) and the original Fusion on
the **same JVM trials**. Preserve the control at each length, including
earlier successes. Evaluate the following changes separately and together.

1. **Cross.** Split all 48 eligible first-visit development enrollments
   from KeyRecs into three groups of 16 by sorted anonymous writer index.
   In each turn use one group for the background and exclude its writers
   from **both** axes of the calibration trials. Every pair is outside
   at least one group. Stop if coverage is incomplete. Each writer
   contributes equally to its group's mean.
2. **Personal.** Add per-writer channel weights to Cross. Split each
   approved 600-key enrollment into two disjoint 300-key halves.
   Instability is the median squared Hellinger distance across all
   pairs of halves of that writer, including across visits. Distinctiveness
   is the squared Hellinger distance of the pooled reference to the group
   mean. Use the square root of (distinctiveness + 1/294) divided by
   (instability + 1/294), clip the result to [0.5, 2] and normalize the
   weights within each family. The constant represents one of the 294
   possible transitions in six 50-key windows. Missing support in a
   half prevents the weighted supplement.
3. **Tempo.** Keep equal weights and add fast, middle and slow backgrounds
   to each group. Rank writers by the mean ordinal band of their enrolled
   press intervals using the existing three tempo bands. Split into
   near-equal thirds, using writer order to break ties. Compare the probe
   to the closest **whole** background among the four, using the same
   background for all ten channels.
4. **Paired evaluation.** The primary candidate **Combined** uses both
   Personal and Tempo on Cross. A separate **Union** accepts a match
   from any of the four new methods. Original Fusion is a comparison
   only. Count lost and newly gained genuine matches separately against
   original Fusion. Check every enrolled profile against Duration for
   increased false acceptances, including trials with outside writers.
   A pooled improvement cannot compensate for a regression on one profile.

For each background group, sum the mean channel KL divergences from
the probe to the owner over the absolute, relative and micro families.
Divide by the analogous sum for the background. Retain the original
1% uniform smoothing. A denominator at or below 1e-12 prevents an
extra match. Require approved enrollment and a mean original Kotlin
distance below 8 for at least one reference over the entire prefix.

Fit one cutoff per method and length, taking the minimum of 0.8 and
80% of the lowest finite other-writer ratio across the three eligible
calibration subsets. Use all rolling starts reaching that length in
the usable within- and between-visit development protocols. At evaluation
the **same method at the same checkpoint** must score strictly below
the cutoff for every group. Writer identity never selects a background
at inference. A success persists at later checkpoints in the attempt.

### Data and trial units

Freeze the rules before evaluating the four public cohorts. Use one
prior visit for held-out [KeyRecs](https://zenodo.org/records/7886743)
and [MIT-CSXPD](https://physionet.org/content/nqmitcsxpd/1.0.0/).
For [CMU LASER](https://www.cs.cmu.edu/~keystroke/laser-2012/) and
[Tappy](https://physionet.org/content/tappy/1.0.0/) use three trusted
visits and test on the fourth, including external held-out KeyRecs
probes as impostors. Tappy uses days as a proxy for visits.

The primary comparison uses disjoint starts and up to 1,200 presses.
Check at 300, 600, 900 and 1,200 presses. Short tails retain their last
decision. Also inspect full-length disjoint attempts (complete), every
300-key start (rolling) and uninterrupted subsets where available.
Usable protocols skip invalid windows. Uninterrupted protocols stop at
the first invalid window. These groups overlap and cannot be summed.

## Results up to 1,200 presses

G counts genuine attempts and I counts other-writer comparisons. The
remaining columns count false rejections. All methods had **zero false
acceptances** on all evaluation rows below. Development is reported
separately.

| Dataset | Starts | Owners | G | I | Duration | Original | Cross | Personal | Tempo | Combined | Union |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| KeyRecs | disjoint | 50 | 119 | 5831 | 107 | 101 | 105 | 105 | 106 | 105 | 104 |
| KeyRecs uninterrupted | disjoint | 22 | 32 | 672 | 31 | 29 | 31 | 31 | 31 | 31 | 31 |
| MIT | disjoint | 12 | 19 | 209 | 16 | 14 | 16 | 16 | 15 | 15 | 15 |
| LASER | disjoint | 20 | 34 | 3026 | 29 | 27 | 29 | 29 | 29 | 29 | 29 |
| LASER uninterrupted | disjoint | 17 | 26 | 960 | 23 | 21 | 23 | 23 | 23 | 23 | 23 |
| Tappy | disjoint | 7 | 10 | 893 | 6 | 6 | 6 | 6 | 6 | 6 | 6 |

Across the four usable disjoint cohorts, Duration rejected 158/182
genuine attempts (86.81%) and original Fusion rejected 148 (81.32%).
Combined rejected 155 (85.16%). It retained two of the ten additional
genuine matches of original Fusion, lost eight and gained one different
KeyRecs match. Union rejected 154 (84.62%). It retained three of the
ten, lost seven and gained one. Neither preserved the original reduction.

Union helped two KeyRecs profiles and one MIT profile relative to
Duration. There was no improvement on disjoint LASER or Tappy attempts.
Across the 89 evaluation profiles there were 9,959 other-writer
comparisons. No new method increased false acceptances for any profile
at any tested checkpoint in these or the additional protocols.

### Complete and rolling starts

| Dataset | Starts | Owners | G | I | Duration | Original | Cross | Personal | Tempo | Combined | Union |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| KeyRecs | complete | 50 | 89 | 4361 | 78 | 73 | 76 | 76 | 77 | 76 | 75 |
| KeyRecs | rolling | 50 | 408 | 19992 | 364 | 341 | 358 | 357 | 363 | 362 | 356 |
| KeyRecs uninterrupted | complete | 22 | 12 | 252 | 11 | 11 | 11 | 11 | 11 | 11 | 11 |
| KeyRecs uninterrupted | rolling | 22 | 84 | 1764 | 80 | 77 | 79 | 79 | 80 | 80 | 79 |
| MIT | complete | 12 | 10 | 110 | 7 | 5 | 7 | 7 | 6 | 6 | 6 |
| MIT | rolling | 12 | 64 | 704 | 52 | 45 | 51 | 51 | 51 | 51 | 50 |
| LASER | complete | 20 | 23 | 2217 | 19 | 18 | 19 | 19 | 19 | 19 | 19 |
| LASER | rolling | 20 | 110 | 10250 | 97 | 88 | 96 | 96 | 97 | 97 | 96 |
| LASER uninterrupted | complete | 17 | 18 | 492 | 16 | 15 | 16 | 16 | 16 | 16 | 16 |
| LASER uninterrupted | rolling | 17 | 85 | 2788 | 76 | 71 | 76 | 76 | 76 | 76 | 76 |
| Tappy | complete | 7 | 5 | 653 | 3 | 3 | 3 | 3 | 3 | 3 | 3 |
| Tappy | rolling | 7 | 25 | 3006 | 16 | 13 | 15 | 15 | 13 | 14 | 13 |

On rolling Tappy starts Tempo and Union retained all three additional
genuine matches. This result does not transfer to disjoint starts.
MIT and Tappy lacked sufficient uninterrupted between-visit cohorts.

### Development diagnostics

On rolling between-visit KeyRecs development starts, Duration made
1 false acceptance in 18,659 comparisons. Original Fusion made 2.
The extra error appeared at 300 presses and persisted at every longer
checkpoint. The probe writer belonged to the original background group
and the owner did not. That pair had been omitted from cutoff fitting.
All new methods removed the extra acceptance at every length. The one
control error remained. No new method added a false acceptance on
any development protocol.

Of the 397 genuine attempts at that horizon, Duration rejected 362,
original Fusion 344, Cross 359, Personal 358, Tempo 360, Combined 360
and Union 358. The stricter agreement and wider calibration coverage
come with a substantial loss of genuine matches. The observed number
of false acceptances cannot establish a zero population FAR. These
are repeatedly studied cohorts with shared impostor probes and few
independent visits. Keep the new rules experimental.

## Reproduce

Follow the [duration setup](DURATION.md#reproduce) with the same JVM
driver, Python 3.11, NumPy 1.26.4 and local public files.

```powershell
python -B "$b/test_fusion_typing.py" -v
if ($LASTEXITCODE) { throw "Fusion regression failed" }
python -B "$b/fusion_typing.py" $env:TYPING_STUDY_JAR `
    "$dir/fixed-text.csv" "$dir/free-text.csv" "$dir/DSL-Free-vs-Transcribed.zip" `
    "$dir/Archived-Data.zip" "$dir/neuroQWERTY.zip"
```

The output starts each row with presses, Duration false rejections and
Duration false acceptances. Each method field gives false rejections,
false acceptances, profiles with fewer rejections, profiles with more
rejections, profiles with more false acceptances, added false acceptances
and the local pass flag relative to Duration. The final four counts are
genuine matches lost and gained, then false matches removed and added,
relative to original Fusion. The local flag requires fewer rejections
and no profile with more false acceptances than Duration. It does not
test full retention of the original gains. Check the paired counts too.
