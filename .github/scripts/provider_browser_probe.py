#!/usr/bin/env python3
"""Browser-level audit of live provider player selectors and iframe/network handoffs."""
from __future__ import annotations

import json
import re
import runpy
from pathlib import Path
from urllib.parse import urlsplit

from playwright.sync_api import TimeoutError as PlaywrightTimeoutError
from playwright.sync_api import sync_playwright

_probe_data = runpy.run_path(".github/scripts/player_script_probe.py")
_base_provider_names = {name for name, _ in _probe_data["SOURCES"]}
SAMPLES = [
    sample for sample in _probe_data["expanded_samples"]()
    if sample[0] in _base_provider_names
    or "target Soul Land 2 episode 178" in sample[0]
]
SAMPLES.append((
    "MisterDonghua legacy hash player",
    "https://misterdonghua.in/#hd9izx",
))
PLAYER_HOSTS = (
    "dailymotion.com", "dai.ly", "ok.ru", "odnoklassniki.ru", "okcdn.ru",
    "rumble.com", "rumble.cloud", "odysee.com", "odycdn.com", "bysejikuar.com",
    "abyssplayer.com", "lplaygo.com", "morencius.com", "mp4upload.com",
    "xianxiaplayer.online", "d.tube", "googlevideo.com",
    "9anime.cx", "vidhide", "filemoon", "streamwish", "streamtape",
    "vidmoly", "filelions", "doodstream", "mixdrop", "voe.sx", "streamsb",
    "streamhub", "gdriveplayer", "uqload", "vidplay", "mycloud", "vidguard",
    "streamruby", "streamup", "streamvid", "upstream", "workers.dev",
)
PLAYER_LABEL = re.compile(
    r"(player|server|mirror|dailymotion|rumble|odysee|ok\.?ru|odnoklassniki|"
    r"byse|abyss|lplaygo|morencius|mp4upload|vid.?hide|multi.?sub|english|subtitles?)",
    re.I,
)
MEDIA_PATH = re.compile(r"\.(?:m3u8|mpd|mp4|m4v|mkv|webm|aac|vtt|srt)(?:$|[?#])", re.I)
UA = (
    "Mozilla/5.0 (Linux; Android 14; Pixel 8 Pro) AppleWebKit/537.36 "
    "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
)


def host(url: str) -> str:
    return (urlsplit(url).hostname or "").lower()


def relevant_url(url: str, page_host: str) -> bool:
    parsed_host = host(url)
    if not parsed_host:
        return False
    if MEDIA_PATH.search(url):
        return True
    if parsed_host == page_host or parsed_host.endswith("." + page_host):
        return False
    return any(parsed_host == item or parsed_host.endswith("." + item) or item in parsed_host
               for item in PLAYER_HOSTS)


def main() -> int:
    reports = []
    with sync_playwright() as p:
        browser = p.chromium.launch(headless=True, args=["--autoplay-policy=no-user-gesture-required"])
        for provider, sample_url in SAMPLES:
            report = {
                "provider": provider,
                "sample_url": sample_url,
                "page_status": None,
                "final_url": sample_url,
                "clicked_controls": [],
                "select_options": [],
                "frames": [],
                "player_network": [],
                "errors": [],
            }
            try:
                context = browser.new_context(
                    user_agent=UA,
                    viewport={"width": 1365, "height": 900},
                    ignore_https_errors=True,
                )
                page = context.new_page()
                page_host = host(sample_url)
                seen = set()

                def record(url: str, kind: str, status=None, content_type="", body_preview=""):
                    same_site_api = (host(url) == page_host or host(url).endswith("." + page_host)) and kind in {"xhr", "fetch"}
                    if not relevant_url(url, page_host) and not same_site_api:
                        return
                    key = (url, kind, status, content_type)
                    if key in seen:
                        return
                    seen.add(key)
                    event = {
                        "host": host(url),
                        "url": url,
                        "kind": kind,
                        "status": status,
                        "content_type": content_type,
                    }
                    if body_preview:
                        event["body_preview"] = body_preview[:6000]
                    report["player_network"].append(event)

                def record_response(res):
                    content_type = res.headers.get("content-type", "")
                    body_preview = ""
                    if any(token in content_type.lower() for token in (
                        "application/json", "application/vnd.apple.mpegurl",
                        "application/x-mpegurl", "text/vtt"
                    )):
                        try:
                            body_preview = res.text()[:6000]
                        except Exception:
                            body_preview = ""
                    record(
                        res.url,
                        res.request.resource_type,
                        res.status,
                        content_type,
                        body_preview,
                    )

                page.on("request", lambda req: record(req.url, req.resource_type))
                page.on("response", record_response)
                page.on("pageerror", lambda exc: report["errors"].append(str(exc)[:300]))

                try:
                    response = page.goto(sample_url, wait_until="domcontentloaded", timeout=35000)
                    report["page_status"] = response.status if response else None
                    report["final_url"] = page.url
                    page.wait_for_timeout(2200)
                except PlaywrightTimeoutError as exc:
                    report["errors"].append("navigation timeout: " + str(exc)[:180])
                except Exception as exc:
                    report["errors"].append("navigation: " + str(exc)[:240])

                def collect_frames():
                    for frame in page.frames:
                        url = frame.url
                        if url and url != "about:blank" and relevant_url(url, page_host):
                            if url not in report["frames"]:
                                report["frames"].append(url)
                                record(url, "frame")

                collect_frames()

                controls = page.locator("button,[role=tab],a[role=tab],.server,.server-item,.player-tab")
                count = min(controls.count(), 60)
                candidates = []
                for index in range(count):
                    control = controls.nth(index)
                    try:
                        if not control.is_visible(timeout=300):
                            continue
                        details = control.evaluate("""el => ({
                            tag: el.tagName.toLowerCase(),
                            text: (el.innerText || el.textContent || '').trim().replace(/\s+/g, ' ').slice(0, 100),
                            id: el.id || '',
                            cls: typeof el.className === 'string' ? el.className.slice(0, 120) : '',
                            href: el.getAttribute('href') || '',
                            data: Object.fromEntries(Array.from(el.attributes).filter(a => a.name.startsWith('data-')).map(a => [a.name, a.value]).slice(0, 12))
                        })""")
                        label = " ".join([details["text"], details["id"], details["cls"],
                                         details["href"], json.dumps(details["data"])])
                        if PLAYER_LABEL.search(label):
                            candidates.append((index, details))
                    except Exception:
                        continue

                for index, details in candidates[:8]:
                    report["clicked_controls"].append(details)
                    try:
                        control = controls.nth(index)
                        control.click(timeout=1800, force=True)
                        page.wait_for_timeout(1100)
                        collect_frames()
                    except Exception as exc:
                        report["errors"].append("control click: " + str(exc)[:180])

                # Inspect native selects whose options explicitly advertise player/server choices.
                selects = page.locator("select")
                for index in range(min(selects.count(), 6)):
                    select = selects.nth(index)
                    try:
                        select_details = select.evaluate("""el => ({
                            name: el.name || '',
                            id: el.id || '',
                            hidden: !!(el.hidden || getComputedStyle(el).display === 'none' ||
                                      getComputedStyle(el).visibility === 'hidden'),
                            options: Array.from(el.options).map(o => ({
                                value: o.value,
                                text: (o.textContent || '').trim(),
                                disabled: !!o.disabled
                            }))
                        })""")
                        options = select_details["options"]
                        choices = [o for o in options if not o["disabled"] and
                                   PLAYER_LABEL.search(o["text"] + " " + o["value"])]
                        report["select_options"].append({
                            "name": select_details["name"],
                            "id": select_details["id"],
                            "hidden": select_details["hidden"],
                            "choices": choices[:12]
                        })
                        for option in choices[:6]:
                            try:
                                # Some WordPress/MacCMS themes deliberately hide
                                # the native select and render pill buttons instead.
                                # Playwright's select_option rejects hidden selects,
                                # but setting the real value and dispatching the same
                                # bubbling events exercises the site's own handler.
                                changed = select.evaluate("""(el, value) => {
                                    const item = Array.from(el.options).find(o => o.value === value);
                                    if (!item || item.disabled) return false;
                                    el.value = value;
                                    el.dispatchEvent(new Event('input', { bubbles: true }));
                                    el.dispatchEvent(new Event('change', { bubbles: true }));
                                    return true;
                                }""", option["value"])
                                if not changed:
                                    raise RuntimeError("option value was not selectable")
                                page.wait_for_timeout(1000)
                                report["clicked_controls"].append({
                                    "tag": "select-option",
                                    "text": option["text"],
                                    "value": option["value"],
                                    "select_name": select_details["name"],
                                    "select_id": select_details["id"],
                                    "hidden_native_select": select_details["hidden"]
                                })
                                collect_frames()
                            except Exception as exc:
                                report["errors"].append("select option: " + str(exc)[:160])
                    except Exception:
                        continue

                collect_frames()
                report["player_network"].sort(key=lambda item: (item["host"], item["kind"], item["url"]))
                context.close()
            except Exception as exc:
                report["errors"].append("provider probe: " + str(exc)[:300])
            reports.append(report)
            print(f"{provider}: status={report['page_status']} frames={len(report['frames'])} "
                  f"network={len(report['player_network'])} controls={len(report['clicked_controls'])}")

        browser.close()

    Path("provider-browser-probe.json").write_text(json.dumps(reports, indent=2) + "\n", encoding="utf-8")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
