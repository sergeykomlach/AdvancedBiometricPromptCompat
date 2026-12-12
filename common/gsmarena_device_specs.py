"""Refresh verified standalone device sheets without walking the review catalogue."""
import hashlib
import json
import sqlite3
from collections import Counter, defaultdict
from contextlib import closing, nullcontext

from fixed_phone_review_url_scraper import fingerprint
from fixed_phone_specs_scraper import (load_existing_specs, save_specs_to_csv, scrape_specifications,
                                       standalone_device_reference)
from gsmarena_http import DEFAULT_REQUEST_DELAY_SECONDS, PoliteHttpClient, ScrapeError
from gsmarena_io import save_json


def refresh_device_specs(source_file, output_file, output_csv, state_file, client=None, *, publish=None):
    records = load_existing_specs(source_file)
    associated = defaultdict(list)
    preferred_urls = defaultdict(Counter)
    for index, record in enumerate(records):
        metadata = record["_metadata"]
        spec_url = metadata["spec_url"]
        if spec_url == metadata["review_url"] or metadata.get("spec_source") == "review_inline":
            continue
        reference = standalone_device_reference(spec_url)
        if reference is None:
            continue
        device_id, fetch_url = reference
        associated[device_id].append(index)
        # Prefer URLs already known to work over HTTPS, then the most common alias.
        preferred_urls[device_id][fetch_url, spec_url.startswith("https://")] += 1
    if not associated:
        raise ScrapeError(f"No verified standalone device links in {source_file}")
    targets = {
        device_id: min(votes, key=lambda candidate: (-candidate[1], -votes[candidate], candidate[0]))[0]
        for device_id, votes in preferred_urls.items()
    }
    # An interrupted job is tied to its exact source snapshot. Bump the version if its identity rules change.
    revision = fingerprint([1, records, targets])
    print(f"Device specifications: {len(targets)} unique devices, "
          f"{len(records) - sum(map(len, associated.values()))} other rows retained", flush=True)

    try:
        with closing(sqlite3.connect(state_file, timeout=0)) as journal:
            # Hold one writer for the run, while committing each completed device independently.
            journal.execute("PRAGMA locking_mode = EXCLUSIVE")
            with journal:
                journal.execute("BEGIN EXCLUSIVE")
                journal.execute("CREATE TABLE IF NOT EXISTS plan (revision TEXT NOT NULL)")
                journal.execute("""CREATE TABLE IF NOT EXISTS sheets (
                    device_id INTEGER PRIMARY KEY, payload TEXT NOT NULL, digest TEXT NOT NULL
                )""")
                if journal.execute("SELECT revision FROM plan").fetchone() != (revision,):
                    journal.execute("DELETE FROM sheets")
                    journal.execute("DELETE FROM plan")
                    journal.execute("INSERT INTO plan VALUES (?)", (revision,))

            reused = 0
            with (nullcontext(client) if client is not None else PoliteHttpClient(
                    base_delay=4.0, retry_base_delay=DEFAULT_REQUEST_DELAY_SECONDS)) as http:
                for count, (device_id, url) in enumerate(targets.items(), 1):
                    saved = journal.execute("SELECT payload, digest FROM sheets WHERE device_id = ?",
                                            (device_id,)).fetchone()
                    if saved is not None and hashlib.sha256(saved[0].encode("utf-8")).hexdigest() == saved[1]:
                        sheet = json.loads(saved[0])
                        reused += 1
                    else:
                        print(f"Device specifications [{count}/{len(targets)}]: {device_id}", flush=True)
                        sheet = scrape_specifications(url, http, expected_device_id=device_id)
                        payload = json.dumps(sheet, ensure_ascii=False, separators=(",", ":"))
                        digest = hashlib.sha256(payload.encode("utf-8")).hexdigest()
                        with journal:
                            journal.execute("INSERT OR REPLACE INTO sheets VALUES (?, ?, ?)",
                                            (device_id, payload, digest))
                    for index in associated[device_id]:
                        records[index] = dict(sheet, _metadata=records[index]["_metadata"])

            save_specs_to_csv(records, output_csv)
            save_json(records, output_file)
            # A failed asset publication must leave every completed device available for retry.
            if publish is not None:
                publish(output_file)
            with journal:
                journal.execute("DELETE FROM sheets")
                journal.execute("DELETE FROM plan")
    except sqlite3.Error as exc:
        raise ScrapeError(f"Cannot use device specification checkpoint {state_file}: {exc}") from exc

    print(f"Device specifications complete: {len(targets) - reused} downloaded, {reused} resumed", flush=True)
    return records
