# Aalto training and pause-aware continuous typing

See [the CMU LASER replay](MULTISESSION.md) for an independent test of
the two existing monitors and adaptive segmentation without a network.

This is a local research benchmark for the session risk signal. It does
not change Android enrollment, capture, timeouts or authentication. No
weights are shipped. A match is never a grant of access.

## Data and separation

* Training uses [Observations on Typing from 136 Million Keystrokes](https://userinterfaces.aalto.fi/136Mkeystrokes/)
  by Vivek Dhakal, Anna Maria Feit, Per Ola Kristensson and Antti Oulasvirta
  (CHI 2018). The authors specify non-commercial use with attribution.
  Use the original [Keystrokes.zip](https://userinterfaces.aalto.fi/136Mkeystrokes/data/Keystrokes.zip)
  only under those terms. Keep source files, derived timings and JVM pipes
  private. The code does not export a model or write a corpus.
* Take the first 6,144 matching participant files in archive order. Check
  the writer against the member name. Keep press/release pairs together
  when sorting by press and group by section. Skip damaged sections.
  Take the first qualifying 25-key run per section until 12 distinct
  sections are available. The 25 presses must span at least 625 ms and
  less than 15 s with nonconstant holds and press intervals. 5,605 writers
  qualified and 539 did not. The 67,260 fragments contain 1,681,500
  presses. The driver pins the shape and SHA-256 of the relative timings.
  No character, text, key code, writer ID or absolute clock is an input
  to the encoder. Relative timings are still sensitive.
* Alternate sections between two groups of six. These are disjoint
  sections of a single test, not independent visits. Reuse the four
  timing channels, 5,120-parameter shared CNN, symmetric contrastive loss
  and Adam optimizer from the [first study](SIAMESE.md). Allow variable
  sequence lengths. Sample 48 distinct writers per update for 1,200
  updates with seed 57.
* Calibrate on the 49 KeyRecs development writers only. For each primary
  score take 0.8 times the minimum other-writer distance over both usable
  protocols. Freeze the strict cutoffs for all evaluations. The other 50
  KeyRecs writers, MIT-CSXPD and Tappy never contribute to the gradients or
  fitted cutoffs. See [the source and visit definitions](SEQUENTIAL.md)
  for attribution and exclusions. These benchmarks were studied before.
  They do not provide blind prospective validation.

## Pauses and decisions

Split at an idle gap of at least 1,500 ms after the latest release of
**all** previous keys in the block. Overlapping keys cannot open a gap.
Within each original block of 50 presses, encode each run of at least
five keys separately and average its vector weighted by the number of
real transitions. No synthetic transition spans a break. Fewer than 25
usable transitions leave that block unscorable. Missing evidence cannot
create a positive and stays in the denominator.

Use the unmodified 30 s Kotlin quality mask and the same genuine and
other-writer attempts for every method. The JVM returns trial indices
and original distances locally. Check the error counts of both
controls per owner before evaluating. Reserve 600 reference
presses even for the short baseline. Each probe uses 300 new presses.

* `flat600` uses unsplit blocks. `pause600` uses the same model with
  pause segmentation. `pause300` uses only the first half of enrollment.
* `combined` keeps the original matches at original distance D < 4.
  For 4 ≤ D < 8, multiply the worse cosine distance from either 300-key
  reference half to the probe by D / 4 and require it below the combined
  cutoff. D ≥ 8 never qualifies. These are offline comparisons only.
* `split` is an **exploratory follow-up** after seeing a false acceptance
  on MIT-CSXPD. Require the same cutoff and penalty for both contiguous
  150-key probe halves against both reference halves as well as the full
  probe. This can only veto additional matches. No thresholds were refit.

A comparison passes only with strictly fewer genuine rejections in that
row and no owner with more false acceptances on the same other-writer
probes. Do not pool overlapping protocols. A single owner regression
disqualifies a candidate regardless of its average FRR.

## Results

Encoder weight SHA-256
`f469ba379c909a078b19ae8c3a4cab8080b4f4a62e534111d50fb98b9f891077`.
Cutoffs in order were 0.014031191980225, 0.014031191978352188,
0.01966338426391534 and 0.03889726827378771 for both combined rules.

G and I count genuine and other-writer attempts. Scores report false
rejections / false acceptances. The last column counts owners with a
FAR increase in the same order as the five candidate columns.

### Usable windows

Skip invalid blocks in each visit.

| Dataset | Visit | Owners | G | I | Original | Flat 600 | Pause 600 | Pause 300 | Combined | Split | FAR up |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | --- |
| KeyRecs | within | 50 | 308 | 15092 | 269/0 | 286/0 | 287/0 | 285/0 | 261/0 | 266/0 | 0 / 0 / 0 / 0 / 0 |
| KeyRecs | between | 50 | 408 | 19992 | 387/0 | 394/0 | 393/0 | 382/0 | 377/0 | 387/0 | 0 / 0 / 0 / 0 / 0 |
| MIT-CSXPD | within | 43 | 118 | 4956 | 96/0 | 97/3 | 96/2 | 96/4 | 86/1 | 90/1 | 2 / 1 / 3 / 1 / 1 |
| MIT-CSXPD | between | 12 | 64 | 704 | 53/0 | 62/0 | 62/0 | 60/0 | 50/0 | 53/0 | 0 / 0 / 0 / 0 / 0 |
| Tappy | within | 12 | 20 | 220 | 19/0 | 7/3 | 9/3 | 9/5 | 17/0 | 17/0 | 2 / 2 / 3 / 0 / 0 |
| Tappy | between | 26 | 54 | 1350 | 54/0 | 37/7 | 35/8 | 35/18 | 53/0 | 54/0 | 5 / 4 / 10 / 0 / 0 |

### Uninterrupted windows

Stop at the first invalid block in each visit. Only three subsets
retained at least two comparable owners.

| Dataset | Visit | Owners | G | I | Original | Flat 600 | Pause 600 | Pause 300 | Combined | Split | FAR up |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | --- |
| KeyRecs | within | 15 | 65 | 910 | 56/0 | 64/0 | 63/0 | 58/0 | 55/0 | 56/0 | 0 / 0 / 0 / 0 / 0 |
| KeyRecs | between | 22 | 84 | 1764 | 82/0 | 82/0 | 82/0 | 80/0 | 81/0 | 82/0 | 0 / 0 / 0 / 0 / 0 |
| MIT-CSXPD | within | 2 | 11 | 11 | 10/0 | 11/0 | 11/0 | 11/0 | 10/0 | 10/0 | 0 / 0 / 0 / 0 / 0 |

Compared with the unsplit model, segmentation changed the number of
false rejections in either direction. For Tappy between days it prevented
two false rejections but added one false acceptance. The combined rule
reduced false rejections in all six usable rows, yet introduced one
false acceptance for one MIT-CSXPD owner. Requiring both probe halves
to agree retained that error. Neither rule satisfies the safety condition.

### Confirmation by the sequential monitor

After observing the MIT-CSXPD regression, we also checked an independent
decision path on the **same** probes, without changing any cutoff. The
JVM emits the actual control decisions in memory. Validate every original
decision against its score and both controls against per-owner error counts.
The sequential control uses the first 300 reference keys. It can return an
early recheck within the same 300-key probe. We still reserve the original
600-key enrollment region and compare at the end of the probe.

* `union` accepts if either existing monitor is consistent. This comparison
  isolates how much of the improvement is available without a network.
* `confirmed` retains all original matches. An additional match requires
  both sequential consistency and the combined Aalto rule. This path
  cannot rescue a trial rejected by both controls. It is exploratory and
  distinct from the split-probe veto.

| Dataset | Protocol | Visit | G | I | Original | Union | Confirmed | FRR down / up, confirmed | FAR up, union / confirmed |
| --- | --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| KeyRecs | usable | within | 308 | 15092 | 269/0 | 265/0 | 269/0 | 0 / 0 | 0 / 0 |
| KeyRecs | usable | between | 408 | 19992 | 387/0 | 382/0 | 386/0 | 1 / 0 | 0 / 0 |
| KeyRecs | uninterrupted | within | 65 | 910 | 56/0 | 54/0 | 56/0 | 0 / 0 | 0 / 0 |
| KeyRecs | uninterrupted | between | 84 | 1764 | 82/0 | 82/0 | 82/0 | 0 / 0 | 0 / 0 |
| MIT-CSXPD | usable | within | 118 | 4956 | 96/0 | 92/0 | 95/0 | 1 / 0 | 0 / 0 |
| MIT-CSXPD | usable | between | 64 | 704 | 53/0 | 53/0 | 53/0 | 0 / 0 | 0 / 0 |
| MIT-CSXPD | uninterrupted | within | 11 | 11 | 10/0 | 10/0 | 10/0 | 0 / 0 | 0 / 0 |
| Tappy | usable | within | 20 | 220 | 19/0 | 19/0 | 19/0 | 0 / 0 | 0 / 0 |
| Tappy | usable | between | 54 | 1350 | 54/0 | 54/0 | 54/0 | 0 / 0 | 0 / 0 |

With the extra sequential condition the one MIT-CSXPD false acceptance
disappeared. Genuine rejections fell by one on KeyRecs between visits
and one on MIT-CSXPD within a visit. No uninterrupted row improved.
The union of the existing controls alone retained more genuine matches
on these data with no observed false accepts. The Aalto veto therefore
has no demonstrated advantage over that simpler control here.

Zero observed false acceptances cannot establish that a new population
has zero risk. In particular, a union rule creates additional acceptance
opportunities. Neither exploratory rule should replace the existing
monitor without new held-out multi-visit data.

### Acquisition diagnostic

For each last visit, try the first 300 or 600 reference presses followed
immediately by 300 more. Do not skip invalid blocks. The separate 60 s
quality mask allows measuring active time excluding pauses. Require less
than 30 s active time, no single pause of 30 s or longer and less than
60 s elapsed, all per 50 presses. Boundaries between blocks are unavailable.
These counts describe eligible prefixes before embedding quality checks.
They do not measure a paired change in FRR or support extending Android
deadlines. There are no focus, device or input-source checks in this replay.

| Dataset | Visits | 300 standard → active | 600 standard → active |
| --- | ---: | ---: | ---: |
| KeyRecs | 50 | 25 → 27 | 15 → 19 |
| MIT-CSXPD | 85 | 4 → 15 | 2 → 12 |
| Tappy | 126 | 0 → 1 | 0 → 1 |

The segmented encoder alone still rejected 25/27 and 17/19 genuine
KeyRecs prefixes, and 10/15 and 8/12 MIT-CSXPD prefixes. With only one
Tappy prefix there is no other-writer comparison.

## Reproduction

Follow the [CPU and JVM setup](SIAMESE.md#reproduce) through setting
`CUDA_VISIBLE_DEVICES`, including compilation of both jars with the
current study driver. Put the original Aalto archive alongside the other
four private data files. Then run from the repository root.

```powershell
python -B "$b/test_siamese_typing.py"
if ($LASTEXITCODE) { throw "Shared tests failed" }
python -B "$b/test_aalto_typing.py"
if ($LASTEXITCODE) { throw "Aalto tests failed" }
python -B "$b/aalto_typing.py" "$qa/30.jar" "$qa/60.jar" `
    "$dir/Keystrokes.zip" "$dir/fixed-text.csv" "$dir/free-text.csv" `
    "$dir/neuroQWERTY.zip" "$dir/Archived-Data.zip"
```

The reported run read the original ZIP directory and first 64 MiB via
HTTPS ranges, reused the pinned numeric KeyRecs data and a 60 s jar built
from the same matcher for the quality mask. The CLI accepts the full
archive locally and verifies the same derived Aalto digest. CPU and
library changes can affect the learned weights. A successful process exit
alone says nothing about the per-protocol pass results.
