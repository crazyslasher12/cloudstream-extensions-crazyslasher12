#!/usr/bin/env python3
"""Real Chromium execution probe for AnimeCube's dynamic player selector."""
import asyncio, json, os, re
from pathlib import Path
from playwright.async_api import async_playwright

BASE = "https://animecube.live"
WATCH = BASE + "/watch/ku4bd3t"
OUT = Path("animecube-browser-diagnostic")
OUT.mkdir(exist_ok=True)
report = {"watch_url": WATCH, "requests": [], "responses": [], "frames": [],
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
    # Click visible controls whose rendered label indicates the DM/Dailymotion source.
    candidates = page.locator("button,a,[role=tab], [role=button]").filter(has_text=re.compile(r"(dm player|dailymotion|\\bdm\\b)",re.I))
    count = min(await candidates.count(), 20)
    for i in range(count):
      el=candidates.nth(i)
      try:
        if await el.is_visible():
          label=(await el.inner_text())[:180]
          await el.click(timeout=5000)
          report["click_attempts"].append({"index":i,"label":label,"clicked":True})
          await page.wait_for_timeout(3500)
          break
      except Exception as e:
        report["click_attempts"].append({"index":i,"error":str(e)[:500]})
    await snapshot(page,"player_elements_after")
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
