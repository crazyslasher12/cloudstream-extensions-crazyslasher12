#!/usr/bin/env python3
"""Real Chromium execution probe for AnimeCube's dynamic player selector."""
import asyncio, json, os, re, urllib.request
from pathlib import Path
from playwright.async_api import async_playwright

BASE = "https://animecube.live"

def discover_target_episode():
    headers = {"User-Agent": "Mozilla/5.0", "Accept": "application/json", "Referer": BASE + "/"}
    def fetch_json(url):
        req = urllib.request.Request(url, headers=headers)
        with urllib.request.urlopen(req, timeout=25) as response:
            return json.loads(response.read().decode("utf-8", "replace"))
    catalog = fetch_json(BASE + "/api/catalog").get("data", {}).get("items", [])
    matches = [item for item in catalog if "soul land 2" in (
        str(item.get("title", "")) + " " + " ".join(map(str, item.get("aliases", [])))
    ).lower()]
    if not matches:
        raise RuntimeError("Soul Land 2 was not present in AnimeCube's live catalogue")
    for item in matches:
        codes = list(dict.fromkeys(filter(None, [
            item.get("primaryWatchEpisodeCode"), item.get("latestWatchEpisodeCode")
        ])))
        for code in codes:
            context = fetch_json(BASE + "/api/watch/" + code + "/context").get("data", {})
            anime_title = str(context.get("anime", {}).get("title", ""))
            if "soul land 2" not in anime_title.lower():
                continue
            for group in context.get("episodeGroups", []):
                for episode in group.get("episodes", []):
                    number = episode.get("number", episode.get("episodeNumber"))
                    try:
                        is_target = int(float(str(number))) == 178
                    except (TypeError, ValueError):
                        is_target = False
                    episode_code = episode.get("episodeCode")
                    if is_target and episode_code:
                        return {"url": BASE + "/watch/" + episode_code,
                                "episode_code": episode_code, "number": 178,
                                "series_title": anime_title}
    raise RuntimeError("Could not resolve Soul Land 2 episode 178 from live episode-group data")

TARGET = discover_target_episode()
WATCH = TARGET["url"]
OUT = Path("animecube-browser-diagnostic")
OUT.mkdir(exist_ok=True)
report = {"watch_url": WATCH, "target_episode": TARGET, "requests": [], "responses": [], "frames": [],
          "player_elements_before": [], "player_elements_after": [],
          "page_errors": [], "console_errors": [], "click_attempts": []}

def interesting(url):
    u = url.lower()
    return any(x in u for x in ("/api/", "dailymotion", "rumble", "player", "source", "embed", "video"))

async def snapshot(page, key):
    data = await page.evaluate("""() => {
      const clean = e => ({tag:e.tagName, text:(e.innerText||e.textContent||'').trim().slice(0,180),
        href:e.href||'', src:e.src||'', data:[...e.attributes].filter(a=>/src|url|player|video|embed|id|tab/i.test(a.name)).reduce((o,a)=>(o[a.name]=a.value,o),{})});
      const nodes=[...document.querySelectorAll('iframe,video,source,embed,object,[role=tab],button,a,[data-player],[data-embed-url],[data-video-url]')];
      return {title:document.title,url:location.href, nodes:nodes.map(clean).filter(x=>x.src||x.href||/dm|daily|player|source|video/i.test(x.text)).slice(0,250),
        scripts:[...document.scripts].map(s=>s.src).filter(Boolean),
        bodyText:(document.body?.innerText||'').slice(0,12000)};
    }""")
    report[key] = data
    for frame in page.frames:
        report["frames"].append({"snapshot":key,"url":frame.url,"name":frame.name})

async def main():
  async with async_playwright() as p:
    browser = await p.chromium.launch(headless=True)
    context = await browser.new_context(user_agent="Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36")
    page = await context.new_page()
    page.on("request", lambda req: report["requests"].append({
      "url":req.url,"method":req.method,"resource_type":req.resource_type,
      "headers":{k:v for k,v in req.headers.items() if k.lower() in ("referer","origin","accept","content-type","x-obf")},
      "post_data":(req.post_data or "")[:4000]}) if interesting(req.url) else None)
    async def response_handler(resp):
      if interesting(resp.url):
        item={"url":resp.url,"status":resp.status,"content_type":resp.headers.get("content-type","")}
        try:
          if "json" in item["content_type"] or "/api/" in resp.url:
            item["body"]=(await resp.text())[:30000]
        except Exception as e: item["body_error"]=str(e)
        report["responses"].append(item)
    page.on("response", response_handler)
    page.on("pageerror", lambda e: report["page_errors"].append(str(e)))
    page.on("console", lambda m: report["console_errors"].append(m.text[:1000]) if m.type=="error" else None)
    try:
      await page.goto(WATCH, wait_until="networkidle", timeout=90000)
    except Exception as e:
      report["navigation_error"]=str(e)
      try: await page.goto(WATCH, wait_until="domcontentloaded", timeout=60000)
      except Exception as e2: report["fallback_navigation_error"]=str(e2)
    await page.wait_for_timeout(6000)
    await snapshot(page,"player_elements_before")
    # The visible player control is a generic "Source" button. Open it first;
    # the Dailymotion/DM choice is nested in that source panel on this build.
    try:
      source_button = page.get_by_role("button", name=re.compile(r"^Source$", re.I)).first
      if await source_button.is_visible():
        await source_button.click(timeout=8000)
        report["click_attempts"].append({"target":"Source menu","clicked":True})
        await page.wait_for_timeout(2500)
        await snapshot(page,"source_menu_open")
    except Exception as e:
      report["click_attempts"].append({"target":"Source menu","error":str(e)[:500]})
    # Search every interactive element and visible text after opening the menu.
    candidates = page.locator("button,a,[role=tab],[role=button],[role=menuitem],label")
    count = min(await candidates.count(), 100)
    for i in range(count):
      el=candidates.nth(i)
      try:
        if await el.is_visible():
          label=(await el.inner_text())[:180]
          if re.search(r"(dm player|dailymotion|third.party|anex player)",label,re.I):
            await el.click(timeout=5000)
            report["click_attempts"].append({"target":"player option","index":i,"label":label,"clicked":True})
            await page.wait_for_timeout(5000)
            break
      except Exception as e:
        report["click_attempts"].append({"target":"player option","index":i,"error":str(e)[:300]})
    await snapshot(page,"player_elements_after")
    # Independently test the public videoId and privateId embed interpretations.
    # These are probes only; record status/redirects, do not treat them as interchangeable.
    for label, url in [
      ("public_video_id", "https://www.dailymotion.com/video/xbsxfda"),
      ("private_video_id", "https://www.dailymotion.com/video/k4e5YxgxKM2pHKMiGku"),
      ("legacy_private_embed", "https://www.dailymotion.com/embed/video/k4e5YxgxKM2pHKMiGku"),
      ("geo_private_id_actual_player", "https://geo.dailymotion.com/player/xtv3w.html?video=k4e5YxgxKM2pHKMiGku")
    ]:
      try:
        tab=await context.new_page()
        response=await tab.goto(url,wait_until="domcontentloaded",timeout=30000)
        await tab.wait_for_timeout(2000)
        report.setdefault("dailymotion_probe_results",[]).append({
          "label":label,"requested_url":url,"status":response.status if response else None,
          "final_url":tab.url,"title":await tab.title(),
          "iframes":await tab.locator("iframe").evaluate_all("(es)=>es.map(e=>e.src).slice(0,20)")})
        await tab.close()
      except Exception as e:
        report.setdefault("dailymotion_probe_results",[]).append({"label":label,"error":str(e)[:500]})
    # Probe all current frames for nested iframe/video URLs after the player tab is selected.
    for frame in page.frames:
      try:
        info=await frame.evaluate("""() => ({url:location.href, title:document.title,
          media:[...document.querySelectorAll('iframe,video,source,embed')].map(e=>({tag:e.tagName,src:e.src||e.getAttribute('src')||'',type:e.type||''})).slice(0,100),
          text:(document.body?.innerText||'').slice(0,3000)})""")
        report.setdefault("frame_details",[]).append(info)
      except Exception as e:
        report.setdefault("frame_details",[]).append({"url":frame.url,"error":str(e)[:500]})
    # Preserve cookies as names only; values are deliberately excluded.
    report["cookie_names"]=[c["name"] for c in await context.cookies()]
    await browser.close()
  (OUT/"report.json").write_text(json.dumps(report,indent=2),encoding="utf-8")
  print(json.dumps({k:v for k,v in report.items() if k not in ("responses","requests")},indent=2))
  print("Captured",len(report["requests"]),"requests and",len(report["responses"]),"responses")

if __name__=="__main__":
  asyncio.run(main())
