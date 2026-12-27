import json
import os
import sqlite3
import subprocess
import sys
import tempfile
import time
import unittest
from contextlib import closing
from pathlib import Path
from textwrap import dedent
from urllib.parse import parse_qs, urlparse
from unittest.mock import Mock, patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import requests
import fixed_phone_review_url_scraper as reviews
import fixed_phone_specs_scraper as specs
import gsmarena_scrape as pipeline
from gsmarena_http import PoliteHttpClient, ScrapeError, select_user_agent
from gsmarena_io import load_json, save_json

REVIEW_URL = "https://www.gsmarena.com/phone-review-1234.php"
SPEC_URL = "https://www.gsmarena.com/phone-12345.php"
SPEC_BODY = b'''<h1 class="specs-phone-name-title">Phone</h1><div id="specs-list">
<table><tr><th>Network</th><td class="ttl">Technology</td><td class="nfo">GSM</td></tr></table>
<table><tr><th>Features</th><td class="ttl">Sensors</td><td class="nfo">Fingerprint (side-mounted)</td></tr></table>
</div>'''
SPEC_HTML = f'<link rel="canonical" href="{SPEC_URL}">'.encode() + SPEC_BODY


def index_html(url=REVIEW_URL, next_page=None, title="Phone", summary=""):
    next_link = f'<a href="reviews.php3?iPage={next_page}">Next</a>' if next_page else ""
    return f'<div class="review-item"><h3><a href="{url}">{title}</a></h3><p>{summary}</p></div>{next_link}'.encode()


def response(status=200, body=b"<html>ok</html>", **headers):
    value = requests.Response()
    value.status_code = status
    value._content = body
    value.headers.update(headers)
    return value


class HttpTests(unittest.TestCase):
    def test_optional_diagnostics_keep_response_for_parser_failure_investigation(self):
        with tempfile.TemporaryDirectory() as directory, patch.dict(os.environ, {"GSMARENA_DIAGNOSTICS_DIR": directory}):
            session = Mock(headers={})
            session.get.return_value = response(body=b"<html>Actual review markup</html>")
            with patch("gsmarena_http.time.sleep"):
                self.assertEqual(b"<html>Actual review markup</html>",
                    PoliteHttpClient(session=session).get_html(REVIEW_URL))
            self.assertEqual(b"<html>Actual review markup</html>", (Path(directory) / "last_response.html").read_bytes())
            self.assertEqual(REVIEW_URL, json.loads((Path(directory) / "last_response.json").read_text())["url"])

    def setUp(self):
        self.env = patch.dict(os.environ, {}, clear=True)
        self.env.start()
        self.addCleanup(self.env.stop)
        self.session = Mock(headers={})
        self.sleeper = patch("gsmarena_http.time.sleep").start()
        self.addCleanup(patch.stopall)

    def client(self, *responses):
        self.session.get.side_effect = responses
        return PoliteHttpClient(base_delay=10, session=self.session, session_factory=lambda: self.session)

    def test_every_request_including_review_to_specs_is_paced(self):
        http = self.client(response(), response())
        http.get_html(REVIEW_URL)
        http.get_html(SPEC_URL)
        self.assertEqual(2, self.sleeper.call_count)
        for call in self.sleeper.call_args_list:
            self.assertTrue(10 <= call.args[0] <= 15)
        self.assertFalse(self.session.get.call_args.kwargs["allow_redirects"])

    def test_connect_and_read_timeouts_are_configured_separately(self):
        with patch.dict(os.environ, {"GSMARENA_CONNECT_TIMEOUT_SECONDS": "4", "GSMARENA_READ_TIMEOUT_SECONDS": "17"}):
            self.client(response()).get_html(REVIEW_URL)
        self.assertEqual((4, 17), self.session.get.call_args.kwargs["timeout"])

    def test_explicit_pacing_overrides_defaults_without_changing_timeouts(self):
        self.session.get.return_value = response()
        with patch.dict(os.environ, {"GSMARENA_DELAY_MIN_SECONDS": "20", "GSMARENA_DELAY_MAX_SECONDS": "35"}):
            with patch("gsmarena_http.random.uniform", return_value=25) as jitter:
                PoliteHttpClient(session=self.session).get_html(REVIEW_URL)
        jitter.assert_called_once_with(20, 35)
        self.sleeper.assert_called_once_with(25)
        self.assertEqual((10, 20), self.session.get.call_args.kwargs["timeout"])

    def test_invalid_timeouts_fail_without_an_http_request(self):
        for value in ("0", "-1", "nan", "inf"):
            with self.subTest(value=value), patch.dict(os.environ, {"GSMARENA_READ_TIMEOUT_SECONDS": value}):
                with self.assertRaisesRegex(ValueError, "timeout"):
                    self.client()
        self.session.get.assert_not_called()

    def test_retry_after_is_a_minimum_wait(self):
        http = self.client(response(429, **{"Retry-After": "90"}), response())
        self.assertIsNone(http.get_with_retry(REVIEW_URL).error)
        self.assertGreaterEqual(self.sleeper.call_args_list[1].args[0], 90)

    def test_long_retry_after_stops_without_early_retry(self):
        http = self.client(response(429, **{"Retry-After": "3600"}))
        outcome = http.get_with_retry(REVIEW_URL)
        self.assertIn("3600", outcome.error)
        self.assertEqual(1, self.session.get.call_count)
        self.assertEqual(1, self.sleeper.call_count)

    def test_rate_limit_without_retry_advice_stops_without_changing_session(self):
        self.session.get.return_value = response(429)
        factory = Mock(return_value=Mock(headers={}))
        http = PoliteHttpClient(base_delay=10, session=self.session, session_factory=factory)
        self.assertIn("HTTP 429", http.get_with_retry(REVIEW_URL).error)
        self.session.get.assert_called_once()
        factory.assert_not_called()

    def test_retry_after_http_date_and_invalid_values(self):
        with patch("gsmarena_http.time.time", return_value=0):
            self.assertEqual(120, PoliteHttpClient._parse_retry_after("Thu, 01 Jan 1970 00:02:00 GMT"))
        self.assertIsNone(PoliteHttpClient._parse_retry_after("not-a-date"))
        self.assertIsNone(PoliteHttpClient._parse_retry_after("Thu, 01 Jan 1970 00:02:00"))

    def test_no_sleep_after_last_failed_attempt(self):
        http = self.client(*(response(503) for _ in range(5)))
        self.assertTrue(http.get_with_retry(REVIEW_URL).error)
        self.assertEqual(5, self.session.get.call_count)
        self.assertEqual(5, self.sleeper.call_count)

    def test_backoff_including_jitter_stays_within_the_wait_budget(self):
        self.session.get.side_effect = [response(503) for _ in range(4)] + [response()]
        with patch("gsmarena_http.random.uniform", side_effect=lambda _minimum, maximum: maximum):
            self.assertIsNone(PoliteHttpClient(session=self.session).get_with_retry(REVIEW_URL).error)

        self.assertEqual([33.75, 50, 95, 180, 180], [call.args[0] for call in self.sleeper.call_args_list])

    def test_authentication_permanent_errors_and_redirect_are_not_retried(self):
        for status in (401, 404, 410, 451, 302):
            with self.subTest(status=status):
                self.session.reset_mock()
                http = self.client(response(status))
                with self.assertRaises(ScrapeError):
                    http.get_html(REVIEW_URL)
                self.assertEqual(1, self.session.get.call_count)

    def test_challenge_even_with_200_or_503_stops(self):
        for status in (200, 403, 429, 503):
            with self.subTest(status=status):
                self.session.reset_mock()
                http = self.client(response(status, b"<title>Just a moment...</title>"))
                self.assertIn("challenge", http.get_with_retry(REVIEW_URL).error)
                self.assertEqual(1, self.session.get.call_count)

    def test_temporary_failure_retries_but_keeps_one_user_agent(self):
        with patch.dict(os.environ, {"GSMARENA_USER_AGENTS": '["UA A", "UA B"]'}):
            http = self.client(requests.Timeout("timeout"), response(503), response())
            self.assertIsNone(http.get_with_retry(REVIEW_URL).error)
            self.assertEqual(3, self.session.get.call_count)
            self.assertEqual("UA A", self.session.headers["User-Agent"])

    def test_user_agent_override_and_pool_validation(self):
        with patch.dict(os.environ, {"GSMARENA_USER_AGENT": "Pinned UA", "GSMARENA_USER_AGENTS": "invalid"}):
            self.assertEqual("Pinned UA", select_user_agent())
        with patch.dict(os.environ, {"GSMARENA_USER_AGENTS": '[""]'}):
            with self.assertRaises(ValueError):
                select_user_agent()

    def test_foreign_url_never_sends_a_request(self):
        http = self.client()
        with self.assertRaises(ScrapeError):
            http.get_html("https://example.org/phone-12345.php")
        self.session.get.assert_not_called()

    def test_owned_session_is_closed_on_failure(self):
        with self.assertRaises(ScrapeError):
            with self.client(response(404)) as http:
                http.get_html(REVIEW_URL)
        self.session.close.assert_called_once()

    def test_plain_403_stops_without_rotating_the_user_agent_or_session(self):
        first = Mock(headers={}, cookies={"blocked": "old"})
        second = Mock(headers={}, cookies={})
        first.get.return_value = response(403, b"<title>Access denied</title>")
        second.get.return_value = response()
        factory = Mock(return_value=second)
        with patch.dict(os.environ, {"GSMARENA_USER_AGENTS": '["UA A", "UA B"]'}):
            with PoliteHttpClient(base_delay=10, session=first, session_factory=factory) as http:
                self.assertIn("HTTP 403", http.get_with_retry(REVIEW_URL).error)
                self.assertEqual("UA A", first.headers["User-Agent"])
                self.assertIs(http.session, first)
                first.get.assert_called_once()
                factory.assert_not_called()
        first.close.assert_called_once()
        second.close.assert_not_called()

    def test_retryable_server_errors_and_rate_limits_share_one_attempt_budget(self):
        self.session.get.side_effect = [response(503), response(429, **{"Retry-After": "20"}),
                                        response(502), response(429, **{"Retry-After": "30"}), response(503)]
        factory = Mock()
        with PoliteHttpClient(base_delay=10, session=self.session, session_factory=factory) as http:
            self.assertIn("HTTP 503", http.get_with_retry(REVIEW_URL).error)
            self.assertEqual(5, self.session.get.call_count)
            self.assertEqual(5, self.sleeper.call_count)
            factory.assert_not_called()
        self.session.close.assert_called_once()

    def test_long_retry_after_on_403_does_not_reset_or_retry(self):
        self.session.get.return_value = response(403, **{"Retry-After": "3600"})
        factory = Mock()
        http = PoliteHttpClient(base_delay=10, session=self.session, session_factory=factory)
        self.assertIn("3600", http.get_with_retry(REVIEW_URL).error)
        factory.assert_not_called()
        self.session.close.assert_not_called()
        self.assertEqual(1, self.session.get.call_count)

    def test_challenge_header_stops_without_retry(self):
        self.session.get.return_value = response(403, **{"cf-mitigated": "challenge"})
        factory = Mock()
        http = PoliteHttpClient(base_delay=10, session=self.session, session_factory=factory)
        self.assertIn("challenge", http.get_with_retry(REVIEW_URL).error)
        factory.assert_not_called()
        self.assertEqual(1, self.session.get.call_count)

    def test_explicit_user_agent_is_preserved_when_retrying_a_rate_limit(self):
        for per_request in (False, True):
            with self.subTest(per_request=per_request):
                session = Mock(headers={}, get=Mock(side_effect=[response(429, **{"Retry-After": "60"}), response()]))
                factory = Mock()
                env = {} if per_request else {"GSMARENA_USER_AGENT": "Pinned UA"}
                headers = {"user-agent": "Pinned UA"} if per_request else None
                with patch.dict(os.environ, env):
                    http = PoliteHttpClient(base_delay=10, session=session, session_factory=factory)
                    self.assertIsNone(http.get_with_retry(REVIEW_URL, headers=headers).error)
                    self.assertEqual(2, session.get.call_count)
                    if per_request:
                        self.assertEqual([headers, headers], [call.kwargs["headers"] for call in session.get.call_args_list])
                    else:
                        self.assertEqual("Pinned UA", session.headers["User-Agent"])
                    factory.assert_not_called()

    def test_legacy_user_agent_list_selects_its_first_profile(self):
        with patch.dict(os.environ, {"GSMARENA_USER_AGENTS": '["UA A", "UA B"]'}):
            self.assertEqual("UA A", select_user_agent())

    def test_default_user_agent_matches_windows_chrome(self):
        with PoliteHttpClient(session=self.session):
            self.assertEqual(
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                "(KHTML, like Gecko) Chrome/159.0.0.0 Safari/537.36",
                self.session.headers["User-Agent"],
            )

    def test_max_attempts_cannot_exceed_five(self):
        http = self.client()
        for attempts in (0, 6, 1.5):
            with self.assertRaises(ValueError):
                http.get_with_retry(REVIEW_URL, max_attempts=attempts)
        self.session.get.assert_not_called()

    def test_single_attempt_does_not_retry_a_rate_limit(self):
        self.session.get.return_value = response(429, **{"Retry-After": "60"})
        factory = Mock()
        http = PoliteHttpClient(base_delay=10, session=self.session, session_factory=factory)
        self.assertTrue(http.get_with_retry(REVIEW_URL, max_attempts=1).error)
        factory.assert_not_called()
        self.assertEqual(1, self.sleeper.call_count)


class ScraperTests(unittest.TestCase):
    def setUp(self):
        environment = patch.dict(os.environ)
        environment.start()
        self.addCleanup(environment.stop)
        for key in list(os.environ):
            if key.startswith("GSMARENA_"):
                del os.environ[key]
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)

    def record(self):
        return {"phone_name": "Phone", "Features": {"Sensors": "Fingerprint"},
                "_metadata": {"review_url": REVIEW_URL, "spec_url": SPEC_URL, "phone_name": "Phone"}}

    def device_card(self, url):
        return {"phone_name": "Other Phone", "Features": {"Sensors": "Accelerometer"},
                "Misc": {"Models": "Other-123"}, "_metadata": {
                    "phone_name": "Other Phone", "spec_source": "device_only", "spec_url": url, "review_url": url}}

    def article(self, title, extra="", canonical=REVIEW_URL, body="Recognized article content."):
        return (f'<link rel="canonical" href="{canonical}"><div class="article-info">'
                f'<h1 class="article-info-name">{title}</h1>{extra}</div>'
                f'<div id="review-body">{body}</div>').encode()

    def paged_index(self, urls):
        def get_page(url):
            page = int(parse_qs(urlparse(url).query)["iPage"][0])
            return index_html(urls[page - 1], next_page=len(urls) if page < len(urls) else None)

        return Mock(get_html=Mock(side_effect=get_page))

    def run_review_pipeline(self, http):
        with patch.dict(os.environ, {"GSMARENA_SPECS_ONLY": "0"}):
            return pipeline.run(self.root, http)

    def run_device_specs_only(self, http, folder=None):
        with patch.dict(os.environ, {"GSMARENA_SPECS_ONLY": "1", "GSMARENA_FORCE_REFRESH": "1",
                                     "GSMARENA_FULL_INDEX": "1", "GSMARENA_PAGE_CACHE_DIR": ""}):
            return pipeline.run(folder or self.root, http)

    def device_spec_page(self, url=SPEC_URL, technology=b"LTE"):
        return f'<link rel="canonical" href="{url}">'.encode() + SPEC_BODY.replace(b"GSM", technology)

    def test_honor_magic_vs_is_not_a_comparison_article(self):
        for title in ("Honor Magic Vs review", "Honor Magic Vs hands-on review", "Honor Magic Vs 5G review",
                      "Honor Magic Vs Pro review", "MWC 2023: Honor Magic Vs Pro hands-on: First look"):
            html = self.article(title, f'<li class="meta-link-specs"><a href="{SPEC_URL}">Honor Magic Vs</a></li>')
            self.assertEqual(SPEC_URL, specs.find_spec_url_from_review(REVIEW_URL,
                Mock(get_html=Mock(return_value=html))))

    def test_renamed_comparison_is_not_a_single_primary_phone(self):
        html = self.article("Apple iPhone 8 Plus vs. Samsung Galaxy Note8 blind camera shootout",
            f'<li class="meta-link-specs"><a href="{SPEC_URL}">First phone</a></li>')
        with self.assertRaisesRegex(ScrapeError, "comparison_article"):
            specs.find_spec_url_from_review(REVIEW_URL, Mock(get_html=Mock(return_value=html)))

    def test_event_prefix_keeps_explicit_multi_device_classification(self):
        html = self.article("Samsung at IFA 2017: Gear Sport, Fit2 Pro, IconX (2018) hands-on review")
        with self.assertRaisesRegex(ScrapeError, "multi_device_article"):
            specs.find_spec_url_from_review(REVIEW_URL, Mock(get_html=Mock(return_value=html)))

    def test_single_device_at_an_event_remains_eligible(self):
        html = self.article("Samsung at IFA 2017: Gear Sport hands-on review",
            f'<li class="meta-link-specs"><a href="{SPEC_URL}">Gear Sport</a></li>')
        self.assertEqual(SPEC_URL, specs.find_spec_url_from_review(REVIEW_URL, Mock(get_html=Mock(return_value=html))))

    def test_wearable_without_standalone_specsheet_is_accounted_for(self):
        for tag in ("Smart wearables", "Wear OS"):
            with self.subTest(tag=tag):
                html = self.article("Watch review", f'<div class="article-tags"><a><b>{tag}</b></a></div>',
                    body=f'<a href="{SPEC_URL}">Another device mentioned in prose</a>')
                with self.assertRaisesRegex(ScrapeError, "no_standalone_specifications"):
                    specs.find_spec_url_from_review(REVIEW_URL, Mock(get_html=Mock(return_value=html)))

    def test_wearable_with_a_primary_specsheet_remains_eligible(self):
        html = self.article("Watch review", '<div class="article-tags"><a>Smart wearables</a></div>'
            f'<li class="meta-link-specs"><a href="{SPEC_URL}">Watch</a></li>')
        self.assertEqual(SPEC_URL, specs.find_spec_url_from_review(REVIEW_URL, Mock(get_html=Mock(return_value=html))))

    def inline_summary(self, name="MOQI i7s"):
        return (f'<h3 class="article-blurb-title">{name} specs</h3><ul class="article-blurb">'
                '<li><b>Body:</b>Plastic, 280 grams</li><li><b>OS:</b>Android 8.1</li>'
                '<li><b>Battery:</b>6000 mAh</li></ul>')

    def test_inline_spec_summary_is_collected_without_another_http_request(self):
        source = self.root / "reviews.csv"
        reviews.save_to_csv([{"phone_name": "MOQI i7s review", "review_url": REVIEW_URL}], source)
        html = self.article("MOQI i7s Android game console review", body=self.inline_summary())
        http = Mock(get_html=Mock(return_value=html))
        result = specs.scrape_specs_from_csv(source, output_file=self.root / "specs.json",
            output_csv=self.root / "specs.csv", state_file=self.root / "state.json", client=http)
        self.assertEqual(1, http.get_html.call_count)
        self.assertEqual("MOQI i7s", result[0]["phone_name"])
        self.assertEqual("Android 8.1", result[0]["Review specifications"]["OS"])
        self.assertEqual("review_inline", result[0]["_metadata"]["spec_source"])
        self.assertEqual("inline_summary", result[0]["_metadata"]["spec_scope"])
        self.assertEqual(REVIEW_URL, result[0]["_metadata"]["spec_url"])

    def test_two_inline_device_summaries_remain_ambiguous(self):
        html = self.article("Device A and Device B review", body=self.inline_summary("Device A") + self.inline_summary("Device B"))
        with self.assertRaises(ScrapeError):
            specs.find_spec_url_from_review(REVIEW_URL, Mock(get_html=Mock(return_value=html)))

    def test_inline_base_model_cannot_supply_a_variant_review(self):
        html = self.article("Samsung Galaxy S6 edge review", body=self.inline_summary("Samsung Galaxy S6"))
        with self.assertRaises(ScrapeError):
            specs.find_spec_url_from_review(REVIEW_URL, Mock(get_html=Mock(return_value=html)))

    def test_inline_key_features_accepts_colon_outside_bold_label(self):
        body = ('<h3 class="article-blurb-title">Apple TV 4K Key Features</h3>'
            '<ul class="article-blurb"><li><b>Chipset</b>: Apple A10X</li>'
            '<li><b>Memory:</b>3GB RAM</li><li><b>Video:</b>4K HDR</li></ul>')
        html = self.article("Apple TV 4K review", body=body)
        parsed = specs.scrape_specifications(REVIEW_URL, Mock(), html=html)
        self.assertEqual("Apple TV 4K", parsed["phone_name"])
        self.assertEqual("Apple A10X", parsed["Review specifications"]["Chipset"])

    def test_inline_review_tagline_does_not_change_the_model(self):
        html = self.article("Doogee Mix review: Dress to impress", body=self.inline_summary("Doogee Mix"))
        self.assertEqual("Doogee Mix", specs.scrape_specifications(REVIEW_URL, Mock(), html=html)["phone_name"])

    def test_inline_selects_one_exact_model_among_multiple_summaries(self):
        body = (self.inline_summary("Moto Z Droid Edition") + self.inline_summary("Moto Z Force Droid Edition")).replace(" specs</h3>", " at a glance:</h3>")
        html = self.article("Moto Z Force Droid Edition hands-on: First look", body=body)
        self.assertEqual("Moto Z Force Droid Edition", specs.scrape_specifications(REVIEW_URL, Mock(), html=html)["phone_name"])

    def test_inline_nested_list_wrapper_and_unlabelled_facts_are_preserved(self):
        body = ('<h3 class="article-blurb-title">Sony Xperia X Performance at a glance:</h3>'
            '<ul class="article-blurb"><ul><li>5-inch LCD display</li><li><b>Front camera</b>: 13MP</li>'
            '<li>No fingerprint sensor on US model</li></ul></ul>')
        html = self.article("Sony Xperia X Performance hands-on: Second encounter", body=body)
        fields = specs.scrape_specifications(REVIEW_URL, Mock(), html=html)["Review specifications"]
        self.assertEqual("5-inch LCD display", fields["Feature 1"])
        self.assertEqual("13MP", fields["Front camera"])
        self.assertEqual("No fingerprint sensor on US model", fields["Feature 3"])
        self.assertNotIn("Sensors", fields)

    def test_verified_inline_model_corrections_are_limited_to_exact_source(self):
        cases = [
            ("https://www.gsmarena.com/huawei_mate_book_mwc_2016-review-1389.php", "Huawei Mate Book", "Huawei Media Book", "Huawei Mate Book"),
            ("https://www.gsmarena.com/letv_le_1s_hands_on-review-1373.php", "LeTV (LeEco) Le 1s", "LeTV Le 1s", "LeTV Le 1s"),
            ("https://www.gsmarena.com/pebble_time-review-1265.php", "Pebble Time", "Key features", "Pebble Time"),
            ("https://www.gsmarena.com/htc_re_camera-review-1179.php", "HTC Re camera", "Key features", "HTC Re camera"),
            ("https://www.gsmarena.com/samsung_galaxy_note_ii_n7100-review-806.php", "Samsung Galaxy Note II", "Samsung Galaxy Note  II N7100", "Samsung Galaxy Note II N7100"),
        ]
        for url, heading, summary, expected in cases:
            with self.subTest(url=url):
                html = self.article(heading + " hands-on: First look", canonical=url, body=self.inline_summary(summary))
                parsed = specs.scrape_specifications(url, Mock(), html=html)
                self.assertEqual(expected, parsed["phone_name"])
                wrong_source = self.article(heading + " hands-on: First look", body=self.inline_summary(summary))
                with self.assertRaises(ScrapeError):
                    specs.scrape_specifications(REVIEW_URL, Mock(), html=wrong_source)

    def test_verified_editorial_title_variants_are_accounted_for(self):
        for title in ("Our mobile chipset guide: The 2017 edition", "Introducing time-saver reviews",
            "SmartSensor Image Stabilization and Super VOOC: Oppo at MWC 2016", "Amazon Kindle Fire HD hands-on: First look",
            "Pop Up, Start, First and Idol 3C hands-on: Alcatel Day 2", "GSMArena.com turns 15: A video trip down memory lane",
            "Samsung Galaxy S6 and S6 edge video review", "Charge test: Battle of the fast chargers",
            "Galaxy shootout: Blind camera test", "Samsung Galaxy S6 and S6 edge preview: Closer encounter",
            "MWC 2015: HTC One M9, Grip hands-on", "MWC 2015: Samsung Galaxy S6 and S6 edge hands-on",
            "CES 2014: Various brands overview", "Samsung Galaxy S III Jelly Bean preview: First look",
            "GSMArena feature labs: The tests", "Fashion phones overview: Man’s best friend",
            "Mobile phones go scalp hunting: The Red List", "MWC 2010: Microsoft Windows Phone 7 Series",
            "Sony Ericsson Media Go review: First look", "MWC 2009: The top 7 things we wish we took home",
            "Samsung G800 launch event: A night at the museum", "GSMArena feature lab: Enter new goodies",
            "Dual SIM review: Mobiles go two-in-one"):
            with self.subTest(title=title), self.assertRaisesRegex(ScrapeError, "Non-device review"):
                specs.find_spec_url_from_review(REVIEW_URL, Mock(get_html=Mock(return_value=self.article(title))))

    def test_editorial_device_links_are_not_exported_as_the_article_device(self):
        html = self.article("MWC 2009: The top 7 things we wish we took home",
            body='<a href="http://www.gsmarena.com/samsung_i8910_omnia_hd-2691.php">Specifications</a>')
        with self.assertRaisesRegex(ScrapeError, "editorial"):
            specs.find_spec_url_from_review(REVIEW_URL, Mock(get_html=Mock(return_value=html)))

    def test_verified_roundup_and_multi_device_reviews_are_excluded(self):
        cases = {
            "Best-sounding phones and tablets we tested in 2025": "roundup",
            "Best US market phones of 2023 - buyer’s guide": "buying_guide",
            "AI Object Removal - which phone is best?": "comparison_article",
            "Motorola Edge 50 and Edge 50 Neo hands-on review": "multi_device_article",
            "Xiaomi Mix Flip and Mix Fold 4 hands-on review": "multi_device_article",
            "Galaxy Z Fold5, Z Flip5, Watch6, Tab S9 hands-on review": "multi_device_article",
            "Samsung Galaxy Z Fold4 and Z Flip4 hands-on review": "multi_device_article",
            "Which cameraphone is king of natural bokeh?": "comparison_article",
            "Realme GT Explorer Master & GT Master hands-on review": "multi_device_article",
            "Samsung Galaxy Z Fold3 and Z Flip3 hands-on review": "multi_device_article",
        }
        links = (f'<li class="meta-link-specs"><a href="{SPEC_URL}">First phone</a></li>'
                 '<li class="meta-link-specs"><a href="other-23456.php">Other phone</a></li>')
        for title, reason in cases.items():
            with self.subTest(title=title):
                html = self.article(title, "" if reason == "comparison_article" else links)
                with self.assertRaises(specs.NonDeviceReview) as excluded:
                    specs.find_spec_url_from_review(REVIEW_URL, Mock(get_html=Mock(return_value=html)))
                self.assertEqual(reason, excluded.exception.reason)

    def test_legacy_unclassed_summary_requires_named_spec_heading(self):
        body = self.inline_summary("Samsung Galaxy A3").replace(' class="article-blurb-title"', '').replace(' class="article-blurb"', '')
        html = self.article("Samsung Galaxy A3 preview: First look", body=body)
        self.assertEqual("Samsung Galaxy A3", specs.scrape_specifications(REVIEW_URL, Mock(), html=html)["phone_name"])
        unrelated = self.article("Samsung Galaxy A3 preview", body=body.replace("Samsung Galaxy A3 specs", "Samsung Galaxy A3"))
        with self.assertRaises(ScrapeError):
            specs.scrape_specifications(REVIEW_URL, Mock(), html=unrelated)

    def test_omitted_li_end_tags_do_not_merge_adjacent_spec_fields(self):
        heading = '<h3>Samsung I9300 Galaxy S III at a glance:</h3>'
        for source_heading in (heading, '<p>' + heading + '</p>'):
            with self.subTest(heading=source_heading):
                body = source_heading + '<ul><li><b>General:</b>GSM<li><b>Display:</b>AMOLED<li><b>Sensors:</b>Fingerprint</ul>'
                html = self.article("Samsung I9300 Galaxy S III preview: First look", body=body)
                fields = specs.scrape_specifications(REVIEW_URL, Mock(), html=html)["Review specifications"]
                self.assertEqual({"General": "GSM", "Display": "AMOLED", "Sensors": "Fingerprint"}, fields)

    def test_real_nested_notes_remain_with_their_own_specification(self):
        body = ('<h3 class="article-blurb-title">Phone specs</h3><ul class="article-blurb">'
            '<li><b>Sensors:</b>Fingerprint<ul><li>Not available in US model</li></ul></li>'
            '<li><b>Display:</b>AMOLED</li><li><b>Battery:</b>4000 mAh</li></ul>')
        html = self.article("Phone review", body=body)
        fields = specs.scrape_specifications(REVIEW_URL, Mock(), html=html)["Review specifications"]
        self.assertEqual("Fingerprint Not available in US model", fields["Sensors"])
        self.assertEqual("AMOLED", fields["Display"])
        self.assertEqual(3, len(fields))

    def test_os_article_subtitles_preserve_single_phone_reviews(self):
        for title in ("Windows 10 for phones preview: First look", "Windows Phone 8.1 review: Major league"):
            with self.assertRaisesRegex(ScrapeError, "software_article"):
                specs.find_spec_url_from_review(REVIEW_URL, Mock(get_html=Mock(return_value=self.article(title))))
        phone = self.article("HTC Windows Phone 8X review: First look", f'<li class="meta-link-specs"><a href="{SPEC_URL}">HTC</a></li>')
        self.assertEqual(SPEC_URL, specs.find_spec_url_from_review(REVIEW_URL, Mock(get_html=Mock(return_value=phone))))

    def test_verified_prose_only_devices_are_explicitly_accounted_for(self):
        for title in ("The Card phone review: The future is modular", "Zopo Speed 8 hands-on: Zopo at MWC 2016",
                      "HTC One hands-on: First look", "Samsung I9300 Galaxy S III hands-on: First look",
                      "Samsung Galaxy Note hands-on: First look", "Samsung F480 preview: First look"):
            with self.subTest(title=title):
                with self.assertRaisesRegex(ScrapeError, "no_standalone_specifications"):
                    specs.find_spec_url_from_review(REVIEW_URL, Mock(get_html=Mock(return_value=self.article(title))))
                primary = self.article(title, f'<li class="meta-link-specs"><a href="{SPEC_URL}">Phone</a></li>')
                self.assertEqual(SPEC_URL, specs.find_spec_url_from_review(REVIEW_URL, Mock(get_html=Mock(return_value=primary))))

    def test_parser_failures_collect_remaining_phones_and_reuse_downloaded_source(self):
        source, state, output = self.root / "reviews.csv", self.root / "state.json", self.root / "specs.json"
        other = "https://www.gsmarena.com/other-review-2222.php"
        reviews.save_to_csv([{"phone_name": "Unknown", "review_url": REVIEW_URL},
                            {"phone_name": "Phone", "review_url": other}], source)
        unknown = self.article("Unknown phone review")
        recognized = self.article("Phone review", f'<li class="meta-link-specs"><a href="{SPEC_URL}">Phone</a></li>', canonical=other)
        with patch.dict(os.environ, {"GSMARENA_PAGE_CACHE_DIR": str(self.root / "pages")}):
            http = Mock(get_html=Mock(side_effect=[unknown, recognized, SPEC_HTML]))
            with self.assertRaisesRegex(ScrapeError, "Unresolved"):
                specs.scrape_specs_from_csv(source, output_file=output, output_csv=self.root / "out.csv", state_file=state, client=http)
            self.assertEqual(3, http.get_html.call_count)
            self.assertEqual(other, load_json(output, list)[0]["_metadata"]["review_url"])
            self.assertIn(REVIEW_URL, load_json(state, dict)["unresolved_reviews"])
            self.assertFalse(load_json(state, dict)["complete"])
            retry = Mock(get_html=Mock(side_effect=AssertionError("Already downloaded source must be reused")))
            with self.assertRaisesRegex(ScrapeError, "Unresolved"):
                specs.scrape_specs_from_csv(source, output_file=output, output_csv=self.root / "out.csv", state_file=state, client=retry)
            retry.get_html.assert_not_called()

    def test_corrupt_page_cache_is_not_silently_accepted(self):
        source = self.root / "reviews.csv"
        reviews.save_to_csv([{"phone_name": "Unknown", "review_url": REVIEW_URL}], source)
        with patch.dict(os.environ, {"GSMARENA_PAGE_CACHE_DIR": str(self.root / "pages")}):
            with self.assertRaises(ScrapeError):
                specs.scrape_specs_from_csv(source, output_file=self.root / "specs.json", state_file=self.root / "state.json",
                    client=Mock(get_html=Mock(return_value=self.article("Unknown phone review"))))
            paths = list((self.root / "pages").glob("*.html"))
            self.assertEqual(1, len(paths))
            paths[0].write_bytes(b"truncated")
            with self.assertRaisesRegex(ScrapeError, "cache"):
                specs.scrape_specs_from_csv(source, output_file=self.root / "specs.json", state_file=self.root / "state.json", client=Mock())

    def test_inline_model_must_belong_to_review_and_identity_must_match(self):
        for title, canonical in (("Different phone review", REVIEW_URL),
                                 ("MOQI i7s review", "https://www.gsmarena.com/wrong-review-9999.php")):
            html = self.article(title, canonical=canonical, body=self.inline_summary())
            with self.assertRaises(ScrapeError):
                specs.find_spec_url_from_review(REVIEW_URL, Mock(get_html=Mock(return_value=html)))

    def test_maker_directories_are_not_legacy_phone_candidates(self):
        html = self.article("Phone preview", body='<a href="samsung-phones-9.php">Samsung</a>'
                            '<a href="nokia_5140-587.php">Nokia 5140</a>')
        self.assertEqual("https://www.gsmarena.com/nokia_5140-587.php",
            specs.find_spec_url_from_review(REVIEW_URL, Mock(get_html=Mock(return_value=html))))

    def test_missing_article_identity_cannot_follow_a_spec_link(self):
        with self.assertRaisesRegex(ScrapeError, "identity"):
            specs.find_spec_url_from_review(REVIEW_URL,
                Mock(get_html=Mock(return_value=f'<a href="{SPEC_URL}">Specifications</a>'.encode())))

    def test_multiple_body_spec_links_are_not_reduced_to_the_first(self):
        html = self.article("Unknown device preview", body=f'<a href="{SPEC_URL}">Specifications</a>'
                            '<a href="other-23456.php">Specifications</a>')
        with self.assertRaisesRegex(ScrapeError, "unambiguous"):
            specs.find_spec_url_from_review(REVIEW_URL, Mock(get_html=Mock(return_value=html)))

    def test_primary_device_link_wins_over_sidebar_specs(self):
        html = self.article("Phone review", f'<a href="other-23456.php">Specifications</a>'
                            f'<li class="meta-link-specs"><a href="{SPEC_URL}">Phone</a></li>')
        self.assertEqual(SPEC_URL, specs.find_spec_url_from_review(REVIEW_URL, Mock(get_html=Mock(return_value=html))))

    def test_legacy_three_digit_device_id_is_supported(self):
        url = "https://www.gsmarena.com/nokia_5140-587.php"
        self.assertEqual(url, specs.find_spec_url_from_review(REVIEW_URL,
            Mock(get_html=Mock(return_value=self.article("Nokia 5140 review",
                body=f'<a href="{url}">Specifications</a>')))))

    def test_roundup_cannot_become_its_single_sidebar_phone(self):
        html = self.article("The best-sounding smartphones and tablets of 2024",
                            f'<a href="{SPEC_URL}">Phone</a>')
        with self.assertRaisesRegex(ScrapeError, "Non-device review"):
            specs.find_spec_url_from_review(REVIEW_URL, Mock(get_html=Mock(return_value=html)))

    def test_article_identity_mismatch_cannot_be_excluded(self):
        html = self.article("Android 12 review", canonical="https://www.gsmarena.com/other-review-9999.php")
        with self.assertRaisesRegex(ScrapeError, "identity"):
            specs.find_spec_url_from_review(REVIEW_URL, Mock(get_html=Mock(return_value=html)))

    def test_editorial_exclusion_is_checkpointed_and_not_refetched(self):
        source, state, output = self.root / "reviews.csv", self.root / "state.json", self.root / "specs.json"
        reviews.save_to_csv([{"phone_name": "Android 12 review", "review_url": REVIEW_URL}], source)
        save_json([dict(self.record(), _metadata=dict(self.record()["_metadata"],
            review_url="https://www.gsmarena.com/existing-review-9999.php"))], output)
        http = Mock(get_html=Mock(return_value=self.article("Android 12 review")))
        result = specs.scrape_specs_from_csv(source, output_file=output, output_csv=self.root / "specs.csv",
            state_file=state, client=http)
        self.assertEqual(1, len(result))
        saved = load_json(state, dict)
        self.assertTrue(saved["complete"])
        self.assertEqual("software_article", saved["excluded_reviews"][REVIEW_URL]["reason"])
        self.assertEqual("Android 12 review", saved["excluded_reviews"][REVIEW_URL]["title"])
        specs.scrape_specs_from_csv(source, output_file=output, output_csv=self.root / "specs.csv",
            state_file=state, client=http)
        self.assertEqual(1, http.get_html.call_count)

    def test_ordinary_phone_without_specs_is_still_an_error(self):
        html = self.article("Oppo Find X3 Pro review", '<a href="a-12345.php">A</a><a href="b-23456.php">B</a>')
        with self.assertRaises(ScrapeError):
            specs.find_spec_url_from_review(REVIEW_URL, Mock(get_html=Mock(return_value=html)))

    def test_duplicate_review_checkpoint_is_rejected(self):
        output = self.root / "specs.json"
        save_json([self.record(), self.record()], output)
        with self.assertRaisesRegex(ScrapeError, "Duplicate"):
            specs.load_existing_specs(output)

    def test_blog_is_not_a_device_in_stored_or_discovered_links(self):
        blog = "https://www.gsmarena.com/ios_beta_program_for_samsung_gear_s2_launched-blog-20126.php"
        self.assertIsNone(specs.standalone_device_reference(blog))
        self.assertIsNone(specs.standalone_device_reference(blog.replace("-blog-", "%2Dblog%2D")))
        article = self.article("Phone review", f'<li class="meta-link-specs"><a href="{blog}">Phone</a></li>')
        with self.assertRaisesRegex(ScrapeError, "unambiguous"):
            specs.find_spec_url_from_review(REVIEW_URL, Mock(), html=article)

    def test_review_must_verify_device_identity_before_replacing_compact_card(self):
        article = self.article("Phone review", f'<li class="meta-link-specs"><a href="{SPEC_URL}">Phone</a></li>')
        wrong = "https://www.gsmarena.com/other-22345.php"
        for index, page in enumerate((SPEC_BODY, self.device_spec_page(wrong),
                                      SPEC_HTML + f'<meta property="og:url" content="{wrong}">'.encode())):
            with self.subTest(index=index):
                root = self.root / str(index)
                root.mkdir()
                output = root / "specs.json"
                card = self.device_card(SPEC_URL)
                save_json([card], output)
                source = root / "reviews.csv"
                reviews.save_to_csv([{"phone_name": "Phone", "review_url": REVIEW_URL}], source)
                http = Mock(get_html=Mock(side_effect=[article, page]))
                with self.assertRaisesRegex(ScrapeError, "Unresolved review"):
                    specs.scrape_specs_from_csv(source, output_file=output, output_csv=root / "out.csv",
                                              state_file=root / "state.json", client=http, force_refresh=True)
                self.assertEqual([card], specs.load_existing_specs(output))
                self.assertFalse((root / "out.csv").exists())

    def test_device_card_is_replaced_by_first_real_review_even_after_checkpoint_recovery(self):
        published = self.root / "src/main/assets/devices/specifications.json"
        published.parent.mkdir(parents=True)
        old = self.device_card("https://www.gsmarena.com/previous_name-12345.php")
        other = self.device_card("https://www.gsmarena.com/other-4321.php")
        save_json([old, other], published)
        article = self.article("Phone", f'<li class="meta-link-specs"><a href="{SPEC_URL}">Phone</a></li>')
        http = Mock(get_html=Mock(side_effect=[index_html(), article, SPEC_HTML]))
        result = self.run_review_pipeline(http)
        self.assertEqual(2, len(result))
        self.assertIn(other, result)
        self.assertNotIn(old, result)
        self.assertIn(REVIEW_URL, {row["_metadata"]["review_url"] for row in result})
        # The published asset is still old when the audit has not published yet.
        with patch.dict(os.environ, {"GSMARENA_RECHECK_LIMIT": "0"}):
            recovered = self.run_review_pipeline(Mock(get_html=Mock(return_value=index_html())))
        self.assertEqual(result, recovered)
        self.assertEqual(result, load_json(self.root / "gsmarena_specifications.json", list))

    def test_compact_card_survives_device_refresh_and_forced_audit_without_extra_fetches(self):
        asset = self.root / "src/main/assets/devices/specifications.json"
        asset.parent.mkdir(parents=True)
        card = self.device_card("https://www.gsmarena.com/other-4321.php")
        save_json([self.record(), card], asset)
        http = Mock(get_html=Mock(return_value=self.device_spec_page()))
        result = self.run_device_specs_only(http)
        self.assertEqual(1, http.get_html.call_count)
        self.assertIn(card, result)
        self.assertIn("Other Phone", (self.root / "gsmarena_device_specifications.csv").read_text("utf-8"))
        article = self.article("Phone", f'<li class="meta-link-specs"><a href="{SPEC_URL}">Phone</a></li>')
        http = Mock(get_html=Mock(side_effect=[index_html(), article, SPEC_HTML]))
        with patch.dict(os.environ, {"GSMARENA_FORCE_REFRESH": "1", "GSMARENA_SPECS_ONLY": "0"}):
            result = pipeline.run(self.root, http, asset_max_bytes=10240)
        self.assertEqual(3, http.get_html.call_count)
        self.assertEqual(result, load_json(asset, list))
        self.assertIn(card, result)

    def test_device_card_requires_its_own_card_url_and_distinct_device_id(self):
        checkpoint = self.root / "specs.json"
        card = self.device_card(SPEC_URL)
        alias = self.device_card("https://www.gsmarena.com/alias-12345.php")
        save_json([card, alias], checkpoint)
        with self.assertRaisesRegex(ScrapeError, "Duplicate"):
            specs.load_existing_specs(checkpoint)
        card["_metadata"]["review_url"] = REVIEW_URL
        self.assertFalse(specs.valid_specification(card))
        self.assertFalse(specs.valid_specification(self.device_card(REVIEW_URL)))

    def test_pipeline_recovers_missing_checkpoint_records_from_published_asset(self):
        published = self.root / "src/main/assets/devices/specifications.json"
        published.parent.mkdir(parents=True)
        recovered = dict(self.record(), _metadata=dict(self.record()["_metadata"],
            review_url="https://www.gsmarena.com/older-review-9999.php"))
        save_json([self.record(), recovered], published)
        current = dict(self.record(), Features={"Sensors": "New sensor"})
        save_json([current], self.root / "gsmarena_specifications.json")
        with patch.dict(os.environ, {"GSMARENA_RECHECK_LIMIT": "0"}):
            result = self.run_review_pipeline(Mock(get_html=Mock(return_value=index_html())))
        self.assertEqual([current, recovered], result)

    def test_pipeline_defaults_to_device_specs_with_a_pending_full_audit(self):
        published = self.root / "src/main/assets/devices/specifications.json"
        published.parent.mkdir(parents=True)
        save_json([self.record()], published)
        audit = self.root / "gsmarena_specs_state.json"
        audit_bytes = b'{"complete": false, "force_refresh_id": "pending"}'
        audit.write_bytes(audit_bytes)
        http = Mock(get_html=Mock(return_value=self.device_spec_page()))

        with patch.dict(os.environ, {}, clear=True):
            result = pipeline.run(self.root, http)

        http.get_html.assert_called_once_with(SPEC_URL)
        self.assertEqual("LTE", result[0]["Network"]["Technology"])
        self.assertEqual(result, load_json(self.root / "gsmarena_device_specifications.json", list))
        self.assertEqual(audit_bytes, audit.read_bytes())
        self.assertFalse((self.root / "gsmarena_reviews.json").exists())

    def test_standalone_scrapers_pace_index_articles_and_specs(self):
        session = Mock(headers={})
        article = self.article("Phone review", f'<li class="meta-link-specs"><a href="{SPEC_URL}">Specs</a></li>')
        session.get.side_effect = [response(body=index_html()), response(body=article), response(body=SPEC_HTML)]
        source = self.root / "reviews.csv"
        with (
            patch("gsmarena_http.requests.Session", return_value=session),
            patch("gsmarena_http.time.sleep") as sleep,
            patch("gsmarena_http.random.uniform", side_effect=lambda minimum, _maximum: minimum) as jitter,
        ):
            rows = reviews.scrape_gsmarena_reviews(json_output=self.root / "reviews.json",
                                                   state_file=self.root / "index_state.json")
            reviews.save_to_csv(rows, source)
            specs.scrape_specs_from_csv(source, output_file=self.root / "specs.json",
                                        output_csv=self.root / "specs.csv", state_file=self.root / "specs_state.json")

        self.assertEqual([(18, 27), (22.5, 33.75), (22.5, 33.75)], [call.args for call in jitter.call_args_list])
        self.assertEqual([18, 22.5, 22.5], [call.args[0] for call in sleep.call_args_list])

    def test_default_device_refresh_randomizes_pacing_and_respects_retry_after(self):
        published = self.root / "src/main/assets/devices/specifications.json"
        published.parent.mkdir(parents=True)
        save_json([self.record()], published)

        for retry_after, wait in (("0", 50), ("Thu, 01 Jan 1970 00:01:30 GMT", 90)):
            with self.subTest(retry_after=retry_after):
                session = Mock(headers={})
                session.get.side_effect = [
                    response(429, **{"Retry-After": retry_after}),
                    response(body=self.device_spec_page()),
                ]
                with (
                    patch.dict(os.environ, {}, clear=True),
                    patch("gsmarena_http.requests.Session", return_value=session) as session_factory,
                    patch("gsmarena_http.time.sleep") as sleep,
                    patch("gsmarena_http.time.time", return_value=0),
                    patch("gsmarena_http.random.uniform", side_effect=lambda _minimum, maximum: maximum) as jitter,
                ):
                    result = pipeline.run(self.root)

                self.assertEqual((22.5, 33.75), jitter.call_args_list[0].args)
                self.assertEqual([33.75, wait], [call.args[0] for call in sleep.call_args_list])
                self.assertEqual([SPEC_URL, SPEC_URL], [call.args[0] for call in session.get.call_args_list])
                session_factory.assert_called_once_with()
                session.close.assert_called_once_with()
                self.assertEqual("LTE", result[0]["Network"]["Technology"])

    def test_device_refresh_resumes_after_asset_replace_failed(self):
        published = self.root / "src/main/assets/devices/specifications.json"
        published.parent.mkdir(parents=True)
        save_json([self.record()], published)
        previous_asset = published.read_bytes()
        journal_path = self.root / "gsmarena_device_specs_state.sqlite3"
        http = Mock(get_html=Mock(return_value=self.device_spec_page()))
        publish_options = {"asset_max_bytes": 10 * 1024 * 1024}
        replace = os.replace

        def replace_unless_asset_is_locked(source, dest):
            if Path(dest) == published:
                raise PermissionError("locked asset")
            replace(source, dest)

        with patch.dict(os.environ, {}, clear=True):
            with patch("gsmarena_io.os.replace", side_effect=replace_unless_asset_is_locked):
                with self.assertRaisesRegex(PermissionError, "locked asset"):
                    pipeline.run(self.root, http, **publish_options)

            http.get_html.assert_called_once_with(SPEC_URL)
            self.assertEqual(previous_asset, published.read_bytes())
            with closing(sqlite3.connect(journal_path)) as journal:
                self.assertEqual(1, journal.execute("SELECT COUNT(*) FROM sheets").fetchone()[0])
            resumed = Mock(get_html=Mock(side_effect=AssertionError("already downloaded")))
            result = pipeline.run(self.root, resumed, **publish_options)

        resumed.get_html.assert_not_called()
        self.assertEqual("LTE", result[0]["Network"]["Technology"])
        self.assertEqual(result, load_json(published, list))
        with closing(sqlite3.connect(journal_path)) as journal:
            self.assertEqual(0, journal.execute("SELECT COUNT(*) FROM sheets").fetchone()[0])

    def test_device_refresh_keeps_asset_and_checkpoint_if_export_exceeds_limit(self):
        published = self.root / "src/main/assets/devices/specifications.json"
        published.parent.mkdir(parents=True)
        save_json([self.record()], published)
        previous_asset = published.read_bytes()
        http = Mock(get_html=Mock(return_value=self.device_spec_page()))

        with patch.dict(os.environ, {}, clear=True), self.assertRaises(ScrapeError):
            pipeline.run(self.root, http, asset_max_bytes=1)

        self.assertEqual(previous_asset, published.read_bytes())
        with closing(sqlite3.connect(self.root / "gsmarena_device_specs_state.sqlite3")) as journal:
            self.assertEqual(1, journal.execute("SELECT COUNT(*) FROM sheets").fetchone()[0])

    def test_pipeline_review_flags_keep_the_review_path(self):
        article = self.article("Phone review", f'<li class="meta-link-specs"><a href="{SPEC_URL}">Phone</a></li>')
        for flag, value in (("GSMARENA_SPECS_ONLY", "0"), ("GSMARENA_FORCE_REFRESH", "1"),
                            ("GSMARENA_FULL_INDEX", "1")):
            with self.subTest(flag=flag):
                folder = self.root / flag
                folder.mkdir()
                http = Mock(get_html=Mock(side_effect=[index_html(), article, SPEC_HTML]))

                with patch.dict(os.environ, {flag: value}, clear=True):
                    result = pipeline.run(folder, http)

                expected_urls = [reviews.page_url(reviews.DEFAULT_BASE_URL, 1), REVIEW_URL, SPEC_URL]
                self.assertEqual(expected_urls, [call.args[0] for call in http.get_html.call_args_list])
                self.assertEqual(result, load_json(folder / "gsmarena_specifications.json", list))
                self.assertFalse((folder / "gsmarena_device_specifications.json").exists())

    def test_device_specs_only_fetches_one_sheet_per_id_and_preserves_review_records(self):
        published = self.root / "src/main/assets/devices/specifications.json"
        published.parent.mkdir(parents=True)
        alias = "https://gsmarena.com/phone_alias-12345.php"
        linked = dict(self.record(), _metadata={"review_url": "https://www.gsmarena.com/other-review-1235.php",
                      "spec_url": alias, "phone_name": "Second review title", "date": "Old date", "note": "Keep"})
        inline_url = "https://www.gsmarena.com/inline-review-1236.php"
        inline = dict(self.record(), _metadata={"review_url": inline_url, "spec_url": inline_url,
                      "phone_name": "Inline review", "spec_source": "review_inline"})
        legacy = dict(self.record(), _metadata={"review_url": "https://www.gsmarena.com/legacy-review-1237.php",
                      "spec_url": "https://www.gsmarena.com/legacy-device.php", "phone_name": "Legacy"})
        save_json([self.record(), linked, inline, legacy], published)
        unpublished = dict(self.record(), _metadata={"review_url": "https://www.gsmarena.com/unpublished-review-1238.php",
                          "spec_url": "https://www.gsmarena.com/unpublished-32345.php", "phone_name": "Local only"})
        save_json([unpublished], self.root / "gsmarena_specifications.json")
        self.root.joinpath("gsmarena_specs_state.json").write_bytes(b'{"complete":false,"force_refresh_id":"pending"}')
        self.root.joinpath("gsmarena_reviews_state.json").write_bytes(b'{"complete":false}')
        self.root.joinpath("gsmarena_reviews.json").write_bytes(b'[]')
        self.root.joinpath("gsmarena_reviews.csv").write_bytes(b'user-owned data')
        self.root.joinpath("gsmarena_specifications.csv").write_bytes(b'user-owned data')
        protected = {path: path.read_bytes() for path in self.root.glob("gsmarena_*")}
        protected[published] = published.read_bytes()
        http = Mock(get_html=Mock(return_value=self.device_spec_page()))

        result = self.run_device_specs_only(http)

        self.assertEqual(1, http.get_html.call_count)
        requested = urlparse(http.get_html.call_args.args[0])
        self.assertEqual("https", requested.scheme)
        self.assertIn(requested.hostname, ("www.gsmarena.com", "gsmarena.com"))
        self.assertIn(requested.path, (urlparse(SPEC_URL).path, urlparse(alias).path))
        by_review = {record["_metadata"]["review_url"]: record for record in result}
        self.assertEqual({REVIEW_URL, linked["_metadata"]["review_url"], inline_url,
                          legacy["_metadata"]["review_url"]}, set(by_review))
        self.assertEqual("LTE", by_review[REVIEW_URL]["Network"]["Technology"])
        updated = by_review[linked["_metadata"]["review_url"]]
        self.assertEqual("LTE", updated["Network"]["Technology"])
        self.assertEqual("Second review title", updated["_metadata"]["phone_name"])
        self.assertEqual("Old date", updated["_metadata"]["date"])
        self.assertEqual("Keep", updated["_metadata"]["note"])
        self.assertEqual(inline, by_review[inline_url])
        self.assertEqual(legacy, by_review[legacy["_metadata"]["review_url"]])
        self.assertEqual(result, load_json(self.root / "gsmarena_device_specifications.json", list))
        self.assertTrue((self.root / "gsmarena_device_specifications.csv").is_file())
        for path, before in protected.items():
            self.assertEqual(before, path.read_bytes(), path.name)

    def test_device_specs_only_verifies_encoded_legacy_phone_slugs(self):
        record = self.record()
        record["_metadata"]["spec_url"] = "http://www.gsmarena.com/phone+_(2026)-12345.php"
        save_json([record], self.root / "gsmarena_specifications.json")
        page = (b'<meta property="og:url" content="https://www.gsmarena.com/phone%2B_%282026%29-12345.php">'
                + SPEC_BODY)
        http = Mock(get_html=Mock(return_value=page))

        result = self.run_device_specs_only(http)

        http.get_html.assert_called_once_with("https://www.gsmarena.com/phone+_(2026)-12345.php")
        self.assertEqual(record["_metadata"], result[0]["_metadata"])

    def test_device_specs_only_rejects_unverified_sheet_without_replacing_a_finished_export(self):
        cases = (SPEC_BODY, self.device_spec_page("https://www.gsmarena.com/other-22345.php"),
                 self.device_spec_page("https://example.org/phone-12345.php"),
                 self.device_spec_page()
                 + b'<meta property="og:url" content="https://www.gsmarena.com/other-22345.php">')
        for index, page in enumerate(cases):
            with self.subTest(index=index):
                folder = self.root / str(index)
                folder.mkdir()
                output = folder / "gsmarena_device_specifications.json"
                save_json([self.record()], folder / "gsmarena_specifications.json")
                save_json([self.record()], output)
                previous = output.read_bytes()
                http = Mock(get_html=Mock(return_value=page))

                with self.assertRaises(ScrapeError):
                    self.run_device_specs_only(http, folder)

                http.get_html.assert_called_once_with(SPEC_URL)
                self.assertEqual(previous, output.read_bytes())
                self.assertFalse((folder / "gsmarena_device_specifications.csv").exists())

    def test_device_specs_only_stops_on_http_block_and_resumes_matching_groups(self):
        spec_urls = [SPEC_URL, "https://www.gsmarena.com/other-22345.php", "https://www.gsmarena.com/third-32345.php"]
        records = [dict(self.record(), _metadata={"review_url": f"https://www.gsmarena.com/phone-review-{index}.php",
                        "spec_url": url, "phone_name": "Phone"}) for index, url in enumerate(spec_urls, 1000)]
        for scenario in ("matching", "changed_source", "damaged_sheet"):
            with self.subTest(scenario=scenario):
                folder = self.root / scenario
                folder.mkdir()
                baseline = folder / "gsmarena_specifications.json"
                save_json(records, baseline)
                before = baseline.read_bytes()
                requests_before_stop = []

                def get_until_blocked(url):
                    requests_before_stop.append(url)
                    if len(requests_before_stop) > 1:
                        raise ScrapeError("HTTP 403")
                    return self.device_spec_page(url)

                stopped = Mock(get_html=Mock(side_effect=get_until_blocked))
                with self.assertRaisesRegex(ScrapeError, "HTTP 403"):
                    self.run_device_specs_only(stopped, folder)
                self.assertEqual(2, stopped.get_html.call_count)
                self.assertEqual(before, baseline.read_bytes())
                self.assertFalse((folder / "gsmarena_device_specifications.json").exists())
                self.assertFalse((folder / "gsmarena_device_specifications.csv").exists())
                checkpoint = folder / "gsmarena_device_specs_state.sqlite3"
                self.assertTrue(checkpoint.is_file())

                if scenario == "changed_source":
                    changed = load_json(baseline, list)
                    changed[0]["Features"]["Sensors"] = "Updated locally since interruption"
                    save_json(changed, baseline)
                elif scenario == "damaged_sheet":
                    with closing(sqlite3.connect(checkpoint)) as journal, journal:
                        journal.execute("UPDATE sheets SET payload = ?", ("{}",))
                resumed = Mock(get_html=Mock(side_effect=self.device_spec_page))
                output = self.run_device_specs_only(resumed, folder)

                expected = set(spec_urls)
                if scenario == "matching":
                    expected.remove(requests_before_stop[0])
                self.assertCountEqual(expected, [call.args[0] for call in resumed.get_html.call_args_list])
                self.assertEqual(["LTE"] * 3, [row["Network"]["Technology"] for row in output])

    def test_completed_device_specs_only_run_starts_a_new_refresh(self):
        save_json([self.record()], self.root / "gsmarena_specifications.json")
        first = Mock(get_html=Mock(return_value=self.device_spec_page()))
        latest = Mock(get_html=Mock(return_value=self.device_spec_page(technology=b"5G")))

        self.run_device_specs_only(first)
        result = self.run_device_specs_only(latest)

        first.get_html.assert_called_once_with(SPEC_URL)
        latest.get_html.assert_called_once_with(SPEC_URL)
        self.assertEqual("5G", result[0]["Network"]["Technology"])

    def test_device_specs_only_cannot_use_an_unpublished_incomplete_audit_as_baseline(self):
        save_json([self.record()], self.root / "gsmarena_specifications.json")
        save_json({"complete": False, "force_refresh_id": "audit"}, self.root / "gsmarena_specs_state.json")
        http = Mock(get_html=Mock())

        with self.assertRaises(ScrapeError):
            self.run_device_specs_only(http)

        http.get_html.assert_not_called()
        self.assertFalse((self.root / "gsmarena_device_specifications.json").exists())

    def test_device_specs_only_rejects_second_writer_before_network(self):
        save_json([self.record()], self.root / "gsmarena_specifications.json")
        other_writer = Mock(get_html=Mock(side_effect=AssertionError("Second writer used the network")))

        def fetch_while_locked(url):
            with self.assertRaisesRegex(ScrapeError, "GSMArena refresh lock"):
                self.run_device_specs_only(other_writer)
            return self.device_spec_page(url)

        owner = Mock(get_html=Mock(side_effect=fetch_while_locked))
        result = self.run_device_specs_only(owner)

        owner.get_html.assert_called_once_with(SPEC_URL)
        other_writer.get_html.assert_not_called()
        self.assertEqual("LTE", result[0]["Network"]["Technology"])

    def test_each_pipeline_holds_the_shared_writer_lock_through_asset_replacement(self):
        module_dir = Path(pipeline.__file__).resolve().parent
        child_script = dedent('''
            import sys

            sys.path.insert(0, sys.argv[1])
            import gsmarena_scrape
            from gsmarena_http import ScrapeError

            class NoNetwork:
                def get_html(self, *args, **kwargs):
                    raise AssertionError("A competing writer used the network")

            try:
                gsmarena_scrape.run(sys.argv[2], NoNetwork(), asset_max_bytes=10 * 1024 * 1024)
            except ScrapeError as exc:
                if "GSMArena refresh lock" not in str(exc):
                    raise
            else:
                raise AssertionError("A competing writer entered the pipeline")
        ''')
        environment = {name: value for name, value in os.environ.items() if not name.startswith("GSMARENA_")}
        index_url = reviews.page_url(reviews.DEFAULT_BASE_URL, 1)
        article = self.article("Phone review", f'<li class="meta-link-specs"><a href="{SPEC_URL}">Phone</a></li>')
        replace = os.replace

        for specs_only in ("1", "0"):
            with self.subTest(specs_only=specs_only):
                folder = self.root / specs_only
                published = folder / "src/main/assets/devices/specifications.json"
                published.parent.mkdir(parents=True)
                save_json([self.record()], published)
                previous_asset = published.read_bytes()
                pages = {SPEC_URL: self.device_spec_page()}
                if specs_only == "0":
                    pages.update({index_url: index_html(), REVIEW_URL: article})
                stages = []
                other_mode = "0" if specs_only == "1" else "1"

                def require_competitor_rejection(stage):
                    stages.append(stage)
                    self.assertEqual(previous_asset, published.read_bytes())
                    child = subprocess.run(
                        [sys.executable, "-X", "utf8", "-B", "-c", child_script, str(module_dir), str(folder)],
                        env=dict(environment, GSMARENA_SPECS_ONLY=other_mode),
                        capture_output=True, encoding="utf-8", timeout=20,
                    )
                    self.assertEqual(0, child.returncode, child.stdout + child.stderr)

                def get_html(url):
                    if not stages:
                        require_competitor_rejection("network")
                    return pages[url]

                def replace_asset(source, destination):
                    if Path(destination) == published:
                        require_competitor_rejection("publication")
                    return replace(source, destination)

                env = dict(environment, GSMARENA_SPECS_ONLY=specs_only,
                           GSMARENA_FORCE_REFRESH=other_mode, GSMARENA_PAGE_CACHE_DIR="")
                with (patch.dict(os.environ, env, clear=True),
                      patch("gsmarena_io.os.replace", side_effect=replace_asset)):
                    result = pipeline.run(folder, Mock(get_html=get_html), asset_max_bytes=10 * 1024 * 1024)

                self.assertEqual(["network", "publication"], stages)
                self.assertEqual("LTE", result[0]["Network"]["Technology"])
                self.assertEqual(result, load_json(published, list))

    def test_incremental_preserves_published_device_specs_only_refresh(self):
        review_environment = {"GSMARENA_SPECS_ONLY": "0", "GSMARENA_FORCE_REFRESH": "0",
                              "GSMARENA_FULL_INDEX": "0", "GSMARENA_RECHECK_LIMIT": "0",
                              "GSMARENA_PAGE_CACHE_DIR": ""}
        review = self.article("Phone review", f'<li class="meta-link-specs"><a href="{SPEC_URL}">Phone</a></li>')
        initial = Mock(get_html=Mock(side_effect=[index_html(), review, SPEC_HTML]))
        with patch.dict(os.environ, review_environment):
            pipeline.run(self.root, initial)

        legacy_output = self.root / "gsmarena_specifications.json"
        published = self.root / "src/main/assets/devices/specifications.json"
        published.parent.mkdir(parents=True)
        published.write_bytes(legacy_output.read_bytes())
        records = load_json(legacy_output, list)
        records[0]["_metadata"]["note"] = "Keep local review metadata"
        save_json(records, legacy_output)
        audit = {path: path.read_bytes() for path in self.root.glob("gsmarena_*")}

        refresh = Mock(get_html=Mock(return_value=self.device_spec_page()))
        self.run_device_specs_only(refresh)
        for path, before in audit.items():
            self.assertEqual(before, path.read_bytes(), path.name)
        candidate = self.root / "gsmarena_device_specifications.json"
        index_url = reviews.page_url(reviews.DEFAULT_BASE_URL, 1)

        unpublished = Mock(get_html=Mock(side_effect={index_url: index_html()}.__getitem__))
        with patch.dict(os.environ, review_environment):
            before_publication = pipeline.run(self.root, unpublished)
        self.assertEqual("GSM", before_publication[0]["Network"]["Technology"])
        unpublished.get_html.assert_called_once_with(index_url)

        published.write_bytes(candidate.read_bytes())
        incremental = Mock(get_html=Mock(side_effect={index_url: index_html()}.__getitem__))
        with patch.dict(os.environ, review_environment):
            result = pipeline.run(self.root, incremental)

        incremental.get_html.assert_called_once_with(index_url)
        self.assertEqual("LTE", result[0]["Network"]["Technology"])
        self.assertEqual("Keep local review metadata", result[0]["_metadata"]["note"])
        self.assertEqual(result, load_json(legacy_output, list))

    def test_specs_use_header_inside_each_table(self):
        result = specs.scrape_specifications(SPEC_URL, Mock(get_html=Mock(return_value=SPEC_HTML)))
        self.assertEqual({"Technology": "GSM"}, result["Network"])
        self.assertEqual({"Sensors": "Fingerprint (side-mounted)"}, result["Features"])

    def test_unrecognized_200_pages_are_errors_not_empty_success(self):
        for call, url in ((specs.scrape_specifications, SPEC_URL), (reviews.scrape_single_page, REVIEW_URL)):
            with self.assertRaises(ScrapeError):
                call(url, Mock(get_html=Mock(return_value=b"<html>Something changed</html>")))

    def test_external_spec_link_is_not_followed(self):
        http = Mock(get_html=Mock(return_value=self.article("Phone review",
            body='<a href="https://example.org/phone-12345.php">Specifications</a>')))
        with self.assertRaises(ScrapeError):
            specs.find_spec_url_from_review(REVIEW_URL, http)

    def test_ambiguous_sidebar_links_do_not_choose_an_arbitrary_phone(self):
        http = Mock(get_html=Mock(return_value=self.article("Phone review",
            '<a href="a-12345.php">A</a><a href="b-23456.php">B</a>')))
        with self.assertRaises(ScrapeError):
            specs.find_spec_url_from_review(REVIEW_URL, http)

    def test_pipeline_reuses_client_and_second_run_skips_known_specs(self):
        http = Mock(get_html=Mock(side_effect=[index_html(), self.article("Phone review",
            body=f'<a href="{SPEC_URL}">Specifications</a>'), SPEC_HTML]))
        self.assertEqual(1, len(self.run_review_pipeline(http)))
        self.assertEqual(3, http.get_html.call_count)
        second = Mock(get_html=Mock(return_value=index_html()))
        self.assertEqual(1, len(self.run_review_pipeline(second)))
        self.assertEqual(1, second.get_html.call_count)

    def test_blocked_review_stops_before_specs_and_preserves_existing_json(self):
        output = self.root / "gsmarena_specifications.json"
        save_json([self.record()], output)
        before = output.read_bytes()
        http = Mock(get_html=Mock(side_effect=ScrapeError("HTTP 403")))
        with self.assertRaises(ScrapeError):
            self.run_review_pipeline(http)
        self.assertEqual(before, output.read_bytes())
        self.assertEqual(1, http.get_html.call_count)

    def test_blocked_specs_stop_instead_of_requesting_the_next_phone(self):
        source = self.root / "reviews.csv"
        reviews.save_to_csv([{"phone_name": "A", "review_url": REVIEW_URL},
                             {"phone_name": "B", "review_url": "https://www.gsmarena.com/b-review-2222.php"}], source)
        http = Mock(get_html=Mock(side_effect=ScrapeError("HTTP 429")))
        with self.assertRaises(ScrapeError):
            specs.scrape_specs_from_csv(source, output_file=self.root / "out.json",
                                       state_file=self.root / "state.json", client=http)
        self.assertEqual(1, http.get_html.call_count)

    def test_interrupted_backfill_does_not_stop_at_its_own_first_page(self):
        out = self.root / "reviews.json"
        state = self.root / "state.json"
        save_json([{"phone_name": "Phone", "review_url": REVIEW_URL}], out)
        save_json({"complete": False, "last_successful_page": 2}, state)
        second_url = "https://www.gsmarena.com/b-review-2222.php"
        http = Mock(get_html=Mock(side_effect=[index_html(next_page=2), index_html(second_url)]))
        result = reviews.scrape_gsmarena_reviews(json_output=out, state_file=state, client=http)
        self.assertEqual(2, len(result))
        self.assertIn("iPage=1", http.get_html.call_args_list[0].args[0])
        self.assertTrue(load_json(state, dict)["complete"])

    def test_interrupted_incremental_refresh_retries_the_same_middle_page(self):
        urls = [f"https://www.gsmarena.com/phone-review-{number}.php" for number in range(1001, 1011)]
        output, state = self.root / "reviews.json", self.root / "state.json"
        reviews.scrape_gsmarena_reviews(json_output=output, state_file=state, client=self.paged_index(urls))
        before = output.read_bytes()
        interrupted = Mock(get_html=Mock(side_effect=[index_html(urls[0], next_page=10),
                                                      index_html(urls[1], next_page=10), ScrapeError("HTTP 503")]))
        with self.assertRaisesRegex(ScrapeError, "HTTP 503"):
            reviews.scrape_gsmarena_reviews(json_output=output, state_file=state, client=interrupted)
        self.assertFalse(load_json(state, dict)["complete"])
        self.assertEqual(before, output.read_bytes())

        resumed = self.paged_index(urls)
        result = reviews.scrape_gsmarena_reviews(json_output=output, state_file=state, client=resumed)

        self.assertEqual(urls, [row["review_url"] for row in result])
        self.assertEqual([reviews.page_url(reviews.DEFAULT_BASE_URL, number) for number in (1, 2, 5, 9, 10)],
                         [call.args[0] for call in resumed.get_html.call_args_list])
        self.assertTrue(load_json(state, dict)["complete"])

    def test_incremental_index_visits_later_pages_after_a_known_first_page(self):
        output, state = self.root / "reviews.json", self.root / "state.json"
        second = "https://www.gsmarena.com/second-review-2222.php"
        added = "https://www.gsmarena.com/added-review-3333.php"
        baseline = Mock(get_html=Mock(side_effect=[index_html(next_page=2), index_html(second, title="Old title")]))
        reviews.scrape_gsmarena_reviews(json_output=output, state_file=state, client=baseline)
        http = Mock(get_html=Mock(side_effect=[index_html(next_page=2),
            index_html(second, title="Corrected title") + index_html(added)]))

        result = reviews.scrape_gsmarena_reviews(json_output=output, state_file=state, client=http)

        self.assertEqual(2, http.get_html.call_count)
        self.assertEqual({REVIEW_URL: "Phone", second: "Corrected title", added: "Phone"},
                         {row["review_url"]: row["phone_name"] for row in result})

    def test_unchanged_index_samples_both_ends_and_rotates_the_middle_page(self):
        urls = [f"https://www.gsmarena.com/phone-review-{number}.php" for number in range(1001, 1011)]
        output, state = self.root / "reviews.json", self.root / "state.json"
        baseline = self.paged_index(urls)
        reviews.scrape_gsmarena_reviews(json_output=output, state_file=state, client=baseline)

        for middle in (5, 6):
            with self.subTest(middle=middle):
                http = self.paged_index(urls)
                result = reviews.scrape_gsmarena_reviews(json_output=output, state_file=state, client=http)
                self.assertEqual(urls, [row["review_url"] for row in result])
                self.assertEqual([reviews.page_url(reviews.DEFAULT_BASE_URL, number) for number in (1, 2, middle, 9, 10)],
                                 [call.args[0] for call in http.get_html.call_args_list])

    def test_middle_page_change_triggers_a_complete_scan_without_repeating_its_request(self):
        urls = [f"https://www.gsmarena.com/phone-review-{number}.php" for number in range(1001, 1011)]
        output, state = self.root / "reviews.json", self.root / "state.json"
        reviews.scrape_gsmarena_reviews(json_output=output, state_file=state, client=self.paged_index(urls))
        replacement = "https://www.gsmarena.com/added-review-2001.php"
        edited = urls[:4] + [replacement] + urls[5:]
        http = self.paged_index(edited)

        result = reviews.scrape_gsmarena_reviews(json_output=output, state_file=state, client=http)

        self.assertEqual(set(edited), {row["review_url"] for row in result})
        calls = [call.args[0] for call in http.get_html.call_args_list]
        self.assertEqual(11, len(calls))  # Ten pages and a first-page recheck before removal.
        self.assertEqual(1, calls.count(reviews.page_url(reviews.DEFAULT_BASE_URL, 5)))
        self.assertTrue(load_json(state, dict)["complete"])

    def test_weekly_scan_finds_changes_outside_the_control_pages(self):
        urls = [f"https://www.gsmarena.com/phone-review-{number}.php" for number in range(1001, 1011)]
        output, state = self.root / "reviews.json", self.root / "state.json"
        reviews.scrape_gsmarena_reviews(json_output=output, state_file=state, client=self.paged_index(urls))
        checkpoint = load_json(state, dict)
        checkpoint["last_full_scan_at"] -= reviews.FULL_SCAN_INTERVAL_SECONDS
        save_json(checkpoint, state)
        replacement = "https://www.gsmarena.com/updated-review-2001.php"
        edited = urls[:2] + [replacement] + urls[3:]

        result = reviews.scrape_gsmarena_reviews(json_output=output, state_file=state, client=self.paged_index(edited))

        self.assertEqual(set(edited), {row["review_url"] for row in result})

    def test_full_index_keeps_old_inventory_on_failure_and_reconciles_on_success(self):
        output, state = self.root / "reviews.json", self.root / "state.json"
        removed = "https://www.gsmarena.com/removed-review-2222.php"
        added = "https://www.gsmarena.com/added-review-3333.php"
        save_json([{"phone_name": "Phone", "review_url": REVIEW_URL},
                   {"phone_name": "Old phone", "review_url": removed}], output)
        save_json({"complete": True, "last_full_scan_at": 0}, state)
        old_inventory = output.read_bytes()
        first = index_html(next_page=2)
        failed = Mock(get_html=Mock(side_effect=[first, ScrapeError("HTTP 503")]))
        with self.assertRaisesRegex(ScrapeError, "HTTP 503"):
            reviews.scrape_gsmarena_reviews(json_output=output, state_file=state, client=failed)
        self.assertEqual(old_inventory, output.read_bytes())
        self.assertFalse(load_json(state, dict)["complete"])

        changed_head = Mock(get_html=Mock(side_effect=[first, index_html(added), index_html(title="Edited", next_page=2)]))
        with self.assertRaisesRegex(ScrapeError, "changed during the scan"):
            reviews.scrape_gsmarena_reviews(json_output=output, state_file=state, client=changed_head)
        self.assertEqual(old_inventory, output.read_bytes())

        http = Mock(get_html=Mock(side_effect=[first, index_html(added), first]))
        result = reviews.scrape_gsmarena_reviews(json_output=output, state_file=state, client=http)

        self.assertEqual({REVIEW_URL, added}, {row["review_url"] for row in result})
        self.assertTrue(load_json(state, dict)["complete"])

    def test_forced_full_index_restarts_after_pagination_is_lost(self):
        output, state = self.root / "reviews.json", self.root / "state.json"
        second = "https://www.gsmarena.com/second-review-2222.php"
        third = "https://www.gsmarena.com/third-review-3333.php"
        save_json([{"phone_name": "Phone", "review_url": url} for url in (REVIEW_URL, second)], output)
        save_json({"complete": True, "last_full_scan_at": time.time()}, state)
        first = index_html(next_page=3)
        failed = Mock(get_html=Mock(side_effect=[first, index_html(second)]))
        with patch.dict(os.environ, {"GSMARENA_FULL_INDEX": "1"}):
            with self.assertRaisesRegex(ScrapeError, "before page 3"):
                reviews.scrape_gsmarena_reviews(json_output=output, state_file=state, client=failed)

        resumed = Mock(get_html=Mock(side_effect=[first, index_html(second, next_page=3), index_html(third)]))
        result = reviews.scrape_gsmarena_reviews(json_output=output, state_file=state, client=resumed)

        self.assertEqual(3, resumed.get_html.call_count)
        self.assertEqual({REVIEW_URL, second, third}, {row["review_url"] for row in result})

    def test_due_known_review_fetches_fresh_specs_with_an_unchanged_index(self):
        script = ('<script type="application/ld+json">{"@type":"Product","review":'
                  '{"@type":"Review","dateModified":"2026-12-08"}}</script>')
        article = self.article("Phone review", f'<li class="meta-link-specs"><a href="{SPEC_URL}">Phone</a></li>{script}')
        new_specs = SPEC_HTML.replace(b"Fingerprint (side-mounted)", b"Fingerprint (under display)")
        with patch.dict(os.environ, {"GSMARENA_PAGE_CACHE_DIR": str(self.root / "pages")}):
            original = Mock(get_html=Mock(side_effect=[index_html(), article, SPEC_HTML]))
            self.run_review_pipeline(original)
            current = Mock(get_html=Mock(side_effect=[index_html(), article, new_specs]))
            with patch.object(specs, "RECHECK_INTERVAL_SECONDS", 0):
                result = self.run_review_pipeline(current)

        self.assertEqual(3, current.get_html.call_count)
        self.assertEqual("Fingerprint (under display)", result[0]["Features"]["Sensors"])
        checks = load_json(self.root / "gsmarena_specs_state.json", dict)["review_checks"]
        self.assertEqual("2026-12-08", checks[REVIEW_URL]["source_modified_at"])

    def test_due_reviews_share_a_fresh_standalone_spec_for_the_run(self):
        other_url = "https://www.gsmarena.com/other-review-2222.php"
        links = f'<li class="meta-link-specs"><a href="{SPEC_URL}">Phone</a></li>'
        source = self.root / "reviews.csv"
        output = self.root / "specs.json"
        reviews.save_to_csv([{"review_url": REVIEW_URL, "phone_name": "Phone"},
                             {"review_url": other_url, "phone_name": "Phone update"}], source)
        other_record = self.record()
        other_record["_metadata"].update(review_url=other_url, phone_name="Phone update")
        save_json([self.record(), other_record], output)
        pages = {REVIEW_URL: self.article("Phone review", links),
                 other_url: self.article("Phone update", links, canonical=other_url),
                 SPEC_URL: SPEC_HTML}
        http = Mock(get_html=Mock(side_effect=pages.__getitem__))

        with patch.dict(os.environ, {"GSMARENA_RECHECK_LIMIT": "2"}):
            result = specs.scrape_specs_from_csv(
                source, output_file=output, output_csv=self.root / "specs.csv",
                state_file=self.root / "state.json", client=http,
            )

        self.assertEqual([REVIEW_URL, SPEC_URL, other_url], [call.args[0] for call in http.get_html.call_args_list])
        self.assertEqual([REVIEW_URL, other_url], [entry["_metadata"]["review_url"] for entry in result])
        self.assertEqual(["Fingerprint (side-mounted)"] * 2, [entry["Features"]["Sensors"] for entry in result])

    def test_new_review_does_not_supply_a_recheck_with_a_cached_spec(self):
        new_url = "https://www.gsmarena.com/new-review-2222.php"
        links = f'<li class="meta-link-specs"><a href="{SPEC_URL}">Phone</a></li>'
        source = self.root / "reviews.csv"
        output = self.root / "specs.json"
        reviews.save_to_csv([{"review_url": new_url, "phone_name": "New review"},
                             {"review_url": REVIEW_URL, "phone_name": "Phone"}], source)
        save_json([self.record()], output)
        fresh_specs = SPEC_HTML.replace(b"Fingerprint (side-mounted)", b"Fingerprint (under display)")
        pages = {new_url: self.article("New review", links, canonical=new_url),
                 REVIEW_URL: self.article("Phone review", links), SPEC_URL: fresh_specs}
        http = Mock(get_html=Mock(side_effect=pages.__getitem__))

        with patch.dict(os.environ, {"GSMARENA_PAGE_CACHE_DIR": str(self.root / "pages"), "GSMARENA_RECHECK_LIMIT": "1"}):
            specs.fetch_page(SPEC_URL, Mock(get_html=Mock(return_value=SPEC_HTML)))
            result = specs.scrape_specs_from_csv(
                source, output_file=output, output_csv=self.root / "specs.csv",
                state_file=self.root / "state.json", client=http,
            )

        sensors = {entry["_metadata"]["review_url"]: entry["Features"]["Sensors"] for entry in result}
        self.assertEqual([new_url, REVIEW_URL, SPEC_URL], [call.args[0] for call in http.get_html.call_args_list])
        self.assertEqual({new_url: "Fingerprint (side-mounted)", REVIEW_URL: "Fingerprint (under display)"}, sensors)

    def test_forced_refresh_reloads_fresh_records_and_resumes_after_a_failure(self):
        other_url = "https://www.gsmarena.com/other-review-2222.php"
        other_spec_url = "https://www.gsmarena.com/other-22345.php"
        index = index_html() + index_html(other_url)
        article = self.article("Phone review", f'<li class="meta-link-specs"><a href="{SPEC_URL}">Phone</a></li>')
        other_article = self.article("Other review", f'<li class="meta-link-specs"><a href="{other_spec_url}">Other</a></li>',
                                     canonical=other_url)
        state = self.root / "gsmarena_specs_state.json"
        with patch.dict(os.environ, {"GSMARENA_PAGE_CACHE_DIR": str(self.root / "pages"), "GSMARENA_RECHECK_LIMIT": "0"}):
            baseline = Mock(get_html=Mock(side_effect=[index, article, SPEC_HTML, other_article,
                                                        self.device_spec_page(other_spec_url, b"GSM")]))
            self.run_review_pipeline(baseline)
            with patch.dict(os.environ, {"GSMARENA_FORCE_REFRESH": "1"}):
                fresh = SPEC_HTML.replace(b"GSM", b"LTE")
                failed = Mock(get_html=Mock(side_effect=[index, article, fresh, ScrapeError("HTTP 503")]))
                with self.assertRaisesRegex(ScrapeError, "HTTP 503"):
                    pipeline.run(self.root, failed)
                self.assertFalse(load_json(state, dict)["complete"])

                resumed = Mock(get_html=Mock(side_effect=[other_article, self.device_spec_page(other_spec_url)]))
                result = pipeline.run(self.root, resumed)

        self.assertEqual([other_url, other_spec_url],
                         [call.args[0] for call in resumed.get_html.call_args_list])
        self.assertEqual(["LTE", "LTE"], [entry["Network"]["Technology"] for entry in result])
        self.assertTrue(load_json(state, dict)["complete"])
        self.assertNotIn("force_refresh_id", load_json(state, dict))

    def test_forced_review_publication_failure_resumes_without_refetching(self):
        published = self.root / "src/main/assets/devices/specifications.json"
        published.parent.mkdir(parents=True)
        save_json([self.record()], published)
        previous_asset = published.read_bytes()
        state = self.root / "gsmarena_specs_state.json"
        replace = os.replace
        publish_options = {"asset_max_bytes": 10 * 1024 * 1024}
        flags = {"GSMARENA_FORCE_REFRESH": "1", "GSMARENA_PAGE_CACHE_DIR": ""}
        index_url = reviews.page_url(reviews.DEFAULT_BASE_URL, 1)
        article = self.article("Phone review", f'<li class="meta-link-specs"><a href="{SPEC_URL}">Phone</a></li>')
        http = Mock(get_html=Mock(side_effect=[index_html(), article, self.device_spec_page()]))

        def fail_asset_replacement(source, destination):
            if Path(destination) == published:
                raise PermissionError("locked asset")
            return replace(source, destination)

        with patch.dict(os.environ, flags, clear=True):
            with (patch("gsmarena_io.os.replace", side_effect=fail_asset_replacement),
                  self.assertRaisesRegex(PermissionError, "locked asset")):
                pipeline.run(self.root, http, **publish_options)

            self.assertEqual([index_url, REVIEW_URL, SPEC_URL], [call.args[0] for call in http.get_html.call_args_list])
            self.assertEqual(previous_asset, published.read_bytes())
            failed_state = load_json(state, dict)
            audit_id = failed_state["force_refresh_id"]
            self.assertIs(failed_state["complete"], False)
            self.assertTrue(audit_id)
            self.assertEqual(audit_id, failed_state["review_checks"][REVIEW_URL]["force_refresh_id"])

            def replace_with_existing_audit(source, destination):
                if Path(destination) == published:
                    self.assertEqual(audit_id, load_json(state, dict)["force_refresh_id"])
                return replace(source, destination)

            resumed = Mock(get_html=Mock(side_effect=AssertionError("Audit was already downloaded")))
            with patch("gsmarena_io.os.replace", side_effect=replace_with_existing_audit):
                result = pipeline.run(self.root, resumed, **publish_options)

        resumed.get_html.assert_not_called()
        self.assertEqual("LTE", result[0]["Network"]["Technology"])
        self.assertEqual(result, load_json(published, list))
        completed_state = load_json(state, dict)
        self.assertIs(completed_state["complete"], True)
        self.assertNotIn("force_refresh_id", completed_state)

    def test_forced_resume_rechecks_changed_device_publication_and_keeps_other_progress(self):
        review_urls = [REVIEW_URL, "https://www.gsmarena.com/other-review-2222.php",
                       "https://www.gsmarena.com/third-review-3333.php"]
        spec_urls = [SPEC_URL, "https://www.gsmarena.com/other-22345.php",
                     "https://www.gsmarena.com/third-32345.php"]
        index = b"".join(index_html(url) for url in review_urls)
        articles = [self.article("Phone review", f'<li class="meta-link-specs"><a href="{spec}">Phone</a></li>',
                                 canonical=review) for review, spec in zip(review_urls, spec_urls)]
        initial = [index]
        for article, url in zip(articles, spec_urls):
            initial.extend([article, self.device_spec_page(url, b"GSM")])
        self.run_review_pipeline(Mock(get_html=Mock(side_effect=initial)))
        baseline = self.root / "gsmarena_specifications.json"
        published = self.root / "src/main/assets/devices/specifications.json"
        published.parent.mkdir(parents=True)
        legacy_publication = load_json(baseline, list)
        legacy_publication[0]["_metadata"]["spec_url"] = spec_urls[0].replace("https:", "http:")
        save_json(legacy_publication, published)
        force = {"GSMARENA_FORCE_REFRESH": "1", "GSMARENA_SPECS_ONLY": "0", "GSMARENA_FULL_INDEX": "0"}
        interrupted = Mock(get_html=Mock(side_effect=initial[:-2] + [ScrapeError("HTTP 403")]))
        with patch.dict(os.environ, force), self.assertRaisesRegex(ScrapeError, "HTTP 403"):
            pipeline.run(self.root, interrupted)

        state_path = self.root / "gsmarena_specs_state.json"
        paused_state = state_path.read_bytes()
        pages = [self.device_spec_page(spec_urls[0])] + [self.device_spec_page(url, b"GSM") for url in spec_urls[1:]]
        self.run_device_specs_only(Mock(get_html=Mock(side_effect=pages)))
        self.assertEqual(paused_state, state_path.read_bytes())
        published.write_bytes((self.root / "gsmarena_device_specifications.json").read_bytes())
        unpublished = [self.device_spec_page(url, b"5G") for url in spec_urls]
        self.run_device_specs_only(Mock(get_html=Mock(side_effect=unpublished)))
        self.assertEqual(paused_state, state_path.read_bytes())

        responses = {review_urls[0]: articles[0], spec_urls[0]: SPEC_HTML.replace(b"GSM", b"LTE"),
                     review_urls[2]: articles[2], spec_urls[2]: self.device_spec_page(spec_urls[2], b"GSM")}
        resumed = Mock(get_html=Mock(side_effect=responses.__getitem__))
        with patch.dict(os.environ, force):
            result = pipeline.run(self.root, resumed)

        self.assertEqual([review_urls[0], spec_urls[0], review_urls[2], spec_urls[2]],
                         [call.args[0] for call in resumed.get_html.call_args_list])
        self.assertEqual(["LTE", "GSM", "GSM"], [row["Network"]["Technology"] for row in result])
        self.assertTrue(load_json(state_path, dict)["complete"])

    def test_incremental_review_during_paused_audit_uses_published_data_and_preserves_audit(self):
        flags = dict(GSMARENA_FORCE_REFRESH="0", GSMARENA_SPECS_ONLY="0",
                     GSMARENA_RECHECK_LIMIT="0", GSMARENA_PAGE_CACHE_DIR="")
        options = dict(asset_max_bytes=1_000_000)
        article = self.article("Phone review", f'<li class="meta-link-specs"><a href="{SPEC_URL}">Phone</a></li>')
        published = self.root / "src/main/assets/devices/specifications.json"
        state = self.root / "gsmarena_specs_state.json"
        with patch.dict(os.environ, flags, clear=True):
            initial = Mock(get_html=Mock(side_effect=[index_html(), article, SPEC_HTML]))
            pipeline.run(self.root, initial, **options)
            paused = load_json(state, dict)
            paused.update(force_refresh_id="unfinished", complete=False)
            save_json(paused, state)
            audit = {path: path.read_bytes() for path in self.root.glob("gsmarena_*") if path.is_file()}
            with patch.dict(os.environ, {"GSMARENA_SPECS_ONLY": "1"}):
                pipeline.run(self.root, Mock(get_html=Mock(return_value=self.device_spec_page())), **options)
            self.assertEqual("LTE", load_json(published, list)[0]["Network"]["Technology"])
            incremental = Mock(get_html=Mock(side_effect=[index_html()]))
            result = pipeline.run(self.root, incremental, **options)
            self.assertEqual("LTE", result[0]["Network"]["Technology"])
            self.assertEqual(result, load_json(published, list))
            for path, before in audit.items():
                self.assertEqual(before, path.read_bytes(), path.name)
            with self.assertRaisesRegex(ScrapeError, "unfinished force audit"):
                specs.scrape_specs_from_csv(
                    self.root / "gsmarena_reviews.csv", output_file=self.root / "gsmarena_specifications.json",
                    output_csv=self.root / "gsmarena_specifications.csv", state_file=state, client=incremental,
                    publish=Mock(side_effect=AssertionError("Published an incomplete audit")),
                )
            with patch.dict(os.environ, {"GSMARENA_FORCE_REFRESH": "1"}):
                resumed = Mock(get_html=Mock(side_effect=[article, self.device_spec_page()]))
                pipeline.run(self.root, resumed, **options)
            self.assertTrue(load_json(state, dict)["complete"])
            self.assertNotIn("force_refresh_id", load_json(state, dict))
            self.assertEqual("LTE", load_json(published, list)[0]["Network"]["Technology"])

    def test_forced_resume_rechecks_an_article_relinked_in_a_newer_publication(self):
        other_url = "https://www.gsmarena.com/other-review-2222.php"
        other_spec_url = "https://www.gsmarena.com/other-22345.php"
        new_spec_url = "https://www.gsmarena.com/corrected-32345.php"
        index = index_html() + index_html(other_url)
        article = self.article("Phone review", f'<li class="meta-link-specs"><a href="{SPEC_URL}">Phone</a></li>')
        corrected = self.article("Phone review", f'<li class="meta-link-specs"><a href="{new_spec_url}">Phone</a></li>')
        other = self.article("Other review", f'<li class="meta-link-specs"><a href="{other_spec_url}">Other</a></li>',
                             canonical=other_url)
        self.run_review_pipeline(Mock(get_html=Mock(side_effect=[index, article, SPEC_HTML, other,
                                                                 self.device_spec_page(other_spec_url, b"GSM")])))
        published = self.root / "src/main/assets/devices/specifications.json"
        published.parent.mkdir(parents=True)
        initial = load_json(self.root / "gsmarena_specifications.json", list)
        save_json(initial, published)
        force = {"GSMARENA_FORCE_REFRESH": "1", "GSMARENA_SPECS_ONLY": "0", "GSMARENA_FULL_INDEX": "0"}
        with patch.dict(os.environ, force):
            stopped = Mock(get_html=Mock(side_effect=[index, article, SPEC_HTML, ScrapeError("HTTP 403")]))
            with self.assertRaisesRegex(ScrapeError, "HTTP 403"):
                pipeline.run(self.root, stopped)
            initial[0]["_metadata"]["spec_url"] = new_spec_url
            save_json(initial, published)
            responses = {REVIEW_URL: corrected, new_spec_url: self.device_spec_page(new_spec_url, b"GSM"),
                         other_url: other, other_spec_url: self.device_spec_page(other_spec_url, b"GSM")}
            resumed = Mock(get_html=Mock(side_effect=responses.__getitem__))
            result = pipeline.run(self.root, resumed)

        self.assertEqual([REVIEW_URL, new_spec_url, other_url, other_spec_url],
                         [call.args[0] for call in resumed.get_html.call_args_list])
        self.assertEqual(new_spec_url, result[0]["_metadata"]["spec_url"])

    def test_forced_resume_rechecks_an_index_that_no_longer_matches_its_checkpoint(self):
        article = self.article("Phone review", f'<li class="meta-link-specs"><a href="{SPEC_URL}">Phone</a></li>')
        index_path = self.root / "gsmarena_reviews.json"
        state_path = self.root / "gsmarena_specs_state.json"
        self.run_review_pipeline(Mock(get_html=Mock(side_effect=[index_html(), article, SPEC_HTML])))
        state = load_json(state_path, dict)
        state.update(complete=False, force_refresh_id="interrupted-refresh")
        save_json(state, state_path)
        changed = load_json(index_path, list)
        changed[0]["snippet"] = "An index entry changed outside the scraper"
        save_json(changed, index_path)

        fresh = Mock(get_html=Mock(side_effect=[index_html(), article, SPEC_HTML]))
        with patch.dict(os.environ, {"GSMARENA_FORCE_REFRESH": "1"}):
            pipeline.run(self.root, fresh)

        self.assertEqual([reviews.page_url(reviews.DEFAULT_BASE_URL, 1), REVIEW_URL, SPEC_URL],
                         [call.args[0] for call in fresh.get_html.call_args_list])
        self.assertEqual("", load_json(index_path, list)[0]["snippet"])

    def test_forced_resume_reuses_a_standalone_spec_shared_by_two_reviews(self):
        other_url = "https://www.gsmarena.com/other-review-2222.php"
        links = f'<li class="meta-link-specs"><a href="{SPEC_URL}">Phone</a></li>'
        first_article = self.article("Phone review", links)
        other_article = self.article("Phone update", links, canonical=other_url)
        source = self.root / "reviews.csv"
        reviews.save_to_csv([{"review_url": REVIEW_URL, "phone_name": "Phone review"},
                             {"review_url": other_url, "phone_name": "Phone update"}], source)
        for checkpoint_kind in ("matching", "changed", "unverified", "missing"):
            with self.subTest(checkpoint_kind=checkpoint_kind):
                matches = checkpoint_kind == "matching"
                folder = self.root / checkpoint_kind
                folder.mkdir()
                output = folder / "specs.json"
                options = dict(output_file=output, output_csv=folder / "specs.csv",
                               state_file=folder / "state.json", force_refresh=True)
                interrupted = Mock(get_html=Mock(side_effect=[first_article, SPEC_HTML, ScrapeError("HTTP 503")]))
                with self.assertRaisesRegex(ScrapeError, "HTTP 503"):
                    specs.scrape_specs_from_csv(source, client=interrupted, **options)

                if checkpoint_kind == "changed":
                    checkpoint = load_json(output, list)
                    checkpoint[0]["Features"]["Sensors"] = "Stale value"
                    save_json(checkpoint, output)
                elif checkpoint_kind in ("unverified", "missing"):
                    state = load_json(options["state_file"], dict)
                    check = state["review_checks"][REVIEW_URL]
                    if checkpoint_kind == "unverified":
                        check["standalone_spec_revision"] = specs.fingerprint(load_json(output, list)[0])
                    else:
                        check.pop("standalone_spec_revision")
                    save_json(state, options["state_file"])
                pages = {REVIEW_URL: first_article, other_url: other_article, SPEC_URL: SPEC_HTML}
                expected_requests = [other_url] if matches else [REVIEW_URL, SPEC_URL, other_url]
                resumed = Mock(get_html=Mock(side_effect=pages.__getitem__))
                records = specs.scrape_specs_from_csv(source, client=resumed, **options)

                self.assertEqual(["Fingerprint (side-mounted)"] * 2,
                                 [row["Features"]["Sensors"] for row in specs.load_existing_specs(output)])
                self.assertEqual(expected_requests, [call.args[0] for call in resumed.get_html.call_args_list])
                self.assertEqual([REVIEW_URL, other_url], [row["_metadata"]["review_url"] for row in records])
                self.assertEqual([SPEC_URL, SPEC_URL], [row["_metadata"]["spec_url"] for row in records])

    def test_legacy_catalogue_detects_a_summary_edit_before_the_first_recheck(self):
        save_json([{"review_url": REVIEW_URL, "phone_name": "Phone", "snippet": "Old summary"}],
                  self.root / "gsmarena_reviews.json")
        save_json([self.record()], self.root / "gsmarena_specifications.json")
        article = self.article("Phone review", f'<li class="meta-link-specs"><a href="{SPEC_URL}">Phone</a></li>')
        http = Mock(get_html=Mock(side_effect=[index_html(summary="Revised summary"), article, SPEC_HTML]))

        with patch.dict(os.environ, {"GSMARENA_RECHECK_LIMIT": "0"}):
            result = self.run_review_pipeline(http)

        self.assertEqual(3, http.get_html.call_count)
        self.assertEqual("Fingerprint (side-mounted)", result[0]["Features"]["Sensors"])

    def test_index_edit_retries_a_known_review_and_preserves_specs_on_failure(self):
        article = self.article("Phone review", f'<li class="meta-link-specs"><a href="{SPEC_URL}">Phone</a></li>')
        original = Mock(get_html=Mock(side_effect=[index_html(), article, SPEC_HTML]))
        self.run_review_pipeline(original)
        checkpoint = self.root / "gsmarena_specifications.json"
        before = checkpoint.read_bytes()
        index = index_html(summary="An updated summary")

        failed = Mock(get_html=Mock(side_effect=[index, self.article("Unknown review")]))
        with self.assertRaisesRegex(ScrapeError, "Unresolved"):
            self.run_review_pipeline(failed)
        self.assertEqual(before, checkpoint.read_bytes())

        current = Mock(get_html=Mock(side_effect=[index, article, SPEC_HTML.replace(b"GSM", b"LTE")]))
        result = self.run_review_pipeline(current)
        self.assertEqual(3, current.get_html.call_count)
        self.assertEqual("LTE", result[0]["Network"]["Technology"])

    def test_edited_exclusion_can_produce_a_specification(self):
        source, state, output = self.root / "reviews.csv", self.root / "state.json", self.root / "specs.json"
        archived = self.record()
        archived["_metadata"]["review_url"] = "https://www.gsmarena.com/archived-review-3333.php"
        save_json([archived], output)
        reviews.save_to_csv([{"review_url": REVIEW_URL, "phone_name": "Android 12 review"}], source)
        options = dict(output_file=output, output_csv=self.root / "specs.csv", state_file=state)
        excluded = Mock(get_html=Mock(return_value=self.article("Android 12 review")))
        specs.scrape_specs_from_csv(source, client=excluded, **options)
        self.assertIn(REVIEW_URL, load_json(state, dict)["excluded_reviews"])

        reviews.save_to_csv([{"review_url": REVIEW_URL, "phone_name": "Phone review"}], source)
        article = self.article("Phone review", f'<li class="meta-link-specs"><a href="{SPEC_URL}">Phone</a></li>')
        current = Mock(get_html=Mock(side_effect=[article, SPEC_HTML]))
        specs.scrape_specs_from_csv(source, client=current, **options)

        self.assertNotIn(REVIEW_URL, load_json(state, dict)["excluded_reviews"])
        saved = load_json(output, list)
        self.assertEqual(2, len(saved))
        self.assertEqual(archived, saved[0])
        self.assertEqual(REVIEW_URL, saved[1]["_metadata"]["review_url"])

    def test_recheck_budget_covers_both_the_newest_and_least_recently_checked_reviews(self):
        now = time.time()
        rows = [dict(review_url=url, date=date) for url, date in (
            ("recent", "01 December 2026"), ("second", "02 November 2026"),
            ("old", "03 October 2026"), ("checked", "02 December 2026"))]
        checks = {"checked": {"checked_at": now}, "second": {"checked_at": now - 8 * 24 * 60 * 60}}

        self.assertEqual({"recent", "old"}, specs.schedule_rechecks(rows, checks, now, limit=2))

    def test_capped_run_is_not_marked_complete(self):
        state = self.root / "state.json"
        reviews.scrape_gsmarena_reviews(json_output=self.root / "out.json", state_file=state,
                                       max_pages=1, client=Mock(get_html=Mock(return_value=index_html(next_page=2))))
        self.assertFalse(load_json(state, dict)["complete"])

    def test_corrupt_checkpoint_is_not_treated_as_empty(self):
        output = self.root / "specs.json"
        output.write_text("truncated-json", encoding="utf-8")
        with self.assertRaises(ScrapeError):
            specs.load_existing_specs(output)
        self.assertEqual("truncated-json", output.read_text())

    def test_atomic_write_failure_preserves_previous_checkpoint(self):
        output = self.root / "specs.json"
        save_json([self.record()], output)
        before = output.read_bytes()
        with patch("gsmarena_io.os.replace", side_effect=OSError("disk error")):
            with self.assertRaises(OSError):
                save_json([], output)
        self.assertEqual(before, output.read_bytes())
        self.assertEqual([output], list(self.root.iterdir()))

    def test_legacy_records_with_metadata_name_remain_readable(self):
        old = self.record()
        del old["phone_name"]
        output = self.root / "specs.json"
        save_json([old], output)
        self.assertEqual([old], specs.load_existing_specs(output))

    def test_main_returns_nonzero_on_failure_even_with_old_output(self):
        with patch("gsmarena_scrape.run", side_effect=ScrapeError("HTTP 403")) as run:
            self.assertEqual(1, pipeline.main([]))
            run.assert_called_once_with(asset_max_bytes=None)

    def test_main_passes_asset_size_limit_for_current_and_legacy_options(self):
        for option in ("--asset-max-bytes", "--device-asset-max-bytes"):
            with self.subTest(option=option), patch("gsmarena_scrape.run", return_value=[]) as run:
                self.assertEqual(0, pipeline.main([option, "10485760"]))
                run.assert_called_once_with(asset_max_bytes=10 * 1024 * 1024)


if __name__ == "__main__":
    unittest.main()
