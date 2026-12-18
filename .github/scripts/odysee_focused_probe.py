#!/usr/bin/env python3
"""Focused live Odysee extraction diagnostic for DonghuaWorld episode 52."""
import asyncio, json, re
from pathlib import Path
from urllib.parse import urlsplit, urlunsplit, parse_qsl, urlencode
from playwright.async_api import async_playwright

EPISODE = "https://donghuaworld.live/beyond-times-gaze-episode-52/"
OUT = Path("odysee-diagnostic")
OUT.mkdir(exist_ok=True)
report = {"episode_url": EPISODE, "requests": [], "responses": [], "frames": [],
          "media": [], "page_errors": [], "console_errors": []}

def safe_url(value):
    if not value: return value
    p = urlsplit(value)
    query = [(k, "[redacted]" if k.lower() in ("signature", "signature_ts", "token", "auth_token") else v)
             for k, v in parse_qsl(p.query, keep_blank_values=True)]
    return urlunsplit((p.scheme, p.netloc, p.path, urlencode(query), p.fragment))

def interesting(url):
    u = url.lower()
    return any(x in u for x in ("odysee", "odycdn", "/api/v1/proxy", "/v5/streams", "/v6/streams",
                                "contenturl", "videoobject", "master.m3u8", ".mp4", ".m3u8", ".vtt", ".srt"))

async def snapshot(frame, label):
    try:
        data = await frame.evaluate("""() => ({
          url: location.href, title: document.title,
          media: [...document.querySelectorAll('video,audio,source,track,iframe')].map(e => ({
            tag:e.tagName, src:e.src||e.getAttribute('src')||'', type:e.type||'',
            label:e.label||'', kind:e.kind||'', lang:e.srclang||'',
            readyState:e.readyState??null, duration:e.duration??null,
            currentSrc:e.currentSrc||'', paused:e.paused??null
          })).slice(0,100),
          scripts:[...document.scripts].map(s=>s.src).filter(Boolean).slice(0,100),
          jsonld:[...document.querySelectorAll('script[type="application/ld+json"]')].map(s=>s.textContent.slice(0,50000)),
          text:(document.body?.innerText||'').slice(0,5000)
        })""")
        data["url"] = safe_url(data["url"])
        for item in data["media"]:
            if item.get("src"): item["src"] = safe_url(item["src"])
            if item.get("currentSrc"): item["currentSrc"] = safe_url(item["currentSrc"])
        report["frames"].append({"label": label, **data})
    except Exception as e:
        report["frames"].append({"label": label, "url": safe_url(frame.url), "error": str(e)[:500]})

async def main():
  async with async_playwright() as p:
    browser = await p.chromium.launch(headless=True)
    context = await browser.new_context(user_agent="Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36",
                                        viewport={"width":1365,"height":900})
    page = await context.new_page()
    page.on("request", lambda req: report["requests"].append({
      "url":safe_url(req.url), "method":req.method, "type":req.resource_type,
      "headers":{k:v for k,v in req.headers.items() if k.lower() in ("referer","origin","accept","content-type")},
      "post_data":(req.post_data or "")[:5000]}) if interesting(req.url) else None)
    async def on_response(resp):
      if interesting(resp.url):
        item={"url":safe_url(resp.url),"status":resp.status,"type":resp.headers.get("content-type","")}
        try:
          if "json" in item["type"] or "text" in item["type"] or "html" in item["type"]:
            item["body"]=(await resp.text())[:50000]
        except Exception as e: item["body_error"]=str(e)[:300]
        report["responses"].append(item)
    page.on("response", on_response)
    page.on("pageerror", lambda e: report["page_errors"].append(str(e)[:1000]))
    page.on("console", lambda m: report["console_errors"].append(m.text[:1000]) if m.type=="error" else None)
    try:
      await page.goto(EPISODE, wait_until="domcontentloaded", timeout=60000)
      await page.wait_for_timeout(3500)
      iframe = page.locator("iframe[src*='odysee.com'], iframe[data-src*='odysee.com']").first
      if await iframe.count():
        raw = await iframe.get_attribute("src") or await iframe.get_attribute("data-src")
        report["episode_iframe"] = safe_url(raw)
        # Open the exact signed iframe URL in a dedicated page and watch its
        # player scripts, media requests, JSON-LD and nested frames.
        embed = await context.new_page()
        await embed.goto(raw, wait_until="domcontentloaded", timeout=60000)
        await embed.wait_for_timeout(10000)
        for frame in embed.frames: await snapshot(frame, "odysee_embed")
        try:
          await embed.locator("video").first.evaluate("(v)=>v.play().catch(()=>{})")
          await embed.wait_for_timeout(4000)
          for frame in embed.frames: await snapshot(frame, "odysee_after_play_attempt")
        except Exception as e: report["play_attempt_error"]=str(e)[:500]
        report["embed_final_url"] = safe_url(embed.url)
      else:
        report["episode_iframe"] = None
        await snapshot(page.main_frame, "episode")
    except Exception as e:
      report["navigation_error"] = str(e)[:1000]
      for frame in page.frames: await snapshot(frame, "episode_fallback")
    report["request_count"] = len(report["requests"])
    report["response_count"] = len(report["responses"])
    report["frame_count"] = len(report["frames"])
    (OUT/"report.json").write_text(json.dumps(report,indent=2),encoding="utf-8")
    print(json.dumps({k:v for k,v in report.items() if k not in ("requests","responses")},indent=2))
    print("Captured",len(report["requests"]),"requests and",len(report["responses"]),"responses")
    await browser.close()

if __name__ == "__main__":
    asyncio.run(main())
