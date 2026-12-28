# Compact finger handwriting population statistics

A 40-byte profile describes typical writing for one calibration task. It lets
an app assess the owner's enrollment locally without access to other writers'
traces. It cannot predict whether another writer will pass the matcher. Keep
it advisory. There is no new success path, persisted credential or model
override. The existing [direct comparison](FINGER-DISTINCTIVENESS.md)
remains available.

## Usage

Use after consent and primary authentication, off the UI thread. Keep a
primary route available without any drawing requirement. Check the same
owner, device and input task before using the result. Discard it if consent
is withdrawn or the session changes. Never train on verification attempts.

```kotlin
val fit = FingerPopulationReferences.mobisigSignatures.assess(
    HandwritingMode.HANDWRITING, marks
)
```

Use three independent finger captures of the same signature for `marks`.
For a research comparison on isolated digits use
`FingerPopulationReferences.digitStyle.assess(HandwritingMode.CONTINUOUS_HANDWRITING, glyphs)`
with 36 separately segmented captures. These examples need no network,
permission, account lookup or additional writers on the device.

- `mobisigSignatures` is a reference from 41 writers of finger signatures
  in the [MOBISIG study](https://www.ms.sapientia.ro/~manyi/mobisig.html)
  on a Nexus 9. Screen size and sampling can change the result.
- `digitStyle` uses 9 writers from a [digit tracing study](https://arxiv.org/abs/2511.11235).
  It illustrates the continuous API on isolated glyphs. Its calibration
  does not cover natural prose.
- Treat these as research examples. The app must choose a suitable
  reference for its hardware, language, content, measurement scale and
  segmentation. The record only distinguishes repeated and continuous
  input. It cannot verify those other conditions.

### Optional offline calibration

To prepare a reference for a different task, use independently licensed or
consented samples from 4–64 different writers. Supply three marks or 24
segmented words per writer. Use a distinct call-local ordinal for each
writer. Do not mix the owner, practiced imitators or evaluation attempts
into calibration. The host enforces disjoint authorship because the record
contains no identifiers or path fingerprints. Treat calibration inputs and
derived statistics as sensitive. Avoid publishing multiple overlapping
summaries from which individual contributions could be inferred.

```kotlin
// Offline, with independently trusted comparison samples.
val reference = FingerPopulationProfile.calibrate(mode, comparisonWriters)
val record = reference?.encode()

// At enrollment, after loading a trusted bundled record.
val result = record?.let { FingerPopulationProfile.decode(it) }
    ?.assess(mode, ownerSamples) ?: FingerPopulationFit.INSUFFICIENT_DATA
```

Calibration and decoding return null for invalid input. The record is
big-endian, with four magic/version bytes (`46 50 50 01`), two bytes for
the window length (1 or 12), two for the writer count, seven pairs of signed
16-bit integers and a four-byte CRC32 over the preceding 36 bytes. CRC32
detects accidental corruption only. Use a trusted source for the record.
The API returns a new byte array and retains no caller buffer.

### Interpretation

Reuse the seven pressure-independent outputs of `WordWindow`. These summarize
pace, vertical travel, slant, bend, pen-down fraction, height and path length
relative to width. They retain neither coordinates nor stroke order.
Each writer contributes three single-mark windows or two 12-word windows
to the mean and population standard deviation. Round each statistic to
quarter units and floor the deviation at one feature unit.

The owner must first pass the existing enrollment and motion checks. For
each of the three owner windows, standardize the seven features, limit each
to ±3 and compute the root mean square. Use the smallest of the three
distances so a single unusual sample cannot determine the result.

| Fit | Meaning |
|---|---|
| `TYPICAL` | At least one distance is at most 1 |
| `BORDERLINE` | The smallest distance is above 1 and below 1.5 |
| `UNCOMMON` | Every distance is at least 1.5 |
| `INSUFFICIENT_DATA` | Incompatible mode, invalid or partial enrollment, insufficient motion or a model-bound mark |

These are fixed research thresholds. A high distance may reflect a
different device, task or motor pattern. It does not establish identity,
repeatability, or resistance to imitation.

## Evaluation

Use the [same writer split and probes](FINGER-DISTINCTIVENESS.md#offline-experiment)
as the direct comparison. For each target, compute the summary only on
the assigned comparison group, then encode and decode it before use.
This evaluates the calibration method across groups. The two bundled
references are examples from the first valid group of at least eight
writers in sorted target order. They are not independently validated
universal defaults.

Keep ordinary recognition and all eligible attempts. For the experimental
arm only, permit a second triple to recover misses when it is repeatable
and both triples are uncommon. Continuous attempts may count an existing
two-window style suggestion only for an uncommon profile. A missing
assessment leaves the original decision intact. Never use these experimental
recoveries to grant access.

The tables compare paired error counts on eligible probes with the baseline
and the earlier local raw-group run. Full FAR includes the comparison
writers' disjoint test captures. The held-out column excludes those writers.
No trial is shared between calibration and verification. Do not add rows
with overlapping marks, windows or writers.

## Results

The compact policy missed the target of at least 20% relative FRR reduction
in every protocol. No enrolled profile showed an additional false acceptance
in any of the three attack sets. False accepts below are identical for all
three policies. A zero count in a finite set does not establish zero risk.

| Dataset and protocol | Enrolled / total | Misses baseline → direct → compact / valid | Profiles improved by compact | Held-out false accepts | All false accepts | Invalid genuine / all other |
|---|---:|---:|---:|---:|---:|---:|
| digits style | 17/20 | 821 → 821 → 821 / 831 | 0 | 3/8263 | 63/15694 | 9 / 262 |
| digits-fixed single | 199/200 | 2802 → 2787 → 2801 / 2904 | 1 | 27/28993 | 39/55046 | 81 / 1669 |
| digits-fixed pair | 199/200 | 1259 → 1247 → 1258 / 1337 | 1 | 21/13341 | 32/25326 | 56 / 1141 |
| digits-fixed shift | 199/200 | 1257 → 1244 → 1256 / 1340 | 1 | 25/13363 | 37/25365 | 53 / 1102 |
| mobisig single | 81/83 | 1177 → 1168 → 1177 / 1213 | 0 | 0/49732 | 0/99470 | 2 / 160 |
| mobisig pair | 81/83 | 538 → 532 → 538 / 565 | 0 | 0/23164 | 0/46334 | 2 / 160 |
| mobisig shift | 81/83 | 536 → 529 → 536 / 565 | 0 | 0/23164 | 0/46334 | 2 / 160 |
| mmg style | 10/10 | 27 → 27 → 27 / 27 | 0 | 1/135 | 1/243 | 0 / 0 |
| mmg-fixed single | 194/210 | 534 → 534 → 534 / 652 | 0 | 81/3226 | 150/5813 | 124 / 1171 |
| mmg-fixed pair | 194/210 | 196 → 196 → 196 / 286 | 0 | 69/1383 | 120/2494 | 102 / 998 |
| mmg-fixed shift | 194/210 | 92 → 92 → 92 / 134 | 0 | 31/632 | 59/1144 | 60 / 602 |
| plucoll style | 24/24 | 18 → 16 → 18 / 31 | 0 | 0/372 | 0/713 | 0 / 0 |
| plucoll-transfer style | 24/24 | 37 → 37 → 37 / 62 | 0 | 0/744 | 0/1426 | 0 / 0 |

Practiced MOBISIG imitations gave 0/1,607 on single attempts, 0/651 on
pairs and 0/637 on shifted pairs. They had 13, 9 and 9 invalid attempts
respectively. Other corpora have no equivalent imitation trials. Include
all enrolled profiles in FAR, even when no eligible genuine pair remains.
Four fixed digit profiles had no genuine pair in each pairing scheme.
For MMG these counts were 12 and 60. The style protocols use isolated
glyphs or pen input. No natural multi-session finger prose was tested.

### Original enrollment by fit

| Dataset | Typical | Borderline | Uncommon | Insufficient |
|---|---:|---:|---:|---:|
| digits | 2 | 1 | 0 | 14 |
| digits-fixed | 130 | 43 | 8 | 18 |
| mobisig | 57 | 21 | 3 | 0 |
| mmg | 0 | 0 | 0 | 10 |
| mmg-fixed | 100 | 17 | 6 | 71 |
| plucoll | 15 | 7 | 2 | 0 |
| plucoll-transfer | 15 | 7 | 2 | 0 |

Only one fixed digit profile and one signature profile had two uncommon
triples. The same digit profile accounted for every improvement in the
three overlapping protocols. Its single-mark misses fell from 12 to 11
of 15, with 0/278 false accepts. Both triples of the five other digit
profiles and all three signature profiles helped by direct comparison
scored typical. Those profiles accounted for 14 and 9 single recoveries
respectively. Seven marginal feature summaries lose information about
specific neighboring writers and the sequence of strokes.

On fixed digits the eight uncommon enrollments had 0/1,146 held-out
false accepts. All 27 held-out false accepts were among the 130 typical
enrollments. On fixed MMG, however, an uncommon enrollment already had
a false match (1/100 held-out trials across the six uncommon profiles).
The three uncommon signature profiles missed all 45 valid genuine attempts.
Rarity is a poor reason to expand access. Keep the matcher unchanged.

## Checks

Focused JVM tests cover calibration, decoding, input reuse, enrollment
eligibility, bundled references and optional model behavior. Python tests
exercise the enrollment policy, recovery counts and export selection.
The two 40-byte tables matched the explicit exports byte for byte.
Use only appropriately licensed data and review redistribution terms
before shipping any derived reference.

## Reproduction

From the repository root, use the [same pinned inputs and Python setup](FINGER-SUITABILITY.md#public-data-and-evaluation).
The jar runs the calibration and assessment source directly. It does not
read the bundled tables. Run each command separately. A complete replay
that misses the predefined target returns a failure status. The export
commands emit one record each and skip verification trials.

```powershell
$m="biometric-custom-behavior"
$b="$m/benchmark"
$ink="$m/build/ink-study"
$p="java/dev/skomlach/biometric/compat/engine/internal/behavior"
$d="$m/src/main/$p"
.\gradlew.bat :biometric-custom-behavior:testDebugUnitTest --tests "*FingerDistinctivenessTest" --tests "*FingerPopulationProfileTest" --tests "*HandwritingProfileTest" --tests "*BehaviorModelTest" --console=plain --offline --max-workers=2
$env:PYTHONPATH="$ink/sigstat/py;$b";python -B -m unittest test_finger_population test_finger_distinctiveness test_finger_sequence test_finger_suitability
$env:JAVA_HOME="$HOME/.jdks/jbr-21.0.11";$env:Path="$env:JAVA_HOME/bin;$env:Path";$files = "BehaviorMode","BehaviorModels","BehaviorSample","BehaviorMatcher","ExtendedEnrollment","HardwarePractice","RelativeRhythm","BehaviorReplayPolicy","BehaviorScorer","BehaviorSignatureMatcher","SignatureMotion","HandwritingProfile","PenTurns","FixedWordMotion","ContinuousTypingProfile","BehaviorVerdict","StylusSignatureProfile","SignatureImitationDetector","SignatureDynamics","BehaviorChallenge","FingerDistinctiveness","FingerPopulationProfile" | ForEach-Object { "$d/$_.kt" }
kotlinc.bat $files "$b/Benchmark.kt" "$b/Comparison.kt" "$b/KeyboardStudy.kt" "$b/HandwritingStudy.kt" "$b/VerdictStudy.kt" "$b/FingerSequenceStudy.kt" "$b/DistinctivenessStudy.kt" -cp "$env:ANDROID_HOME/platforms/android-36/android.jar" -include-runtime -d "$ink/finger-population.jar"
python -B -u "$b/finger_sequence.py" "$ink/finger-population.jar" mobisig "$ink/MOBISIG.ZIP" --population
python -B -u "$b/finger_sequence.py" "$ink/finger-population.jar" digits "$ink/digits.zip" --population
python -B -u "$b/finger_sequence.py" "$ink/finger-population.jar" digits-fixed "$ink/digits.zip" --population
python -B -u "$b/finger_sequence.py" "$ink/finger-population.jar" mmg "$ink/mmg.zip" --population
python -B -u "$b/finger_sequence.py" "$ink/finger-population.jar" mmg-fixed "$ink/mmg.zip" --population
python -B -u "$b/finger_sequence.py" "$ink/finger-population.jar" plucoll "$ink/plucoll-2001.tgz" --population
python -B -u "$b/finger_sequence.py" "$ink/finger-population.jar" plucoll-transfer "$ink/plucoll-2001.tgz" --population
python -B -u "$b/finger_sequence.py" "$ink/finger-population.jar" mobisig "$ink/MOBISIG.ZIP" --export-reference
python -B -u "$b/finger_sequence.py" "$ink/finger-population.jar" digits "$ink/digits.zip" --export-reference
```
