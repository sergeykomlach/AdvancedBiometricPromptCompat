# Fixed-word challenge study

The comparison starts with the opt-in three-reference Kotlin
[adaptive matcher](HANDWRITING-PARITY.md#adaptive-fixed-words).
Existing sessions, model-bound signatures and Android authentication routes
are unchanged. The new challenge is an optional, single-use risk signal.
The [example](../README.md) describes host responsibilities.

## Rules for one or two words

- For three timed references with identical stroke counts, calculate
  mean pairwise velocity distance plus one third of absolute log duration
  ratio per stroke. Invert 0.20 plus this spread, capped at 0.60 before
  inversion. Normalize weights to mean one. Apply them to duration and
  velocity only. A new primary match requires two weighted votes within the
  original limits (0.21 without gaps, 0.24 with gaps), each also within
  unweighted limits of 0.24 and 0.27. No stroke is dropped. Missing or
  incompatible motion cannot create a stability vote.
- For two independently trusted sessions, require a strict unweighted vote
  and a near vote (0.24 and 0.27) from opposite sessions. Validate any
  fourth reference with the entire triple, including uniqueness and shape
  consistency. It can support the cross-session rule only. The first three
  still define the baseline. If enrollment with four fails, the application
  can keep its previous valid triple. The study uses that triple for both
  sides. This is separate from fourth-sample recovery of a failed triple.
- Only a first word with two timed votes within 0.31 and 0.35 can request
  another word after all single-word rules miss. A different, preselected
  second prompt must independently match the adaptive baseline. The same
  two original references must each have similarity at least 0.84, style
  distance at most 1.0 and strict timed support using the enrollment weights
  when available. No second challenge or probe-driven enrollment is allowed.

## Paired data

Use the [pinned public datasets](INDEPENDENT-INK.md#protocol) and the
same stylus quality checks. Every primary trial stays in the denominator
even when the second prompt is missing. An unavailable confirmation cannot
recover it. Pair a word only with the same writer's same set index at the
next prompt, wrapping around in the fixed vocabulary order. Separately
repeat with the previous prompt. Never select a second probe by its score.
These are overlapping evaluations of prerecorded attempts, so counts are
paired and cannot be treated as independent repetitions.

[PluColl](https://doi.org/10.5281/zenodo.7894283) records the first two sets
on one day, the next two on another and the probes on later days. Verify
dates in the archive. The original 24 writers have sets 1–3 and at least
one later probe from sets 5–6. Sixteen have set 4. The additional cohort
must have exactly three sets among 1–4 including set 4, two distinct ordered
enrollment days and a later probe day. Its authors are disjoint from the
original cohort. Compare random attempts **within** each cohort. Use all
210 prompts for the additional writers.

SVC2004 has one signature per writer as the prompt and only one trusted
enrollment session under the existing split. PenDigits has no dated
sessions and the selected traces have one stroke. These are controls for
the stability and baseline decisions. They cannot validate targeted
imitation of a two-word challenge. Keep SVC2004 data research-only.

## Results

The original confirmation experiment checked ordinary acceptance, shape
and style. On the 180 words it recovered 230 genuine attempts but added
two random matches in two profiles. Reversing the pairing added one random
match. We rejected this rule and required strict timed corroboration for
the second prompt. This makes the 180 prompts development evidence too.
Freeze the amended rule before evaluating the additional writers.

| Cohort | Enrolled | Genuine eligible | Adaptive FRR → combined | Random matches in both | Improved profiles |
| --- | ---: | ---: | ---: | ---: | ---: |
| 24 writers, 30 words | 566/720 | 746 | 57.91% → 54.16% | 56/16,800 | 26 |
| 24 writers, 180 words | 3,558/4,320 | 4,658 | 60.03% → 56.72% | 230/105,640 | 148 |
| 17 additional writers, 210 words | 2,942/3,570 | 5,884 | 60.20% → 58.74% | 378/94,144 | 77 |
| SVC2004 Task 1 | 23/40 | 223 | 81.61% → 81.61% | 0/8,586 | 0 |
| SVC2004 Task 2 | 26/40 | 256 | 75.78% → 75.78% | 0/10,040 | 0 |
| PenDigits test | 109/140 | 2,235 | 73.42% → 73.42% | 140/26,747 | 0 |

Targeted imitation matches remained 11/439 and 12/517 on SVC2004 tasks
1 and 2 respectively. No profile lost genuine matches or gained random or
targeted matches under either final pairing. The model-bound check still
rejected every potential extra match on the first prompt. These results
are conditional on successful initial enrollment. They do not establish
a population FAR guarantee or security against two-word imitations.

### Genuine matches per rule

Each individual column adds one rule to the adaptive baseline. Contributions
can overlap, so use the combined column for the overall effect.

| Words | Adaptive | Stability | Sessions | Two words | Combined | Combined, previous prompt |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 30 | 314 | 314 | 328 | 329 | 342 | 343 |
| 180 | 1,862 | 1,862 | 1,942 | 1,945 | 2,016 | 2,012 |
| 210 additional | 2,342 | 2,344 | 2,379 | 2,399 | 2,428 | 2,434 |

The combined rule requested a second word on 60/746, 341/4,658 and
318/5,884 genuine attempts respectively. It also requested one on 15,
145 and 29 random attempts. The challenge requires enrolling a separate
second prompt to offer confirmation. Initial profile counts refer to the
first prompt. A fourth trusted primary reference passed enrollment for
326, 2,084 and zero profiles respectively.

The additional cohort improved by 1.46 percentage points with the fixed
next-prompt rule, less than the 3.31 points on the 180 development words.
The benefit of weighting alone was two genuine matches. The absolute FRR
remains high. Keep the challenge optional and retain independent primary
authentication. Different people in the same corpus do not establish
transfer to other writing surfaces or capture systems.

A separate local check compared exact traces after Float conversion and
rebasing time and stroke IDs. It found no repeats in the two original
splits. One pair in the additional cohort belonged to the same writer
and prompt, both in the second enrollment session. The three-reference
uniqueness check rejects this profile. Neither copy was a verification probe.

## Longer sequences

The optional `FixedWordChallenge.enrollSequence` accepts three to five
ordered, distinct prompt IDs. Every prompt requires the same three or four
trusted samples as before. Five prompts therefore cost 15–20 enrollment
captures even when verification finishes early. The original `enroll` entry
points still accept just one or two prompts.

The original decisions on matches after one or two words stand. The extended
path may continue if two of the three original references meet costs of 0.40
without pauses and 0.45 with pauses, using the same shape and stroke checks
as above. The first word on this path never counts as a positive vote.
For recovery on words three to five, require two subsequent matches.
For a borderline first word at least one match must pass strict
confirmation. For a weaker first word both matches must pass strict
confirmation. Stop on a contradiction, a wrong prompt, a replay across
any slot, a tool change, or insufficient remaining prompts.
Offer another prompt only on `COLLECTING`. The host must cancel on loss of
consent, focus or trusted context.

For each original primary trial compare against its own **two-word**
outcome. Continue cyclically in the same direction with the same writer
and set index. Cap the available sequence at the first missing enrollment.
The host can use the old one- or two-word API for those shorter prefixes.
Never skip a missing probe or select an easy confirmation by its result.
Report all original trials, including short prefixes. Compare the next
and previous directions separately. Pin genuine counts for both legacy
orders and the original genuine, random and imitation denominators.
The Kotlin study shares the production sequence decision code, with
public API checks in `HandwritingProfileTest`.

The budgets below are maximum lengths. Mean lengths include early exits
and shorter enrolled prefixes. These are the same previously studied
PluColl cohorts. No fresh holdout or multi-word imitation data is available.

The first experiment needed zero strict later votes for a borderline start
and one for a weaker start. It introduced no random regressions in the forward
order but failed the reverse-order check on 180 prompts. At three words it
added one false match on one profile. At four and five words it added three
false matches on two profiles. Reject that rule. The results below use the
stricter requirements in both directions.

### Results against the two-word challenge

Forward pairing, same primary probes at each limit. A profile is one
enrolled writer and primary prompt. There were no extra random matches
and no lost genuine matches for any profile at any limit in either order.

| PluColl | FRR ≤2 | FRR ≤3 | FRR ≤4 | FRR ≤5 | Random matches at every limit |
| --- | ---: | ---: | ---: | ---: | ---: |
| 30 words | 54.16% | 53.49% | 53.08% | 52.55% | 56/16,800 |
| 180 words | 56.72% | 56.20% | 55.71% | 55.35% | 230/105,640 |
| 210 words, additional writers | 58.74% | 58.45% | 58.26% | 58.11% | 378/94,144 |

Genuine matches at limits 2 / 3 / 4 / 5, in that order. The last column
counts profiles that gained at least one genuine match relative to their
respective two-word results.

| PluColl | Genuine trials | Forward | Reverse | Improved at five, forward / reverse |
| --- | ---: | ---: | ---: | ---: |
| 30 words | 746 | 342 / 347 / 350 / 354 | 343 / 346 / 351 / 356 | 12 / 13 |
| 180 words | 4,658 | 2,016 / 2,040 / 2,063 / 2,080 | 2,012 / 2,040 / 2,056 / 2,076 | 61 / 62 |
| 210 words, additional writers | 5,884 | 2,428 / 2,445 / 2,456 / 2,465 | 2,434 / 2,452 / 2,464 / 2,470 | 35 / 34 |

Submitted words per genuine attempt in the forward order. The means
include early rejections. A missing probe cannot count as a submitted word.

| PluColl | 1 / 2 / 3 / 4 / 5 used at limit five | Mean ≤2 | Mean ≤3 | Mean ≤4 | Mean ≤5 |
| --- | ---: | ---: | ---: | ---: | ---: |
| 30 words | 653 / 48 / 16 / 15 / 14 | 1.080 | 1.153 | 1.206 | 1.243 |
| 180 words | 4,108 / 290 / 101 / 106 / 53 | 1.073 | 1.142 | 1.195 | 1.219 |
| 210 words, additional writers | 5,343 / 303 / 105 / 87 / 46 | 1.054 | 1.108 | 1.145 | 1.163 |

Across the 11,288 original genuine attempts in the forward order,
the third, fourth and fifth slots recovered 46, 37 and 30
additional attempts respectively. In the reverse order they recovered
49, 33 and 31. Do not sum the two orders. They reuse the same probes.

Pooling by trial across the three splits gives a forward FRR of 57.60%
at two words and 56.60% at five. The random FAR stayed at 664/216,584
(0.307%) across 7,066 enrolled profiles. Only 113 genuine attempts reached
a fifth prompt in the forward order. The two-word limit averaged 1.064
submitted words and the five-word limit averaged 1.191. The small gain
must be weighed against the up-front cost of enrollment.

Both SVC2004 tasks and PenDigits reproduced all the single-prompt
results above at every limit, including both targeted imitation counts.
They do not exercise the longer sequences. Keep this an optional risk
signal. The absolute false rejection rates remain high.

## Reproduce

Use the [previous archive setup](INDEPENDENT-INK.md#reproduce). Only
Python 3.11+, gzip, Kotlin CLI, Android SDK 36, JDK and the archives are
needed for this comparison. No .NET dependencies or network calls.

```powershell
$m = "biometric-custom-behavior"
$b = "$m/benchmark"
$d = "$m/src/main/java/dev/skomlach/biometric/compat/engine/internal/behavior"
$ink = "$m/build/ink-study"
$jar="$ink/sequence.jar"
$files = "BehaviorMode","BehaviorModels","BehaviorSample","BehaviorMatcher","ExtendedEnrollment","HardwarePractice","RelativeRhythm","BehaviorReplayPolicy","BehaviorScorer","BehaviorSignatureMatcher","SignatureMotion","HandwritingProfile","PenTurns","FixedWordMotion","FixedWordChallenge" | ForEach-Object { "$d/$_.kt" }
kotlinc.bat $files "$b/Benchmark.kt" "$b/Comparison.kt" "$b/KeyboardStudy.kt" "$b/HandwritingStudy.kt" "$b/WordChallengeStudy.kt" -cp "$env:ANDROID_HOME/platforms/android-36/android.jar" -include-runtime -d $jar
if ($LASTEXITCODE) { throw "Kotlin compilation failed" }
python -B "$b/test_independent_ink.py"
.\gradlew.bat :biometric-custom-behavior:testDebugUnitTest --tests "*HandwritingProfileTest" --tests "*MultiStrokeSignatureTest" --console=plain --offline
python -B "$b/word_challenge.py" "$ink/sequence.jar" "$ink/plucoll-2001.tgz" --study fixed-development
python -B "$b/word_challenge.py" "$ink/sequence.jar" "$ink/plucoll-2001.tgz" --study fixed
python -B "$b/word_challenge.py" "$ink/sequence.jar" "$ink/plucoll-2001.tgz" --study additional
python -B "$b/word_challenge.py" "$ink/sequence.jar" "$ink/Task1.zip"
python -B "$b/word_challenge.py" "$ink/sequence.jar" "$ink/Task2.zip"
python -B "$b/word_challenge.py" "$ink/sequence.jar" "$ink/pendigits.zip" --gzip "C:/Program Files/Git/usr/bin/gzip.exe"
```

Check each exit status. The comparison rejects regressions in genuine
matches or either type of false match per enrolled profile for each rule
and both pair orders. The three sequence lengths must preserve all earlier
matches on the same trial. The study checks the model-bound signature scorer
separately on potential extra matches. No model inference, Android input collection,
lockout or device checks take place here.
