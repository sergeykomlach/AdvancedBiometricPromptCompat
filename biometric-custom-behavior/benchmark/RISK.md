# Imitation detection and personal typing risk

These are two diagnostic signals for one authenticated owner. Do not
unlock, extend a session or block access based on either one. The
ordinary verifier, model vetoes, stored credentials, prompts and
existing signal values are unchanged. A higher recovery count below
describes a simulated policy. **The live verifier has the original
FRR and FAR.**

`LOW`, `UNCERTAIN` and `ELEVATED` are categorical deviations from
a reference, without a probability interpretation. Null means no
applicable observation. Preserve an independently accessible primary
route and the [existing consent and lifecycle contract](VERDICTS.md#contract-and-decision).
Use a fresh profile per account, device, tool and session. Read each
diagnostic before starting the next observation. Close on loss of
focus, change of owner/device or consent withdrawal. Do not log samples
or use attempts for enrollment.

For a signature, after `challenge.observe(sample, channel)` read
`challenge.imitationRisk`. The original `recoverySuggested` remains
the unfiltered dynamic suggestion. It never overrides the returned
verdict. The risk is absent on phrase challenges, bound models, invalid
input, replay and close. For keyboard monitoring read
`session.personalRisk` at the callback as described below.

## Comparison rules

Use paired **verification** attempts at a claimed profile, with the
[existing protocols](VERDICTS.md#protocol). Genuine errors count all
eligible genuine attempts without a match, including uncertainty.
Exclude failed acquisition on both sides and report it separately.
Compare random and practiced attacks separately for every enrolled
profile, even when there is no genuine probe of that length. Require
eligible negatives of each applicable kind. Also fail on **any**
newly accepted attack even if another false match disappeared for the
same owner, or on a lost genuine match. The existing target for a substantial
improvement is at least 20% fewer genuine misses relative to
baseline. No final comparison reached this target. Zero observed new
matches does not bound risk for unseen writers, sensors or attacks.

## Signature imitation

The detector draws on [Sae-Bae and Memon's analysis of speed and
direction distributions](https://arxiv.org/pdf/1808.03399#page=5).
It does not reproduce the paper or a commercial SDK. Compute a soft
8-direction × 5-log-speed histogram, plus one stationary bin. Weight by
contact time. Skip time ties and air displacement. Measure speed
relative to mean contact speed, with one octave between bins. At least
12 timed contact intervals and a nonzero path are necessary. Insufficient
timing evidence in any anchor precludes a low-risk verdict.

For each of the original three anchors, use the maximum of these
normalized differences. These are exploratory limits.

| Difference | Divisor |
|---|---:|
| Absolute log duration ratio | 0.10 |
| Absolute log contact path length ratio | 0.14 |
| Absolute log mean contact speed ratio | 0.10 |
| Absolute difference of contact fractions | 0.06 |
| Squared Hellinger distance of histograms | 0.05 |
| Half the L1 distance between eight successive fractions of elapsed time along the ink path | 0.08 |

The ordered measure captures hesitation even if swapping two sections
preserves the histogram. Pen lifts still consume time. Require all
three costs ≤ 1 for LOW. Two or more costs ≥ 2 produce ELEVATED.
Other outcomes are UNCERTAIN. Trusted later samples can inform the
existing dynamic matcher but cannot change the detector anchors.

The experimental rule retains each existing match and considers an
extra match only with both a dynamic suggestion and LOW. Thus a high
risk indication on an already accepted imitation cannot reduce the
existing FAR. Assess the detector separately from this rule.

### Development history

Testing on previously inspected public data informed the design.
On SVC 1 and 2 the old dynamic proposal would add 36 and 52
accepted imitations respectively. A two-anchor test with unordered
histograms let 1 and 4 through. Adding ordered rhythm left 0 and 1,
and retained 1 and 3 additional genuine matches. The remaining new
false match affected one Task 2 profile, including when later
enrollment was attempted. Requiring unanimous agreement removed
that regression but also lost those three proposed Task 2 gains.
On the PluColl word control, the ordered two-anchor rule recovered
26 attempts, with no new false match. The same rule failed on SVC,
so the stricter policy applies across datasets. All of these corpora informed development. A blind evaluation remains outstanding.

### Final paired signature results

The filter on proposed matches never added a random or practiced false match
in these rows and lost no baseline genuine match. Thus one column per
attack gives the same count before and after. SVC later reserves
S11–13 for both arms. 13 and 18 enrolled owners added a trusted batch
in Tasks 1 and 2 respectively. PluColl is a word control with one
profile per writer and prompt. It has no practiced imitations.

| Protocol | Enrolled | Genuine misses / trials | FRR | Random accepted | Practiced accepted | Owners improved | Invalid genuine/random/practiced |
|---|---:|---:|---:|---:|---:|---:|---:|
| svc2 | 26/40 | 205 → 205 / 256 | 80.08 → 80.08% | 0/10040 | 10/517 | 0 | 4/100/3 |
| svc2-pressure | 24/40 | 173 → 173 / 236 | 73.31 → 73.31% | 0/9268 | 3/477 | 0 | 4/92/3 |
| svc1 | 23/40 | 186 → 185 / 223 | 83.41 → 82.96% | 0/8586 | 8/439 | 1 | 7/384/21 |
| svc1-later | 23/40 | 129 → 127 / 157 | 82.17 → 80.89% | 0/5984 | 8/439 | 1 | 4/295/21 |
| svc2-later | 26/40 | 141 → 141 / 178 | 79.21 → 79.21% | 0/6998 | 10/517 | 0 | 4/100/3 |
| signeeg | 64/70 | 470 → 470 / 556 | 84.53 → 84.53% | 0/37268 | 0/899 | 0 | 0/1152/17 |
| plucoll | 566/720 | 448 → 444 / 746 | 60.05 → 59.52% | 56/16800 | — | 4 | 0/0/— |
| mobisig | 81/83 | 2353 → 2353 / 2427 | 96.95 → 96.95% | 0/199020 | 0/1607 | 0 | 3/240/13 |

### Detector alone

These are classifications of every screened probe. Count ELEVATED as
an alarm. An uncertain imitation supplies no positive evidence but
does not count as a detected imitation either.

| Protocol | Genuine low / uncertain / elevated | Genuine alarm rate | Practiced low / uncertain / elevated | Practiced alarm rate |
|---|---:|---:|---:|---:|
| svc2 | 3 / 163 / 90 | 35.2% | 0 / 77 / 440 | 85.1% |
| svc2-pressure | 3 / 155 / 78 | 33.1% | 0 / 71 / 406 | 85.1% |
| svc1 | 5 / 103 / 115 | 51.6% | 0 / 36 / 403 | 91.8% |
| svc1-later | 4 / 75 / 78 | 49.7% | 0 / 36 / 403 | 91.8% |
| svc2-later | 3 / 116 / 59 | 33.1% | 0 / 77 / 440 | 85.1% |
| signeeg | 7 / 359 / 190 | 34.2% | 0 / 44 / 855 | 95.1% |
| plucoll | 12 / 495 / 239 | 32.0% | — | — |
| mobisig | 4 / 598 / 1825 | 75.2% | 0 / 56 / 1551 | 96.5% |

Of the 88 additional practiced matches proposed on SVC 1 and 2,
65 were elevated and 23 uncertain. None was low. Of the 18 practiced
matches already accepted by the baseline, nine were elevated and
nine uncertain. The large genuine alarm rates preclude using the
detector to veto ordinary matches or label an individual a forger.
One random MOBISIG sample received LOW but failed the dynamic check.

### Does measured pen pressure help?

The default SVC adapter omits pressure to preserve the historical
protocol. In the extra Task 2 run the [seventh column of the original
records](https://cse.hkust.edu.hk/svc2004/instructions.pdf#page=1)
reaches the existing pressure-aware matchers. Normalize by 1,023,
the maximum observed pen-down value. Do not infer pressure for Task 1.
The new imitation detector uses motion independently of pressure.
The [SVC data](https://cse.hkust.edu.hk/svc2004/download.html) are
for noncommercial research. No recordings or fitted templates ship.

Only 24 of 40 writers enrolled with pressure, compared with 26 without.
Pair on the same 24 owners, same actor, kind and capture position and
require eligible input in both arms. Enabling pressure produced these
same changes for the legacy rule and the guarded experiment.

| Error | Without pressure | With pressure |
|---|---:|---:|
| False rejection | 185/236 (78.39%) | 173/236 (73.31%) |
| Random false acceptance | 0/9,268 | 0/9,268 |
| Practiced false acceptance | 10/477 (2.10%) | 3/477 (0.63%) |

Ten owners had fewer genuine misses. No owner had a higher **count**
of accepted imitations. However, 11 previously successful genuine
attempts were lost and two previously rejected imitations succeeded.
This fails the stronger trial-level rule. Keep the capture switch
limited to the offline study. No Android pressure setting changed.

## Continuous physical keyboard

`ContinuousTypingSession.personalRisk` is a nullable `BehaviorRiskLevel`.
Read it on the main thread at CONSISTENT or RECHECK on the original
monitor. The sequential monitor, startup, enrollment, a partial group
after a new 50-key block, and a closed session have no assessment.
No key label, character or raw timing record is added to the profile.

Adapt the scaled Manhattan detector in
[Killourhy and Maxion, section 5.5](https://www.cs.cmu.edu/~keystroke/KillourhyMaxion09.pdf#page=5)
to the 18 existing [whitened moment differences](CONTINUOUS.md).
The original study used fixed passwords. Here each observation is a
50-key free-text window. Use only the twelve trusted windows to compute
the per-coordinate mean absolute deviation from the owner's mean.
Divide each deviation by the mean deviation, clamp to [0.5, 2], then
use 2 / (1 + ratio) and normalize the weights to mean one. Zero
overall deviation gives uniform weights. Dispose of the twelve
individual feature vectors. Enrollment never learns from checks.

Every 300 keys compute the existing squared distance D. At D ≥ 8 report
ELEVATED. Otherwise a weighted sum of absolute residuals below 6.25
gives LOW. If borderline, test the mean of the current and immediately
previous check under both limits. Otherwise report UNCERTAIN. A large
current deviation cannot be averaged away. The previous check alone
cannot trigger LOW. Each new assessment replaces the old one.

The score limit was chosen on 49 KeyRecs development writers before
running the 50 held writers. Across contiguous spans of one to four
checks, the smallest other-writer cost with 4 ≤ D < 8 was 6.98807.
We took 90% rounded down to a quarter. The minimum including D < 4
was 6.56630. In the initial four-check experiment the 50 held writers
included one newly accepted stranger at a cost of 6.22909. The same
regression appeared with shifted starts. The two-check bound and
current-window guard were selected **after** this observation. The
resulting estimates are exploratory and need fresh validation.

### Paired results

One attempt contains up to one (single), two (pool) or four (long)
complete 300-key checks. Keep shorter tails. Shifted starts advance
one check instead of an entire attempt. The final algorithm uses at
most two adjacent checks even inside a long attempt. Reset history
between attempts, actors and profiles. The baseline recognizes any
ordinary D < 4 check in this budget. The candidate additionally counts
any LOW in the same budget. The control uses equal weights in the same
calculation. It isolates the gain from personalization. Counts below
use the same probes on both sides. No row gained a false match for any
owner or lost a genuine match. Do not add overlapping trials or tasks.

| Corpus | Budget | Genuine misses / trials | FRR | Other matches / trials | Owners improved | Additional genuine matches with equal / personal weights |
|---|---|---:|---:|---:|---:|---:|
| KeyRecs | single | 387 → 387 / 408 | 94.85 → 94.85% | 0 → 0 / 19992 | 0 | 0 / 0 |
| LASER-Free | single | 122 → 119 / 127 | 96.06 → 93.70% | 0 → 0 / 2413 | 2 | 1 / 3 |
| LASER-Trans | single | 90 → 89 / 93 | 96.77 → 95.70% | 1 → 1 / 1767 | 1 | 1 / 1 |
| MIT-CSXPD | single | 53 → 53 / 64 | 82.81 → 82.81% | 0 → 0 / 2564 | 0 | 0 / 0 |
| Tappy | single | 54 → 54 / 54 | 100.00 → 100.00% | 0 → 0 / 2962 | 0 | 0 / 0 |
| KeyRecs | pool-disjoint | 198 → 190 / 217 | 91.24 → 87.56% | 0 → 0 / 10633 | 8 | 6 / 8 |
| LASER-Free | pool-disjoint | 64 → 57 / 68 | 94.12 → 83.82% | 0 → 0 / 1292 | 5 | 4 / 7 |
| LASER-Trans | pool-disjoint | 48 → 44 / 50 | 96.00 → 88.00% | 1 → 1 / 950 | 4 | 4 / 4 |
| MIT-CSXPD | pool-disjoint | 26 → 26 / 36 | 72.22 → 72.22% | 0 → 0 / 1464 | 0 | 0 / 0 |
| Tappy | pool-disjoint | 34 → 33 / 34 | 100.00 → 97.06% | 0 → 0 / 1967 | 1 | 1 / 1 |
| KeyRecs | pool-shifted | 370 → 355 / 408 | 90.69 → 87.01% | 0 → 0 / 19992 | 10 | 11 / 15 |
| LASER-Free | pool-shifted | 120 → 109 / 127 | 94.49 → 85.83% | 0 → 0 / 2413 | 6 | 7 / 11 |
| LASER-Trans | pool-shifted | 88 → 80 / 93 | 94.62 → 86.02% | 2 → 2 / 1767 | 6 | 7 / 8 |
| MIT-CSXPD | pool-shifted | 47 → 47 / 64 | 73.44 → 73.44% | 0 → 0 / 2564 | 0 | 0 / 0 |
| Tappy | pool-shifted | 54 → 53 / 54 | 100.00 → 98.15% | 0 → 0 / 2962 | 1 | 1 / 1 |
| KeyRecs | long-disjoint | 100 → 95 / 119 | 84.03 → 79.83% | 0 → 0 / 5831 | 5 | 3 / 5 |
| LASER-Free | long-disjoint | 36 → 31 / 40 | 90.00 → 77.50% | 0 → 0 / 760 | 4 | 5 / 5 |
| LASER-Trans | long-disjoint | 28 → 25 / 30 | 93.33 → 83.33% | 1 → 1 / 570 | 3 | 3 / 3 |
| MIT-CSXPD | long-disjoint | 12 → 12 / 19 | 63.16 → 63.16% | 0 → 0 / 857 | 0 | 0 / 0 |
| Tappy | long-disjoint | 27 → 26 / 27 | 100.00 → 96.30% | 0 → 0 / 1626 | 1 | 1 / 1 |
| KeyRecs | long-shifted | 348 → 324 / 408 | 85.29 → 79.41% | 0 → 0 / 19992 | 9 | 17 / 24 |
| LASER-Free | long-shifted | 118 → 102 / 127 | 92.91 → 80.31% | 0 → 0 / 2413 | 6 | 14 / 16 |
| LASER-Trans | long-shifted | 86 → 74 / 93 | 92.47 → 79.57% | 4 → 4 / 1767 | 4 | 9 / 12 |
| MIT-CSXPD | long-shifted | 44 → 44 / 64 | 68.75 → 68.75% | 0 → 0 / 2564 | 0 | 0 / 0 |
| Tappy | long-shifted | 54 → 53 / 54 | 100.00 → 98.15% | 0 → 0 / 2962 | 1 | 1 / 1 |

On KeyRecs at 600 keys the new comparison recovered 8 attempts,
including a net 2 beyond equal weights. The earlier [pooled distance
experiment](VERDICTS.md#candidate-results) recovered 13 on these same
attempts. Its 1,200-key result was also better (11 versus 5). The
personal score has no demonstrated advantage over every previous
candidate. No final row met the 20% target.

[KeyRecs](https://zenodo.org/records/7886743) enrolled 50/50,
[CMU LASER](https://www.cs.cmu.edu/~keystroke/laser-2012/) 20/20 in
both tasks, [MIT-CSXPD](https://physionet.org/content/nqmitcsxpd/1.0.0/)
12/85 and [Tappy](https://physionet.org/content/tappy/1.0.0/) 29/126.
The latter denominators include people with only one usable visit.
See the [source adapters](STABILITY.md#reproduce) for visit definitions.
Use first-visit enrollment and second-visit checks. Keep other-writer
probes from participants unable to enroll. After adapter screening,
Kotlin excluded 590, 11, 3, 1,301 and 4,938 windows respectively.
The offline study concatenates surviving windows. A live invalid block
ends observation. This comparison measures the algorithm under that
screening protocol, without device authentication or a replay of UI events.

## Reproduce and verify

Use the [decision study inputs](VERDICTS.md#reproduce), JBR 21,
Android SDK 36, Kotlin CLI, Python 3.11 and NumPy. Never put recordings in
source control. These were the local paths. The two Python suites and
the targeted debug tests ran from the checkout root.

```powershell
$m="biometric-custom-behavior"
$b="$m/benchmark"
$ink="$m/build/ink-study"
$p="java/dev/skomlach/biometric/compat/engine/internal/behavior"
$d="$m/src/main/$p"
$t="$m/src/test/$p"
$qa="build/local-qa"
$data="$qa/behavior-8d604179"
$four="$qa/behavior-four-8d604179"
$env:JAVA_HOME="$HOME/.jdks/jbr-21.0.11"
$env:Path="$env:JAVA_HOME/bin;$env:Path"
$env:PYTHONPATH="$ink/sigstat/py"
python -B "$b/test_independent_ink.py"
python -B "$b/test_verdicts.py"
.\gradlew.bat :biometric-custom-behavior:testDebugUnitTest --tests "*BehaviorVerdictTest" --tests "*BehaviorModelTest" --tests "*BehaviorMonitorModeTest" --tests "*ContinuousTypingProfileTest" --tests "*SequentialTypingTest" --console=plain --offline --max-workers=2
.\gradlew.bat :biometric-custom-behavior:testDebugUnitTest --tests "*BehaviorVerdictTest" --tests "*BehaviorMonitorModeTest" --tests "*ContinuousTypingProfileTest" --console=plain --offline --max-workers=2
.\gradlew.bat :biometric-custom-behavior:testDebugUnitTest --tests "*BehaviorVerdictTest" --console=plain --offline --max-workers=2
```

The first build used `risk.jar` for the unordered histogram and unrestricted
averages. The second used `risk-paired.jar` for ordered rhythm, majority
support and the final keyboard rule. The last build below uses unanimous
support, adds the pressure experiment and keeps the keyboard rule.
The first two builds used the same source selection at the respective
stages. Earlier ink results document development observations.
Rebuilding the current sources reproduces the final algorithm.
The original weighted pooling control remains available with `--wide`.

```powershell
$files = "BehaviorMode","BehaviorModels","BehaviorSample","BehaviorMatcher","ExtendedEnrollment","HardwarePractice","RelativeRhythm","BehaviorReplayPolicy","BehaviorScorer","BehaviorSignatureMatcher","SignatureMotion","HandwritingProfile","PenTurns","FixedWordMotion","ContinuousTypingProfile","BehaviorVerdict","SignatureImitationDetector","SignatureDynamics","BehaviorChallenge" | ForEach-Object { "$d/$_.kt" }
kotlinc.bat $files "$b/Benchmark.kt" "$b/Comparison.kt" "$b/KeyboardStudy.kt" "$b/HandwritingStudy.kt" "$b/VerdictStudy.kt" -cp "$env:ANDROID_HOME/platforms/android-36/android.jar" -include-runtime -d "$ink/risk-consensus.jar"
if ($LASTEXITCODE) {exit $LASTEXITCODE}
python -B -u "$b/verdicts.py" $ink $data "$four/fixed-text.csv" "$qa/behavior-continuous-8d604179/timing-only.npz" --jar "$ink/risk-consensus.jar" --risk --only svc2 svc2-pressure svc1 svc1-later svc2-later signeeg plucoll mobisig
python -B -u "$b/verdicts.py" $ink $data "$four/fixed-text.csv" "$qa/behavior-continuous-8d604179/timing-only.npz" --jar "$ink/risk-paired.jar" --risk --only single pool-disjoint pool-shifted long-disjoint long-shifted
python -B -u "$b/verdicts.py" $ink $data "$four/fixed-text.csv" "$qa/behavior-continuous-8d604179/timing-only.npz" --jar "$ink/risk-consensus.jar" --risk --only dev-long-shifted long-disjoint long-shifted --wide
```

Use `risk-consensus.jar` in place of `risk-paired.jar` for a new checkout.
A complete verdict run returns 1 when any row misses the accuracy gate.
The initial wide run used the first build with `--risk --only dev-long-shifted
single pool-disjoint pool-shifted long-disjoint long-shifted`. The JVM
did not yet need the separate `--wide` switch. The two exploratory ink
runs used `--risk --only svc1 svc2 svc1-later svc2-later signeeg plucoll mobisig`.

For the additional public keyboard studies the following PowerShell
command reads the archives into memory and uses existing digest-checked
parsers. The initial run used `risk.jar` and included `"single"` first in
the list, followed by the same four budgets. The 300-key path was
unchanged in the second build. Read each printed verdict separately.
The outer wrapper exits normally after all reports.

```powershell
$env:PYTHONPATH="$ink/sigstat/py;$b"; @'
import subprocess, io
from pathlib import Path
from verdicts import evaluate
from multisession_typing import read_laser, visits
from sequential_typing import mit_rows, tappy_rows
def fetch(url,size):
 return io.BytesIO(subprocess.check_output(["curl.exe","--proto","=https","--proto-redir","=https","-fsSL","--max-time","180","--max-filesize",str(size),url]))
def trial(dataset, rows):
 rows=list(rows)
 for tag in ["pool-disjoint","pool-shifted","long-disjoint","long-shifted"]:
  print(dataset,tag,flush=True)
  evaluate(Path("biometric-custom-behavior/build/ink-study/risk-paired.jar"),tag,None,risk=True,rows=rows)
laser=read_laser(fetch("https://www.cs.cmu.edu/~keystroke/laser-2012/DSL-Free-vs-Transcribed.zip",2422995))
for task in ("Free","Trans"):
 trial("LASER-"+task,visits(laser,task))
for name,path,parse,size in (
 ("MIT-CSXPD","nqmitcsxpd/1.0.0/neuroQWERTY.zip",mit_rows,2173208),
 ("Tappy","tappy/1.0.0/Archived-Data.zip",tappy_rows,89176394)):
 trial(name,parse(fetch("https://physionet.org/files/"+path,size)))
'@ | python -B -u -
```

The paired pressure ablation uses the same deterministic trial order
including placeholders for invalid inputs. It retains the intersection
of enrolled profiles, then the intersection of valid trials. Only
counts enter this comparison. It does not compute a score curve.

```powershell
$env:PYTHONPATH="$ink/sigstat/py;$b"; @'
from verdicts import signatures, write_capture, Comparison
from pathlib import Path
import subprocess,io
root=Path("biometric-custom-behavior/build/ink-study")
def read(force):
 buf=io.StringIO()
 for capture in signatures(root/"Task2.zip",False,pressure=force):
  write_capture(buf,*capture)
 print("end",file=buf)
 jvm=["java","-Xmx1g","-cp",str(root/"risk-consensus.jar"),"dev.skomlach.biometric.compat.engine.internal.behavior.VerdictStudyKt","ink","risk"]
 out=subprocess.run(jvm,input=buf.getvalue(),text=True,stdout=subprocess.PIPE,check=True,timeout=1800).stdout.splitlines()
 assert out.pop()=="end"
 groups={}
 for line in out:
  if line.startswith("enrolled "):
   key=line.split()[1]
   assert key not in groups
   groups[key]=[]
  elif not line.startswith("skip "):
   owner,kind,old,verdict,*extras=line.split()
   assert owner==key and kind in "gri" and verdict in "XRUM"
   groups[key].append((kind,verdict!="X",old=="1",old=="1" or verdict=="M" and extras[2]=="LOW"))
 return groups
a,b=read(False),read(True)
common=set(a)&set(b)
print("profiles original / pressure / common",len(a),len(b),len(common))
for i in [2,3]:
 c=Comparison(require_imitations=True)
 for owner in common:
  for left,right in zip(a[owner],b[owner],strict=True):
   assert left[0]==right[0]
   if not left[1] or not right[1]: continue
   c.add(owner,left[0],left[i],"M" if right[i] else "R",0.,0.)
 print("old" if i==2 else "guarded")
 c.report(common,scores=False)
'@ | python -B -u -
```

### Local review

43 distinct JVM tests passed across the focused runs, including Robolectric
input ownership and teardown. Both Python suites passed (22 tests).
No device, release, R8, accessibility service or real model inference
was exercised. Synthetic veto and close-during-classification tests
cover the model-bound path separately. Raw trials and code review stayed local.
Only public articles and benchmark files were fetched.

Android security checklist 2026-10-28 for the changed files below,
plus the module README. No unresolved implementation blocker for
diagnostic use was found. The error rates still block authorization.

- AS-08 PASS, source and focused tests. Legacy score, replay checks,
  three-way decision, Combined and bound vetoes stay authoritative.
- AS-14 PASS, source. No additional permission, text capture or listener.
  Existing host consent, non-secret input and surface ownership still apply.
- AS-17 PASS, source. No new Android logging. The local pipe contains
  anonymous trial labels and scores. Only aggregates reach the report.
- AS-18 PASS, source and focused tests. Screened strokes, finite timing
  vectors, optional Task 2 pressure, pinned archives and per-probe checks.
- AS-20 PASS, source and focused tests. Bounded enrollment, one previous
  check, immutable original signature anchors, focus loss, replay and close.
- AS-01–07, AS-09–13, AS-15–16 and AS-19 OUT_OF_SCOPE. No build, key,
  persistence, transport, IPC, screen, backup, anti-tamper, WebView,
  dependency, server authorization or external entry changes.
- Accessibility review covered the same focused field and unchanged
  event dispatch. Preserve an accessible primary alternative. No prompt,
  focus behavior or gesture was added. TalkBack and device behavior remain
  unverified.

Scoped whitespace checks included the untracked benchmark and source files.

```powershell
git diff --check -- "$m/README.md"
if ($LASTEXITCODE) { exit $LASTEXITCODE }
foreach ($file in "$d/BehaviorChallenge.kt","$d/SignatureImitationDetector.kt","$d/ContinuousTypingProfile.kt","$d/BehaviorMonitorMode.kt","$t/BehaviorVerdictTest.kt","$t/BehaviorMonitorModeTest.kt","$t/ContinuousTypingProfileTest.kt","$b/VerdictStudy.kt","$b/verdicts.py","$b/test_verdicts.py","$b/independent_ink.py","$b/test_independent_ink.py","$b/VERDICTS.md","$b/RISK.md") {
    if (!(Test-Path -LiteralPath $file)) { throw "Missing file $file" }
    $issues = git diff --no-index --check -- /dev/null $file
    if ($issues -or $LASTEXITCODE -gt 1) { throw "$file $issues" }
}
Write-Output "Scoped diff OK"
exit 0
```
