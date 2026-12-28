# Trusted multi-session typing study

This offline extension to [Preserve](STABILITY.md) asks whether prior,
independently confirmed typing visits improve a later session. It uses
no ML. The Android monitor still forgets the reference when cleared.
No new Android API, persistence, consent flow or authentication decision
is introduced.

## Enrollment and trust boundary

The research replay treats each public writer and enrollment visit label
as a stand-in for an independent primary confirmation. This simulates
correct attribution. It cannot verify a real credential, consent, session
freshness or resistance to profile poisoning.

A single-threaded `TrustedProfile` requests a one-shot aggregate for its
owner and visit from the injected source. Visits advance strictly from 1
through 3. An attempt consumes that opportunity even on failure. The
profile copies only finite nonnegative histograms with the expected shape
and the same 294–588 transitions in every channel. It rejects an exact
duplicate aggregate. Snapshots cannot update enrollment. The harness
disables all additions to the original single-visit control if any requested
visit is missing or rejected. The Kotlin controls can still operate when
the statistical supplement has insufficient evidence.

The source is trusted by construction in this experiment. For an Android
integration the host would have to bind each enrollment to a fresh primary
authorization, an account and a capture session, with opt-in, revocation,
deletion and an accessible independent alternative. A consistent typing
signal must never authorize an update. Relative timings and histograms
remain sensitive. Keep them out of reports, storage and logs.

## Protocol

* Enrollment takes 12 usable windows of 50 presses from **each** of visits
  1 and 2, or 1, 2 and 3. All decisions use disjoint six-window probes from
  visit 4. Thus enrollment costs 1,200 or 1,800 usable presses, against 600
  for a single reference. The sequential control uses its usual short prefix.
* The same 30 s Kotlin driver selects windows and returns both monitors'
  decisions and original distances. Pair all methods on the intersection
  of writers eligible for each of the three references. Require identical
  fourth-visit probe indices. Usable runs skip invalid windows. The overlapping
  uninterrupted subset stops at the first invalid window in each visit.
* [CMU LASER 2012](https://www.cs.cmu.edu/~keystroke/laser-2012/) supplies
  four indexed sessions per writer. Ten start with free composition and ten
  with transcription. Tasks alternate, so only visit 2 has the same task as
  visit 4 among the references. Session indices do not establish days apart.
* For [Tappy 1.0.0](https://physionet.org/content/tappy/1.0.0/), use the first
  four qualifying calendar days in YYMMDD order as proxies for sessions.
  Keep the existing 900-record day minimum, first 1,800 pairs and reconstructed
  press times. Of 266 writer entries, 78 supplied four days and only 7 had
  enough usable windows for all comparisons. Fewer than two qualified for
  uninterrupted comparison. The 30 s window still applies.
* Keep the original [KeyRecs](https://zenodo.org/records/7886743) development
  split of 49 writers and both strict Preserve cutoffs. KeyRecs has only two
  visits. No KeyRecs writer supplies a multi-visit profile. No cutoff is
  selected from the evaluation data.

## Decision rules

The primary baseline is Preserve on the first visit. Also compare with
Preserve on the most recent enrolled visit. Every alternative keeps all
first-visit matches.

* **Pooled** (primary) normalizes each session histogram separately, then
  averages them equally. Estimate per-channel drift from all pairs of
  the owner's sessions. Use their component-wise median and the same
  bounded [feature weights](STABILITY.md) as before. The personal threshold
  is the weighted drift plus 1/294, capped at 0.006727612293197533. Add
  a match only if the weighted squared Hellinger distance is strictly below
  this cap-adjusted threshold and at least one original distance is below 8.
* **Corroborated** adds a later Preserve match when at least two enrolled
  original distances are below 8. **Combined** accepts either supplement.
* **Any** accepts Preserve on any trusted reference. This expands the
  acceptance region as references accumulate.

A row passes only with fewer total false rejections and zero writers
with more false acceptances on the same probes. Also count newly accepted
other-writer trials and genuine matches lost relative to each control.
Success against the first visit need not imply success against the latest.

## Results

Cells after I are false rejections. G and I are genuine and other-writer
trial counts. All methods recorded zero false acceptances within each
corpus. No profile's FAR increased in these comparisons. Rows overlap.

| Corpus | Visits enrolled | Writers | G | I | First | Latest | Pooled | Corroborated | Combined | Any |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| LASER | 1, 2 | 20 | 110 | 2090 | 107 | 104 | 106 | 107 | 106 | 102 |
| LASER | 1, 2, 3 | 20 | 110 | 2090 | 107 | 106 | 106 | 105 | 104 | 98 |
| LASER uninterrupted | 1, 2 | 17 | 85 | 1360 | 82 | 80 | 81 | 82 | 81 | 78 |
| LASER uninterrupted | 1, 2, 3 | 17 | 85 | 1360 | 82 | 82 | 81 | 81 | 80 | 75 |
| Tappy | 1, 2 | 7 | 25 | 150 | 23 | 24 | 21 | 23 | 21 | 22 |
| Tappy | 1, 2, 3 | 7 | 25 | 150 | 23 | 24 | 21 | 21 | 19 | 21 |

Pooled recovered one LASER probe and two Tappy probes, each improvement
concentrated in one profile. Adding a third session did not lower its
rejection count further. Against the latest reference, three-visit Pooled
lost four genuine LASER matches and gained four others. It lost one and
gained four on Tappy. Three-visit Combined improved three LASER profiles
and two Tappy profiles over First. Relative to Latest it lost two genuine
LASER matches and none on Tappy. The largest observed reductions came
from different secondary methods on each corpus. Do not select a rule
per corpus using these results.

### Additional other-writer check

After the first comparison, repeat the same rules with 50 held-out KeyRecs
writers as extra sources of other-writer probes. The JVM uses their first
visit for eligibility and their second for probes. Disjoint numeric IDs
and removal of external reference rows prevent cross-corpus enrollment.
The same 408 external probes are checked against each usable profile.
These additional trials test a different population from the original
within-corpus comparison.

The three-visit **Any** rule fails. On LASER it admitted two new other-writer
probes for one profile (2/10,250). The last visit alone made the same two
errors. The overlapping uninterrupted comparison had one such acceptance
in 2,788 trials. Pooled, Corroborated and Combined had zero false acceptances
on both LASER protocols. All methods retained zero false acceptances
in 3,006 Tappy trials. The genuine trial counts were unchanged.
The wider test rules out deploying Any despite its lower observed LASER FRR.

These are conditional matcher observations on small, previously examined
populations. Repeated probes from one writer are dependent. They cannot
establish zero population FAR, protection against targeted attacks, or
suitability for authentication. Keep the experiment offline.

The [duration study](DURATION.md) keeps the three-visit Combined result
at 300 presses and evaluates longer probes on these same writers.

## Reproduce

Use the JVM, Python and input setup from [STATISTICAL.md](STATISTICAL.md#reproduce).
Only KeyRecs, LASER and Tappy are needed. The archives are digest-checked
and read in memory. The CLI reports aggregate counts only.

```powershell
python -B "$b/test_trusted_typing.py" -v
if ($LASTEXITCODE) { throw "Trusted profile regression failed" }
foreach ($mode in @("primary", "extra")) {
    $options = @()
    if ($mode -eq "extra") { $options += "--extra" }
    python -B "$b/trusted_typing.py" @options $env:TYPING_STUDY_JAR `
        "$dir/fixed-text.csv" "$dir/free-text.csv" "$dir/DSL-Free-vs-Transcribed.zip" `
        "$dir/Archived-Data.zip"
    if ($LASTEXITCODE) { throw "Evaluation failed" }
}
```
