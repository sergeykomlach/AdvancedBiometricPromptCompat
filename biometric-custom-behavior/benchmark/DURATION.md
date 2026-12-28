# How many presses are needed for a typing decision?

This is a model-free offline extension to the [trusted enrollment study](TRUSTED.md).
It changes neither the Android monitor nor its deadline. No timing records,
text, keys or profiles are written by the evaluator.

## Paired comparison

* The control at 300 presses is **Combined** from visits 1–3 on
  [CMU LASER](https://www.cs.cmu.edu/~keystroke/laser-2012/) and
  [Tappy](https://physionet.org/content/tappy/1.0.0/). Every probe comes
  from visit 4. Tappy calendar days are proxies for visits. The held-out
  [KeyRecs](https://zenodo.org/records/7886743) cohort supplies additional
  other-writer probes for each of these profiles.
* KeyRecs itself has two visits. Test its 50 held-out writers separately
  with [Preserve](STABILITY.md) on visit 1 and probes from visit 2. The
  calibration partition of 49 other writers stays separate throughout.
* Each 300-key block contains six JVM-selected 50-key windows. Keep the
  same 30-second window limit. Usable comparisons skip invalid windows.
  The uninterrupted subset ends at the first invalid window. Neither
  protocol measures end-to-end elapsed time.
* At 600, 900 and 1,200 presses, pool timing histograms from the start
  of the attempt. Never create transitions across window boundaries.
  Every contributing block must independently meet the existing floor
  of 147 transitions. Use the same frozen reference and feature weights.
  No probe updates any enrollment. A successful result is final.
  A short tail retains the last available result, including rejection.
* For each enrolled visit, average its original Kotlin distances over
  the blocks so far. At least one visit must have mean distance strictly
  below 8. The guard cannot switch to a different visit for each block.
  The **two** comparison requires two supporting visits and applies only
  to multi-visit enrollment.
* **Calibrated** and **two** require the personalized squared Hellinger
  distance to fall strictly below the lowest of the owner's threshold,
  the prior global ceiling and the length-specific cap. The latter is
  80% of the closest other-writer distance across all complete rolling
  prefixes in the usable within- and between-visit KeyRecs development
  comparisons. The **fixed** comparison omits only the length-specific cap.

| Presses | Global upper bound |
| ---: | ---: |
| 300 | 0.006727612293197533 |
| 600 | 0.0046725115051619364 |
| 900 | 0.004793151978288442 |
| 1,200 | 0.005409069243345509 |

The bounds apply to personalized distances. The 300-key control also
retains its earlier decision paths. The caps use a single-visit development
profile. Their transfer to multi-visit references is an empirical question.

## Reading the results

**Disjoint** is the primary comparison. Start at blocks 1, 5, 9 and so on,
restarting at each writer, even for writers outside the enrolled cohort.
No attempt shares keystrokes with the next. Keep the same genuine (G)
and other-writer (I) trials for every checkpoint, including short tails.
Count a pass only when total false rejections decrease and no profile has
more false acceptances. Check every profile even if its owner cannot
supply a long genuine probe. New and lost matches are counted separately.

**Complete** restricts the comparison to disjoint starts reaching all four
blocks. **Rolling** starts at every 300-key block to reproduce the previous
300-key population and check alternate starting positions. These attempts
overlap. Do not add trials across protocols, checkpoints or populations.

## Results

For calibrated accumulation, the columns from 300 to 1,200 give **false
rejections** at that checkpoint. Profiles improved counts writers with
fewer rejections at 1,200 than at 300. Each primary evaluation row recorded
zero false acceptances at every checkpoint. No profile gained a false
acceptance or lost a genuine match.

| Corpus | Profiles | G | I | 300 | 600 | 900 | 1,200 | Profiles improved |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| KeyRecs | 50 | 119 | 5831 | 111 | 111 | 109 | 107 | 4 |
| KeyRecs uninterrupted | 22 | 32 | 672 | 32 | 32 | 32 | 31 | 1 |
| LASER | 20 | 34 | 3026 | 32 | 31 | 29 | 29 | 3 |
| LASER uninterrupted | 17 | 26 | 960 | 24 | 24 | 23 | 23 | 1 |
| Tappy | 7 | 10 | 893 | 6 | 6 | 6 | 6 | 0 |

On usable disjoint attempts, KeyRecs FRR fell from 93.28% to 89.92%.
LASER fell from 94.12% to 85.29%, with all three recoveries by 900 keys.
Tappy stayed at 60% on only ten attempts. The additional 300 keys beyond
900 recovered two KeyRecs attempts and none of the other disjoint usable
attempts. High rejection rates preclude a recommendation for authentication.

### Coverage

Each cell gives the number of genuine attempts with that many usable keys
and the number of owners with at least one such attempt. These counts
describe available input, including attempts that already succeeded.
They do not estimate how long a user would actually need to keep typing.

| Corpus | 300 | 600 | 900 | 1,200 |
| --- | ---: | ---: | ---: | ---: |
| KeyRecs | 119 / 50 | 102 / 50 | 98 / 50 | 89 / 50 |
| KeyRecs uninterrupted | 32 / 22 | 25 / 18 | 15 / 10 | 12 / 8 |
| LASER | 34 / 20 | 28 / 20 | 25 / 20 | 23 / 20 |
| LASER uninterrupted | 26 / 17 | 22 / 16 | 19 / 15 | 18 / 15 |
| Tappy | 10 / 7 | 5 / 5 | 5 / 5 | 5 / 5 |

### Sensitivity to starting position

The rolling 300-key control counts reproduce the earlier studies.
For these evaluations too, the calibrated rule added no false acceptances.
Tappy had too few uninterrupted writers to compare. Its rolling improvement
does not reproduce on disjoint starts, and only five disjoint attempts
reached 1,200 keys.

| Corpus | Starts | G | I | 300 | 600 | 900 | 1,200 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| KeyRecs | complete | 89 | 4361 | 82 | 82 | 80 | 78 |
| KeyRecs | rolling | 408 | 19992 | 380 | 377 | 373 | 364 |
| KeyRecs uninterrupted | complete | 12 | 252 | 12 | 12 | 12 | 11 |
| KeyRecs uninterrupted | rolling | 84 | 1764 | 82 | 82 | 81 | 80 |
| LASER | complete | 23 | 2217 | 22 | 21 | 19 | 19 |
| LASER | rolling | 110 | 10250 | 104 | 102 | 99 | 97 |
| LASER uninterrupted | complete | 18 | 492 | 17 | 17 | 16 | 16 |
| LASER uninterrupted | rolling | 85 | 2788 | 80 | 79 | 77 | 76 |
| Tappy | complete | 5 | 653 | 3 | 3 | 3 | 3 |
| Tappy | rolling | 25 | 3006 | 19 | 17 | 16 | 16 |

### Alternatives and the false acceptance check

Final rejection counts on disjoint attempts at up to 1,200 presses follow.

| Corpus | 300 | Calibrated | Fixed | Two |
| --- | ---: | ---: | ---: | ---: |
| KeyRecs | 111 | 107 | 97 | — |
| KeyRecs uninterrupted | 32 | 31 | 30 | — |
| LASER | 32 | 29 | 27 | 31 |
| LASER uninterrupted | 24 | 23 | 21 | 23 |
| Tappy | 6 | 6 | 6 | 6 |

**Do not use Fixed.** None of the alternatives had an observed false
acceptance on these evaluation sets. However, on KeyRecs development
between visits with rolling starts, Fixed increased false acceptances from
1 to 2 at 600 presses and to 3 at 900 and 1,200, out of 18,659 trials.
Both additional matches affected one profile. On disjoint starts that
same development comparison had zero false acceptances for all variants.
Calibrated retained the original 1/18,659 rolling false acceptances.
The stricter two-visit guard yielded fewer genuine recoveries than
Calibrated on LASER. No further tuning was performed.

## Reproduce

Use the [JVM and environment setup](STATISTICAL.md#reproduce) for the
30-second driver, JDK 21, Python 3.11 and NumPy 1.26.4. Only KeyRecs,
LASER and Tappy are required. Keep datasets private. The benchmark does
not fetch archives or require a model.

```powershell
python -B "$b/test_duration_typing.py" -v
if ($LASTEXITCODE) { throw "Duration regression failed" }
python -B "$b/test_trusted_typing.py" -v
if ($LASTEXITCODE) { throw "Enrollment regression failed" }
python -B "$b/duration_typing.py" $env:TYPING_STUDY_JAR `
    "$dir/fixed-text.csv" "$dir/free-text.csv" "$dir/DSL-Free-vs-Transcribed.zip" `
    "$dir/Archived-Data.zip"
```

Inspect the profile-level FAR checks on development and evaluation splits.
A successful process exit means the study completed. Each pass flag refers
only to that row and that cohort. These repeated observations provide no
guarantee of a particular FAR in another population.

The [timing rhythm study](RHYTHM.md) compares relative tempo, motif
transitions and likelihood ratios with the calibrated results at each length.
