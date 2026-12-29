# GSMArena device metadata refresh

## GitHub Actions

The default `:common:refreshDeviceAssets` task imports the latest completed **GSMArena refresh**
artifact from `main`. Ordinary builds use checked-in assets and require no credentials.
The workflow has read-only repository access. It never commits files or publishes a release.

1. From the repository root, install the dependencies in your Python environment with
   `python -m pip install -r common/requirements-gsmarena.txt` (Python 3.11 or 3.12).
2. Generate a Fernet key once. For example, with an authenticated GitHub CLI in PowerShell
   the following sets the repository secret without putting the value on the command line.
   Save the same key in a password manager for future imports. Keep it out of Git and logs.

   ```powershell
   $env:GSMARENA_ARTIFACT_KEY = python -c "from cryptography.fernet import Fernet; print(Fernet.generate_key().decode())"
   $env:GSMARENA_ARTIFACT_KEY | gh secret set GSMARENA_ARTIFACT_KEY -R sergeykomlach/AdvancedBiometricPromptCompat
   ```

3. Once the workflow is on `main`, use **Actions → GSMArena refresh → Run workflow** or
   wait for the schedule. The workflow uses GitHub's own token. Losing or changing the
   key makes existing artifacts unreadable. Retain it for all active checkpoints.
4. To download, set `GSMARENA_ARTIFACT_KEY` locally and provide a token with repository
   **Actions: read** in `GH_TOKEN` or `GITHUB_TOKEN`. Use either command from the repository root.

   ```powershell
   .\gradlew.bat :common:refreshDeviceAssets --console=plain
   python -X utf8 common/gsmarena_actions.py download
   ```

Every six hours the schedule checks whether seven days have elapsed since the **start** of the
last completed cycle, or whether a checkpoint needs resuming. Manual dispatch starts early
or resumes pending work. Each runner stops taking new devices after five hours. It saves
the SQLite checkpoint as `gsmarena-progress`. The next runner reuses verified rows only for
the matching source revision. Long retryable `Retry-After` delays survive runner changes
and manual dispatch. Access denial, parsing errors and other terminal scraper errors pause
the cycle for manual investigation. An interrupted runner can lose work since the last upload.

Only a full, validated pass produces `gsmarena-result`. Both artifact types contain one
encrypted file with a manifest and a gzip payload, retained for up to 90 days under repository
policy. After all artifacts expire a new cycle starts from the checked-in catalogue.
The importer checks authentication, run, artifact type, SHA-256, size (10 MiB) and structure.
It requires the same source asset as the runner or an unchanged earlier import from that
source. It writes the matching local JSON export and atomically replaces the Android asset.
Finish any local refresh first if you need its checkpoint. A changed asset invalidates
the previous device plan on the next local scrape. No automatic fallback to scraping occurs.

## Local scraping

`gsmarena_scrape.py` runs from `common/`. The default local refresh visits each
review-linked specification page by device ID. Each run uses one `requests.Session` and issues
HTTP requests sequentially, with a random pause before **every** request.
The old `phone_*` filenames are compatibility entry points to the maintained `fixed_*` modules.

Run manually from `common/`:

```powershell
python -X utf8 gsmarena_scrape.py
```

The default device-ID refresh, the combined review pipeline and the standalone CSV
scraper randomly wait 22.5–33.75 seconds before each request. A standalone review-index
run waits 18–27 seconds. The connection timeout is 10 seconds and the read timeout is 20 seconds.
Timeouts, connection failures and transient 5xx responses share a budget of five attempts
per URL and retry with backoff.
These settings override the default pacing and timeouts:

```powershell
$env:GSMARENA_DELAY_MIN_SECONDS = '20'
$env:GSMARENA_DELAY_MAX_SECONDS = '35'
$env:GSMARENA_CONNECT_TIMEOUT_SECONDS = '10'
$env:GSMARENA_READ_TIMEOUT_SECONDS = '20'
```

The default User-Agent matches Chrome 159 on Windows and stays fixed for the session. Set
`GSMARENA_USER_AGENT` to use a custom identifier. The legacy `GSMARENA_USER_AGENTS`
setting takes its first entry as a fixed value.

HTTP 403, CAPTCHA/JS challenges, authentication errors such as 401, permanent errors such
as 404/410/451, and redirects stop the run. HTTP 429 retries in the same session only when
the server sends a usable `Retry-After` within the 180-second wait budget. Both an HTTP date
and a delay in seconds are supported. The retry waits for the longer of the server's delay
and local backoff, including jitter, and shares the same five-attempt budget. In device-ID
mode the first retry waits at least 45 seconds. If the server asks for more than
180 seconds, the run stops and retains its checkpoint for a later retry.

Use `-PgsmarenaSpecsOnly=false` with Gradle or `GSMARENA_SPECS_ONLY=0` with Python to select
the review-based incremental refresh. After a verified full scan, incremental runs compare the first
two pages, the last two pages, and one rotating page in between. A change to the review URLs, titles, dates, summaries, or
linked page range starts a full scan and reuses the pages already fetched in that run. The
first run and the first refresh at least seven days after the last full scan visit every page.
Set `GSMARENA_FULL_INDEX=1` to scan the full index with the standard specification refresh.

Only a completed traversal can remove absent reviews from the active index. Before pruning
on a multi-page scan, the scraper checks that the first page stayed stable during traversal.
Previously verified device specifications remain available when a review disappears from the
index. The log reports index pages, additions, edits and removals.

New reviews, changed index entries and unresolved reviews are processed on the next refresh.
For known reviews with an unchanged index entry, `GSMARENA_RECHECK_LIMIT` controls how many
are rechecked per run (default 30, with a seven-day interval per URL). Part of the budget goes
to recent articles and the rest to the least recently checked ones. A value of `0` disables
only these scheduled rechecks. Rechecks fetch the article and the current specification page,
compare the parsed result and replace the existing record only when it changes. The local
checkpoint saves the comparison data and the article's `dateModified` when available.

To force a full index scan and re-download the source pages for all active reviews, run:

```powershell
.\gradlew.bat :common:refreshDeviceAssets -PallowUnpinnedDeviceAssetDownloads=true -PgsmarenaForceRefresh=true --console=plain
```

You can also set `gsmarenaForceRefresh=true` in `gradle.properties`. For a direct Python
run, set `$env:GSMARENA_FORCE_REFRESH = '1'` before running `gsmarena_scrape.py`. The forced
refresh bypasses the recheck budget, cooldown and HTML cache. After an interruption, the same
flag resumes the remaining specifications and reuses a recent, verified full index when it
still matches its checkpoint. Set `GSMARENA_FULL_INDEX=1` to scan the index again on resume.
Within the same forced refresh, reviews that point to the same specification URL share one
verified response, including across a resume with a matching specification checkpoint.

Network, parsing and checkpoint errors exit with a nonzero code. For either Gradle mode,
Python validates the completed JSON against the same size and structure limits and atomically
replaces the Android asset before finalizing that mode's checkpoint. A failed publication
retains the previous asset and the downloaded work for a retry.

Standard refreshes, review audits and the standalone scraper commands share one exclusive
SQLite lock per output directory. Each run acquires it before reading its baseline or
checkpoint and holds it through publication or export. A competing scraper exits immediately.
The lock is released when the owning process exits, including after interruption.

JSON/CSV/state writes use temporary files and replacement. The index is saved after its scan
succeeds, and each successful phone is saved as it is processed. Before scraping, the pipeline
recovers any records missing from the working specification
checkpoint from `src/main/assets/devices/specifications.json`. Existing checkpoint records
win on overlap, so an interrupted or older checkpoint cannot discard published devices.
Duplicate review URLs are rejected; multiple reviews may legitimately share a specification URL.

Some index entries are software reviews, roundups, buying guides or multi-device articles.
`gsmarena_review_policy.py` contains explicit title rules for these exclusions. The fetched
page must first have the expected canonical URL, article heading and nonempty review body.
Exclusions, their fetched titles and matched rules are recorded in `gsmarena_specs_state.json`;
they are not fabricated specification records. Unknown/ambiguous single-device articles still
stop the run. Device discovery prefers the article's primary `meta-link-specs` link before
compatibility fallbacks, and accepts legacy device IDs with fewer than four digits.

An article may supply its own structured specification summary without a separate device
database page. A single model-matching `article-blurb` list with at least three labelled
fields is retained under `Review specifications`; metadata explicitly records
`spec_source: review_inline`, `spec_scope: inline_summary`, and the actual review source URL.
These summaries retain only source fields: missing Sensors/Models or other fields are not
invented. Base-model summaries cannot populate variant-model reviews. Wearable articles
without either a usable summary or a standalone sheet have an explicit exclusion reason.
Unlabelled specification bullets remain verbatim as `Feature N`. Multiple summaries are
usable only when exactly one matches the article model. Per-article typo/brand corrections
are restricted to verified canonical URLs and recorded in metadata. Android sensor lookup
keeps its existing fallback when an inline summary lacks usable explicit Sensors data.

The specification state becomes `complete: true` only after every review in a full run has
either a stored specification or an explicit exclusion and the CSV export succeeds. The review
index must also be complete before the combined pipeline can proceed to specifications.
Parsing failures on successfully downloaded pages accumulate under `unresolved_reviews`.
Other reviews can continue, but an unresolved active review prevents publication even when
it already has a saved specification. HTTP, challenge, cache-integrity and write failures
still stop the run immediately.

Optionally set `GSMARENA_PAGE_CACHE_DIR` to a dedicated directory for one refresh. Successful
review/specification responses can then be reused for parser repairs for up to six hours,
with URL and SHA-256 checks and atomic writes. The review index and known review articles
rechecked by the current run fetch live pages. Use a fresh directory for an independent refresh.

For parser troubleshooting, optionally set `GSMARENA_DIAGNOSTICS_DIR` to a local directory.
The last HTTP response is retained as `last_response.html` and `last_response.json` (URL,
status and error; no cookie/header capture). This allows inspecting the actual failed page
before retrying. CAPTCHA/challenge and HTTP error handling remain unchanged.

Unrecognized pages and ambiguous specification links are errors: a sidebar phone must not
be silently attributed to the current review. Inspect such a reported URL before retrying.
Legacy records remain readable, including records named only in `_metadata`. The scraper
uses each table's own header when it fetches and parses the record again.

## Refreshing known device specifications by ID

The default mode refreshes standalone specification pages once per review-linked GSMArena device ID.
All linked review records get the new specifications and keep their review metadata. Inline
summaries and records without a verified standalone source remain available for a review audit.

Supplementary records from the external catalogue have `spec_source=device_only` and
carry only the name, sensors, model codes and source metadata. Their device page is also
the unique `review_url` key for compatibility with existing exports. Both refresh modes
retain them without fetching extra pages or expanding the compact rows into full sheets.
Their source timestamp is `scraped_at`. A successful review of the same numeric device ID
replaces the compact row, including when the page slug has changed. Multiple genuine reviews
of the same device are retained. The complete Android asset must stay within 10 MiB.

```powershell
.\gradlew.bat :common:refreshDeviceAssets -PgsmarenaSpecsOnly=true --console=plain
```

This Gradle invocation updates only `specifications.json`. Direct Python invocations use the same
default. A force or full-index flag selects the review pipeline unless the specs-only choice is
explicitly set. To force specs-only mode, use `-PgsmarenaSpecsOnly=true` or `GSMARENA_SPECS_ONLY=1`.

The mode uses the published asset as its baseline. If the asset is unavailable, it can use the
local catalogue as long as there is no unfinished review audit. Verified downloads are saved in
`gsmarena_device_specs_state.sqlite3` for resuming an interrupted run. The finished local exports
are `gsmarena_device_specifications.json` and `gsmarena_device_specifications.csv`.
After a failed publication, the next run can reuse the sheets already downloaded against the
same baseline. A direct Python invocation clears the checkpoint after writing the local exports.

The next ordinary refresh carries forward a published specs-only result for matching standalone
sources. A resumed full audit rechecks already completed reviews whose published device sheets
changed. It retains the other completed work.

## Verification

Offline verification from the repository root:

```powershell
python -B -X utf8 -m unittest discover -s common/tests -p "test_gsmarena*.py"
```

Run `.\gradlew.bat :common:refreshDeviceAssets -PgsmarenaSpecsOnly=false --console=plain` from the
repository root to update the GitHub catalogues and use the review-based GSMArena refresh.
Run the release build separately after the refresh succeeds. Tests use fixture HTML and mocked HTTP responses.

References: [Requests sessions](https://requests.readthedocs.io/en/latest/user/advanced/#session-objects),
[HTTP Retry-After semantics](https://www.rfc-editor.org/rfc/rfc9110.html#name-retry-after).
