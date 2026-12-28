# Behavior model pilot and Android study

The pilot results below predate hardware and stylus calibration. See the
[paired comparison](ACCURACY.md) for the same models with the revised matcher.

The release decision is **experimental, supplemental only**. Keep an accessible
primary authentication route. These candidates reject too many genuine attempts.
No weights or training data are part of the published provider.

## Reproduce the pilot

Follow [the public-data setup](README.md#reproduce) through compilation of
the benchmark JAR. Use a private working directory and the same PowerShell
variables. The additional environment below is for research only.

```
python -m venv "$dir/venv"
$py = "$dir/venv/Scripts/python.exe"
& $py -m pip install tensorflow==2.20.0 numpy==1.26.4
& $py -B "$m/benchmark/test_train.py"
foreach ($item in "meu.zip","cmu.csv","signatures.zip") {
    $dataset = if ($item -eq "signatures.zip") { "signeeg" } else { $item.Split('.')[0] }
    & $py -B "$m/benchmark/train.py" $jar $dataset "$dir/$item" "$dir/models"
    if ($LASTEXITCODE) { throw "Training failed for $item" }
}
```

Use only the pinned corpora. The internal `--training-pipe` sends derived
distances directly to the Python child-process reader. Keep those values private.
Do not redirect the pipe to disk or send it to analytics. Each run produces
one local model and a JSON file with the digest, threshold, conversion error,
zero-input reference, and aggregate counts. Discard failed runs. Respect the
original corpus terms before considering redistribution.

* Both typing models adapt the temporal and channel branches, Gaussian encoding,
  LSTM and attention ideas of [TypeFormer](https://arxiv.org/abs/2212.13075)
  to ten positions. This is a small reimplementation trained from scratch.
  It omits block recurrence and key identities. Each position has log dwell and
  inter-press deviations from the enrolled median plus their enrollment ranges.
* The stylus model uses eight features from shape, motion, duration and pen lifts.
  It trained on 273 genuine, 529 random and 85 targeted imitation pairs. Each
  training batch has 32 genuine, 16 random and 16 imitation rows.
* The JVM harness and Android use the same Kotlin feature extraction and
  enrollment checks. The split shuffles subject IDs using seed 57 and assigns
  four groups. Groups 0 and 1 train for 240 updates, group 2 calibrates and group
  3 evaluates. Known signers and targets stay in the same group. Signers outside
  the genuine roster are eligible only for testing. Calibrate random and
  imitation cutoffs separately and take the stricter threshold. The nominal 1%
  calibration constraint gives no guarantee on unseen trials.
* For SignEEG, reserve six attempts for enrollment for every writer. Keep three
  consistent captures, replacing incompatible unfinished attempts. This
  enrolled 64 of 70 writers, including 29 from the first three. Exclude all
  reserved attempts from testing. The pipeline skipped 43 unusable probes across
  the groups. Counts below refer only to usable pairs for enrolled targets.
  The [original fixed protocol](README.md#protocol-and-results) remains separate.

Accepted pairs in the held-out group from one run, using built-in LiteRT ops only.

| Source and trial | Trials | Deterministic | ML alone | Both |
| --- | ---: | ---: | ---: | ---: |
| MEU touch genuine | 672 | 404 | 131 | 123 |
| MEU touch random | 182 | 13 | 6 | 4 |
| CMU hardware genuine | 4200 | 171 | 545 | 56 |
| CMU hardware random | 132 | 6 | 2 | 1 |
| SignEEG stylus genuine | 141 | 14 | 18 | 3 |
| SignEEG stylus random | 240 | 0 | 0 | 0 |
| SignEEG stylus imitation | 43 | 0 | 0 | 0 |

The largest absolute Keras to LiteRT output difference was below 0.000001.
The corpora already informed development. This split cannot establish independent
Android accuracy. Zero accepted imitations out of 43 is insufficient to certify
a low error rate. There are no learned finger or jointly trained Combined models.

## Optional runtime

Default consumers keep `:biometric-custom-behavior` alone. For local experiments
use `implementation project(':biometric-custom-behavior-litert')` in the host,
package only trusted model assets and pin the SHA-256 and cutoff in the host.
Install once per process on a worker, before allowing enrollment or lookup.

```kotlin
import dev.skomlach.biometric.behavior.litert.BehaviorLiteRt
import dev.skomlach.biometric.compat.engine.internal.behavior.BehaviorChannel

fun installTouchModel(context: android.content.Context, digest: String, cutoff: Float) {
    BehaviorLiteRt.install(context, BehaviorChannel.TOUCH_KEYS, "meu.tflite", digest, cutoff)
}
```

Stop that enrollment flow if installation fails. The library cannot infer that
the host intended to require an unregistered model. The separate `BehaviorModels.install`
API accepts a trusted process-local scorer. Return a finite 0–1 probability
promptly. Do not log, persist, transmit or retain the input buffer.
The timing model only applies to ten-key samples. Match the actual input
channel. Never substitute a stylus model for finger input.

Legacy v3 account records retain deterministic verification, including after
installation. Enrollment without a matching model still writes v3. New v4 records
bind the measured source and all applicable registered channel names, digests
and exact float cutoffs. The v4 contract fixes the feature layout. A different
layout requires a new version. Verification first requires the deterministic
match, then every enrolled channel to pass. Hardware profiles with a model
use the same timing calibration as the training pipe. See the
[separate evaluation of practice effects](PRACTICE.md#profiles-with-a-model).
A changed set of channels, a missing
model or a different cutoff makes the record unavailable. Users can still remove
the record after primary authentication and enroll again. Do this before
downgrading a pilot host to a build that only reads v3. No remote switch, automatic
profile conversion or training on verification input is supported.

## Isolated Android study

Only build this test APK for a dedicated research device. It uses local test
signing and requires ADB. Supplying `behaviorLabModels` stages the six named
artifacts only. Omit that property for collection without the model probe.

```powershell
.\gradlew.bat :behavior-lab:assembleRelease -PbehaviorLab=true "-PbehaviorLabModels=$dir/models" --console=plain
$apk = "$m/benchmark/android/build/outputs/apk/release/behavior-lab-release.apk"
$pkg = "dev.skomlach.behavior.lab"
adb -s $serial install -t -r $apk
adb -s $serial shell am instrument -w "$pkg/$pkg.StudyProbe"
adb -s $serial shell am start -W -n "$pkg/.StudyActivity"
```

Choose the study device explicitly in `$serial`. Verify the installed base APK
digest against `Get-FileHash $apk`. The instrumentation requires all three
models. Check `step=done` and result code -1. It tests local synthetic records,
replay, withdrawal and zero-vector parity. Timing covers eight synchronous
Combined verifier calls including feature extraction and applicable vetoes.
Short-circuiting can skip the second model. This excludes prompt time and storage.
The instrumented process never reads the participant store.

Before a real study, agree on the purpose, retention deadline, operators,
withdrawal and independent evaluation protocol. Use only volunteers with
informed consent. A participant may decline any task. Keep the number assignment
separate from the device. Never use legal signatures, passwords or production
accounts. Use a dedicated device for each study group and control physical access.

1. Select the writer, reference number, session, trial kind and capture mode.
   Confirm consent separately for each trial. Use the practice word `biometrics`
   and an invented flourish. Cancel or leave the activity to discard unfinished input.
2. In session 1 enroll each input source separately. Collect up to six attempts
   for three consistent references. Check the reported source after each save.
   Use the built-in keys and a physical keyboard separately, finger and stylus
   separately, then each available typing and drawing combination.
3. Reserve later sessions for genuine, unrelated and consented imitation trials.
   Use distinct writers and targets for negative trials. Keep sessions on
   different days. Fix references and thresholds before testing. Track failures
   to enroll and discarded attempts separately. Never mix device or source cohorts.
4. The app stores at most 512 encrypted local records using the existing protected
   preferences. It displays deterministic accepted counts per target and source.
   Record aggregates only. There is no sample export or automatic upload.
   Withdraw by writer number to erase both authored and targeted records. The
   operator must erase remaining participants' records at the agreed study end.
5. Before changing release status, evaluate fresh independent cohorts, including
   per-source enrollment failures, false acceptance, false rejection, targeted
   imitation, replay, uncertainty by participant, device latency and memory.
   Exercise physical input, accessibility, cancellation and process restart.
   Freeze criteria before inspecting results. These steps require real sessions.
