#!/usr/bin/env python3
"""Inspect external player scripts and static player AJAX endpoints.

This is a diagnostic only: it never guesses dynamic parameters or claims that an
HTTP 200 embed is playable. It reports the source page, discovered player hosts,
and whether Dailymotion metadata actually exposes an HLS stream.
"""
from __future__ import annotations
import base64
import hashlib
import json
import secrets
from http.client import HTTPException
from concurrent.futures import ThreadPoolExecutor
import re
import sys
import time
from html import unescape
from html.parser import HTMLParser
from pathlib import Path
from urllib.error import HTTPError, URLError
from urllib.parse import parse_qs, quote, unquote, urljoin, urlsplit
from urllib.request import Request, urlopen

UA = ("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
      "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36")
PLAYER_HOSTS = (
    "dailymotion.com", "dai.ly", "ok.ru", "odnoklassniki.ru", "rumble.com",
    "filemoon.sx", "filemoon.to", "streamwish.to", "streamwish.com",
    "streamtape.com", "streamtape.to", "vidhide.com", "vidhidepro.com",
    "vidhideplus.com", "vidmoly.to", "filelions.to", "mp4upload.com",
    "doodstream.com", "mixdrop.co", "voe.sx", "streamsb.net", "sbembed.com",
    "streamhub.to", "gdriveplayer.to", "googlevideo.com", "uqload.com",
    "vidplay.online", "vidplay.site", "mycloud.to", "vidguard.to",
    "streamruby.com", "streamup.to", "streamvid.net", "upstream.to",
    "odysee.com", "odycdn.com", "rumble.cloud", "d.tube", "9anime.cx",
    "bysejikuar.com", "xianxiaplayer.online", "abyssplayer.com",
    "lplaygo.com", "morencius.com", "workers.dev",
)
SCRIPT_PATH = re.compile(r"(player|video|embed|server|theme|custom|widget|main|ajax)", re.I)
ENDPOINT = re.compile(
    r"""(?i)(?:(?:ajaxurl|playerUrl|embedUrl)\s*[:=]\s*|["'](?:url|endpoint)["']\s*:\s*)["']([^"']*(?:admin-ajax\.php|wp-json/|/ajax/|/player/|/embed/)[^"']*)["']"""
)
URL_PATTERN = re.compile(r"""(?i)(?:https?:)?//[^\s"'<>\\]+""")
SOURCES = (
    ("AnimeCube", "https://animecube.live/watch/x83r3zh"),
    ("DonghuaFun", "https://donghuafun.com/index.php/vod/detail/id/25.html"),
    ("Anime4i", "https://anime4i.com/beyond-times-gaze-episode-52-english-subtitles"),
    ("ChineseAnime", "https://chineseanime.in/2026/12/13/martial-master-episode-717-multiple-subtitles/"),
    ("ChineseAnimeTV", "https://chineseanimetv.com/watch/a-good-day-to-ascend-episode-24"),
    ("DonghuaNation", "https://donghuanation.com/watch/martial-universe-season-7-episode-5"),
    ("DonghuaWorld", "https://donghuaworld.live/beyond-times-gaze-episode-52/"),
    ("Donghive", "https://donghive.vip/beyond-times-gaze-episode-52-subtitle-indonesia/"),
    ("DonghuaZone", "https://www.donghuazone.com/2026/12/beyond-times-gaze-episode-52-4k-indo.html"),
    ("LMAnime", "https://lmanime.com/jade-dynasty-episode-96/"),
    ("MisterDonghua", "https://misterdonghua.com/shrouding-the-heavens-episode-193-mister-donghua/"),
    ("MyDonghua", "https://mydonghua.com/watch/a-record-of-a-mortals-journey-to-immortality.html/204"),
    ("NarulDonghua", "https://naruldonghua.com/the-demon-hunter-chang-yuan-tu-episode-107-multi-sub/"),
    ("XiaoBhai", "https://xiaobhaidonghua.com/martial-master-episode-717-subtitle-multi/"),
)

TARGETED_EPISODE_SAMPLES = (
    ("MisterDonghua target Soul Land 2 episode 178",
     "https://misterdonghua.com/soul-land-2-the-peerless-tang-sect-episode-178-mister-donghua/"),
    ("Anime4i target Soul Land 2 episode 178",
     "https://anime4i.com/soul-land-2-the-peerless-tang-sect-episode-178-english-subtitles"),
    ("NarulDonghua target Byse Jikuar episode 1",
     "https://naruldonghua.com/dao-of-the-bizarre-immortal-episode-1-english-sub/"),
)


class VisibleTextParser(HTMLParser):
    HIDDEN = {"script", "style", "template", "noscript"}

    def __init__(self):
        super().__init__()
        self.hidden_depth = 0
        self.parts = []

    def handle_starttag(self, tag, attrs):
        if tag.lower() in self.HIDDEN:
            self.hidden_depth += 1

    def handle_endtag(self, tag):
        if tag.lower() in self.HIDDEN and self.hidden_depth:
            self.hidden_depth -= 1

    def handle_data(self, data):
        if not self.hidden_depth and data.strip():
            self.parts.append(data)


def visible_text(html):
    parser = VisibleTextParser()
    parser.feed(html or "")
    return " ".join(" ".join(parser.parts).split())


def has_dead_player_message(html):
    return bool(re.search(
        r"video cannot be played|video unavailable|not available in your region",
        visible_text(html)[:100_000],
        re.I,
    ))


def classify_http_probe(status):
    """Describe a probe response without confusing access blocks with dead player routes."""
    if status is None:
        return "not_checked"
    if status in (200, 206):
        return "reachable"
    if status == 400:
        return "request_rejected_or_signed_url"
    if status in (401, 403):
        return "access_restricted_from_probe"
    if status == 404:
        return "not_found_at_probe_url"
    if status == 429:
        return "rate_limited"
    if status == 0:
        return "network_inconclusive"
    if 500 <= status <= 599:
        return "upstream_error"
    if 300 <= status <= 399:
        return "redirect"
    return "http_status_" + str(status)

def should_probe_ajax_endpoint(url):
    parsed = urlsplit(url)
    return not (
        parsed.path.rstrip("/").endswith("/admin-ajax.php")
        and not re.search(r"(?:^|&)action=", parsed.query, re.I)
    )


def abyssplayer_payload_urls(body, page_url):
    urls = set()
    summaries = []
    pattern = re.compile(r"""(?is)\bdatas\s*[:=]\s*["']([A-Za-z0-9_+/=-]{24,})["']""")
    for match in pattern.finditer(body or ""):
        token = match.group(1)
        try:
            decoded = base64.urlsafe_b64decode(token + "=" * (-len(token) % 4)).decode("utf-8", "replace")
        except (ValueError, TypeError):
            continue
        try:
            payload = json.loads(decoded)
        except (ValueError, TypeError):
            continue
        found = extract_urls(decoded, page_url, allow_unknown=True)
        urls.update(found)
        summaries.append({
            "keys": sorted(payload.keys()) if isinstance(payload, dict) else [],
            "candidate_hosts": sorted({host(url) for url in found}),
            "candidate_count": len(found),
        })
    return sorted(urls), summaries


class PageProbe(HTMLParser):
    def __init__(self):
        super().__init__()
        self.script_urls = []
        self.script_bodies = []
        self.anchor_links = []
        self.payloads = []
        self.media_payloads = []
        self.controls = []
        self._control_stack = []
        self._script = False
        self._current_script = []

    def handle_starttag(self, tag, attrs):
        values = dict(attrs)
        if tag == "a" and values.get("href"):
            self.anchor_links.append(values["href"])
        if tag == "script":
            self._script = True
            self._current_script = []
            if values.get("src"):
                self.script_urls.append(values["src"])
        if tag in ("iframe", "video", "source", "embed", "object"):
            for key in ("src", "data-src", "data-url", "data-embed"):
                if values.get(key):
                    self.media_payloads.append(values[key])
        if tag in ("iframe", "video", "source", "embed", "object", "button", "option", "a"):
            for key, value in values.items():
                if key in ("src", "href", "onclick", "value", "data-src", "data-url",
                           "data-embed", "data-player", "data-server", "data-id") and value:
                    self.payloads.append(value)
        if tag in ("button", "option") or values.get("role") in ("button", "tab") or (tag == "a" and values.get("onclick")):
            self._control_stack.append({"tag": tag, "attrs": values, "parts": []})
        for key, value in values.items():
            if key.startswith("data-") and value:
                self.payloads.append(value)

    def handle_data(self, data):
        if self._script and data.strip():
            self._current_script.append(data)
        for control in self._control_stack:
            control["parts"].append(data)

    def handle_endtag(self, tag):
        if tag == "script" and self._script:
            self.script_bodies.append("\n".join(self._current_script))
            self._current_script = []
            self._script = False
        if self._control_stack and self._control_stack[-1]["tag"] == tag:
            control = self._control_stack.pop()
            label = " ".join(" ".join(control["parts"]).split())
            self.controls.append({"label": label, "tag": tag, "attrs": control["attrs"]})


def get(url, referer=None, extra_headers=None):
    headers = {
        "User-Agent": UA,
        "Accept": "text/html,application/json,*/*",
        "Accept-Language": "en-US,en;q=0.9",
        "Cache-Control": "no-cache",
    }
    if referer:
        headers["Referer"] = referer
    if extra_headers:
        headers.update(extra_headers)
    last_error = ""
    for attempt in range(2):
        try:
            with urlopen(Request(url, headers=headers), timeout=18) as response:
                body = response.read(2_000_000).decode("utf-8", "replace")
                return {"status": response.status, "url": response.geturl(),
                        "type": response.headers.get("Content-Type", ""), "body": body, "error": ""}
        except HTTPError as exc:
            last_error = str(exc)
            if attempt == 0 and exc.code in (500, 502, 503, 504):
                time.sleep(1.2)
                continue
            if attempt == 0 and exc.code == 429:
                # Respect a short Retry-After only. Do not hammer a rate-limited
                # source or substitute a different route; retain the observed route.
                retry_after = exc.headers.get("Retry-After", "")
                if retry_after.isdigit() and 0 < int(retry_after) <= 8:
                    time.sleep(int(retry_after))
                    continue
            body = exc.read(500_000).decode("utf-8", "replace")
            return {"status": exc.code, "url": exc.geturl(),
                    "type": exc.headers.get("Content-Type", ""), "body": body, "error": last_error}
        except (URLError, TimeoutError, OSError, HTTPException) as exc:
            last_error = str(exc)
            if attempt == 0:
                time.sleep(0.6)
                continue
            return {"status": 0, "url": url, "type": "", "body": "", "error": last_error}
    return {"status": 0, "url": url, "type": "", "body": "", "error": last_error}


def decode_rsc(body):
    chunks = []
    for match in re.finditer(r'self\.__next_f\.push\(\[1,"(.*?)"\]\)', body, re.S):
        try:
            chunks.append(json.loads('"' + match.group(1) + '"'))
        except (ValueError, TypeError):
            continue
    return "\n".join(chunks)


def rsc_hints(body, terms):
    text = decode_rsc(body)
    snippets = []
    for term in terms:
        match = re.search(term, text, re.I)
        if match:
            snippets.append(text[max(0, match.start() - 180):match.start() + 620])
    api_paths = sorted(set(re.findall(r"""["'](/api/[^"'\s]+)""", text)))
    chunk_paths = sorted(set(re.findall(r'"(static/chunks/[^"]+\.js)"', text)))
    return {"api_paths": api_paths[:80], "chunk_paths": chunk_paths[:80], "snippets": snippets[:20]}


def probe_next_chunks(origin, body, referer):
    hints = rsc_hints(body, ())
    # Next.js App Router pages reference numeric shared chunks in the route
    # bundle's webpack runtime. The HTML already lists the hashed filenames;
    # join those two sources to inspect the actual client-side player resolver.
    all_paths = sorted(set(re.findall(r"""["']?(/?_next/static/chunks/[^"'\s]+\.js)""", decode_rsc(body))))
    all_paths = [p.lstrip("/") for p in all_paths]
    paths = [
        path for path in hints["chunk_paths"]
        if re.search(r"static/chunks/app/(?:title|catalog|watch)/", path)
    ]
    if not paths:
        paths = [path for path in hints["chunk_paths"] if "static/chunks/app/" in path]
    results = []
    fetched = set()
    pending = list(paths[:8])
    while pending and len(fetched) < 48:
        path = pending.pop(0)
        if path in fetched:
            continue
        fetched.add(path)
        url = urljoin(origin.rstrip("/") + "/_next/", path)
        response = get(url, referer)
        script = response["body"]
        api_paths = sorted(set(re.findall(r"""["'](/api/[^"'\s]+)""", script)))
        snippets = []
        for term in ("primaryTabId", "seasonId", "episodeCode", "releaseId",
                     "coreVersion", "videoId", "dailymotion", "fetch(", "sources",
                     "player", "watch/"):
            matches = list(re.finditer(re.escape(term), script, re.I))
            for match in matches[:3]:
                snippets.append({
                    "term": term,
                    "text": script[max(0, match.start() - 220):match.start() + 700],
                })
        chunk_ids = []
        for match in re.finditer(r"e\.O\(0,\[([^\]]+)\]", script):
            chunk_ids.extend(re.findall(r"\d+", match.group(1)))
        # Map the route's numeric webpack chunk IDs to the hashed filenames
        # explicitly embedded in this same page's HTML.
        for chunk_id in dict.fromkeys(chunk_ids):
            candidate = next((p for p in all_paths
                              if re.search(rf"/{re.escape(chunk_id)}-[^/]+\.js$", "/" + p)), None)
            if candidate and candidate not in fetched:
                pending.append(candidate)
        results.append({
            "path": path,
            "status": response["status"],
            "final_url": response["url"],
            "api_paths": api_paths[:60],
            "webpack_chunk_ids": list(dict.fromkeys(chunk_ids))[:120],
            "snippets": snippets[:30],
        })
    return results


def host(url):
    return (urlsplit(url).hostname or "").lower()


def normalize_internal_link(raw, base_url):
    value = unescape(str(raw)).strip().replace(r'\"', '"').replace(r'\/', '/')
    value = value.strip().strip("\"'")
    if not value or value.startswith(("javascript:", "mailto:", "data:", "#")):
        return None
    absolute = urljoin(base_url, value)
    if host(absolute) != host(base_url) or urlsplit(absolute).scheme not in ("http", "https"):
        return None
    return absolute


CONTENT_ROUTE_PATH = re.compile(
    r"/(?:anime|series|donghua|title|watch|episode|detail|search/label|a-z)(?:/|$)"
    r"|/\d{4}/\d{1,2}/\d{1,2}/",
    re.I,
)
CONTENT_ROUTE_SLUG = re.compile(
    r"(?:^|/)[^/]*(?:episode|season|multi-sub|english-sub|movie)[^/]*(?:/|$)",
    re.I,
)


def is_content_route(url):
    path = urlsplit(url).path
    return bool(CONTENT_ROUTE_PATH.search(path) or CONTENT_ROUTE_SLUG.search(path))


def is_direct_media_url(url):
    parsed = urlsplit(str(url or ""))
    parsed_host = (parsed.hostname or "").lower()
    if parsed_host.endswith(".vkuser.net") and parse_qs(parsed.query).get("cmd") == ["videoPlayerCdn"]:
        return False
    return bool(re.search(r"(?i)\.(?:m3u8|pmp4|mp4|mkv|webm|m4v)(?:$|[?#])", str(url or "")))


def host_is_or_subdomain(parsed_host, domain):
    return parsed_host == domain or parsed_host.endswith("." + domain)


def is_signed_dailymotion_media(url):
    parsed = urlsplit(str(url or ""))
    parsed_host = (parsed.hostname or "").lower()
    return (
        host_is_or_subdomain(parsed_host, "dailymotion.com")
        and parsed.path.lower().startswith("/cdn/")
        and "sec" in parse_qs(parsed.query)
    )


def is_xianxia_post_endpoint(url):
    parsed = urlsplit(str(url or ""))
    parsed_host = (parsed.hostname or "").lower()
    return host_is_or_subdomain(parsed_host, "xianxiaplayer.online") and parsed.path.lower().endswith("/session/refresh")


def is_okru_cdn_command(url):
    parsed = urlsplit(str(url or ""))
    parsed_host = (parsed.hostname or "").lower()
    return parsed_host.endswith(".vkuser.net") and parse_qs(parsed.query).get("cmd") == ["videoPlayerCdn"]


def is_worker_pool_origin(url):
    parsed = urlsplit(str(url or ""))
    parsed_host = (parsed.hostname or "").lower()
    return host_is_or_subdomain(parsed_host, "workers.dev") and parsed.path in ("", "/")


def is_rumble_non_player_page(url):
    parsed = urlsplit(str(url or ""))
    parsed_host = (parsed.hostname or "").lower()
    path = parsed.path.lower()
    return host_is_or_subdomain(parsed_host, "rumble.com") and (
        path.startswith(("/v", "/share/", "/user/", "/search", "/i/"))
    )


def is_player(url):
    if is_direct_media_url(url):
        return True
    parsed = urlsplit(url)
    parsed_host = host(url)
    path = parsed.path.lower()
    if parsed_host.endswith(".dailymotion.com") or parsed_host == "dailymotion.com":
        if parsed_host == "geo.dailymotion.com":
            return "/player/" in path and path.endswith(".html")
        if parsed_host in ("www.dailymotion.com", "dailymotion.com"):
            return "/video/" in path or "/embed/video/" in path
        return False
    if parsed_host == "dai.ly":
        return bool(path.strip("/"))
    if parsed_host in ("ok.ru", "m.ok.ru"):
        return bool(re.search(r"/(?:video|videoembed)/\d+", path))
    if host_is_or_subdomain(parsed_host, "odycdn.com"):
        return "/v6/streams/" in path or "/player/" in path
    if host_is_or_subdomain(parsed_host, "rumble.com"):
        return path.startswith("/embed/") or (parsed_host == "e.rumble.com" and path.startswith("/~"))
    if host_is_or_subdomain(parsed_host, "rumble.cloud"):
        return "/hls" in path or bool(re.search(r"\.(?:m3u8|mp4)(?:$|[?#])", url, re.I))
    if host_is_or_subdomain(parsed_host, "xianxiaplayer.online"):
        return not path.endswith("/session/refresh") and (
            "/api/v1/embed/" in path or "/embed/" in path or "/player/" in path
        )
    if host_is_or_subdomain(parsed_host, "lplaygo.com"):
        return path.startswith(("/e/", "/embed", "/player/"))
    if host_is_or_subdomain(parsed_host, "morencius.com"):
        return path.startswith(("/e/", "/embed", "/player/"))
    if host_is_or_subdomain(parsed_host, "abyssplayer.com"):
        return bool(path.strip("/"))
    if host_is_or_subdomain(parsed_host, "bysejikuar.com"):
        return path.startswith(("/d/", "/embed", "/player/")) or bool(re.search(r"/[a-z0-9_-]{8,}", path))
    if parsed_host == "odysee.com" or parsed_host.endswith(".odysee.com"):
        return path.startswith(("/@", "/$/embed/@"))
    if parsed_host == "vidhide.com" or parsed_host.endswith(".vidhide.com"):
        return path.startswith(("/v/", "/embed/", "/player/"))
    if parsed_host == "streamwish.to" or parsed_host.endswith(".streamwish.to"):
        return path.startswith(("/e/", "/embed/", "/player/"))
    if host_is_or_subdomain(parsed_host, "d.tube"):
        return "/v/" in path or "/watch" in path
    if host_is_or_subdomain(parsed_host, "workers.dev"):
        return parsed_host != "a.workers.dev" and ("/media/v1." in path or path.startswith("/media/v1/"))
    if parsed_host == "st.okcdn.ru":
        return bool(re.search(r"\.(?:m3u8|mp4)(?:$|[?#])", url, re.I))
    known_host = any(
        parsed_host == item or parsed_host.endswith("." + item)
        for item in PLAYER_HOSTS if item not in ("dailymotion.com", "dai.ly")
    )
    if known_host:
        if path in ("", "/", "/cookiepolicy") or path.startswith(("/static/", "/assets/", "/cookiepolicy", "/api/")):
            return False
        return True
    return is_direct_media_url(url)


def extract_urls(payload, base, allow_unknown=False):
    normalized = unescape(str(payload or "")).replace(r"\/", "/").replace(r"\u002F", "/").replace(r"\x2F", "/")
    scan_texts = [normalized]
    # Some server tabs store an entire iframe document as a Base64 value attribute.
    for token in re.findall(r"(?i)[A-Za-z0-9+/_=-]{32,}", normalized):
        try:
            padded = token + "=" * ((4 - len(token) % 4) % 4)
            decoded = base64.urlsafe_b64decode(padded).decode("utf-8", "replace")
            if "<iframe" in decoded.lower() or "http" in decoded.lower():
                scan_texts.append(unescape(decoded.replace(r"\/", "/")))
        except (ValueError, UnicodeError):
            continue
    found = []
    for text in scan_texts:
        for match in URL_PATTERN.finditer(text):
            value = match.group(0).rstrip("),;]")
            try:
                absolute = urljoin(base, value)
            except ValueError:
                continue
            parsed_host = host(absolute)
            if (is_okru_cdn_command(absolute) or is_worker_pool_origin(absolute)
                    or is_rumble_non_player_page(absolute) or is_xianxia_post_endpoint(absolute)):
                continue
            blocked = ("doubleclick", "googlesyndication", "google-analytics", "adservice", "ads.", "adserver",
                       "s.w.org", "w.org", "wordpress.org", "schema.org", "histats.com", "t.me", "telegram", "whatsapp", "dmca", "googletagmanager", "googleapis.com", "gstatic.com", "googleusercontent.com",
                       "facebook", "instagram", "twitter", "gravatar", "disqus", "tracker")
            known_player = is_player(absolute)
            valid_host = bool(re.fullmatch(
                r"(?=.{1,253}$)(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)(?:\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)+",
                parsed_host, re.I
            ))
            labelled_external = (
                allow_unknown and valid_host and parsed_host != host(base)
                and not any(token in parsed_host for token in blocked)
                and urlsplit(absolute).scheme in ("http", "https")
            )
            if known_player or labelled_external:
                found.append(absolute)
    return found

def control_player_candidates(controls, base):
    """Allow unknown hosts only when an explicit server/player control advertises them."""
    found = set()
    player_label = re.compile(
        r"(dailymotion|ok\.?ru|okru|rumble|odysee|lplaygo|morencius|abyss|byse|d\.tube|multi|dark|av player|server|player|mirror|"
        r"vid.?hide|mp4upload|myplayer|xianxia|magaplay|ab-ads|\bdm\b)",
        re.I,
    )
    for control in controls:
        label = control.get("label", "")
        if not player_label.search(label):
            continue
        for key, value in control.get("attrs", {}).items():
            if key in ("href", "onclick", "value") or key.startswith("data-"):
                found.update(extract_urls(value, base, allow_unknown=True))
    return found


def mirror_page_routes(controls, page_url):
    """Find site-owned /v/<server>/ routes advertised by player selectors."""
    routes = set()
    for control in controls:
        for key in ("value", "href", "data-url", "data-src"):
            raw = control["attrs"].get(key, "")
            if not raw:
                continue
            absolute = urljoin(page_url, unescape(raw))
            parsed = urlsplit(absolute)
            if host(absolute) == host(page_url) and re.search(r"/v/\d+/?$", parsed.path, re.I):
                routes.add(absolute)
    return sorted(routes)


def player_config_routes(controls, page_url):
    """Find same-site JSON endpoints explicitly attached to player controls."""
    routes = set()
    for control in controls:
        raw = control["attrs"].get("data-player-config-url", "")
        if not raw:
            continue
        cleaned = unescape(raw).replace("\\/", "/").replace("\\\"", "").replace('"', "").strip()
        absolute = urljoin(page_url, cleaned)
        parsed = urlsplit(absolute)
        if host(absolute) == host(page_url) and "player-config" in parsed.path.lower():
            routes.add(absolute)
    return sorted(routes)



def maccms_player_candidates(body, base):
    """Resolve a MacCMS player_aaaa object without guessing when its source is empty."""
    match = re.search(r"""var\s+player_aaaa\s*=\s*""", body or "")
    if not match:
        return []
    start = (body or "").find("{", match.end())
    if start < 0:
        return []
    depth = 0
    quoted = False
    escaped = False
    object_text = None
    for index in range(start, len(body)):
        char = body[index]
        if quoted:
            if escaped:
                escaped = False
            elif char == "\\":
                escaped = True
            elif char == '"':
                quoted = False
        else:
            if char == '"':
                quoted = True
            elif char == "{":
                depth += 1
            elif char == "}":
                depth -= 1
                if depth == 0:
                    object_text = body[start:index + 1]
                    break
    if not object_text:
        return []
    try:
        config = json.loads(object_text.replace(r"\/", "/"))
    except (ValueError, TypeError):
        return []
    if not isinstance(config, dict):
        return []
    raw = str(config.get("url") or "").strip()
    if not raw:
        return []
    try:
        encrypt = int(config.get("encrypt") or 0)
    except (ValueError, TypeError):
        encrypt = 0
    try:
        if encrypt == 1:
            token = raw + "=" * ((4 - len(raw) % 4) % 4)
            raw = base64.urlsafe_b64decode(token).decode("utf-8", "replace")
        elif encrypt == 2:
            raw = unquote(raw)
    except (ValueError, TypeError, UnicodeError):
        return []
    raw = unescape(raw).replace(r"\/", "/").strip()
    iframe = re.search(r"""(?is)<iframe[^>]+src=["']([^"']+)""", raw)
    if iframe:
        raw = iframe.group(1)
    if raw.startswith(("http://", "https://", "//")):
        target = urljoin(base, raw)
    else:
        provider = str(config.get("from") or "").strip().lower()
        if provider in ("dailymotion", "dm"):
            target = "https://www.dailymotion.com/embed/video/" + raw
        elif provider == "rumble":
            target = "https://rumble.com/embed/" + raw.strip("/")
        elif provider in ("okru", "ok.ru", "ok"):
            target = "https://ok.ru/videoembed/" + raw
        elif provider in ("youtube", "you-tube"):
            target = "https://www.youtube.com/embed/" + raw
        else:
            return []
    if host(target) == host(base) or not is_player(target):
        return []
    return [target]



def player_config_candidates(body, base):
    """Resolve provider-config JSON the same way the CloudStream provider does."""
    try:
        config = json.loads(body)
    except (ValueError, TypeError):
        return []
    if not isinstance(config, dict):
        return []
    found = set()
    provider = str(config.get("provider", "")).lower()
    video_id = str(config.get("video_id", "")).strip()
    if provider == "dailymotion" and video_id:
        player_id = str(config.get("player_id") or "x1j18a").strip()
        found.add(f"https://geo.dailymotion.com/player/{player_id}.html?video={video_id}")
    raw_embed = str(config.get("embed_url", "")).strip()
    if raw_embed:
        absolute = urljoin(base, unescape(raw_embed).replace("\\/", "/"))
        if "/stream/embed/" in absolute:
            token = absolute.split("/stream/embed/", 1)[1].split("?", 1)[0].strip("/")
            try:
                padded = token.replace("-", "+").replace("_", "/")
                padded += "=" * ((4 - len(padded) % 4) % 4)
                decoded = base64.urlsafe_b64decode(padded).decode("utf-8", "replace")
                target = json.loads(decoded).get("u", "")
                if target:
                    absolute = urljoin(absolute, target)
            except (ValueError, TypeError, UnicodeError):
                pass
        if host(absolute) and host(absolute) != host(base):
            found.add(absolute)
    return sorted(found)


def xianxia_config_urls(html):
    """Find tokenized Xianxia config URLs embedded in its player page."""
    pattern = re.compile(
        r"""https://xianxiaplayer\.online/api/v1/embed/[A-Za-z0-9-]+/config\?token=[^"'<>\s]+""",
        re.I,
    )
    return list(dict.fromkeys(match.group(0).rstrip("\\") for match in pattern.finditer(html or "")))


def dailymotion_metadata_summary(body):
    try:
        root = json.loads(body)
    except (ValueError, TypeError):
        return {"hls_auto_count": 0, "progressive_auto_count": 0, "subtitle_count": 0, "subtitle_labels": []}
    qualities = root.get("qualities") or {}
    auto = qualities.get("auto") or []
    hls_count = sum(
        1 for item in auto
        if isinstance(item, dict) and ".m3u8" in str(item.get("url", "")).lower()
    ) if isinstance(auto, list) else 0
    progressive_count = sum(
        1 for item in auto
        if isinstance(item, dict) and re.search(r"(?i)\.(?:pmp4|mp4)(?:$|[?#])", str(item.get("url", "")))
    ) if isinstance(auto, list) else 0
    subtitle_data = ((root.get("subtitles") or {}).get("data") or {})
    labels = []
    if isinstance(subtitle_data, dict):
        for key, entry in subtitle_data.items():
            if not isinstance(entry, dict):
                continue
            urls = entry.get("urls") or []
            if isinstance(urls, list) and any(isinstance(url, str) and url.startswith(("https://", "http://")) for url in urls):
                labels.append(str(entry.get("label") or key))
    return {
        "hls_auto_count": hls_count,
        "progressive_auto_count": progressive_count,
        "subtitle_count": len(labels),
        "subtitle_labels": sorted(set(labels)),
    }


def should_warn_player(player):
    if player.get("dead_player_message"):
        return True
    if player.get("kind") in ("direct_media", "signed_media") or is_direct_media_url(player.get("url")):
        return False
    host = str(player.get("host") or "").lower()
    # GeoDailymotion embeds load their video/config dynamically; the iframe
    # HTML is not expected to expose Dailymotion's HLS metadata endpoint.
    if host == "geo.dailymotion.com":
        return False
    if not host.endswith("dailymotion.com"):
        return False
    metadata_status = player.get("metadata_status")
    if metadata_status is not None and metadata_status != 200:
        return True
    return metadata_status == 200 and not (
        player.get("hls_auto_count", 0) or player.get("progressive_auto_count", 0)
    )


def xianxia_stream_urls(body):
    try:
        root = json.loads(body)
    except (ValueError, TypeError):
        return []
    data = root.get("data") if isinstance(root, dict) else {}
    sources = data.get("sources") if isinstance(data, dict) else []
    if not isinstance(sources, list):
        return []
    return list(dict.fromkeys(
        item.get("src", "").strip() for item in sources
        if isinstance(item, dict) and isinstance(item.get("src", ""), str)
        and item.get("src", "").strip().startswith(("https://", "http://"))
    ))


def hls_manifest_summary(body):
    text = body.decode("utf-8", "replace") if isinstance(body, bytes) else str(body or "")
    lines = [line.strip() for line in text.splitlines() if line.strip()]
    audio_tracks = []
    subtitle_tracks = []
    variant_count = 0

    def attributes(line):
        result = {}
        for match in re.finditer(r'([A-Z0-9-]+)=("(?:[^"]*)"|[^,]*)', line):
            result[match.group(1)] = match.group(2).strip('"')
        return result

    for line in lines:
        if line.startswith("#EXT-X-STREAM-INF:"):
            variant_count += 1
        elif line.startswith("#EXT-X-MEDIA:"):
            item = attributes(line)
            kind = item.get("TYPE", "").upper()
            track = {
                "name": item.get("NAME", ""),
                "language": item.get("LANGUAGE", ""),
                "default": item.get("DEFAULT", "").upper() == "YES",
                "autoselect": item.get("AUTOSELECT", "").upper() == "YES",
                "uri": item.get("URI", ""),
            }
            if kind == "AUDIO":
                audio_tracks.append(track)
            elif kind == "SUBTITLES":
                subtitle_tracks.append(track)

    return {
        "variant_count": variant_count,
        "audio_tracks": audio_tracks,
        "subtitle_tracks": subtitle_tracks,
    }


def probe_stream(url, referer):
    headers = {
        "User-Agent": UA,
        "Accept": "*/*",
        "Referer": referer,
        "Range": "bytes=0-65535",
    }
    try:
        with urlopen(Request(url, headers=headers), timeout=12) as response:
            body = response.read(65536)
            is_hls = body.lstrip().startswith(b"#EXTM3U")
            return {
                "status": response.status,
                "content_type": response.headers.get("Content-Type", ""),
                "hls_manifest": is_hls,
                "hls_details": hls_manifest_summary(body) if is_hls else None,
            }
    except HTTPError as exc:
        return {"status": exc.code, "content_type": exc.headers.get("Content-Type", ""), "hls_manifest": False, "hls_details": None}
    except (URLError, TimeoutError, OSError, HTTPException):
        return {"status": 0, "content_type": "", "hls_manifest": False, "hls_details": None}


def xianxia_config_summary(body):
    try:
        root = json.loads(body)
    except (ValueError, TypeError):
        return {"source_count": 0, "track_count": 0, "source_types": [], "stream_hosts": []}
    data = root.get("data") if isinstance(root, dict) else {}
    data = data if isinstance(data, dict) else {}
    sources = data.get("sources") or []
    tracks = data.get("tracks") or []
    if not isinstance(sources, list):
        sources = []
    if not isinstance(tracks, list):
        tracks = []
    stream_urls = [
        item.get("src", "") for item in sources
        if isinstance(item, dict) and isinstance(item.get("src", ""), str)
    ]
    return {
        "source_count": len(stream_urls),
        "track_count": len(tracks),
        "source_types": sorted({str(item.get("type", "")) for item in sources if isinstance(item, dict)}),
        "stream_hosts": sorted({host(url) for url in stream_urls if host(url)}),
    }


def odysee_request_params(candidate):
    """Preserve the signed embed query when preparing Odysee's get request."""
    parsed = urlsplit(candidate)
    raw_path = parsed.path
    if "/embed/" not in raw_path:
        return None
    claim_path = unquote(raw_path.split("/embed/", 1)[1]).strip("/")
    if not claim_path.startswith("@") or "/" not in claim_path:
        return None
    params = {"uri": "lbry://" + claim_path, "save_file": False}
    query = parse_qs(parsed.query)
    for key in ("signature", "signature_ts", "r"):
        if query.get(key):
            params[key] = query[key][0]
    return params


def odysee_stream_url(payload):
    """Read the streaming URL from current and legacy Odysee get() response shapes."""
    if not isinstance(payload, dict):
        return ""
    root = payload.get("result") or payload.get("data") or payload
    if not isinstance(root, dict):
        return ""
    output = (root.get("outputs") or [{}])[0]
    if not isinstance(output, dict):
        output = {}
    candidates = (
        root.get("streaming_url"),
        root.get("content_url"),
        root.get("contentUrl"),
        (root.get("value") or {}).get("streaming_url")
            if isinstance(root.get("value"), dict) else None,
        output.get("streaming_url"),
        (output.get("value") or {}).get("streaming_url")
            if isinstance(output.get("value"), dict) else None,
        (root.get("result") or {}).get("streaming_url")
            if isinstance(root.get("result"), dict) else None,
        (root.get("data") or {}).get("streaming_url")
            if isinstance(root.get("data"), dict) else None,
    )
    return next((item for item in candidates
                 if isinstance(item, str) and item.startswith(("https://", "http://"))), "")


def odysee_v6_direct_url(value):
    signed_stream = odysee_stream_url(value)
    if not signed_stream:
        return ""
    parts = [unquote(part) for part in urlsplit(signed_stream).path.split("/") if part]
    try:
        streams_index = parts.index("streams")
    except ValueError:
        return ""
    if streams_index < 1 or parts[streams_index - 1].lower() != "v6" or streams_index + 2 >= len(parts):
        return ""
    claim_id = parts[streams_index + 1]
    sd_hash = parts[streams_index + 2]
    if sd_hash.lower().endswith(".mp4"):
        sd_hash = sd_hash[:-4]
    if not claim_id or not sd_hash:
        return ""
    return f"https://player.odycdn.com/v6/streams/{claim_id}/{sd_hash[:6]}.mp4"


def odysee_embedded_content_url(body):
    """Extract the progressive media URL published by Odysee's embed JSON-LD."""
    text = unescape((body or "").replace(r"\/", "/").replace(r"\u0026", "&"))
    match = re.search(
        r"""(?is)["']contentUrl["']\s*:\s*["']([^"']+)["']""",
        text,
    )
    if not match:
        return ""
    return unescape(match.group(1)).replace(r"\/", "/").replace(r"\u0026", "&")


def probe_media_range(url, referer):
    """Request only the first KiB so the live audit can detect CDN HTTP failures."""
    headers = {
        "User-Agent": UA,
        "Accept": "*/*",
        "Range": "bytes=0-1023",
        "Origin": "https://odysee.com",
        "Referer": referer,
    }
    try:
        with urlopen(Request(url, headers=headers), timeout=15) as response:
            response.read(1024)
            return {
                "status": response.status,
                "content_type": response.headers.get("Content-Type", ""),
                "content_range": response.headers.get("Content-Range", ""),
                "accept_ranges": response.headers.get("Accept-Ranges", ""),
            }
    except HTTPError as exc:
        return {
            "status": exc.code,
            "content_type": exc.headers.get("Content-Type", ""),
            "content_range": exc.headers.get("Content-Range", ""),
            "accept_ranges": exc.headers.get("Accept-Ranges", ""),
        }
    except (URLError, TimeoutError, OSError, HTTPException):
        return {"status": 0, "content_type": "", "content_range": "", "accept_ranges": ""}


def post_json(url, payload, referer):
    headers = {
        "User-Agent": UA,
        "Accept": "application/json",
        "Content-Type": "application/json-rpc",
        "Origin": "https://odysee.com",
        "Referer": referer,
        "X-Requested-With": "XMLHttpRequest",
    }
    request = Request(url, data=json.dumps(payload).encode("utf-8"), headers=headers, method="POST")
    try:
        with urlopen(request, timeout=12) as response:
            return {"status": response.status, "body": response.read(1_000_000).decode("utf-8", "replace")}
    except HTTPError as exc:
        return {"status": exc.code, "body": exc.read(500_000).decode("utf-8", "replace")}
    except (URLError, TimeoutError, OSError, HTTPException):
        return {"status": 0, "body": ""}


def rumble_embed_summary(body):
    """Mirror the repository's SiteRumbleExtractor file/subtitle discovery."""
    media = re.findall(
        r"""["']file["']\s*:\s*["'](https?://[^"']+\.(?:mp4|m3u8)(?:[^"']*)?)["']""",
        body or "",
        re.I,
    )
    subtitles = re.findall(
        r"""["']file["']\s*:\s*["'](https?://[^"']+\.vtt[^"']*)["']\s*,\s*["']label["']\s*:\s*["']([^"']+)["']""",
        body or "",
        re.I,
    )
    return {
        "rumble_file_count": len(set(media)),
        "rumble_subtitle_labels": sorted({label for _, label in subtitles}),
    }


def rumble_hls_count(body):
    """Count HLS URLs exposed by the same Rumble embedJS response used by providers."""
    try:
        root = json.loads(body)
    except (ValueError, TypeError):
        return 0
    streams = set()
    variants = (root.get("ua") or {}).get("hls") or {}
    if isinstance(variants, dict):
        for item in variants.values():
            if isinstance(item, dict):
                url = item.get("url", "")
                if isinstance(url, str) and url.startswith(("https://", "http://")):
                    streams.add(url)
    fallback = ((root.get("u") or {}).get("hls") or {}).get("url", "")
    if isinstance(fallback, str) and fallback.startswith(("https://", "http://")):
        streams.add(fallback)
    return len(streams)


def sample_cache_path(provider):
    slug = re.sub(r"[^a-z0-9]+", "_", provider.lower()).strip("_")
    return Path("monitor-output") / "pages" / (slug + ".html")


def load_sample_page(provider, page_url):
    cached = sample_cache_path(provider)
    if cached.is_file():
        try:
            return {
                "status": 200,
                "url": page_url,
                "type": "text/html",
                "body": cached.read_text(encoding="utf-8", errors="replace"),
                "error": "",
                "cached": True,
            }
        except OSError:
            pass
    return get(page_url)


def animecube_api_summary(page_url):
    """Exercise AnimeCube's live context/source APIs, including its X-Obf AES-GCM payload."""
    parsed = urlsplit(page_url)
    episode_code = parse_qs(parsed.query).get("episode", [None])[0]
    if not episode_code and parsed.path.startswith("/watch/"):
        episode_code = parsed.path.rstrip("/").split("/")[-1]
    if not episode_code:
        return {"animecube_episode_code": "", "animecube_api_note": "No episode query or legacy watch code."}

    encoded_code = quote(episode_code, safe="")
    context = get(
        f"https://animecube.live/api/watch/{encoded_code}/context",
        page_url,
    )
    summary = {
        "animecube_episode_code": episode_code,
        "animecube_context_status": context["status"],
    }
    try:
        envelope = json.loads(context["body"])
        data = envelope.get("data") if isinstance(envelope, dict) else None
        summary["animecube_context_success"] = bool(envelope.get("success")) if isinstance(envelope, dict) else False
        if isinstance(data, dict):
            anime = data.get("anime") or {}
            summary["animecube_context_title"] = anime.get("title", "") if isinstance(anime, dict) else ""
            groups = data.get("episodeGroups") or []
            summary["animecube_context_episode_count"] = sum(
                len(group.get("episodes") or []) for group in groups if isinstance(group, dict)
            ) if isinstance(groups, list) else 0
    except (ValueError, TypeError, AttributeError):
        summary["animecube_context_success"] = False

    obf = secrets.token_hex(16)
    source_response = get(
        f"https://animecube.live/api/watch/{encoded_code}/sources",
        page_url,
        {"X-Obf": obf, "Accept": "application/json"},
    )
    summary["animecube_sources_status"] = source_response["status"]
    try:
        envelope = json.loads(source_response["body"])
        data = envelope.get("data") if isinstance(envelope, dict) else None
        if not isinstance(data, dict):
            return summary
        encrypted = data.get("d")
        if isinstance(encrypted, str) and encrypted:
            raw = base64.b64decode(encrypted)
            if len(raw) <= 28:
                raise ValueError("Encrypted source payload is too short.")
            from cryptography.hazmat.primitives.ciphers.aead import AESGCM
            key = hashlib.sha256(obf.encode("utf-8")).digest()
            decoded = AESGCM(key).decrypt(raw[:12], raw[12:], None).decode("utf-8")
            payload = json.loads(decoded)
        else:
            payload = data
        sources = payload.get("sources") if isinstance(payload, dict) else None
        summary["animecube_sources_success"] = bool(envelope.get("success")) if isinstance(envelope, dict) else False
        summary["animecube_source_count"] = len(sources) if isinstance(sources, list) else 0
        summary["animecube_source_types"] = sorted({
            str(item.get("provider") or item.get("type") or item.get("server") or "")
            for item in sources if isinstance(item, dict)
        }) if isinstance(sources, list) else []
        summary["animecube_source_urls"] = extract_urls(payload, page_url, allow_unknown=True)[:30]
        text_payload = json.dumps(payload, ensure_ascii=False)
        summary["animecube_dailymotion_private_ids"] = sorted(set(re.findall(
            r"""(?i)(?:videoId|privateId|dailymotionId|dailymotion_id)["']?\s*[:=]\s*["'](k[a-z0-9]{5,})""",
            text_payload,
        )))
    except Exception as exc:
        summary["animecube_sources_decode_error"] = str(exc)[:240]
    return summary


def decode_packed_player_script(script):
    """Decode the bounded Dean Edwards Packer form used by the 9anime JWPlayer."""
    start = (script or "").find("eval(function(p,a,c,k,e,d)")
    if start < 0:
        return None
    return_end = script.find("return p}", start)
    if return_end < 0:
        return None

    cursor = return_end + len("return p}")

    def skip_spaces():
        nonlocal cursor
        while cursor < len(script) and script[cursor].isspace():
            cursor += 1

    def read_js_string():
        nonlocal cursor
        skip_spaces()
        if cursor >= len(script) or script[cursor] != "'":
            return None
        cursor += 1
        out = []
        while cursor < len(script):
            ch = script[cursor]
            if ch == "\\" and cursor + 1 < len(script):
                out.extend((ch, script[cursor + 1]))
                cursor += 2
            elif ch == "'":
                cursor += 1
                return "".join(out)
            else:
                out.append(ch)
                cursor += 1
        return None

    def read_int():
        nonlocal cursor
        skip_spaces()
        begin = cursor
        while cursor < len(script) and script[cursor].isdigit():
            cursor += 1
        return int(script[begin:cursor]) if cursor > begin else None

    def consume_comma():
        nonlocal cursor
        skip_spaces()
        if cursor >= len(script) or script[cursor] != ",":
            return False
        cursor += 1
        return True

    def unescape_js(value):
        out = []
        index = 0
        while index < len(value):
            if value[index] != "\\" or index + 1 >= len(value):
                out.append(value[index])
                index += 1
                continue
            nxt = value[index + 1]
            if nxt in ("\\", "/", "'", '"'):
                out.append(nxt)
                index += 2
            elif nxt in ("n", "r", "t"):
                out.append({"n": "\n", "r": "\r", "t": "\t"}[nxt])
                index += 2
            elif nxt == "u" and index + 6 <= len(value):
                try:
                    out.append(chr(int(value[index + 2:index + 6], 16)))
                    index += 6
                except ValueError:
                    out.append(nxt)
                    index += 2
            elif nxt == "x" and index + 4 <= len(value):
                try:
                    out.append(chr(int(value[index + 2:index + 4], 16)))
                    index += 4
                except ValueError:
                    out.append(nxt)
                    index += 2
            else:
                out.append(nxt)
                index += 2
        return "".join(out)

    skip_spaces()
    if cursor >= len(script) or script[cursor] != "(":
        return None
    cursor += 1
    packed_raw = read_js_string()
    if packed_raw is None or not consume_comma():
        return None
    radix = read_int()
    if radix is None or radix < 2 or radix > 62 or not consume_comma():
        return None
    count = read_int()
    if count is None or count < 1 or count > 10000 or not consume_comma():
        return None
    tokens_raw = read_js_string()
    if tokens_raw is None:
        return None

    def token_name(value):
        if value >= radix:
            return token_name(value // radix) + token_name(value % radix)
        return chr(value + 29) if value > 35 else "0123456789abcdefghijklmnopqrstuvwxyz"[value]

    tokens = unescape_js(tokens_raw).split("|")
    decoded = unescape_js(packed_raw)
    for index in range(count - 1, -1, -1):
        token = tokens[index] if index < len(tokens) else ""
        if not token:
            continue
        key = token_name(index)
        decoded = re.sub(r"\b" + re.escape(key) + r"\b", lambda _match, value=token: value, decoded)
    return decoded


def nineanime_player_summary(player_url, html):
    """Decode the actual JWPlayer source, worker pool, and caption URLs."""
    page_probe = PageProbe()
    page_probe.feed(html or "")
    packed_scripts = [
        body for body in page_probe.script_bodies
        if "eval(function(p,a,c,k,e,d)" in body
    ]
    decoded = next(
        (value for value in (decode_packed_player_script(body) for body in packed_scripts)
         if value and "/media/v1." in value and "tracks" in value),
        None,
    )
    if not decoded:
        return {"decoded": False, "packed_script_count": len(packed_scripts)}

    source_section = decoded.split("tracks", 1)[0]
    source_file = re.search(r"""['"]file['"]\s*:\s*['"]([^'"]+)""", source_section)
    source_type = re.search(r"""['"]type['"]\s*:\s*['"]([^'"]+)""", source_section)
    source_label = re.search(r"""['"]label['"]\s*:\s*['"]([^'"]+)""", source_section)
    source_url = source_file.group(1).replace("\\/", "/") if source_file else ""
    media_path = urlsplit(source_url).path if source_url else ""
    pool_origins = list(dict.fromkeys(re.findall(
        r"https?://[A-Za-z0-9.-]+\.workers\.dev", html or ""
    )))
    media_urls = [origin.rstrip("/") + media_path for origin in pool_origins if media_path]

    tracks = []
    for block in re.findall(r"\{[^{}]{0,4096}\}", decoded):
        if not re.search(r"""['"]?kind['"]?\s*:\s*['"]captions['"]""", block, re.I):
            continue
        file_match = re.search(r"""['"]?file['"]?\s*:\s*['"]([^'"]+)""", block, re.I)
        label_match = re.search(r"""['"]?label['"]?\s*:\s*['"]([^'"]+)""", block, re.I)
        if not file_match:
            continue
        subtitle_path = file_match.group(1).replace("\\/", "/").replace(" ", "%20")
        subtitle_url = urljoin(player_url, subtitle_path)
        tracks.append({
            "label": label_match.group(1) if label_match else "Unknown",
            "url": subtitle_url,
        })

    english = next((track for track in tracks if "english" in track["label"].lower()), None)
    english_probe = None
    if english:
        response = get(english["url"], player_url)
        english_probe = {
            "status": response["status"],
            "content_type": response["type"],
            "srt_format": bool(re.search(r"(?m)^\d+\s*$", response["body"]) and "-->" in response["body"]),
            "preview": response["body"][:220],
        }

    mirror_results = []
    with ThreadPoolExecutor(max_workers=4) as pool:
        mirror_results = list(pool.map(
            lambda url: {"url": url, **probe_stream(url, player_url)},
            media_urls,
        ))

    return {
        "decoded": True,
        "source_count": 1 if source_url else 0,
        "source_type": source_type.group(1).replace("\\/", "/") if source_type else "",
        "quality": source_label.group(1) if source_label else "",
        "source_url": source_url,
        "worker_mirror_count": len(media_urls),
        "worker_mirror_results": mirror_results,
        "subtitle_track_count": len(tracks),
        "subtitle_labels": [track["label"] for track in tracks],
        "english_subtitle_url": english["url"] if english else "",
        "english_subtitle_probe": english_probe,
    }


def yurn_player_summary(player_url, html):
    """Decode Yurn's packed JWPlayer config, HLS mirrors, audio groups, and captions."""
    page_probe = PageProbe()
    page_probe.feed(html or "")
    packed_scripts = [
        body for body in page_probe.script_bodies
        if "eval(function(p,a,c,k,e,d)" in body
    ]
    decoded = next(
        (value for value in (decode_packed_player_script(body) for body in packed_scripts)
         if value and "jwplayer" in value and "links" in value and "sources" in value),
        None,
    )
    if not decoded:
        return {"decoded": False, "packed_script_count": len(packed_scripts)}

    links_block = re.search(r"""links\s*=\s*\{([^}]+)\}""", decoded, re.S)
    hls_urls = []
    if links_block:
        hls_urls = list(dict.fromkeys(re.findall(
            r"""['"]hls\d+['"]\s*:\s*['"]([^'"]+)""",
            links_block.group(1),
        )))

    tracks = []
    for block in re.findall(r"\{[^{}]{0,4096}\}", decoded):
        if not re.search(r"""['"]?kind['"]?\s*:\s*['"]captions['"]""", block, re.I):
            continue
        file_match = re.search(r"""['"]?file['"]?\s*:\s*['"]([^'"]+)""", block, re.I)
        label_match = re.search(r"""['"]?label['"]?\s*:\s*['"]([^'"]+)""", block, re.I)
        if not file_match:
            continue
        track_url = file_match.group(1).replace("\\/", "/")
        track_url = urljoin(player_url, track_url)
        tracks.append({
            "label": label_match.group(1) if label_match else "Unknown",
            "url": track_url,
        })

    hls_probes = [
        {"url": stream_url, **probe_stream(stream_url, player_url)}
        for stream_url in hls_urls
    ]
    subtitle_probes = []
    for track in tracks:
        response = get(track["url"], player_url)
        subtitle_probes.append({
            "label": track["label"],
            "url": track["url"],
            "status": response["status"],
            "content_type": response["type"],
            "vtt_format": response["body"].lstrip().startswith("WEBVTT"),
        })

    return {
        "decoded": True,
        "hls_source_count": len(hls_urls),
        "hls_sources": hls_probes,
        "audio_tracks": [
            item
            for source in hls_probes
            for item in ((source.get("hls_details") or {}).get("audio_tracks") or [])
        ],
        "manifest_subtitle_tracks": [
            item
            for source in hls_probes
            for item in ((source.get("hls_details") or {}).get("subtitle_tracks") or [])
        ],
        "jwplayer_subtitle_track_count": len(tracks),
        "jwplayer_subtitle_labels": [track["label"] for track in tracks],
        "subtitle_asset_probes": subtitle_probes,
        "english_audio_selected_by_page": bool(
            re.search(r"""audio_set\(['"]English['"]\)""", decoded)
            or re.search(r"""set_audio_track\(['"]English['"]\)""", decoded)
        ),
        "quality_labels": re.findall(r"""['"]\d+['"]\s*:\s*['"]([^'"]+p)['"]""", decoded),
    }


def inspect(name, page_url):
    page = load_sample_page(name, page_url)
    result = {
        "provider": name, "page_status": page["status"], "page_final_url": page["url"],
        "page_assessment": classify_http_probe(page["status"]),
        "page_cached": page.get("cached", False),
        "external_scripts_checked": 0, "static_ajax_endpoints_checked": 0,
        "candidate_players": [], "player_probes": [], "nested_player_candidates": [], "xianxia_config_results": [], "warnings": [],
        "control_labels": [], "control_details": [], "mirror_pages_followed": [], "mirror_page_results": [], "player_config_routes_followed": [], "player_config_results": [], "external_script_paths": [],
        "static_ajax_urls": [], "inline_player_hints": [], "maccms_player_config": {},
    }
    if name.lower().startswith("animecube"):
        result.update(animecube_api_summary(page_url))
    if page["status"] != 200 or not page["body"]:
        result["warnings"].append("Episode page did not return readable HTTP 200 HTML.")
        # The Blogger page can be rate-limited independently of its advertised
        # Multi Sub wrapper. Probe the already-observed wrapper directly so the
        # media configuration can still be inspected without guessing a URL.
        if name == "DonghuaZone":
            fallback_url = "https://secure.9anime.cx/videos/gAFe6a94xLAMkeC"
            fallback = get(fallback_url, page_url)
            result["fallback_wrapper"] = {"url": fallback_url, "status": fallback["status"]}
            if fallback["status"] == 200 and fallback["body"]:
                nested_probe = PageProbe()
                nested_probe.feed(fallback["body"])
                result["fallback_inline_hints"] = []
                result["fallback_inline_scripts"] = [
                    body[:40000] for body in nested_probe.script_bodies
                    if re.search(r"(__MEDIA_POOL|jwplayer|playlist|sources|token)", body, re.I)
                ][:3]
                for payload in nested_probe.payloads + nested_probe.script_bodies + nested_probe.media_payloads:
                    for term in ("__MEDIA_POOL", "/media/v1.", "sources", "file", "jwplayer", "video", "stream", "pool", "token"):
                        offset = payload.lower().find(term.lower())
                        if offset >= 0:
                            result["fallback_inline_hints"].append({
                                "term": term,
                                "snippet": payload[max(0, offset - 180):offset + 520],
                            })
                result["fallback_script_hints"] = []
                for script_src in nested_probe.script_urls[:3]:
                    script_url = urljoin(fallback_url, unescape(script_src))
                    if host(script_url) != host(fallback_url):
                        continue
                    script_response = get(script_url, fallback_url)
                    if script_response["status"] != 200:
                        continue
                    body = script_response["body"]
                    for term in ("workers.dev", "fetch(", "XMLHttpRequest", "m3u8", "mp4", "video", "source", "iframe", "abyssplayer.stream", "atob", "datas"):
                        offset = body.lower().find(term.lower())
                        if offset >= 0:
                            result["fallback_script_hints"].append({
                                "path": urlsplit(script_url).path,
                                "term": term,
                                "snippet": body[max(0, offset - 180):offset + 420],
                            })
        return result

    probe = PageProbe()
    probe.feed(page["body"])
    base_url = page["url"] or page_url
    internal_links = set()
    for payload in probe.anchor_links:
        absolute = normalize_internal_link(payload, base_url)
        if absolute:
            internal_links.add(absolute)
    result["internal_links"] = sorted(internal_links)[:300]
    result["content_routes"] = sorted(
        url for url in internal_links if is_content_route(url)
    )[:150]

    # AnimeCube's player is hydrated after the server-rendered watch DTO.
    # Inspect its route-specific Next.js chunks; a markup-only pass can miss
    # the actual source API and incorrectly report that no player exists.
    if name == "AnimeCube":
        parsed_base = urlsplit(base_url)
        origin = f"{parsed_base.scheme}://{parsed_base.netloc}"
        result["next_chunk_results"] = probe_next_chunks(origin, page["body"], base_url)
    result["control_labels"] = [item["label"] for item in probe.controls if item["label"]]
    result["control_details"] = [
        {
            "label": item["label"],
            "tag": item["tag"],
            "attrs": {
                key: value for key, value in item["attrs"].items()
                if key in ("id", "class", "onclick", "href", "value", "aria-controls", "data-target")
                or key.startswith("data-")
            },
        }
        for item in probe.controls
        if item["label"] and re.search(r"(dailymotion|okru|dtube|oddsey|morencius|english|multi|sub|dark|av player|odysee|rumble|vid.?hide|server|myplayer|xianxia|magaplay|ab-ads|\bdm\b)", item["label"], re.I)
    ]
    for body in probe.script_bodies:
        if re.search(r"(okru|dailymotion|player|server|ajax)", body, re.I):
            hints = []
            for term in ("okru", "dailymotion", "admin-ajax", "ajaxurl", "player", "server"):
                match = re.search(term, body, re.I)
                if match:
                    hints.append(re.sub(r"\s+", " ", body[max(0, match.start()-90):match.end()+160])[:260])
            if hints:
                result["inline_player_hints"].extend(hints[:8])
    candidates = set()
    for payload in probe.payloads + probe.script_bodies:
        candidates.update(extract_urls(payload, page_url))

    # Some WordPress themes expose a same-site /v/<server>/ URL in each
    # select option. The actual player is on that mirror page, not the episode
    # page; following only those explicitly advertised routes mirrors the
    # provider's own resolution flow without crawling arbitrary site links.
    config_routes = player_config_routes(probe.controls, page_url)
    result["player_config_routes_followed"] = config_routes
    for config_url in config_routes[:12]:
        config = get(config_url, page_url)
        config_candidates = player_config_candidates(config["body"], page_url) if config["status"] == 200 else []
        result["player_config_results"].append({
            "path": urlsplit(config_url).path,
            "status": config["status"],
            "candidate_hosts": sorted({host(url) for url in config_candidates}),
        })
        candidates.update(config_candidates)
        if config["status"] != 200:
            result["warnings"].append(
                f"Player config endpoint returned HTTP {config['status']}: {urlsplit(config_url).path}"
            )

    mirror_pages = mirror_page_routes(probe.controls, page_url)
    result["mirror_pages_followed"] = mirror_pages
    for mirror_url in mirror_pages[:20]:
        mirror = get(mirror_url, page_url)
        route_hosts = []
        if mirror["status"] == 200 and mirror["body"]:
            mirror_probe = PageProbe()
            mirror_probe.feed(mirror["body"])
            route_candidates = set()
            for payload in mirror_probe.payloads + mirror_probe.script_bodies:
                route_candidates.update(extract_urls(payload, mirror_url))
            for payload in mirror_probe.media_payloads:
                route_candidates.update(extract_urls(payload, mirror_url, allow_unknown=True))
            route_candidates.update(control_player_candidates(mirror_probe.controls, mirror_url))
            route_hosts = sorted({host(url) for url in route_candidates})
            candidates.update(route_candidates)
        result["mirror_page_results"].append({
            "path": urlsplit(mirror_url).path,
            "status": mirror["status"],
            "final_url": mirror["url"],
            "candidate_hosts": route_hosts,
        })
        if mirror["status"] != 200 or not mirror["body"]:
            result["warnings"].append(
                f"Advertised mirror route returned HTTP {mirror['status']}: {urlsplit(mirror_url).path}"
            )

    candidates.update(control_player_candidates(probe.controls, page_url))

    page_host = host(page_url)
    allowed_script_hosts = {page_host}
    if name == "DonghuaZone":
        allowed_script_hosts.update({"www.blogger.com", "blogger.googleusercontent.com", "www.gstatic.com"})

    scripts = []
    for raw in probe.script_urls:
        script_url = urljoin(page_url, unescape(raw))
        parsed = urlsplit(script_url)
        if host(script_url) in allowed_script_hosts and SCRIPT_PATH.search(parsed.path):
            scripts.append(script_url)
    scripts = list(dict.fromkeys(scripts))[:5]
    result["external_script_paths"] = [urlsplit(item).path for item in scripts]

    ajax_urls = []
    for inline_body in probe.script_bodies:
        for match in ENDPOINT.finditer(inline_body):
            try:
                endpoint = urljoin(page_url, unescape(match.group(1)))
            except ValueError:
                continue
            if host(endpoint) in allowed_script_hosts and not re.search(r"[$\{\}]", endpoint):
                ajax_urls.append(endpoint)

    for script_url in scripts:
        script = get(script_url, page_url)
        result["external_scripts_checked"] += 1
        if script["status"] != 200 or not script["body"]:
            result["warnings"].append(f"External player script unavailable: HTTP {script['status']}")
            continue
        candidates.update(extract_urls(script["body"], page_url))
        for match in ENDPOINT.finditer(script["body"]):
            endpoint = urljoin(page_url, unescape(match.group(1)))
            if host(endpoint) in allowed_script_hosts and not re.search(r"[$\{\}]", endpoint):
                ajax_urls.append(endpoint)

    ajax_urls = list(dict.fromkeys(ajax_urls))[:6]
    skipped_ajax_urls = [item for item in ajax_urls if not should_probe_ajax_endpoint(item)]
    ajax_urls = [item for item in ajax_urls if should_probe_ajax_endpoint(item)]
    result["static_ajax_urls"] = [urlsplit(item).path for item in ajax_urls]
    result["static_ajax_skipped"] = [urlsplit(item).path for item in skipped_ajax_urls]
    for endpoint in ajax_urls:
        response = get(endpoint, page_url)
        result["static_ajax_endpoints_checked"] += 1
        if response["status"] == 200 and response["body"]:
            candidates.update(extract_urls(response["body"], page_url))
        else:
            result["warnings"].append(f"Static player endpoint returned HTTP {response['status']}")

    maccms_candidates = maccms_player_candidates(page["body"], page_url)
    result["maccms_player_config"] = {
        "candidate_count": len(maccms_candidates),
        "candidate_hosts": sorted({host(url) for url in maccms_candidates}),
    }
    candidates.update(maccms_candidates)

    candidate_queue = sorted(candidates)[:24]
    probed_candidates = set()
    nested_candidates = set()
    while candidate_queue and len(probed_candidates) < 24:
        candidate = candidate_queue.pop(0)
        if candidate in probed_candidates:
            continue
        probed_candidates.add(candidate)
        signed_media = is_signed_dailymotion_media(candidate)
        direct_media = is_direct_media_url(candidate) and not signed_media
        media_probe = probe_stream(candidate, page_url) if direct_media else None
        response = (
            {"status": media_probe["status"], "type": media_probe["content_type"], "body": ""}
            if media_probe is not None else
            {"status": None, "type": "signed Dailymotion media URL", "body": ""}
            if signed_media else get(candidate, page_url)
        )
        probe_result = {"url": candidate, "host": host(candidate),
                        "kind": "signed_media" if signed_media else "direct_media" if direct_media else "player",
                        "http_status": response["status"],
                        "probe_assessment": classify_http_probe(response["status"]),
                        "content_type": response["type"],
                        "dead_player_message": False}
        if media_probe is not None:
            probe_result["direct_media_probe"] = media_probe
        probe_result["dead_player_message"] = has_dead_player_message(response["body"])
        if host(candidate).endswith("9anime.cx") and response["status"] == 200 and response["body"]:
            probe_result["nineanime_player"] = nineanime_player_summary(candidate, response["body"])
        if host(candidate) == "yurn.online" and response["status"] == 200 and response["body"]:
            probe_result["yurn_player"] = yurn_player_summary(candidate, response["body"])
        video_match = re.search(r"[?&]video=([kx][A-Za-z0-9]+)", candidate, re.I)
        if not video_match:
            video_match = re.search(r"/(?:video|embed/video)/([kx][A-Za-z0-9]+)", candidate, re.I)
        if host(candidate) == "xianxiaplayer.online":
            config_urls = xianxia_config_urls(response["body"])
            if "/api/v1/embed/" in urlsplit(candidate).path and urlsplit(candidate).path.endswith("/config"):
                config_urls = [candidate] + config_urls
            for config_url in list(dict.fromkeys(config_urls))[:3]:
                config_response = get(config_url, candidate)
                summary = xianxia_config_summary(config_response["body"])
                streams = xianxia_stream_urls(config_response["body"])
                stream_probe = (
                    probe_stream(streams[0], "https://xianxiaplayer.online/")
                    if streams else {"status": 0, "content_type": "", "hls_manifest": False}
                )
                result["xianxia_config_results"].append({
                    "path": urlsplit(config_url).path,
                    "status": config_response["status"],
                    "stream_probe": stream_probe,
                    **summary,
                })
                if config_response["status"] == 200:
                    for stream_url in extract_urls(config_response["body"], config_url, allow_unknown=True):
                        if stream_url not in candidates and stream_url not in probed_candidates:
                            candidates.add(stream_url)
                            candidate_queue.append(stream_url)

        if host(candidate) == "play.d.tube":
            video_id = parse_qs(urlsplit(candidate).query).get("v", [""])[0]
            probe_result["dtube_video_id"] = video_id
            if video_id:
                api = get(f"https://api.d.tube/videos/{video_id}", "https://play.d.tube/")
                probe_result["dtube_api_status"] = api["status"]
                try:
                    stored_id = json.loads(api["body"]).get("id") or video_id
                except (ValueError, TypeError):
                    stored_id = video_id
                probe_result["dtube_stored_id"] = stored_id
                delivery_results = []
                for delivery_host in ("https://nas1.d.tube", "https://nas2.d.tube"):
                    master = f"{delivery_host}/videos/{stored_id}/master.m3u8"
                    stream = get(master, "https://play.d.tube/")
                    delivery_results.append({
                        "host": host(master),
                        "status": stream["status"],
                        "hls_manifest": stream["body"].lstrip().startswith("#EXTM3U"),
                        "content_type": stream["type"],
                    })
                probe_result["dtube_delivery_results"] = delivery_results
        if "odysee.com" in host(candidate):
            params = odysee_request_params(candidate)
            if params:
                resolve_payload = {
                    "jsonrpc": "2.0",
                    "method": "resolve",
                    "params": {"urls": [params["uri"]]},
                    "id": 1,
                }
                resolved = post_json(
                    "https://api.na-backend.odysee.com/api/v1/proxy?m=resolve",
                    resolve_payload,
                    candidate,
                )
                probe_result["odysee_resolve_status"] = resolved["status"]
                payload = {"jsonrpc": "2.0", "method": "get", "params": params, "id": 1}
                metadata = post_json(
                    "https://api.na-backend.odysee.com/api/v1/proxy?m=get",
                    payload,
                    candidate,
                )
                probe_result["odysee_metadata_status"] = metadata["status"]
                try:
                    parsed = json.loads(metadata["body"])
                    content_stream = odysee_embedded_content_url(response["body"])
                    api_stream = odysee_stream_url(parsed)
                    content_delivery = probe_media_range(content_stream, candidate) if content_stream else {}
                    api_delivery = (
                        probe_media_range(api_stream, candidate)
                        if api_stream and api_stream != content_stream
                        else content_delivery
                    )
                    probe_result["odysee_stream_available"] = bool(content_stream or api_stream)
                    probe_result["odysee_content_url"] = content_stream
                    probe_result["odysee_content_url_http_status"] = content_delivery.get("status")
                    probe_result["odysee_api_stream_url"] = api_stream
                    probe_result["odysee_api_stream_host"] = host(api_stream) if api_stream else ""
                    probe_result["odysee_api_stream_http_status"] = api_delivery.get("status")
                    v6_direct = odysee_v6_direct_url(parsed)
                    v6_delivery = probe_media_range(v6_direct, candidate) if v6_direct else {}
                    probe_result["odysee_v6_direct_url"] = v6_direct
                    probe_result["odysee_v6_direct_http_status"] = v6_delivery.get("status")
                    preferred_stream = api_stream or content_stream
                    preferred_delivery = api_delivery if api_stream else content_delivery
                    if preferred_stream:
                        probe_result["odysee_stream_host"] = host(preferred_stream)
                        probe_result["odysee_stream_http_status"] = preferred_delivery.get("status")
                        probe_result["odysee_stream_content_type"] = preferred_delivery.get("content_type")
                        probe_result["odysee_stream_content_range"] = preferred_delivery.get("content_range")
                        probe_result["odysee_stream_accept_ranges"] = preferred_delivery.get("accept_ranges")
                except (ValueError, TypeError):
                    probe_result["odysee_stream_available"] = False
        if "rumble.com" in host(candidate):
            probe_result.update(rumble_embed_summary(response["body"]))
        rumble_match = re.search(r"rumble\.com/embed/(v[a-z0-9]+)", candidate, re.I)
        if "rumble.com" in host(candidate) and rumble_match:
            embed_id = rumble_match.group(1)
            endpoint = f"https://rumble.com/embedJS/u3/?request=video&ver=2&v={embed_id}"
            metadata = get(endpoint, candidate)
            probe_result["rumble_metadata_status"] = metadata["status"]
            probe_result["hls_variant_count"] = rumble_hls_count(metadata["body"])
        if "dailymotion.com" in host(candidate) and video_match and not direct_media and not signed_media:
            video_id = video_match.group(1)
            metadata_url = f"https://www.dailymotion.com/player/metadata/video/{video_id}"
            metadata = get(metadata_url, candidate)
            probe_result["metadata_status"] = metadata["status"]
            probe_result.update(dailymotion_metadata_summary(metadata["body"]))
        result["player_probes"].append(probe_result)

        # Some advertised hosts are only wrapper pages. Inspect one layer of
        # their iframe/video/script payloads to find the actual media host while
        # keeping the crawl bounded and excluding known social/ad destinations.
        if response["status"] == 200 and response["body"]:
            nested_probe = PageProbe()
            nested_probe.feed(response["body"])
            probe_result["nested_inline_hints"] = []
            probe_result["nested_inline_scripts"] = [
                body[:40000] for body in nested_probe.script_bodies
                if re.search(r"(__MEDIA_POOL|jwplayer|playlist|sources|token)", body, re.I)
            ][:3]
            for payload in nested_probe.payloads + nested_probe.script_bodies + nested_probe.media_payloads:
                for term in ("__MEDIA_POOL", "/media/v1.", "sources", "file", "jwplayer", "video", "stream", "pool", "token"):
                    offset = payload.lower().find(term.lower())
                    if offset >= 0:
                        probe_result["nested_inline_hints"].append({
                            "term": term,
                            "snippet": payload[max(0, offset - 180):offset + 520],
                        })
            nested_urls = set()
            if host(candidate) == "player.abyssplayer.com":
                abyss_urls, abyss_summaries = abyssplayer_payload_urls(response["body"], candidate)
                probe_result["abyssplayer_payloads"] = abyss_summaries
                nested_urls.update(abyss_urls)
            for payload in nested_probe.payloads + nested_probe.script_bodies:
                nested_urls.update(extract_urls(payload, candidate))
            for payload in nested_probe.media_payloads:
                nested_urls.update(extract_urls(payload, candidate, allow_unknown=True))
            nested_urls.update(control_player_candidates(nested_probe.controls, candidate))
            # Inspect a small same-host script set only for the 9anime wrapper
            # used by this player family. Keep the rest of the provider audit fast.
            candidate_host = host(candidate)
            inspect_player_scripts = (
                candidate_host.endswith("9anime.cx")
                or candidate_host == "player.abyssplayer.com"
            )
            for script_src in (
                nested_probe.script_urls[:3] if inspect_player_scripts else []
            ):
                script_url = urljoin(candidate, unescape(script_src))
                script_host = host(script_url)
                same_player_domain = (
                    script_host == candidate_host
                    or candidate_host.endswith("9anime.cx") and script_host.endswith(".9anime.cx")
                    or candidate_host == "player.abyssplayer.com" and script_host.endswith(".abyssplayer.com")
                )
                if not same_player_domain:
                    continue
                script_response = get(script_url, candidate)
                probe_result.setdefault("nested_script_results", []).append({
                    "path": urlsplit(script_url).path,
                    "status": script_response["status"],
                })
                if script_response["status"] != 200 or not script_response["body"]:
                    continue
                script_body = script_response["body"]
                probe_result.setdefault("nested_script_hints", [])
                for term in ("workers.dev", "fetch(", "XMLHttpRequest", "m3u8", "mp4", "video", "source", "iframe"):
                    offset = script_body.lower().find(term.lower())
                    if offset >= 0:
                        probe_result["nested_script_hints"].append({
                            "path": urlsplit(script_url).path,
                            "term": term,
                            "snippet": script_body[max(0, offset - 180):offset + 420],
                        })
                nested_urls.update(extract_urls(script_body, candidate, allow_unknown=True))
                if candidate_host == "player.abyssplayer.com":
                    abyss_urls, abyss_summaries = abyssplayer_payload_urls(script_body, candidate)
                    probe_result.setdefault("abyssplayer_payloads", []).extend(abyss_summaries)
                    nested_urls.update(abyss_urls)
                probe_result.setdefault("nested_script_endpoint_results", [])
                for endpoint_match in list(ENDPOINT.finditer(script_response["body"]))[:2]:
                    endpoint_url = urljoin(candidate, unescape(endpoint_match.group(1)))
                    if host(endpoint_url) != host(candidate) or re.search(r"[$\\{\\}]", endpoint_url):
                        continue
                    endpoint_response = get(endpoint_url, candidate)
                    probe_result["nested_script_endpoint_results"].append({
                        "path": urlsplit(endpoint_url).path,
                        "status": endpoint_response["status"],
                    })
                    if endpoint_response["status"] == 200 and endpoint_response["body"]:
                        nested_urls.update(extract_urls(endpoint_response["body"], endpoint_url, allow_unknown=True))
            for nested in nested_urls:
                if nested not in candidates and nested not in nested_candidates:
                    nested_candidates.add(nested)
                    candidates.add(nested)
                    candidate_queue.append(nested)

    result["nested_player_candidates"] = sorted(nested_candidates)
    result["candidate_players"] = [
        {
            "host": host(url),
            "url": url.split("?", 1)[0],
            "kind": "signed_media" if is_signed_dailymotion_media(url) else "direct" if is_direct_media_url(url) else "embed",
        }
        for url in sorted(candidates)
    ]
    if not candidates:
        result["warnings"].append("No recognized player URL was found in page markup, external scripts, or static GET responses.")
    return result


def expanded_samples():
    """Audit the configured episode plus two current episode links from each live homepage."""
    samples = list(SOURCES) + list(TARGETED_EPISODE_SAMPLES)
    for provider, sample_url in SOURCES:
        slug = re.sub(r"[^a-z0-9]+", "_", provider.lower()).strip("_")
        home_path = Path("monitor-output") / "pages" / (slug + "_home.html")
        if not home_path.is_file():
            continue
        try:
            home_html = home_path.read_text(encoding="utf-8", errors="replace")
        except OSError:
            continue
        parser = PageProbe()
        parser.feed(home_html)
        homepage = urlsplit(sample_url)
        home_url = f"{homepage.scheme}://{homepage.netloc}/"
        candidates = []
        seen = {sample_url.rstrip("/")}
        for raw in parser.anchor_links:
            url = normalize_internal_link(raw, home_url)
            if not url or url.rstrip("/") in seen or not is_content_route(url):
                continue
            seen.add(url.rstrip("/"))
            candidates.append(url)
            if len(candidates) >= 2:
                break
        for index, url in enumerate(candidates, 1):
            samples.append((f"{provider} sample {index}", url))
    return samples


def main():
    samples = expanded_samples()
    with ThreadPoolExecutor(max_workers=6) as pool:
        results = list(pool.map(lambda item: inspect(*item), samples))
    report = json.dumps(results, indent=2)
    with open("player-probe-output.json", "w", encoding="utf-8") as output:
        output.write(report + "\n")
    print(report)
    # Source/CDN blocks are diagnostic outcomes, not a compilation failure.
    # Keep the workflow green unless the diagnostic itself crashes.
    for item in results:
        if item["page_status"] != 200:
            print(f"WARN: {item['provider']} source page probe inconclusive (HTTP {item['page_status']})")
        for player in item["player_probes"]:
            if should_warn_player(player):
                reason = "reported unavailable" if player.get("dead_player_message") else "has no HLS or progressive MP4 metadata"
                print(f"WARN: {item['provider']} player {player['host']} {reason}")
    return 0


if __name__ == "__main__":
    sys.exit(main())