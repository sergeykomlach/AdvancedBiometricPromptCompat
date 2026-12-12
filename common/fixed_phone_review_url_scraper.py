"""Incremental GSMArena review index; shared HTTP client also serves the specs stage."""
import hashlib
import json
import os
import sys
import time
from contextlib import nullcontext
from dataclasses import dataclass
from urllib.parse import urljoin, parse_qs, urlparse, urlencode, urlunparse

from bs4 import BeautifulSoup

from gsmarena_http import BASE_DOMAIN, PoliteHttpClient, ScrapeError, validate_url
from gsmarena_io import exclusive_gsmarena_refresh, load_json, save_json, save_csv

DEFAULT_BASE_URL = BASE_DOMAIN + "reviews.php3"
DEFAULT_STATE_FILE = "gsmarena_reviews_state.json"
FULL_SCAN_INTERVAL_SECONDS = 7 * 24 * 60 * 60
MAX_INDEX_PAGES = 1000


@dataclass
class PageScrapeResult:
    reviews: list
    has_next: bool
    last_linked_page: int


def load_existing_reviews(json_file):
    reviews = load_json(json_file, list)
    if any(not isinstance(row, dict) or not all(isinstance(row.get(key), str) and row[key]
               for key in ("review_url", "phone_name")) for row in reviews):
        raise ScrapeError(f"Invalid review checkpoint: {json_file}")
    return reviews


def load_state(state_file):
    return load_json(state_file, dict)


def save_state(state, state_file):
    return save_json(state, state_file)


def save_to_json(data, filename="gsmarena_reviews.json"):
    return save_json(data, filename)


def save_to_csv(data, filename="gsmarena_reviews.csv"):
    return save_csv(data, filename)


def extract_reviews_from_soup(soup):
    reviews = []
    for item in soup.select(".review-item, .review-item-new"):
        title = item.find("h3") or item.find("h2") or item.find("a", class_="review-item-title")
        if title is None:
            continue
        link = title if title.name == "a" else title.find("a")
        if link is None or not link.get("href"):
            continue
        url = validate_url(urljoin(BASE_DOMAIN, link["href"]))
        img = item.find("img")
        date = item.find("li") or item.find("span", class_="review-date")
        snippet = item.find("p")
        reviews.append({
            "phone_name": title.get_text(" ", strip=True),
            "review_url": url,
            "image_url": (img.get("src") or img.get("data-src") or "") if img else "",
            "image_alt": img.get("alt", "") if img else "",
            "date": date.get_text(" ", strip=True) if date else "",
            "snippet": snippet.get_text(" ", strip=True) if snippet else "",
        })
    return reviews


def page_url(base_url, page):
    parts = urlparse(base_url)
    query = parse_qs(parts.query)
    query["iPage"] = [str(page)]
    return urlunparse(parts._replace(query=urlencode(query, doseq=True)))


def scrape_single_page(url, client):
    soup = BeautifulSoup(client.get_html(url), "html.parser")
    reviews = extract_reviews_from_soup(soup)
    if not reviews:
        # An access challenge or changed markup must not masquerade as the end of pagination.
        raise ScrapeError(f"No recognizable reviews on {url}")
    source = urlparse(url)
    page = int(parse_qs(source.query).get("iPage", ["1"])[0])
    last_linked_page = page
    for link in soup.select("a[href]"):
        target = urlparse(urljoin(url, link["href"]))
        if target.hostname not in ("www.gsmarena.com", "gsmarena.com") or target.path != source.path:
            continue
        candidate = parse_qs(target.query).get("iPage", ["0"])[0]
        if candidate.isascii() and candidate.isdigit():
            if len(candidate) > 4 or int(candidate) > MAX_INDEX_PAGES:
                raise ScrapeError(f"Unexpected GSMArena index page number: {url}")
            last_linked_page = max(last_linked_page, int(candidate))
    return PageScrapeResult(reviews, last_linked_page > page, last_linked_page)


def fingerprint(data):
    return hashlib.sha256(json.dumps(data, ensure_ascii=False).encode("utf-8")).hexdigest()


def review_revision(row):
    summary = [row.get(field) or "" for field in ("phone_name", "date", "snippet")]
    return fingerprint(summary)


def page_revision(page):
    return fingerprint((page.last_linked_page, [(row["review_url"], review_revision(row)) for row in page.reviews]))


def catalogue_revision(base_url, reviews):
    rows = sorted((url, review_revision(row)) for url, row in reviews.items())
    return fingerprint((base_url, rows))


def has_fresh_full_scan(state, base_url, existing):
    last_full_scan = state.get("last_full_scan_at")
    page_revisions = state.get("full_page_revisions")
    now = time.time()
    return (state.get("full_scan_pending") is not True and bool(existing)
            and type(last_full_scan) in (int, float) and 0 <= last_full_scan <= now
            and now - last_full_scan < FULL_SCAN_INTERVAL_SECONDS
            and isinstance(page_revisions, list) and 1 <= len(page_revisions) <= MAX_INDEX_PAGES
            and all(isinstance(revision, str) and len(revision) == 64 for revision in page_revisions)
            and state.get("full_catalogue_revision") == catalogue_revision(base_url, existing))


def sample_pages(last_page, previous_middle):
    if last_page < 5:
        return range(1, last_page + 1), None
    middle = (last_page + 1) // 2
    if type(previous_middle) is int and 3 <= previous_middle <= last_page - 2:
        middle = previous_middle + 1 if previous_middle < last_page - 2 else 3
    return (1, 2, middle, last_page - 1, last_page), middle


def scrape_gsmarena_reviews(base_url=DEFAULT_BASE_URL, start_page=1, max_pages=None, delay=12.0,
                            json_output="gsmarena_reviews.json", state_file=DEFAULT_STATE_FILE,
                            stop_on_known_review=True, client=None):
    if not 1 <= start_page <= MAX_INDEX_PAGES or (max_pages is not None and max_pages < 1):
        raise ValueError("Invalid review page range")
    existing = {row["review_url"]: row for row in load_existing_reviews(json_output)}
    state = load_state(state_file)
    full_page_revisions = state.get("full_page_revisions")
    incremental = (stop_on_known_review and os.environ.get("GSMARENA_FULL_INDEX") != "1"
                   and start_page == 1 and max_pages is None and has_fresh_full_scan(state, base_url, existing))
    state.pop("completed_review_count", None)
    if start_page == 1 and not incremental:
        state["full_scan_pending"] = True
    state["complete"] = False
    save_state(state, state_file)
    print(f"Review index scan: {'incremental' if incremental else 'full'}", flush=True)

    observed = {}
    fetched_pages = {}
    page = start_page
    expected_last_page = start_page
    with nullcontext(client) if client is not None else PoliteHttpClient(base_delay=delay) as http:
        def read_page(number):
            if number not in fetched_pages:
                url = page_url(base_url, number)
                print(f"Review index page {number}: {url}", flush=True)
                fetched_pages[number] = scrape_single_page(url, http)
            return fetched_pages[number]

        try:
            if incremental:
                pages, middle = sample_pages(len(full_page_revisions), state.get("last_sampled_middle"))
                for page in pages:
                    if page_revision(read_page(page)) != full_page_revisions[page - 1]:
                        print(f"Review index changed on page {page}; scanning the full index", flush=True)
                        state["full_scan_pending"] = True
                        save_state(state, state_file)
                        break
                else:
                    state.pop("last_attempted_page", None)
                    state.update(last_successful_page=page, last_error=None, complete=True, last_sampled_middle=middle)
                    save_state(state, state_file)
                    print(f"Review index: {len(existing)} records, {len(fetched_pages)} control pages unchanged", flush=True)
                    return list(existing.values())

            page = start_page
            while True:
                result = read_page(page)
                rows = {row["review_url"]: row for row in result.reviews}
                if rows.keys() <= observed.keys():
                    raise ScrapeError(f"Review index repeated an earlier page: {page_url(base_url, page)}")
                observed.update(rows)
                expected_last_page = max(expected_last_page, result.last_linked_page)
                reached_end = not result.has_next
                if reached_end and page < expected_last_page:
                    raise ScrapeError(f"Review pagination ended on page {page}, before page {expected_last_page}")
                if reached_end or (max_pages is not None and page - start_page + 1 >= max_pages):
                    break
                page += 1

            full_inventory = reached_end and start_page == 1
            removed = existing.keys() - observed.keys() if full_inventory else set()
            if removed:
                if page == 1 and len(removed) > len(observed):
                    raise ScrapeError("Review pagination disappeared before the stored inventory was covered")
                if page > 1 and page_revision(scrape_single_page(page_url(base_url, 1), http)) != page_revision(fetched_pages[1]):
                    raise ScrapeError("Review index changed during the scan; keeping the previous inventory")
            merged = {url: row for url, row in existing.items() if url not in removed}
            merged.update(observed)
            all_reviews = list(merged.values())
            if all_reviews != list(existing.values()):
                save_to_json(all_reviews, json_output)
            if full_inventory:
                state["last_full_scan_at"] = time.time()
                state["full_page_revisions"] = [page_revision(fetched_pages[number]) for number in range(1, page + 1)]
                state["full_catalogue_revision"] = catalogue_revision(base_url, merged)
                state.pop("full_scan_pending", None)
            state.pop("last_attempted_page", None)
            state.update(last_successful_page=page, last_error=None, complete=full_inventory)
            save_state(state, state_file)
        except (ScrapeError, OSError) as exc:
            state.update(last_attempted_page=page, last_error=str(exc), complete=False)
            save_state(state, state_file)
            raise
    updated = sum(review_revision(observed[key]) != review_revision(existing[key]) for key in observed.keys() & existing.keys())
    print(f"Review index: {len(all_reviews)} records, {len(fetched_pages)} pages visited, "
          f"{len(observed.keys() - existing.keys())} new, {updated} updated, {len(removed)} removed", flush=True)
    return all_reviews


def main():
    try:
        with exclusive_gsmarena_refresh():
            reviews = scrape_gsmarena_reviews()
            save_to_csv(reviews)
        return 0
    except (ScrapeError, OSError, ValueError) as exc:
        print(f"Scrape failed: {exc}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
