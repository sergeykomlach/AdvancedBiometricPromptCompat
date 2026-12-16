"""Shared request pacing and bounded retries for both GSMArena scraping stages."""
import json
import math
import os
import random
import time
from pathlib import Path
from dataclasses import dataclass
from email.utils import parsedate_to_datetime
from typing import Optional
from urllib.parse import urlparse

import requests

BASE_DOMAIN = "https://www.gsmarena.com/"
DEFAULT_USER_AGENT = (
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
    "(KHTML, like Gecko) Chrome/159.0.0.0 Safari/537.36"
)
DEFAULT_REQUEST_DELAY_SECONDS = 15.0


class ScrapeError(RuntimeError):
    pass


def select_user_agent():
    configured = os.environ.get("GSMARENA_USER_AGENT")
    if configured:
        return configured
    legacy = os.environ.get("GSMARENA_USER_AGENTS")
    if legacy is None:
        return DEFAULT_USER_AGENT
    pool = json.loads(legacy)
    if not isinstance(pool, list) or any(not isinstance(ua, str) or not ua.strip() for ua in pool):
        raise ValueError("GSMARENA_USER_AGENTS must be a JSON array of nonempty UA strings")
    return pool[0] if pool else DEFAULT_USER_AGENT


def validate_url(url):
    parsed = urlparse(url)
    if (parsed.scheme != "https" or parsed.hostname not in ("www.gsmarena.com", "gsmarena.com")
            or parsed.username or parsed.password or parsed.port not in (None, 443)):
        raise ScrapeError(f"Unexpected GSMArena URL: {url}")
    return url


@dataclass
class FetchOutcome:
    response: Optional[requests.Response]
    error: Optional[str] = None
    rate_limited: bool = False
    retry_after_seconds: Optional[float] = None
    retryable: bool = False


class PoliteHttpClient:
    def __init__(self, base_delay=DEFAULT_REQUEST_DELAY_SECONDS, max_delay=180.0, timeout=20, *,
                 retry_base_delay=1.0, session=None, session_factory=None):
        minimum = float(os.environ.get("GSMARENA_DELAY_MIN_SECONDS", base_delay))
        maximum = float(os.environ.get("GSMARENA_DELAY_MAX_SECONDS", minimum * 1.5))
        if not all(math.isfinite(x) for x in (minimum, maximum, max_delay)) or minimum < 0 or maximum < minimum or max_delay <= 0:
            raise ValueError("Invalid request delay range")
        if not math.isfinite(retry_base_delay) or retry_base_delay <= 0:
            raise ValueError("Retry base delay must be finite and positive")
        self.base_delay, self.delay_max, self.max_delay = minimum, maximum, max_delay
        self.retry_base_delay = max(minimum, retry_base_delay)
        default_connect, default_read = timeout if isinstance(timeout, tuple) else (min(timeout, 10), timeout)
        connect_timeout = float(os.environ.get("GSMARENA_CONNECT_TIMEOUT_SECONDS", default_connect))
        read_timeout = float(os.environ.get("GSMARENA_READ_TIMEOUT_SECONDS", default_read))
        if not all(math.isfinite(value) and value > 0 for value in (connect_timeout, read_timeout)):
            raise ValueError("Connection and read timeout must be finite positive seconds")
        self.timeout = (connect_timeout, read_timeout)
        self.default_headers = {
            "User-Agent": select_user_agent(),
            "Accept": "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
            "Accept-Language": "en-US,en;q=0.9",
        }
        factory = session_factory if session_factory is not None else requests.Session
        self.session = session if session is not None else factory()
        self.session.headers.update(self.default_headers)

    def __enter__(self):
        return self

    def __exit__(self, *args):
        self.session.close()

    def sleep(self, seconds):
        if seconds > 0:
            time.sleep(seconds)

    @staticmethod
    def _parse_retry_after(value):
        if not value:
            return None
        try:
            if value.strip().isdigit():
                seconds = float(value)
            else:
                date = parsedate_to_datetime(value)
                if date.tzinfo is None:
                    return None
                seconds = date.timestamp() - time.time()
            return max(0.0, seconds) if math.isfinite(seconds) else None
        except (ValueError, TypeError, OverflowError):
            return None

    def get_once(self, url, headers=None, minimum_wait=0):
        validate_url(url)
        # Pacing covers EVERY request: review -> specs, errors and retries.
        self.sleep(max(minimum_wait, random.uniform(self.base_delay, self.delay_max)))
        try:
            response = self.session.get(url, headers=headers, timeout=self.timeout, allow_redirects=False)
        except (requests.Timeout, requests.ConnectionError) as exc:
            return FetchOutcome(None, str(exc), retryable=True)
        except requests.RequestException as exc:
            return FetchOutcome(None, str(exc))
        status = response.status_code
        retry_after = self._parse_retry_after(response.headers.get("Retry-After"))
        content = response.text[:200_000].lower()
        if (response.headers.get("cf-mitigated", "").lower() == "challenge"
                or any(marker in content for marker in ("/cdn-cgi/challenge-platform/", "g-recaptcha", "hcaptcha.com/", "<title>just a moment"))):
            return FetchOutcome(response, "Access challenge received; stop and retry later")
        if status == 403:
            cooldown = f"; Retry-After={retry_after:.0f}s" if retry_after is not None else ""
            return FetchOutcome(response, f"HTTP 403; access denied{cooldown}", retry_after_seconds=retry_after)
        if status == 429:
            if retry_after is None:
                return FetchOutcome(response, "HTTP 429 without a usable Retry-After; stopped", rate_limited=True)
            return FetchOutcome(response, "HTTP 429", rate_limited=True, retry_after_seconds=retry_after, retryable=True)
        if "<title>access denied" in content:
            return FetchOutcome(response, "Access denied without a retryable blocking status")
        if status in (500, 502, 503, 504):
            return FetchOutcome(response, f"HTTP {status}", retry_after_seconds=retry_after, retryable=True)
        if status != 200:
            # Redirects can lead to challenge/login/foreign endpoints; do not follow implicitly.
            return FetchOutcome(response, f"HTTP {status}; stopped without retry")
        return FetchOutcome(response)

    def get_with_retry(self, url, headers=None, max_attempts=5):
        if not isinstance(max_attempts, int) or not 1 <= max_attempts <= 5:
            raise ValueError("max_attempts must be an integer from 1 to 5 (including the first request)")
        wait = 0.0
        for attempt in range(max_attempts):
            outcome = self.get_once(url, headers, minimum_wait=wait)
            if not outcome.error or not outcome.retryable or attempt + 1 == max_attempts:
                return outcome
            # Never shorten Retry-After. Long server cooldowns stop this run, instead of sleeping
            # for hours or sending another request before the server's requested time.
            if outcome.retry_after_seconds is not None and outcome.retry_after_seconds > self.max_delay:
                outcome.error += f"; Retry-After={outcome.retry_after_seconds:.0f}s exceeds this run's wait budget; resume later"
                return outcome
            backoff = min(self.retry_base_delay * 2 ** (attempt + 1), self.max_delay)
            local_wait = min(backoff + random.uniform(0, min(5.0, backoff * 0.2)), self.max_delay)
            wait = max(local_wait, outcome.retry_after_seconds or 0)
            if outcome.response is not None:
                outcome.response.close()
            print(f"Request failed ({outcome.error}); attempt {attempt + 2}/{max_attempts} no sooner than {wait:.1f}s")

    def get_html(self, url):
        outcome = self.get_with_retry(url)
        diagnostics = os.environ.get("GSMARENA_DIAGNOSTICS_DIR")
        if diagnostics and outcome.response is not None:
            target = Path(diagnostics)
            target.mkdir(parents=True, exist_ok=True)
            (target / "last_response.html").write_bytes(outcome.response.content)
            (target / "last_response.json").write_text(json.dumps({
                "url": url, "status": outcome.response.status_code, "error": outcome.error
            }, indent=2), encoding="utf-8")
        if outcome.error or outcome.response is None:
            raise ScrapeError(f"{url}: {outcome.error or 'No response'}")
        return outcome.response.content
