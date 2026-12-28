# Independent multi-session replay without ML

The [statistical profile follow-up](STATISTICAL.md) keeps short runs
inside a block and compares several local typing tempos.

The union of the two existing monitors recovered **one genuine free-text
probe**. No writer gained a false acceptance in either task. Transcription
retained the original false acceptance. Adaptive block selection recovered
no additional attempts. These results do not support changing Android
authentication, the risk signal or the timeout.

## Source and isolation

Kevin S. Killourhy and Roy A. Maxion, [Free vs. Transcribed Text for
Keystroke-Dynamics Evaluations](https://www.cs.cmu.edu/~keystroke/laser-2012/)
(LASER 2012). This distinct study of continuous input was held out of the
prior KeyRecs, MIT-CSXPD, Tappy and Aalto experiments. It is separate from
the CMU fixed-password benchmark. No identity linkage across datasets was
attempted. Session indices establish separate tasks, not a guaranteed
number of days between visits.

We checked header, counts, index alignment and task structure before
freezing the comparison. No model or fitted threshold uses LASER. The
public archive contains key labels. The reader checks the archive digest
before opening any member and verifies both digraph endpoints in memory.
It never runs archive code, extracts members to disk, concatenates text
or writes raw records. Treat even derived timings and pipes as sensitive.

* Pair the lower and higher session index **within each task** for each
  of 20 writers. All 80 sessions have 8 screens. Reconstruct press times
  from 158,433 down-down intervals and releases from 158,513 holds.
  Reset time at each screen. Discard the transition to the next screen
  and incomplete 50-key tails. There are 1,665 free and 1,190 transcribed
  blocks. The original, more permissive quality diagnostic is separate.
* Keep the actual Kotlin 30-second matcher. Use its first 12 eligible
  blocks from the first session and disjoint groups of six from the
  second. Compare every probe with every owner in that protocol.
  `usable` skips failed blocks. `uninterrupted` stops at the first
  failed full block in each session. Both are conditional on recorded
  blocks. Neither reconstructs real focus, device transitions or elapsed
  time between screens. Do not pool the overlapping protocols.
* `union` keeps every original match and adds sequential matches using
  the first six enrollment blocks. The short path still reserves the
  full 600-key region. Every probe has 300 new presses. The Kotlin
  driver checks actual signals and the Python reader reconciles each
  original decision and both controls' per-owner counts.
* For `fixed` and `adaptive` split at idle time **at least** the limit
  since the latest release, including overlaps within the block. Use
  1,500 ms for fixed. Use six times the median within-block down-down
  interval across the claimed profile's 12 reference blocks, bounded to
  750–2,500 ms, for adaptive. Freeze it before the probe. Keep the first
  six whole enrollment blocks with no internal split in chronological
  order. No joining partial runs, shrinking gaps or adding extra keys.
* Replay the selected six blocks first for the sequential monitor. Append
  the other six reference blocks for the original order-independent mean.
  Check that all original decisions, probe indices and ownership masks
  are unchanged. Allow a new sequential match only if enrollment has
  enough whole blocks and at least three of the six probe blocks also
  have no internal split. The matcher always sees the complete probe.
  Missing support cannot remove a trial or override an original match.
  `confirmed` requires both the union and the adaptive decision.
* Require fewer false rejections with **no increase in false acceptances
  for any owner** on identical probes. A tie in FRR fails the improvement
  criterion. Zero observed increases cannot guarantee future FAR.

## Paired results

G and I are genuine and other-writer trial counts. Each cell gives false
rejections / false acceptances. All five candidate columns had zero
owners with increased FAR in these four comparisons.

| Task | Windows | Owners | G | I | Original | Sequential | Union | Fixed | Adaptive | Confirmed |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Free | usable | 20 | 127 | 2,413 | 122/0 | 126/0 | **121/0** | 122/0 | 122/0 | 122/0 |
| Free | uninterrupted | 18 | 105 | 1,785 | 100/0 | 104/0 | **99/0** | 100/0 | 100/0 | 100/0 |
| Transcribed | usable | 20 | 93 | 1,767 | 90/1 | 93/0 | 90/1 | 90/1 | 90/1 | 90/1 |
| Transcribed | uninterrupted | 19 | 84 | 1,512 | 82/1 | 84/0 | 82/1 | 82/1 | 82/1 | 82/1 |

Only the free-text union passed. Its FRR changed from 96.06% to 95.28%
on usable blocks and from 95.24% to 94.29% on the uninterrupted subset.
One profile improved in each comparison. On usable transcription the
sequential monitor rejected all 93 genuine probes. A union could neither
recover a genuine match nor veto the existing false acceptance.

## Segmentation and acquisition

Eligible G and I count opportunities for the extra sequential decision.
All other trials keep their original result and remain in the denominator.

| Task, usable windows | Rule | References with 6 clean blocks | References changed | Eligible G | Eligible I |
| --- | --- | ---: | ---: | ---: | ---: |
| Free | Fixed | 9/20 | 6 | 53/127 | 667/2,413 |
| Free | Adaptive | 1/20 | 0 | 6/127 | 28/2,413 |
| Transcribed | Fixed | 19/20 | 7 | 86/93 | 1,624/1,767 |
| Transcribed | Adaptive | 19/20 | 12 | 86/93 | 1,437/1,767 |

The adaptive rule excluded 19 free-text references from the short path.
The one remaining reference already used the selected six blocks.
Transcription had materially better coverage but reselection produced
no additional genuine matches. The synthetic replay also shows that
reselection can increase an owner's FAR even when it reduces FRR.

The acquisition diagnostic uses the first 12 full enrollment blocks.
Compare the original deadline against the 60 s quality mask with less
than 30 s active time and no individual idle gap of 30 s or more.
Use the [previous active-time rule](AALTO.md#acquisition-diagnostic)
with either fixed pauses or a limit derived from earlier enrollment
blocks only (1,500 ms for the first). Eligible free-text prefixes rose
from 19/20 to 20/20 with both rules. Transcription stayed at 20/20.
These extra prefixes do not enter the paired scoring experiment.

## Reproduction

Use the Kotlin and JDK 21 setup in [the JVM instructions](SIAMESE.md#reproduce)
through setting `SIAMESE_STUDY_JARS`, including the separate 60-second
diagnostic jar. No TensorFlow, previous datasets or weights are required.
Use Python 3.11 and NumPy 1.26.4. Place the original
[ZIP](https://www.cs.cmu.edu/~keystroke/laser-2012/DSL-Free-vs-Transcribed.zip)
in a private directory outside the checkout.

```powershell
$env:CMU_LASER_ZIP = Join-Path $dir "DSL-Free-vs-Transcribed.zip"
python -B "$b/test_multisession_typing.py" -v
if ($LASTEXITCODE) { throw "Replay failed" }
```

The regression test checks the published counts including the existing
false acceptance. A passing test verifies the recorded result, including
unsuccessful candidates. For a metrics-only run use
`python -B "$b/multisession_typing.py" "$qa/30.jar" "$qa/60.jar" "$env:CMU_LASER_ZIP"`.
The test also accepts `CMU_LASER_ZIP=-` with a binary ZIP on stdin.
Without the two environment variables the public replay is skipped.
