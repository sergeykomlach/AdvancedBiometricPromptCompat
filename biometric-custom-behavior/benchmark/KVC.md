# KVC Desktop, timing-only replay

This benchmark computes similarity scores. It does not change Android
decisions, persist profiles, train a model or submit anything to CodaLab.
Use the [organizers' study](https://arxiv.org/abs/2412.20530) and
[reference scripts](https://github.com/gstrag/Keystroke-Verification-Challenge)
for the protocol and attribution.

## Local replay

For non-commercial research use the [original Aalto data](https://userinterfaces.aalto.fi/136Mkeystrokes/)
under the terms in its readme. Cite Vivek Dhakal, Anna Maria Feit,
Per Ola Kristensson and Antti Oulasvirta, *Observations on Typing from
136 Million Keystrokes*, CHI 2018. Keep recordings, timing arrays,
participant attributes, scores and generated archives private. The local
study writes only aggregates to standard output.

Skip the first 6,144 recording files used by the [earlier study](AALTO.md).
Require a known age and gender, a consistent writer and 15 complete
sections. Reject an entire malformed recording before selection.
Reserve the first 96 eligible writers for background construction and
use the first eligible 48 of their first sentences. Take subsequent
eligible writers in archive order up to the twelve quotas in KVC Table II.
Age and gender only select trials. They never enter the scorers.

For each of 15,000 writers use the first five chronological sentences
as enrollment and the remaining ten as genuine probes. Take ten different
other writers from the same age and gender group and ten from a different
age group and gender. Sample one verification sentence per other writer
with NumPy seed 57. Score all five references separately, then average
their similarities for each probe. This gives 2,250,000 pairs and
450,000 verification scores. The local split and draws differ from the
private KVC evaluation. Aalto sentences come from a typing exercise.
These measurements do not establish performance across days or devices.

## What is compared

* Take the first 50 paired keystrokes in press order, preserving overlaps
  and retaining shorter sequences without padding. No key or text feature
  enters the score. Unsupported pairs receive similarity zero and stay
  in the denominator. Report coverage before averaging.
* Kotlin runs the project's timing moments and squared distance with
  the frozen KeyRecs transform. Sentence lengths of 5–49 are allowed
  only by the offline adapter. Production capture still requires 50.
  L1 and L2 are unweighted Manhattan and Euclidean controls over exactly
  the same 18 features on exactly the same pairs.
* Cross is the [Fusion](FUSION.md) score with three groups of 16
  independent background writers, equal channel weights and the worst
  group ratio. Use all three timing families. Motif transitions require
  at least six keys. The first argument is the reference. No enrollment
  halves or sequence of 300-key probes exist at this comparison unit.
  This tests raw Cross, not a thresholded Union or a grant of access.
* Map supported distances to one minus distance divided by the largest
  supported distance for the method. Identical zero distances give one.
  Compute global AUC, EER at the nearest crossing and FNMR at the first
  nearest FMR on the simplified ROC, following
  [KVC metrics.py](https://github.com/gstrag/Keystroke-Verification-Challenge/blob/main/utils/metrics.py).
  These are evaluation statistics. Do not use the resulting operating
  points for authentication or interpret them as per-profile guarantees.

## Local results

This local replay scanned 41,129 recording files. It excluded 52 malformed
recordings while filling the quotas. Of 225,000 evaluation sentences,
98,270 supplied a full 50-key window, 123,134 supplied shorter windows and
3,596 failed initial timing checks. No comparison was removed.

All rates are percentages. Each FMR / FNMR cell reports the actual
operating point nearest the indicated target. The denominator for FMR
is 300,000 scores and for FNMR is 150,000 scores.

| Method | Unsupported pairs | AUC | EER | FMR / FNMR near 0.1% | FMR / FNMR near 1% | FMR / FNMR near 10% |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Kotlin | 69,469 | 85.8760 | 19.5440 | 0.1000 / 94.1440 | 1.0000 / 76.6247 | 10.0000 / 33.3240 |
| Fusion Cross | 73,151 | 81.1236 | 25.3800 | 0.0997 / 96.2560 | 0.9997 / 85.8767 | 10.0000 / 50.6333 |
| Manhattan (L1) | 69,469 | 88.5114 | 16.7538 | 0.1000 / 93.8380 | 1.0000 / 73.3373 | 10.0000 / 26.2680 |
| Euclidean (L2) | 69,469 | 87.7257 | 17.8605 | 0.0997 / 94.9107 | 1.0000 / 76.3893 | 10.0000 / 29.6887 |

Kotlin outperformed Cross on every reported operating point. The
Manhattan control had the lowest local EER. Its advantage over Kotlin
at 0.1% FMR was only 0.306 percentage points. The high rejection rates,
shorter inputs and different calibration corpus warrant independent
validation before any change to the session monitor. This table is
not an official submission or a ranking against KVC entrants.

## Reproduce

Use Python 3.11, NumPy 1.26.4, JDK 21 and kotlinc. Set `BEHAVIOR_DATA`
to a private directory containing the original Keystrokes.zip.

```powershell
$b = "biometric-custom-behavior/benchmark"
$d = "biometric-custom-behavior/src/main/java/dev/skomlach/biometric/compat/engine/internal/behavior"
if (!$env:BEHAVIOR_DATA) { throw "Set BEHAVIOR_DATA" }
$env:KVC_JAR = Join-Path $env:BEHAVIOR_DATA "kvc.jar"
$env:OPENBLAS_NUM_THREADS = "1"
kotlinc.bat "$d/ContinuousTypingProfile.kt" "$b/KvcStudy.kt" -include-runtime -d $env:KVC_JAR
if ($LASTEXITCODE) { throw "Kotlin driver compilation failed" }
python -B "$b/test_kvc_typing.py" -v
if ($LASTEXITCODE) { throw "KVC tests failed" }
python -B "$b/kvc_aalto.py" $env:KVC_JAR "$env:BEHAVIOR_DATA/Keystrokes.zip"
```

## Preparing a future official evaluation

Follow the [organizers' registration instructions](https://sites.google.com/view/bida-kvc/participate).
The [Unconstrained track](https://sites.google.com/view/bida-kvc/data)
accounts for the Kotlin matcher's existing external calibration. Use
the same track for both methods. Obtain the official Desktop development
and test mappings and ordered comparisons through the authorized starter
kit. Only use verified, trusted inputs. The adapter accepts already-loaded
objects so it never needs to unpickle a file or evaluate text as Python.

In the trusted Python environment add the benchmark directory to the
module search path and pass the official mappings and pair list. The
development mapping must contain sessions per writer. Evaluation keys are
opaque session IDs. Preserve every pair in the order supplied. Confirm
reference-first ordering for the directional Cross score with the current
kit before submitting. No subject labels are inferred from pair order.

```python
from kvc_desktop import submissions

archives = submissions(jar, development, evaluation, comparisons, private_directory)
```

The output directory must already exist. Kotlin.zip and Cross.zip each
contain one desktop_unconstrained_predictions.txt with 2,250,000 scores.
The local Aalto replay never creates these files. The official server
holds the evaluation labels. Only its returned metrics belong alongside
the [KVC leaderboard](https://sites.google.com/view/bida-kvc/).
