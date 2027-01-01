#!/usr/bin/env python3
"""Daily, conservative health monitor for the CloudStream source providers."""
from __future__ import annotations
import base64, hashlib, json, os, re, sys, time
from datetime import datetime, timezone
from html.parser import HTMLParser
from concurrent.futures import ThreadPoolExecutor
from urllib.error import HTTPError, URLError
from urllib.request import Request, urlopen

SOURCES = [
    {"name":"AnimeCube","home":"https://animecube.live/","sample":"https://animecube.live/watch/x83r3zh"},
    {"name":"DonghuaFun","home":"https://donghuafun.com/","sample":"https://donghuafun.com/index.php/vod/play/id/25/sid/1/nid/1.html"},
    {"name":"Anime4i","home":"https://anime4i.com/","sample":"https://anime4i.com/beyond-times-gaze-episode-52-english-subtitles"},
    {"name":"ChineseAnime","home":"https://chineseanime.in/","sample":"https://chineseanime.in/2026/12/13/martial-master-episode-717-multiple-subtitles/"},
    {"name":"ChineseAnimeTV","home":"https://chineseanimetv.com/","sample":"https://chineseanimetv.com/watch/a-good-day-to-ascend-episode-24"},
    {"name":"DonghuaNation","home":"https://donghuanation.com/","sample":"https://donghuanation.com/watch/martial-universe-season-7-episode-5"},
    {"name":"DonghuaWorld","home":"https://donghuaworld.live/","sample":"https://donghuaworld.live/beyond-times-gaze-episode-52/"},
    {"name":"Donghive","home":"https://donghive.vip/","sample":"https://donghive.vip/beyond-times-gaze-episode-52-subtitle-indonesia/"},
    {"name":"DonghuaZone","home":"https://www.donghuazone.com/","sample":"https://www.donghuazone.com/2026/12/beyond-times-gaze-episode-52-4k-indo.html"},
    {"name":"LMAnime","home":"https://lmanime.com/","sample":"https://lmanime.com/jade-dynasty-episode-96/"},
    {"name":"MisterDonghua","home":"https://misterdonghua.com/","sample":"https://misterdonghua.com/shrouding-the-heavens-episode-193-mister-donghua/"},
    {"name":"MyDonghua","home":"https://mydonghua.com/","sample":"https://mydonghua.com/watch/a-record-of-a-mortals-journey-to-immortality.html/204"},
    {"name":"NarulDonghua","home":"https://naruldonghua.com/","sample":"https://naruldonghua.com/the-demon-hunter-chang-yuan-tu-episode-107-multi-sub/"},
    {"name":"XiaoBhai","home":"https://xiaobhaidonghua.com/","sample":"https://xiaobhaidonghua.com/martial-master-episode-717-subtitle-multi/"},
]
UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
PLAYER = re.compile(r"dailymotion|rumble|youtube|ok\.ru|vidhide|streamwish|mp4upload|streamtape|odysee|xianxia|myplayer|player-config|abyssplayer|lplaygo|morencius|bysejikuar|9anime|workers\.dev|d\.tube|embed|dark.?player", re.I)
CATALOGUE = re.compile(r"/(?:anime|watch|category|series|donghua)/|/vod/(?:detail|type)/|episode[-_/]?\d+|/20\d{2}/\d{1,2}/", re.I)

class Probe(HTMLParser):
    def __init__(self):
        super().__init__(); self.hrefs=[]; self.embeds=[]; self.payloads=[]; self.images=[]; self.headings=[]
        self.title=False; self.title_text=[]; self.script=False; self.script_text=[]
        self.heading_tag=None; self.heading_text=[]
    def handle_starttag(self, tag, attrs):
        a=dict(attrs)
        if a.get("href"): self.hrefs.append(a["href"])
        if tag=="img" and any(a.get(k) for k in ("src","data-src","data-lazy-src","data-original","srcset")):
            self.images.append(next((a[k] for k in ("data-src","data-lazy-src","data-original","src") if a.get(k)), a.get("srcset","")))
        for key, value in a.items():
            if value and (key.startswith("data-") or key in ("value", "onclick")):
                self.payloads.append(value)
        if tag in ("iframe","video","source") or any(k in a for k in ("data-src","data-url","data-embed")):
            for k in ("src","data-src","data-url","data-embed"):
                if a.get(k): self.embeds.append(a[k])
        if tag in ("h1","h2","h3","h4","h5"):
            self.heading_tag=tag; self.heading_text=[]
        if tag=="title": self.title=True
        if tag=="script": self.script=True
    def handle_endtag(self, tag):
        if tag=="title": self.title=False
        if tag=="script": self.script=False
        if self.heading_tag==tag:
            heading=" ".join(part for part in self.heading_text if part).strip()
            if heading: self.headings.append(heading)
            self.heading_tag=None; self.heading_text=[]
    def handle_data(self, data):
        if self.title: self.title_text.append(data.strip())
        if self.heading_tag and data.strip(): self.heading_text.append(data.strip())
        if self.script and data.strip(): self.script_text.append(data)

def request(url, referer=None):
    headers={
        "User-Agent":UA,
        "Accept":"text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8",
        "Accept-Language":"en-US,en;q=0.9",
        "Cache-Control":"no-cache",
        "Pragma":"no-cache",
    }
    if referer: headers["Referer"]=referer
    req=Request(url, headers=headers)
    started=time.perf_counter()
    try:
        with urlopen(req, timeout=15) as r:
            body=r.read(3_000_000).decode("utf-8","replace")
            elapsed_ms=round((time.perf_counter()-started)*1000, 1)
            return {"status":r.status,"final_url":r.geturl(),"body":body,"error":None,"elapsed_ms":elapsed_ms}
    except HTTPError as e:
        elapsed_ms=round((time.perf_counter()-started)*1000, 1)
        return {"status":e.code,"final_url":e.geturl(),"body":"","error":str(e),"elapsed_ms":elapsed_ms}
    except (URLError,TimeoutError, OSError) as e:
        elapsed_ms=round((time.perf_counter()-started)*1000, 1)
        return {"status":0,"final_url":url,"body":"","error":str(e),"elapsed_ms":elapsed_ms}

def probe_url(url, referer=None):
    last=None
    for attempt in range(2):
        last=request(url, referer)
        if last["status"]==200: break
        if attempt<1: time.sleep(1)
    return last

def inspect(source):
    home=probe_url(source["home"]); sample=probe_url(source["sample"], source["home"])
    hp=Probe(); sp=Probe()
    if home["body"]: hp.feed(home["body"])
    if sample["body"]: sp.feed(sample["body"])
    cache_name = re.sub(r"[^a-z0-9]+", "_", source["name"].lower()).strip("_")
    if home["status"] == 200 and home["body"]:
        with open(os.path.join("monitor-output", "pages", cache_name + "_home.html"), "w", encoding="utf-8") as cached:
            cached.write(home["body"])
    if sample["status"] == 200 and sample["body"]:
        with open(os.path.join("monitor-output", "pages", cache_name + ".html"), "w", encoding="utf-8") as cached:
            cached.write(sample["body"])
    links=[x for x in hp.hrefs if CATALOGUE.search(x)]
    embeds=[x for x in sp.embeds if PLAYER.search(x)]
    for payload in sp.payloads + sp.script_text:
        candidates=[payload]
        try:
            decoded=base64.urlsafe_b64decode(payload + "=" * (-len(payload) % 4)).decode("utf-8","replace")
            if decoded and decoded != payload: candidates.append(decoded)
        except (ValueError, TypeError):
            pass
        for value in candidates:
            embeds.extend(match.group(0).rstrip(",;)]}") for match in re.finditer(r"https?://[^\s\"'<>]+", value, re.I)
                          if PLAYER.search(match.group(0)))
    embeds=list(dict.fromkeys(embeds))
    title=" ".join(hp.title_text)[:160]
    record={
        "name":source["name"],"home_status":home["status"],"home_final":home["final_url"],
        "sample_status":sample["status"],"sample_final":sample["final_url"],
        "home_latency_ms":home["elapsed_ms"],"sample_latency_ms":sample["elapsed_ms"],
        "title":title,"catalogue_link_count":len(links),"player_embed_count":len(embeds),
        "home_html_bytes":len(home["body"].encode("utf-8")),"home_image_count":len(hp.images),
        "home_headings":hp.headings[:20],
        "home_fingerprint":hashlib.sha256((title+"|"+str(len(links))).encode()).hexdigest()[:16],
        "redirected":(url_host(source["home"]) != url_host(home["final_url"])),
        "home_error":home["error"],"sample_error":sample["error"]
    }
    record["state"], record["sample_state"] = classify_source_state(
        home["status"], len(home["body"]), sample["status"]
    )
    return record


def classify_source_state(home_status, home_bytes, sample_status):
    """Separate confirmed site failures from rate limits and probe-network failures.

    A reachable homepage is positive evidence that the provider is online even
    when one sample route is blocked by a CDN/WAF. HTTP 0 means the runner could
    not establish a connection; it is not evidence that the source is offline.
    """
    inconclusive_statuses = (0, 403, 429, 503)
    if home_status == 200 and home_bytes >= 1000:
        state = "HEALTHY" if sample_status in (200, *inconclusive_statuses) else "BROKEN"
    elif home_status in inconclusive_statuses:
        state = "INCONCLUSIVE"
    else:
        state = "BROKEN"

    if sample_status in inconclusive_statuses:
        sample_state = "INCONCLUSIVE"
    elif sample_status == 200:
        sample_state = "RESPONDING"
    else:
        sample_state = "ROUTE_CHANGED"
    return state, sample_state

def url_host(url):
    from urllib.parse import urlparse
    return (urlparse(url).hostname or "").lower()

def main():
    if len(SOURCES) != 14 or len({source["name"] for source in SOURCES}) != len(SOURCES):
        raise RuntimeError("Source monitor must cover all 14 umbrella providers exactly once; update SOURCES when providers are added or renamed.")
    os.makedirs("monitor-output/pages",exist_ok=True)
    with ThreadPoolExecutor(max_workers=8) as pool: results=list(pool.map(inspect,SOURCES))
    snapshot={"checked_at":datetime.now(timezone.utc).isoformat(),"providers":results}
    with open("monitor-output/current.json","w") as f: json.dump(snapshot,f,indent=2)
    previous=os.environ.get("PREVIOUS_SNAPSHOT","")
    changes=[]
    if previous and os.path.isfile(previous):
        try:
            old=json.load(open(previous)); oldmap={p["name"]:p for p in old.get("providers",[])}
            for p in results:
                q=oldmap.get(p["name"])
                if q and q.get("home_final")!=p["home_final"]:
                    changes.append(f'{p["name"]}: homepage redirect target changed from {q.get("home_final")} to {p["home_final"]}')
                if q and q.get("state")=="HEALTHY" and p["state"]=="BROKEN":
                    changes.append(f'{p["name"]}: source health changed from healthy to broken')
                if q and q.get("sample_state")=="RESPONDING" and p["sample_state"]=="ROUTE_CHANGED":
                    changes.append(f'{p["name"]}: sample episode route changed from responding to HTTP {p["sample_status"]}')
                old_count=q.get("catalogue_link_count",0) if q else 0
                if q and q.get("state")=="HEALTHY" and p["state"]=="HEALTHY" and old_count>=10 and p["catalogue_link_count"] < old_count*0.3:
                    changes.append(f'{p["name"]}: catalogue link count collapsed from {old_count} to {p["catalogue_link_count"]}')
        except Exception as e: changes.append("Previous baseline could not be read: "+str(e))
    hard=[p for p in results if p["state"]=="BROKEN"]
    review_changes=[x for x in changes if "redirect target changed" in x or "catalogue link count collapsed" in x]
    lines=["# Autonomous source monitor", "",f'Checked: {snapshot["checked_at"]}',"",
           "This report checks website reachability, redirects, catalogue-link volume, and sample player-page embeds. It does not prove in-app playback/audio.",
           "", "| Provider | Home | Sample | Catalogue links | Direct embeds | State |",
           "|---|---:|---:|---:|---:|---|"]
    for p in results:
        lines.append(f'| {p["name"]} | {p["home_status"]} | {p["sample_status"]} ({p["sample_state"]}) | {p["catalogue_link_count"]} | {p["player_embed_count"]} | {p["state"]} |')
    lines += ["","## Homepage structure snapshots",
               "| Provider | HTML bytes | Images | Headings |",
               "|---|---:|---:|---|"]
    for p in results:
        headings=" · ".join(p.get("home_headings",[])[:6]).replace("|","/")
        lines.append(f'| {p["name"]} | {p.get("home_html_bytes",0)} | {p.get("home_image_count",0)} | {headings} |')
    lines += ["","## Redirect / baseline changes"]
    lines += [f"- {x}" for x in changes] if changes else ["- None detected."]
    lines += ["","## Performance observations",
              "- Home/sample latency is one network probe in this CI runner, not an end-to-end CloudStream timing or a device benchmark.",
              "- Compare repeated runs and status codes before drawing conclusions; CDN, geography, cache state and rate limits affect these values.",
              "- These measurements are diagnostic only and never fail a build based on a single slow response.",
              "", "## Notes","- Direct embed counts cover the sample episode page itself; nested mirror pages are inspected separately by the player scrape."]
    for p in results:
        if p["redirected"]: lines.append(f'- {p["name"]}: redirected to {p["home_final"]}; review before changing provider base URL.')
        if p["state"]=="INCONCLUSIVE": lines.append(f'- {p["name"]}: homepage probe inconclusive (HTTP {p["home_status"]}); this does not establish that the source is offline.')
        elif p["state"]=="BROKEN": lines.append(f'- {p["name"]}: confirmed homepage/route failure; HTTP {p["home_status"]}; {p["home_error"] or "inspect source manually"}.')
        if p["sample_state"]=="INCONCLUSIVE": lines.append(f'- {p["name"]}: sample route probe inconclusive (HTTP {p["sample_status"]}); possible access restriction, rate limit, or runner network issue; route is preserved.')
        if p["sample_state"]=="ROUTE_CHANGED": lines.append(f'- {p["name"]}: sample route returned HTTP {p["sample_status"]}; sample route may have moved.')
    with open("monitor-output/report.md","w") as f: f.write("\n".join(lines)+"\n")
    print("\n".join(lines))
    sys.exit(1 if hard or review_changes else 0)

if __name__=="__main__": main()
