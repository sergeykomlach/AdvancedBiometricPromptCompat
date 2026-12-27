"""GSMArena specification parsing with resumable, atomic per-phone checkpoints."""
import csv
import json
import os
import re
import sys
import time
from contextlib import nullcontext
from datetime import datetime
from urllib.parse import unquote, urljoin, urlparse
from uuid import uuid4

from bs4 import BeautifulSoup, NavigableString, CData

from fixed_phone_review_url_scraper import fingerprint, review_revision
from gsmarena_http import BASE_DOMAIN, DEFAULT_REQUEST_DELAY_SECONDS, PoliteHttpClient, ScrapeError, validate_url
from gsmarena_io import exclusive_gsmarena_refresh, load_json, save_json, save_csv
from gsmarena_review_policy import NonDeviceReview, non_device_reason, PROSE_ONLY_REVIEW_TITLES
from gsmarena_cache import fetch_page

DEFAULT_STATE_FILE = "gsmarena_specs_state.json"
RECHECK_INTERVAL_SECONDS = 7 * 24 * 60 * 60
DEFAULT_RECHECK_LIMIT = 30
DEVICE_PATH = re.compile(r"/[a-z0-9_][a-z0-9_()+&-]*-([1-9][0-9]{0,5})\.php")

# Exact source corrections, verified against each article's H1 and body; never fuzzy model matching.
INLINE_MODEL_CORRECTIONS = {
    ("https://www.gsmarena.com/samsung_galaxy_note_ii_n7100-review-806.php", "samsung galaxy note ii n7100", "samsung galaxy note ii"):
        ("Samsung Galaxy Note II N7100", "Article title omits the N7100 model code explicitly supplied by its summary"),
    ("https://www.gsmarena.com/htc_re_camera-review-1179.php", "key features", "htc re camera"):
        ("HTC Re camera", "Generic summary heading identifies the HTC Re camera described by the H1 and body"),
    ("https://www.gsmarena.com/pebble_time-review-1265.php", "key features", "pebble time"):
        ("Pebble Time", "Generic summary heading identifies the single Pebble Time described by the H1 and body"),
    ("https://www.gsmarena.com/huawei_mate_book_mwc_2016-review-1389.php", "huawei media book", "huawei mate book"):
        ("Huawei Mate Book", "Summary model typo; H1 and body identify Huawei Mate Book"),
    ("https://www.gsmarena.com/letv_le_1s_hands_on-review-1373.php", "letv le 1s", "letv (leeco) le 1s"):
        ("LeTV Le 1s", "Article identifies LeTV and LeEco as names for this same model"),
}


class SpecificationParseError(ScrapeError):
    pass


def parse_downloaded_page(parser, *args, **kwargs):
    try:
        return parser(*args, **kwargs)
    except NonDeviceReview:
        raise
    except ScrapeError as exc:
        raise SpecificationParseError(str(exc)) from exc


def load_state(state_file):
    return load_json(state_file, dict)


def save_state(state, state_file):
    return save_json(state, state_file)


def save_to_json(data, filename):
    return save_json(data, filename)


def valid_specification(entry):
    if not isinstance(entry, dict) or not isinstance(entry.get("_metadata"), dict):
        return False
    metadata = entry["_metadata"]
    if metadata.get("spec_source") == "device_only":
        url = metadata.get("spec_url")
        if metadata.get("review_url") != url or standalone_device_reference(url) is None:
            return False
        for group, field in (("Features", "Sensors"), ("Misc", "Models")):
            value = entry.get(group)
            if not isinstance(value, dict) or not isinstance(value.get(field), str) or not value[field].strip():
                return False
        return isinstance(entry.get("phone_name"), str) and bool(entry["phone_name"].strip())
    return (bool(entry.get("phone_name") or metadata.get("phone_name"))
            and bool(metadata.get("review_url")) and bool(metadata.get("spec_url"))
            and any(isinstance(value, dict) and bool(value) for key, value in entry.items()
                    if key != "_metadata"))


def load_existing_specs(output_file):
    data = load_json(output_file, list)
    if any(not valid_specification(entry) for entry in data):
        raise ScrapeError(f"Invalid specification checkpoint: {output_file}")
    urls = [entry["_metadata"]["review_url"] for entry in data]
    if len(urls) != len(set(urls)):
        raise ScrapeError(f"Duplicate review URL in specification checkpoint: {output_file}")
    device_card_urls(data)
    return data


def device_card_urls(records):
    cards = {}
    for entry in records:
        metadata = entry["_metadata"]
        if metadata.get("spec_source") == "device_only":
            device_id = standalone_device_reference(metadata["spec_url"])[0]
            if device_id in cards:
                raise ScrapeError(f"Duplicate device-only ID in specification checkpoint: {device_id}")
            cards[device_id] = metadata["review_url"]
    return cards


def read_phone_rows(csv_file):
    with open(csv_file, encoding="utf-8", newline="") as stream:
        reader = csv.DictReader(stream)
        if not reader.fieldnames or "review_url" not in reader.fieldnames:
            raise ScrapeError(f"Missing review_url column in {csv_file}")
        rows = {}
        for row in reader:
            if row.get("review_url"):
                url = validate_url(row["review_url"])
                rows[url] = dict(phone_name=row.get("phone_name") or "", review_url=url,
                                 date=row.get("date") or "", snippet=row.get("snippet") or "")
    if not rows:
        raise ScrapeError(f"No review URLs in {csv_file}")
    return list(rows.values())


def verified_review_heading(soup, review_url):
    title = soup.select_one("h1.article-info-name")
    body = soup.select_one("#review-body")
    canonical = soup.find("link", rel="canonical")
    if (title is None or canonical is None or canonical.get("href") != review_url
            or body is None or not body.get_text(strip=True)):
        raise ScrapeError(f"Unverified review identity or incomplete article: {review_url}")
    heading = title.get_text(" ", strip=True)
    excluded = non_device_reason(heading)
    if excluded:
        raise NonDeviceReview(heading, *excluded)
    return heading


def inline_review_specifications(soup, review_url):
    heading = verified_review_heading(soup, review_url)
    summaries = []
    for block in soup.select("#review-body ul"):
        title = block.find_previous_sibling(["h2", "h3"])
        previous = block.find_previous_sibling()
        if previous is not None and previous.name == "p":
            wrapped = previous.find(["h2", "h3"], recursive=False)
            if wrapped is not None and previous.get_text(" ", strip=True) == wrapped.get_text(" ", strip=True):
                title = wrapped
        if title is None:
            continue
        title_text = " ".join(title.get_text(" ", strip=True).split())
        if "article-blurb" in block.get("class", []):
            if "article-blurb-title" not in title.get("class", []):
                continue
        elif block.get("class") or not re.search(
                r"\s+(?:(?:specs|specifications|key features)(?: at a glance)?|at a glance)\s*[:.]?$",
                title_text, re.IGNORECASE):
            continue
        name = re.sub(r"\s+(?:(?:specs|specifications|key features)(?: at a glance)?|at a glance)\s*[:.]?$", "",
                      title_text, flags=re.IGNORECASE).strip()
        fields = {}
        container = block
        while not container.find_all("li", recursive=False):
            wrappers = container.find_all("ul", recursive=False)
            if len(wrappers) != 1:
                break
            container = wrappers[0]
        # HTMLParser nests legacy LI elements when their optional closing tags were omitted.
        # Keep each logical item within this UL, excluding genuine nested sublists.
        items = [item for item in container.find_all("li") if item.find_parent("ul") is container]
        logical_item_ids = {id(item) for item in items}
        def field_owner(node):
            return next((parent for parent in node.parents if id(parent) in logical_item_ids), None)
        for index, item in enumerate(items, 1):
            text = " ".join(str(node).strip() for node in item.find_all(string=True)
                if type(node) in (NavigableString, CData) and field_owner(node) is item and str(node).strip())
            if not text:
                continue
            label = next((node for node in item.find_all(["b", "strong"]) if node.find_parent("li") is item), None)
            if label is None:
                fields[f"Feature {index}"] = text
                continue
            raw_label = label.get_text(" ", strip=True)
            key = raw_label.rstrip(":").strip()
            value = text[len(raw_label):].strip()
            if not raw_label.endswith(":"):
                if not value.startswith(":"):
                    fields[f"Feature {index}"] = text
                    continue
                value = value[1:].strip()
            if key and value:
                fields[key] = value
        if len(fields) >= 3:
            summaries.append((name, fields))
    article_name = re.sub(r"\s+(?:long[- ]term review|hands[- ]on(?: review)?|review|preview)(?:\s*:\s*.*)?$", "",
                          " ".join(heading.split()), flags=re.IGNORECASE).strip().casefold()
    matching = []
    for name, fields in summaries:
        original_name, expected_name, provenance = name, article_name, {}
        correction = INLINE_MODEL_CORRECTIONS.get((review_url, name.casefold(), article_name))
        if correction:
            name, note = correction
            expected_name = name.casefold()
            provenance = dict(inline_original_model=original_name, inline_model_note=note)
        allowed_names = {name.casefold(), *(f"{name.casefold()} {kind}" for kind in
            ("android game console", "watch", "smartwatch", "camera", "tablet", "phone", "smartphone"))}
        if len(name) >= 4 and expected_name in allowed_names:
            matching.append((name, fields, provenance))
    if len(matching) != 1:
        return None
    name, fields, provenance = matching[0]
    result = {"phone_name": name, "Review specifications": fields}
    if provenance:
        result["_metadata"] = provenance
    return result


def find_spec_url_from_review(review_url, client, html=None):
    soup = BeautifulSoup(client.get_html(review_url) if html is None else html, "html.parser")
    return find_specification_link(soup, review_url)


def find_specification_link(soup, review_url):
    heading = verified_review_heading(soup, review_url)

    def spec_url(link):
        url = urljoin(BASE_DOMAIN, link["href"])
        return validate_url(url) if standalone_device_reference(url) is not None else None

    primary = {url for link in soup.select(".article-info .meta-link-specs a[href]") if (url := spec_url(link))}
    if len(primary) == 1:
        return primary.pop()
    if len(primary) > 1:
        raise ScrapeError(f"Multiple primary device specifications on {review_url}")

    # Compatibility links must belong to the article, never global maker/sidebar navigation.
    links = soup.select(".article-info a[href], #review-body a[href]")
    labelled = set()
    for link in links:
        text = link.get_text(" ", strip=True).lower()
        if any(word in text for word in ("specification", "specs", "full phone")):
            candidate = spec_url(link)
            if candidate:
                labelled.add(candidate)
    if len(labelled) == 1:
        return labelled.pop()
    if len(labelled) > 1:
        raise ScrapeError(f"No unambiguous specification link on {review_url}")
    if inline_review_specifications(soup, review_url) is not None:
        return review_url
    if " ".join(heading.split()).casefold() in PROSE_ONLY_REVIEW_TITLES:
        raise NonDeviceReview(heading, "no_standalone_specifications", f"verified_prose_only:{heading}")
    tags = {link.get_text(" ", strip=True).casefold() for link in soup.select(".article-tags a")}
    unsupported_tags = tags & {"smart wearables", "wear os"}
    if unsupported_tags:
        # Some wearable articles contain only an inline prose spec summary, not a database sheet.
        raise NonDeviceReview(heading, "no_standalone_specifications",
            f"article_tag:{sorted(unsupported_tags)[0]}; no spec link")
    # A single unambiguous device link is usable. Do not arbitrarily take a sidebar's first phone.
    candidates = {url for link in links if (url := spec_url(link))}
    if len(candidates) == 1:
        return candidates.pop()
    raise ScrapeError(f"No unambiguous specification link on {review_url}")


def standalone_device_reference(url):
    """Recognize a stored phone-card URL and return its numeric ID and HTTPS fetch URL."""
    if not isinstance(url, str) or any(char.isspace() for char in url):
        return None
    try:
        parts = urlparse(url)
        if (parts.scheme not in ("http", "https") or parts.hostname not in ("www.gsmarena.com", "gsmarena.com")
                or parts.username is not None or parts.password is not None or parts.port is not None
                or parts.params or parts.query or parts.fragment):
            return None
    except ValueError:
        return None
    path = unquote(parts.path)
    match = DEVICE_PATH.fullmatch(path)
    if match is None or any(marker in path for marker in ("-review-", "-reviews-", "-news-", "-blog-", "-phones-")):
        return None
    return int(match[1]), urljoin(BASE_DOMAIN, path)


def verified_sheet_revision(record):
    # A digest from before identity validation must not vouch for another article.
    return fingerprint(["verified-device-v1", record])


def scrape_specifications(spec_url, client, html=None, *, expected_device_id=None):
    soup = BeautifulSoup(client.get_html(spec_url) if html is None else html, "html.parser")
    title = soup.find("h1", class_="specs-phone-name-title")
    spec_list = soup.find("div", id="specs-list")
    if expected_device_id is not None:
        identity_urls = [tag.get("href") or tag.get("content") for tag in
                         soup.select('link[rel~=canonical], meta[property="og:url"]')]
        try:
            identities = [standalone_device_reference(urljoin(spec_url, url)) if url else None
                          for url in identity_urls]
        except ValueError as exc:
            raise ScrapeError(f"Malformed specification identity for device_id {expected_device_id}: {spec_url}") from exc
        if (not identities or any(ref is None or ref[0] != expected_device_id for ref in identities)
                or title is None or not title.get_text(strip=True) or spec_list is None):
            raise ScrapeError(f"Unverified specification identity for device_id {expected_device_id}: {spec_url}")
    if title is None or spec_list is None:
        inline = inline_review_specifications(soup, spec_url)
        if inline is not None:
            return inline
        raise ScrapeError(f"Unrecognized specification page: {spec_url}")
    specifications = {"phone_name": title.get_text(" ", strip=True)}
    for table in spec_list.find_all("table"):
        # The header belongs to THIS table. find_previous('th') assigned the preceding category.
        header = table.find("th")
        if header is None:
            continue
        category = header.get_text(" ", strip=True)
        values = {}
        for row in table.find_all("tr"):
            label = row.find("td", class_="ttl")
            value = row.find("td", class_="nfo")
            if label is not None and value is not None:
                name = re.sub(r"\s+", " ", label.get_text(" ", strip=True))
                text = re.sub(r"\s+", " ", value.get_text(" ", strip=True))
                if name and text:
                    values[name] = text
        if category and values:
            specifications.setdefault(category, {}).update(values)
    if len(specifications) <= 1:
        raise ScrapeError(f"No specification fields on {spec_url}")
    return specifications


def flatten_specs_for_csv(specs_data):
    result = []
    for entry in specs_data:
        row = dict(entry.get("_metadata", {}))
        for category, fields in entry.items():
            if category != "_metadata" and isinstance(fields, dict):
                row.update({f"{category} - {name}": value for name, value in fields.items()})
        result.append(row)
    return result


def save_specs_to_csv(data, filename="gsmarena_specifications.csv"):
    return save_csv(flatten_specs_for_csv(data), filename)


def review_modified_at(soup):
    for script in soup.find_all("script", type="application/ld+json"):
        try:
            nodes = [json.loads(script.string or "")]
        except (ValueError, RecursionError):
            continue
        while nodes:
            entry = nodes.pop()
            if isinstance(entry, list):
                nodes.extend(reversed(entry))
                continue
            if not isinstance(entry, dict):
                continue
            # GSMArena embeds article metadata under Product.review on device review pages.
            nodes.extend((entry.get("@graph"), entry.get("review")))
            kind = entry.get("@type")
            kinds = kind if isinstance(kind, list) else [kind]
            value = entry.get("dateModified")
            if (not any(kind in ("Article", "NewsArticle", "TechArticle", "Review") for kind in kinds)
                    or not isinstance(value, str) or not 10 <= len(value) <= 40):
                continue
            try:
                datetime.fromisoformat(value.replace("Z", "+00:00"))
            except ValueError:
                continue
            return value
    return None


def published_date(row):
    try:
        return datetime.strptime(row["date"], "%d %B %Y")
    except ValueError:
        return datetime.min


def schedule_rechecks(rows, review_checks, now, limit):
    if limit == 0:
        return set()
    last_checked = {url: info["checked_at"] for url, info in review_checks.items() if 0 <= info["checked_at"] <= now}
    due = [row for row in rows if row["review_url"] not in last_checked
           or now - last_checked[row["review_url"]] >= RECHECK_INTERVAL_SECONDS]
    recent = {row["review_url"] for row in sorted(due, key=published_date, reverse=True)[:limit // 2]}
    # Reserve part of the budget for older reviews even if the latest articles are always due.
    oldest = sorted((row["review_url"] for row in due if row["review_url"] not in recent), key=lambda url: last_checked.get(url, 0))
    return recent.union(oldest[:limit - len(recent)])


def scrape_specs_from_csv(csv_file, output_file="gsmarena_specifications.json",
                          output_csv="gsmarena_specifications.csv", max_phones=None, delay=DEFAULT_REQUEST_DELAY_SECONDS,
                          start_from=0, state_file=DEFAULT_STATE_FILE, client=None, *, force_refresh=False,
                          publish=None):
    if start_from < 0 or (max_phones is not None and max_phones < 1):
        raise ValueError("Invalid phone range")
    rows = read_phone_rows(csv_file)[start_from:]
    if max_phones is not None:
        rows = rows[:max_phones]
    known = {entry["_metadata"]["review_url"]: entry for entry in load_existing_specs(output_file)}
    # Imported cards have no article. Retire only the matching card once a real
    # review has supplied its specifications, including after a checkpoint resume.
    cards = device_card_urls(known.values())
    state = load_state(state_file)
    if not force_refresh and state.get("force_refresh_id"):
        raise ScrapeError("Cannot reuse an unfinished force audit for incremental review publication")
    excluded_reviews = state.setdefault("excluded_reviews", {})
    if not isinstance(excluded_reviews, dict) or any(
            not isinstance(info, dict) or not all(isinstance(info.get(key), str) and info[key]
                for key in ("title", "reason", "matched_rule")) for info in excluded_reviews.values()):
        raise ScrapeError(f"Invalid review exclusion checkpoint: {state_file}")
    unresolved = state.setdefault("unresolved_reviews", {})
    if not isinstance(unresolved, dict) or any(not isinstance(info, dict) or not isinstance(info.get("error"), str)
            for info in unresolved.values()):
        raise ScrapeError(f"Invalid unresolved review checkpoint: {state_file}")
    review_checks = state.setdefault("review_checks", {})
    if not isinstance(review_checks, dict) or any(
            not isinstance(info, dict) or type(info.get("checked_at")) not in (int, float)
            or not isinstance(info.get("index_revision"), str) for info in review_checks.values()):
        raise ScrapeError(f"Invalid review freshness checkpoint: {state_file}")
    active_urls = {row["review_url"] for row in rows}
    handled = known.keys() | excluded_reviews.keys()
    revisions = {row["review_url"]: review_revision(row) for row in rows}
    required = (active_urls - handled) | (active_urls & unresolved.keys())
    for row in rows:
        url = row["review_url"]
        previous_revision = review_checks.get(url, {}).get("index_revision")
        if previous_revision is not None:
            if previous_revision != revisions[url]:
                required.add(url)
        elif url in known:
            metadata = known[url]["_metadata"]
            if any(metadata.get(field) and metadata[field] != row[field] for field in ("phone_name", "date")):
                required.add(url)
    force_refresh_id = None
    refreshed_sheets = {}
    if force_refresh:
        saved_id = state.get("force_refresh_id")
        force_refresh_id = saved_id if isinstance(saved_id, str) and saved_id else uuid4().hex
        state["force_refresh_id"] = force_refresh_id
        work = required.copy()
        for url in active_urls:
            check = review_checks.get(url, {})
            if check.get("force_refresh_id") != force_refresh_id:
                work.add(url)
                continue
            record = known.get(url)
            if record is None or record["_metadata"]["spec_url"] == url:
                # Excluded and inline reviews have no separate device sheet.
                continue
            revision = check.get("standalone_spec_revision")
            if isinstance(revision, str) and revision == verified_sheet_revision(record):
                refreshed_sheets[record["_metadata"]["spec_url"]] = record
            else:
                # An audit ID alone cannot certify the original row after a partial write.
                work.add(url)
        print(f"Forced specification refresh: {len(work)} of {len(active_urls)} active reviews remaining", flush=True)
    else:
        limit = int(os.environ.get("GSMARENA_RECHECK_LIMIT", DEFAULT_RECHECK_LIMIT))
        if limit < 0:
            raise ValueError("GSMARENA_RECHECK_LIMIT must be nonnegative")
        scheduled = schedule_rechecks([row for row in rows if row["review_url"] not in required], review_checks, time.time(), limit)
        work = required | scheduled
    state["complete"] = False
    save_state(state, state_file)
    added, updated, checked, article_edits, reused = 0, 0, 0, 0, 0
    with nullcontext(client) if client is not None else PoliteHttpClient(base_delay=delay) as http:
        for index, row in enumerate(rows, 1):
            review_url = row["review_url"]
            if review_url not in work:
                continue
            print(f"Specifications [{index}/{len(rows)}]: {row['phone_name']}", flush=True)
            rechecking = force_refresh or review_url in handled
            standalone_spec_revision = None
            try:
                html = fetch_page(review_url, http, refresh=rechecking)
                soup = BeautifulSoup(html, "html.parser")
                modified_at = review_modified_at(soup)
                spec_url = parse_downloaded_page(find_specification_link, soup, review_url)
                reference = standalone_device_reference(spec_url) if spec_url != review_url else None
                if spec_url != review_url and reference is None:
                    raise SpecificationParseError(f"Invalid device specification link: {spec_url}")
                shared = refreshed_sheets.get(spec_url) if spec_url != review_url else None
                if shared is None:
                    spec_html = html if spec_url == review_url else fetch_page(spec_url, http, refresh=rechecking)
                    specifications = parse_downloaded_page(scrape_specifications, spec_url, http, html=spec_html,
                                                           expected_device_id=reference[0] if reference else None)
                else:
                    specifications = shared.copy()
                    reused += 1
                provenance = specifications.get("_metadata", {})
                specifications["_metadata"] = dict(provenance, phone_name=row["phone_name"], review_url=review_url,
                                                   date=row["date"], spec_url=spec_url)
                if spec_url == review_url:
                    specifications["_metadata"].update(spec_source="review_inline", spec_scope="inline_summary")
                previous = known.get(review_url)
                if specifications != previous:
                    if reference and reference[0] in cards:
                        del known[cards.pop(reference[0])]
                    known[review_url] = specifications
                    save_to_json(list(known.values()), output_file)
                    added += previous is None
                    updated += previous is not None
                # Retain fresh sheets for other rechecks. A new review can replay cached HTML.
                if rechecking and spec_url != review_url:
                    refreshed_sheets[spec_url] = known[review_url]
                    if force_refresh_id:
                        standalone_spec_revision = verified_sheet_revision(known[review_url])
                excluded_reviews.pop(review_url, None)
                state["last_successful_review_url"] = review_url
            except NonDeviceReview as exc:
                if review_url in known:
                    print(f"Keeping the last verified specifications: {exc.reason}", flush=True)
                else:
                    excluded_reviews[review_url] = dict(title=exc.title, reason=exc.reason, matched_rule=exc.rule)
                    print(f"Excluded {review_url}: {exc.reason} ({exc.title})", flush=True)
            except SpecificationParseError as exc:
                unresolved[review_url] = dict(error=str(exc))
                state.update(last_attempted_review_url=review_url, last_error=str(exc))
                save_state(state, state_file)
                print(f"Unresolved {review_url}: {exc}", flush=True)
                continue
            except (ScrapeError, OSError) as exc:
                # A blocking response stops the whole run, instead of hammering the next phone.
                unresolved[review_url] = dict(error=str(exc))
                state.update(last_attempted_review_url=review_url, last_error=str(exc))
                save_state(state, state_file)
                raise
            previous_date = review_checks.get(review_url, {}).get("source_modified_at")
            article_edits += bool(modified_at and previous_date and modified_at != previous_date)
            review_checks[review_url] = dict(checked_at=time.time(), index_revision=revisions[review_url],
                                             source_modified_at=modified_at)
            if force_refresh_id:
                review_checks[review_url]["force_refresh_id"] = force_refresh_id
                if standalone_spec_revision is not None:
                    review_checks[review_url]["standalone_spec_revision"] = standalone_spec_revision
            checked += 1
            unresolved.pop(review_url, None)
            state["last_error"] = None
            save_state(state, state_file)

    pending = (active_urls - known.keys() - excluded_reviews.keys()) | (active_urls & unresolved.keys())
    if pending:
        state.update(complete=False, unresolved_count=len(pending), last_error=f"Unresolved review specifications: {len(pending)}")
        save_state(state, state_file)
        raise ScrapeError(f"Unresolved review specifications: {len(pending)}")
    all_specs = list(known.values())
    if not all_specs:
        raise ScrapeError("No specifications collected")
    save_specs_to_csv(all_specs, output_csv)
    complete = start_from == 0 and max_phones is None
    if complete and publish is not None:
        publish(output_file)
    if complete and force_refresh_id:
        state.pop("force_refresh_id", None)
        state.pop("force_audit_asset_sha256", None)
        for check in review_checks.values():
            check.pop("force_refresh_id", None)
            check.pop("standalone_spec_revision", None)
    state.update(complete=complete, last_error=None,
                 specifications_count=len(all_specs), excluded_count=len(excluded_reviews), reviews_count=len(rows), unresolved_count=0)
    save_state(state, state_file)
    print(f"Specifications complete: {len(all_specs)} records, {len(excluded_reviews)} explicit exclusions, "
          f"{checked} checked, {added} new, {updated} updated, {article_edits} article revision dates changed, "
          f"{reused} shared specification requests avoided", flush=True)
    return all_specs


def main():
    try:
        with exclusive_gsmarena_refresh():
            scrape_specs_from_csv("gsmarena_reviews.csv")
        return 0
    except (ScrapeError, OSError, ValueError) as exc:
        print(f"Scrape failed: {exc}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
