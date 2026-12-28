# Behavior regression replay

Use [the offline evaluation setup](README.md) and [decision study](VERDICTS.md) for
the local, licensed corpora. Keep archives, replay jars and output outside version control.
The scripts never fetch datasets. Use Python 3.11 or newer, NumPy, the SigStat reader
dependencies used by the existing studies, Kotlin and a JDK. Treat each jar as executable
code. Use a trusted, frozen pre-change build and build a distinct candidate from source.

From the repository root in PowerShell, with the Android SDK in `ANDROID_HOME` and a
new local output folder in `$stage`, build the candidate as follows.

```powershell
$m = "biometric-custom-behavior"
$b = "$m/benchmark"
$d = "$m/src/main/java/dev/skomlach/biometric/compat/engine/internal/behavior"
$files = "BehaviorMode","BehaviorModels","BehaviorSample","BehaviorMatcher","ExtendedEnrollment","HardwarePractice","RelativeRhythm","BehaviorReplayPolicy","BehaviorScorer","BehaviorSignatureMatcher","SignatureMotion","HandwritingProfile","PenTurns","FixedWordMotion","ContinuousTypingProfile","BehaviorVerdict","StylusSignatureProfile","SignatureImitationDetector","SignatureDynamics","BehaviorChallenge","FingerDistinctiveness","FingerPopulationProfile" | ForEach-Object { "$d/$_.kt" }
kotlinc.bat $files "$b/Benchmark.kt" "$b/Comparison.kt" "$b/KeyboardStudy.kt" "$b/HandwritingStudy.kt" "$b/VerdictStudy.kt" "$b/FingerSequenceStudy.kt" "$b/DistinctivenessStudy.kt" "$b/EvidenceStudy.kt" "$b/FingerStudy.kt" -cp "$env:ANDROID_HOME/platforms/android-36/android.jar" -include-runtime -d "$stage/behavior.jar"
```

Provide `$baseline` and `$stage/behavior.jar` with the same study entry points. Set
`$ink` to the directory containing `Task2.zip`, `MOBISIG.ZIP` and `Bahri-English.csv`.
Set the remaining paths to the CMU CSV, KeyRecs fixed CSV, KeyRecs free timing cache
or original free input, and the SignEEG archive, respectively.

```powershell
$env:PYTHONPATH = "$ink/sigstat/py;$b"
python -B -m unittest test_behavior_gate test_verdicts test_keyboard_study test_keyboard_alternatives test_handwriting test_finger test_independent_ink
if ($LASTEXITCODE) { throw "Behavior study tests failed" }
python -B -u "$b/behavior_gate.py" $baseline "$stage/behavior.jar" $ink $cmu $fixed $free $signatures
if ($LASTEXITCODE) { throw "Replay failed or changed decisions" }
```

The default suite compares fixed CMU and KeyRecs, single, disjoint and shifted continuous
typing, Bahri touch typing, SVC Task 2 with and without additional pen axes, SignEEG and
MOBISIG. Use `--protocols` for a focused run. A subset cannot establish full equivalence.
The runner checks the builds' SHA-256 before and after replay, enrollment coverage, and
the ordered genuine, random and available imitation decisions per profile. The fixed
keyboard panel compares its selection mask and ordinary matches. The other protocols
also compare invalid trials and candidate verdicts. Preserve the pinned study ordering.
An equal overall FAR can hide an individual regression. A changed decision fails this
refactoring check even when aggregate rates improve. Verify bound-model vetoes separately
with the Android module's model and challenge unit tests.

## Paired motion experiment

```powershell
python -B -u "$b/motion_study.py" "$stage/behavior.jar" "$ink/MOBISIG.ZIP"
```

This separate experiment tests improvement. It returns 1 when the existing research
criterion fails, even after a successful replay. Passing requires at least 20% fewer
genuine errors, no lost genuine matches, no new random or imitation matches and
attack coverage per enrolled profile.

[MOBISIG](https://www.ms.sapientia.ro/~manyi/mobisig.html) supplies finger paths, contact
and simultaneous acceleration and angular velocity on a tablet. Use genuine captures
1–6 and 16–18 for motion calibration, 31–45 for evaluation and all 20 imitations per
writer. The contact control uses the existing finger study. The candidate may recover a
miss only when the first visit supports the contact, the imitation check allows it
and both motion sensors agree. Motion features use the 75th and 95th percentiles and
RMS of consecutive vector changes. Compare on a log scale against the enrollment
median and scaled median absolute deviation with a floor of 0.15. Require a mean
squared standardized distance of at most one for each sensor. Missing, stationary or
invalid motion cannot recover a miss. Keep these trials in the contact comparison.

In the local paired run, 81 of 83 profiles enrolled and 42 added the later contact
visit. Of 1,213 eligible genuine probes, 298 had usable motion paired with a model.
Contact alone missed 1,133 and adding motion missed 1,132. No new acceptance occurred
among 99,470 eligible other-writer attempts or 1,607 imitations. The one recovered
attempt falls short of the criterion. Keep the algorithm offline. These results cover
paired finger and motion data only. They provide no estimate for typing plus writing
or an unseen device population.
