"""Gradle entry point: one paced HTTP session across review discovery and specifications."""
import os
import sys
from contextlib import nullcontext
from pathlib import Path

from fixed_phone_review_url_scraper import (
    DEFAULT_BASE_URL, has_fresh_full_scan, load_existing_reviews, review_revision, scrape_gsmarena_reviews, save_to_csv,
)
from fixed_phone_specs_scraper import scrape_specs_from_csv, load_existing_specs
from gsmarena_http import PoliteHttpClient, ScrapeError
from gsmarena_io import load_json, save_json


def run(output_dir=".", client=None):
    root = Path(output_dir)
    force_refresh = os.environ.get("GSMARENA_FORCE_REFRESH") == "1"
    output = root / "gsmarena_specifications.json"
    review_json = root / "gsmarena_reviews.json"
    reviews_state_file = root / "gsmarena_reviews_state.json"
    specs_state_file = root / "gsmarena_specs_state.json"
    specs_state = load_json(specs_state_file, dict)
    if "review_checks" not in specs_state:
        previous_reviews = load_existing_reviews(review_json)
        if previous_reviews:
            # Capture the old summaries before discovery replaces them. A seeded row is due for checking.
            specs_state["review_checks"] = {row["review_url"]: dict(checked_at=0, index_revision=review_revision(row))
                                            for row in previous_reviews}
            save_json(specs_state, specs_state_file)
    asset = root / "src/main/assets/devices/specifications.json"
    if asset.exists():
        current = load_existing_specs(output)
        known = {row["_metadata"]["review_url"] for row in current}
        recovered = [row for row in load_existing_specs(asset) if row["_metadata"]["review_url"] not in known]
        if recovered:
            save_json(current + recovered, output)
            print(f"Recovered {len(recovered)} existing specifications from published assets", flush=True)
    with nullcontext(client) if client is not None else PoliteHttpClient() as http:
        reviews = None
        force_refresh_id = specs_state.get("force_refresh_id")
        if (force_refresh and isinstance(force_refresh_id, str) and force_refresh_id
                and specs_state.get("complete") is False and os.environ.get("GSMARENA_FULL_INDEX") != "1"):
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
            client=http, force_refresh=force_refresh)


def main():
    try:
        results = run()
        print(f"Scrape completed: {len(results)} specifications available for copying")
        return 0
    except (ScrapeError, OSError, ValueError) as exc:
        print(f"Scrape failed; assets must not be replaced: {exc}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
