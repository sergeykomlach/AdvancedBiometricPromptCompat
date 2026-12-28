"""Refresh GSMArena specifications and optionally publish the Android asset."""
import argparse
import hashlib
import json
import os
import sys
from contextlib import nullcontext
from functools import partial
from pathlib import Path

from fixed_phone_review_url_scraper import (
    DEFAULT_BASE_URL, has_fresh_full_scan, load_existing_reviews, review_revision, scrape_gsmarena_reviews, save_to_csv,
)
from fixed_phone_specs_scraper import (load_existing_specs, scrape_specs_from_csv, standalone_device_reference,
                                       valid_specification)
from gsmarena_device_specs import refresh_device_specs
from gsmarena_http import PoliteHttpClient, ScrapeError
from gsmarena_io import atomic_write, exclusive_gsmarena_refresh, load_json, save_json


def _merge_device_publication(current, published, asset_bytes, publication_sha, device_output,
                              specs_state, resuming_audit):
    audit_asset_sha = specs_state.get("force_audit_asset_sha256")
    audit_baseline_changed = resuming_audit and audit_asset_sha is not None and audit_asset_sha != publication_sha
    if not audit_baseline_changed and (publication_sha == specs_state.get("device_specs_publication_sha256")
            or not device_output.is_file() or device_output.stat().st_size != len(asset_bytes)
            or device_output.read_bytes() != asset_bytes):
        return None, 0

    by_review = {row["_metadata"]["review_url"]: row for row in published}

    updated = 0
    requeued = 0
    audit_id = specs_state.get("force_refresh_id")
    checks = specs_state.get("review_checks", {})
    if resuming_audit and not isinstance(checks, dict):
        raise ScrapeError("Invalid review freshness checkpoint")
    for index, row in enumerate(current):
        metadata = row["_metadata"]
        review_url = metadata["review_url"]
        published_row = by_review.get(review_url)
        if published_row is None:
            continue
        current_source = _spec_source(metadata)
        published_source = _spec_source(published_row["_metadata"])
        matches_standalone_card = isinstance(current_source, int) and current_source == published_source
        if not audit_baseline_changed and not matches_standalone_card:
            continue
        updated_row = dict(published_row, _metadata=metadata)
        if current_source == published_source and updated_row == row:
            continue
        if resuming_audit:
            check = checks.get(review_url)
            if isinstance(check, dict) and check.get("force_refresh_id") == audit_id:
                # Re-verify the article/sheet association instead of importing an audit result.
                check.pop("force_refresh_id")
                check.pop("standalone_spec_revision", None)
                requeued += 1
        else:
            current[index] = updated_row
            updated += 1
    if requeued:
        print(f"Requeued {requeued} audited reviews whose published device specifications changed", flush=True)
    return publication_sha, updated


def _spec_source(metadata):
    spec_url = metadata["spec_url"]
    if metadata.get("spec_source") != "review_inline" and metadata["review_url"] != spec_url:
        reference = standalone_device_reference(spec_url)
        if reference:
            return reference[0]
    return spec_url


def _recover_specifications(current, published):
    # A newly verified review and an older compact card have different review keys.
    # Prefer reviews by device ID, without folding multiple articles about the same phone.
    known = {row["_metadata"]["review_url"] for row in current}
    combined = current + [row for row in published if row["_metadata"]["review_url"] not in known]
    covered = {_spec_source(row["_metadata"]) for row in combined}
    result = []
    for row in combined:
        metadata = row["_metadata"]
        if metadata.get("spec_source") == "device_only":
            device_id = standalone_device_reference(metadata["spec_url"])[0]
            if device_id in covered:
                continue
            covered.add(device_id)
        result.append(row)
    return result


def validate_specs(payload, max_bytes):
    if len(payload) > max_bytes:
        raise ScrapeError(f"GSMArena specifications exceed {max_bytes} bytes")
    records = json.loads(payload)
    if not isinstance(records, list) or not records or any(not valid_specification(row) for row in records):
        raise ScrapeError("Invalid GSMArena specifications")


def _publish_specs(source, *, asset, max_bytes):
    with source.open("rb") as stream:
        payload = stream.read(max_bytes + 1)
    validate_specs(payload, max_bytes)
    asset.parent.mkdir(parents=True, exist_ok=True)
    atomic_write(asset, lambda stream: stream.write(payload), mode="wb")


def run(output_dir=".", client=None, *, asset_max_bytes=None):
    if asset_max_bytes is not None and asset_max_bytes <= 0:
        raise ScrapeError("Asset publication requires a positive byte limit")
    root = Path(output_dir)
    with exclusive_gsmarena_refresh(root):
        return _run_locked(root, client, asset_max_bytes)


def _incremental_workspace(root, asset, audit_id):
    # Never seed an incremental publication from a partially verified force audit.
    if not asset.is_file():
        raise ScrapeError("Resume the unfinished review audit before seeding an incremental refresh")
    workspace = root / "gsmarena_incremental"
    workspace.mkdir(exist_ok=True)
    state_file = workspace / "gsmarena_specs_state.json"
    state = load_json(state_file, dict)
    baseline = hashlib.sha256(asset.read_bytes()).hexdigest()
    if state.get("source_audit_id") != audit_id or state.get("incremental_asset_sha256") != baseline:
        # Keep discovery and all per-review progress separate, including on a failed retry.
        published = load_existing_specs(asset)
        save_json(published, workspace / "gsmarena_specifications.json")
        for name, kind in (("gsmarena_reviews.json", list), ("gsmarena_reviews_state.json", dict)):
            save_json(load_json(root / name, kind), workspace / name)
        save_json(dict(source_audit_id=audit_id, incremental_asset_sha256=baseline), state_file)
    return workspace


def _run_locked(root, client, asset_max_bytes):
    output = root / "gsmarena_specifications.json"
    device_output = root / "gsmarena_device_specifications.json"
    asset = root / "src/main/assets/devices/specifications.json"
    specs_state_file = root / "gsmarena_specs_state.json"
    force_refresh = os.environ.get("GSMARENA_FORCE_REFRESH") == "1"
    full_index = os.environ.get("GSMARENA_FULL_INDEX") == "1"
    specs_only_override = os.environ.get("GSMARENA_SPECS_ONLY")
    specs_only = not (force_refresh or full_index) if specs_only_override is None else specs_only_override == "1"
    publish = (partial(_publish_specs, asset=asset, max_bytes=asset_max_bytes)
               if asset_max_bytes is not None else None)
    if specs_only:
        source = asset
        if not source.exists():
            if load_json(specs_state_file, dict).get("complete") is False:
                raise ScrapeError("An unfinished review audit cannot seed the device specification refresh")
            source = output
        return refresh_device_specs(
            source_file=source,
            output_file=device_output,
            output_csv=root / "gsmarena_device_specifications.csv",
            state_file=root / "gsmarena_device_specs_state.sqlite3",
            client=client,
            publish=publish,
        )

    specs_state = load_json(specs_state_file, dict)
    if not force_refresh and specs_state.get("force_refresh_id"):
        root = _incremental_workspace(root, asset, specs_state["force_refresh_id"])
        output = root / "gsmarena_specifications.json"
        specs_state_file = root / "gsmarena_specs_state.json"
        specs_state = load_json(specs_state_file, dict)
    review_json = root / "gsmarena_reviews.json"
    reviews_state_file = root / "gsmarena_reviews_state.json"
    if "review_checks" not in specs_state:
        previous_reviews = load_existing_reviews(review_json)
        if previous_reviews:
            # Capture the old summaries before discovery replaces them. A seeded row is due for checking.
            specs_state["review_checks"] = {row["review_url"]: dict(checked_at=0, index_revision=review_revision(row))
                                            for row in previous_reviews}
            save_json(specs_state, specs_state_file)
    if asset.exists():
        current = load_existing_specs(output)
        published = load_existing_specs(asset)
        publication_sha, updated = None, 0
        asset_sha = None
        audit_id = specs_state.get("force_refresh_id")
        # Older incremental runs could mark a paused audit complete without clearing its ID.
        resuming_audit = force_refresh and isinstance(audit_id, str) and bool(audit_id)
        incremental_handoff = not force_refresh and not audit_id and device_output.is_file()
        if force_refresh or incremental_handoff:
            asset_bytes = asset.read_bytes()
            # Keep the checksum bound to the same published rows used for reconciliation.
            if json.loads(asset_bytes) != published:
                raise ScrapeError("Published specifications changed while loading the audit baseline")
            asset_sha = hashlib.sha256(asset_bytes).hexdigest()
        if resuming_audit or incremental_handoff:
            publication_sha, updated = _merge_device_publication(
                current, published, asset_bytes, asset_sha, device_output, specs_state, resuming_audit
            )
        merged = _recover_specifications(current, published)
        if updated or merged != current:
            save_json(merged, output)
        if updated:
            print(f"Adopted {updated} device specifications from the published refresh", flush=True)
        if len(merged) > len(current):
            print(f"Recovered {len(merged) - len(current)} existing specifications from published assets", flush=True)
        if publication_sha is not None:
            specs_state["device_specs_publication_sha256"] = publication_sha
        audit_baseline_changed = force_refresh and asset_sha != specs_state.get("force_audit_asset_sha256")
        if audit_baseline_changed:
            specs_state["force_audit_asset_sha256"] = asset_sha
        if publication_sha is not None or audit_baseline_changed:
            save_json(specs_state, specs_state_file)
    with nullcontext(client) if client is not None else PoliteHttpClient() as http:
        reviews = None
        force_refresh_id = specs_state.get("force_refresh_id")
        if (force_refresh and isinstance(force_refresh_id, str) and force_refresh_id
                and specs_state.get("complete") is False and not full_index):
            reviews_state = load_json(reviews_state_file, dict)
            if reviews_state.get("complete") is True:
                cached = load_existing_reviews(review_json)
                by_url = {row["review_url"]: row for row in cached}
                if len(by_url) == len(cached) and has_fresh_full_scan(reviews_state, DEFAULT_BASE_URL, by_url):
                    reviews = cached
                    print(f"Resuming from the verified review index: {len(reviews)} records", flush=True)
        if reviews is None:
            reviews = scrape_gsmarena_reviews(
                json_output=review_json, state_file=reviews_state_file, stop_on_known_review=not force_refresh, client=http)
            if load_json(reviews_state_file, dict).get("complete") is not True:
                raise ScrapeError("Review discovery is incomplete; assets must not be replaced")
        review_csv = root / "gsmarena_reviews.csv"
        save_to_csv(reviews, review_csv)
        return scrape_specs_from_csv(
            review_csv, output_file=output,
            output_csv=root / "gsmarena_specifications.csv", state_file=specs_state_file,
            client=http, force_refresh=force_refresh, publish=publish)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--asset-max-bytes", "--device-asset-max-bytes", type=int,
                        help="Publish the result to Android assets with this byte limit")
    args = parser.parse_args(argv)
    try:
        results = run(asset_max_bytes=args.asset_max_bytes)
        print(f"Scrape completed: {len(results)} specifications")
        return 0
    except (ScrapeError, OSError, ValueError) as exc:
        print(f"Scrape failed: {exc}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
