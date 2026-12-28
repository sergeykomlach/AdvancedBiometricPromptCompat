# Local handwriting study

This measures **1:1 verification** of an enrolled owner. It does not identify an
unknown writer, read characters or verify that somebody understood a prompt.
The Android provider, stored profiles and optional model veto are unchanged.
Neither new signal grants access. Use an accessible primary route.

See the [comparison with open implementations and next experiments](HANDWRITING-PARITY.md)
for the separate pen-direction experiment. The tables here describe the original two-argument API.

## Evidence and limits

The initial continuous rule accepted 60/124 genuine 12-word windows,
up from 18/124, and introduced a random match (1/2,852). It was discarded.
Requiring a second independent window for a borderline result changes the
trial unit. Only compare counts **within** the same row below.

| Corpus and trial | Enrolled | Genuine matches before → after | Random matches before → after | Targeted before → after | Improved profiles |
| --- | ---: | ---: | ---: | ---: | ---: |
| PluColl, fixed | 201/240 | 100 → 102 / 265 | 33 → 33 / 5,966 | unavailable | 2 |
| PluColl, reserved fixed | 177/240 | 96 → 98 / 232 | 10 → 10 / 5,255 | unavailable | 2 |
| PluColl, two windows | 24/24 | 14 → 25 / 62 | 0 → 0 / 1,426 | unavailable | 7 |
| PluColl, reserved windows | 24/24 | 10 → 13 / 31 | 0 → 0 / 713 | unavailable | 3 |
| SignEEG, stylus | 64/70 | 86 → 100 / 556 | 0 → 0 / 37,268 | 0 → 0 / 899 | 10 |
| MOBISIG, finger | 81/83 | 74 → 74 / 2,427 | 0 → 0 / 199,020 | 0 → 0 / 1,607 | 0 |

No enrolled profile had more genuine rejections, random matches or targeted
matches in the final comparisons. Combining trials from the two prompt
lists, fixed FRR moved from 60.56% to 59.76% with 43/11,221 random
matches both times. Continuous FRR moved from 74.19% to 59.14% with
0/2,139 random matches. The same 24 continuous profiles appear in both rows.
Do not sum their improved-profile counts.

Excluded before matching (genuine / random / targeted) were 0 / 1,152 / 17
for SignEEG and 3 / 240 / 13 for MOBISIG. No PluColl trials were excluded
once enrolled. Zero observations are not a guarantee. The finger result is
especially poor despite no observed false accepts.

Both PluColl lists ran on the final build. SignEEG ran before the final
pressure guard. All 2,027 distinct input traces have varying float pressure,
so the same two votes apply. MOBISIG ran before the continuous confirmation,
timed-ink and stylus changes. All 4,648 selected finger captures have timed
ink and monotone stroke IDs. The finger branch uses only the existing matcher.

## Protocol

- [PluColl](https://doi.org/10.5281/zenodo.7894283), UNIPEN/NICI/HP,
  CC BY 4.0, `plucoll-2001.tgz`. This is the independent pen corpus here.
  Read original UNIPEN word boundaries at 100 Hz and divide coordinates by
  ten (5 units/mm). Preserve elapsed pen-up samples without joining strokes.
  Keep both OK and BAD annotations for the selected prompts. Exclude incomplete
  sets and test.dat. Require complete sets 1–3 and at least one complete set
  5 or 6 dated strictly later than all three references. This leaves 24 writers.
  Data collection days need not be equally spaced. There is no pressure channel.
- Fixed text uses ten words at indices 0, 21, …, 189 of the sorted vocabulary.
  Each (writer, word) is a distinct profile. Compare only other writers of
  the **same** word, including writers whose enrollment failed. The host
  supplies boundaries and prompt identity. Report enrollment failures separately.
- Continuous evidence excludes all ten fixed words. From the remaining sorted
  list take disjoint slices 0–11, 12–23, 24–35 in sets 1–3 respectively.
  In sets 5 and 6 use positions 36–83 and 84–131 respectively. No word
  from the enrollment prompt list is reused. There are two trials of 24
  words per available later set. Compare the same two windows in each trial.
  The strict baseline accepts if either window agrees with all three reference
  windows. The candidate also accepts two consecutive, independently
  supported windows. Both have the same retry budget. This is a new
  experimental baseline, not a previously shipped continuous matcher.
  Isolated words do not cover segmentation of connected prose.
- `--holdout` retains the same continuous enrollment and uses two new
  windows per available later set from positions 132–155 and 156–179.
  Fixed prompts use positions 180, 182, …, 198 of that same remaining
  list. These prompts are disjoint from all original prompts. The writers
  are the same. With two supporting references and no pressure measurement,
  random matches on these new fixed words rose from 10 to 12 across 5,255
  comparisons, affecting two profiles. The stricter pressure rule followed
  this observation. Treat these fixed words as development data from now on.
- [SignEEG v1.0](https://doi.org/10.5281/zenodo.8332198), Mishra et al.,
  CC BY 4.0. Use [the existing deduplicating adapter](evaluate.py).
  Reserve six genuine attempts. Use the first consistent set of three
  from the existing rolling enrollment. Score remaining genuine traces,
  other writers' held-out traces and targeted imitations separately.
- [MOBISIG](https://doi.org/10.1155/2018/3127042) is a finger pseudosignature
  corpus. Reserve six attempts in session one, exclude the remainder of
  that session, and score genuine samples 16–45 and all 20 imitations per
  owner. As in the earlier local finger study, infer lifts from gaps over
  100 ms. This is a proxy for missing Android contact events. Additional
  stylus corroboration is disabled for finger input.
- Both signature datasets were seen during earlier matcher development.
  Results are regression checks. They cannot establish out-of-sample FAR.
  [PDA Collected Signatures](https://doi.org/10.17632/cw56k4nt9p.1) could
  not be retrieved (HTTP 403). [iSignDB](https://doi.org/10.17632/n978dpgcgn.1)
  and [SCUT-MMSIG](https://github.com/SCUT-BIP-Lab/SCUT-MMSIG) require agreements.
  The sampled [all3DSignDB](https://doi.org/10.5281/zenodo.20394514) files
  have x,y,z only. No timing was invented for them.

The fixed baseline is the current Kotlin signature profile matcher.
Both methods receive the same three distinct references. The candidate can
corroborate a rejected stylus sample only when at least two references each
support shape, lift count, duration, time-aligned motion and style together.
With missing or constant pressure on any input all three must support it.
Style uses log speed, vertical travel, slant, change of direction, contact time
fraction, height, path length relative to width and available pressure.
Its scales assume comparable input hardware and coordinates.

The harness checks changes per enrolled profile before pooling. It fails
on any increase in random accepts, targeted accepts or genuine rejections,
or loss of an existing fixed enrollment. It counts unusable probes separately.
It never exports text, paths, scores or owner IDs. Empirical counts exclude
failures of Android capture, consent, liveness and lockout.

## Reproduce

Use Python 3.11+, Kotlin CLI and Android SDK 36. As in the [existing
benchmark](README.md), keep original public archives outside source control.
Set `BEHAVIOR_DATA` to their directory. The archive reader verifies the
exact archive hashes for PluColl and MOBISIG and the signature entries
for SignEEG. No network access, deserialization of models or archive extraction
is needed by the benchmark.

```powershell
$m = "biometric-custom-behavior"
$b = "$m/benchmark"
$d = "$m/src/main/java/dev/skomlach/biometric/compat/engine/internal/behavior"
$jar = "$m/build/ink-study/checked.jar"
New-Item -ItemType Directory -Force -Path (Split-Path $jar) | Out-Null
$files = "BehaviorMode","BehaviorModels","BehaviorSample","BehaviorMatcher","ExtendedEnrollment","HardwarePractice","RelativeRhythm","BehaviorReplayPolicy","BehaviorScorer","BehaviorSignatureMatcher","SignatureMotion","HandwritingProfile","PenTurns","FixedWordMotion" | ForEach-Object { "$d/$_.kt" }
kotlinc.bat $files "$b/Benchmark.kt" "$b/Comparison.kt" "$b/KeyboardStudy.kt" "$b/HandwritingStudy.kt" "$b/HandwritingParity.kt" "$b/FixedWordStudy.kt" -cp "$env:ANDROID_HOME/platforms/android-36/android.jar" -include-runtime -d $jar
if ($LASTEXITCODE) { throw "Compilation failed" }
python -B "$b/test_handwriting.py"
if ($LASTEXITCODE) { throw "Adapter tests failed" }
foreach ($item in "plucoll","signeeg","mobisig") {
    $archive = @{plucoll="plucoll-2001.tgz"; signeeg="signatures.zip"; mobisig="MOBISIG.ZIP"}[$item]
    python -B "$b/handwriting.py" $jar $item "$env:BEHAVIOR_DATA/$archive"
    if ($LASTEXITCODE) { throw "Paired comparison failed for $item" }
}
python -B "$b/handwriting.py" $jar plucoll "$env:BEHAVIOR_DATA/plucoll-2001.tgz" --holdout
if ($LASTEXITCODE) { throw "Reserved prompt comparison failed" }
.\gradlew.bat :biometric-custom-behavior:testDebugUnitTest --tests "*HandwritingProfileTest" --tests "*MultiStrokeSignatureTest" --console=plain --offline
```
