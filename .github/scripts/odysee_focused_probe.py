#!/usr/bin/env python3
"""Focused live Odysee diagnostic: signed, v3, v4/v6 HLS and MP4 routes."""
import asyncio, json, re
from pathlib import Path
from urllib.parse import urlsplit, urlunsplit, parse_qsl, urlencode, quote, urljoin
from playwright.async_api import async_playwright

EPISODE = "https://donghuaworld.live/beyond-times-gaze-episode-52/"
OUT = Path("odysee-diagnostic")
OUT.mkdir(exist_ok=True)
report = {"episode_url": EPISODE, "requests": [], "responses": [], "frames": [],
          "media": [], "page_errors": [], "console_errors": []}

def safe_url(value):
    if not value: return value
    p = urlsplit(value)
    query = [(k, "[redacted]" if k.lower() in ("signature", "signature_ts", "token", "auth_token", "hash77") else v)
             for k, v in parse_qsl(p.query, keep_blank_values=True)]
    path = re.sub(r"^/(?:[^/]{8,},\\d+)/v6/", "/[signed-path]/v6/", p.path) if p.netloc.lower() == "secure.odycdn.com" else p.path
    return urlunsplit((p.scheme, p.netloc, path, urlencode(query), p.fragment))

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
      "headers":{k:(safe_url(v) if k.lower()=="referer" else v) for k,v in req.headers.items() if k.lower() in ("referer","origin","accept","content-type")},
      "post_data":(req.post_data or "")[:5000]}) if interesting(req.url) else None)
    async def on_response(resp):
      if interesting(resp.url):
        item={"url":safe_url(resp.url),"status":resp.status,"type":resp.headers.get("content-type",""),"headers":{k:v for k,v in resp.headers.items() if k.lower() in ("content-range","content-length","accept-ranges","location","cache-control")}}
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

        # Reproduce Odysee's current public SDK calls independently of the UI.
        claim_uri = "lbry://@Dontreto#9/AX-beyond-time-ep-52-eng#1"
        sdk_headers = {"Content-Type":"application/json-rpc","Accept":"application/json",
                       "Origin":"https://odysee.com","Referer":"https://odysee.com/",
                       "User-Agent": await page.evaluate("() => navigator.userAgent")}
        async def sdk_call(method, params):
          payload={"jsonrpc":"2.0","method":method,"params":params,"id":1}
          try:
            response=await context.request.post(
              "https://api.na-backend.odysee.com/api/v1/proxy?m="+method,
              data=json.dumps(payload),headers=sdk_headers,timeout=30000)
            body=await response.text()
            report.setdefault("sdk_tests",[]).append({
              "method":method,"status":response.status,"body":body[:50000]})
            try: return response.status,json.loads(body)
            except Exception: return response.status,None
          except Exception as e:
            report.setdefault("sdk_tests",[]).append({"method":method,"error":str(e)[:1000]})
            return 0,None
        _, resolve_json = await sdk_call("resolve", {"urls":[claim_uri]})
        # Test get with the exact signed query values carried by the site iframe.
        # Never write signature values to the report.
        signed_params = dict(parse_qsl(urlsplit(raw).query, keep_blank_values=True))
        get_params = {"uri":claim_uri,"save_file":False}
        for key in ("signature", "signature_ts", "r"):
          if signed_params.get(key): get_params[key] = signed_params[key]
        _, get_json = await sdk_call("get", get_params)
        signed_stream_url = None
        if isinstance(get_json, dict):
          get_result = get_json.get("result", {})
          if isinstance(get_result, dict):
            signed_stream_url = get_result.get("streaming_url") or get_result.get("streamingUrl")
        report["signed_get"] = {
          "signature_present": bool(get_params.get("signature")),
          "signature_ts_present": bool(get_params.get("signature_ts")),
          "r_present": bool(get_params.get("r")),
          "returned_stream_url": bool(get_json and isinstance(get_json.get("result"),dict)
                                      and any(k in get_json["result"] for k in
                                              ("streaming_url","streamingUrl","media_url","mediaUrl"))),
          "returned_error": (get_json or {}).get("error",{}).get("message")
                            if isinstance(get_json,dict) else None
        }
        claim = None
        if resolve_json:
          result=resolve_json.get("result",{})
          claim=result.get(claim_uri) if isinstance(result,dict) else None
          if claim is None and isinstance(result,dict):
            claim=next((v for v in result.values() if isinstance(v,dict) and v.get("claim_id")),None)
        content_url=None
        sd_hash=None
        claim_id=None
        if isinstance(claim,dict):
          claim_id=claim.get("claim_id")
          value=claim.get("value",{})
          source=value.get("source",{}) if isinstance(value,dict) else {}
          sd_hash=source.get("sd_hash")
          name=claim.get("name") or "AX-beyond-time-ep-52-eng"
          prefix=(sd_hash or "")[:6]
          if claim_id and prefix:
            content_url=f"https://player.odycdn.com/api/v3/streams/free/{name}/{claim_id}/{prefix}.mp4"
        jsonld_url=None
        for frame_data in report["frames"]:
          for raw in frame_data.get("jsonld",[]):
            try:
              obj=json.loads(raw)
              if obj.get("@type")=="VideoObject" and obj.get("contentUrl"):
                jsonld_url=obj["contentUrl"]
            except Exception: pass
        media_type = source.get("media_type") if isinstance(source, dict) else None
        media_extension = "webm" if media_type == "video/webm" else "m3u8" if media_type in (
          "application/vnd.apple.mpegurl", "application/x-mpegurl"
        ) else "mp4"
        # Match Odysee's own generateDownloadUrl(): only the first six sd_hash
        # characters belong in the v6 path.
        v6_url=(f"https://player.odycdn.com/v6/streams/{claim_id}/{sd_hash[:6]}.{media_extension}"
                if claim_id and sd_hash else None)
        claim_name = claim.get("name") if isinstance(claim, dict) else None
        claim_name = claim_name or "AX-beyond-time-ep-52-eng"
        v6_hls_url=(f"https://player.odycdn.com/v6/streams/{claim_id}/{sd_hash}/master.m3u8"
                    if claim_id and sd_hash and media_type and media_type.startswith("video/") else None)
        v4_hls_url=(f"https://player.odycdn.com/api/v4/streams/tc/{quote(claim_name, safe='')}/{claim_id}/{sd_hash}/master.m3u8"
                    if claim_id and sd_hash and media_type and media_type.startswith("video/") else None)
        v4_mp4_url=(f"https://player.odycdn.com/api/v4/streams/free/{quote(claim_name, safe='')}/{claim_id}/{sd_hash[:6]}"
                    if claim_id and sd_hash else None)
        signed_hls_url=(signed_stream_url.replace(".mp4", "/master.m3u8", 1)
                        if signed_stream_url and ".mp4" in signed_stream_url else None)
        report["claim_resolution"]={"claim_uri":claim_uri,"claim_id":claim_id,
                                     "sd_hash":sd_hash,"v3_url":safe_url(content_url),
                                     "jsonld_url":safe_url(jsonld_url),"v6_url":safe_url(v6_url),
                                     "v6_hls_url":safe_url(v6_hls_url),
                                     "v4_hls_url":safe_url(v4_hls_url),
                                     "v4_mp4_url":safe_url(v4_mp4_url),
                                     "signed_hls_url":safe_url(signed_hls_url)}
        # Odysee's frontend also exposes a public RSS media route. Probe it
        # separately as a candidate; do not publish it to CloudStream unless
        # it returns actual media bytes.
        rss_url = None
        if claim_id and isinstance(claim, dict) and isinstance(source, dict):
          rss_name = claim.get("name") or "AX-beyond-time-ep-52-eng"
          rss_ext = "webm" if media_type == "video/webm" else "m3u8" if media_type in (
            "application/vnd.apple.mpegurl", "application/x-mpegurl"
          ) else "mp4"
          rss_filename = ((sd_hash or "")[:6] or "stream") + "." + rss_ext
          rss_url = ("https://odysee.com/$/rss/media/" + quote(rss_name, safe="") + "/" +
                     quote(claim_id, safe="") + "/" + quote(rss_filename, safe=""))
        report["claim_resolution"]["rss_url"] = safe_url(rss_url)
        # Also probe every unsigned MP4 URL actually exposed by the site's
        # iframe/network/player DOM, rather than relying only on reconstructed paths.
        discovered_mp4 = []
        for req in report["requests"]:
          candidate = req.get("url", "")
          if ".mp4" in candidate.lower() and "secure.odycdn.com" not in candidate.lower():
            discovered_mp4.append(candidate)
        for frame_data in report["frames"]:
          for media_item in frame_data.get("media", []):
            candidate = media_item.get("src", "")
            if ".mp4" in candidate.lower() and "secure.odycdn.com" not in candidate.lower():
              discovered_mp4.append(candidate)
            candidate = media_item.get("currentSrc", "")
            if ".mp4" in candidate.lower() and "secure.odycdn.com" not in candidate.lower():
              discovered_mp4.append(candidate)
        # JSON-LD contentUrl is a site-published unsigned MP4 candidate even
        # when the browser player never initializes a <video> element.
        if jsonld_url and ".mp4" in jsonld_url.lower():
          discovered_mp4.append(jsonld_url)
        known = {safe_url(x) for x in (jsonld_url, content_url, v6_url) if x}
        for index, media_url in enumerate(dict.fromkeys(discovered_mp4)):
          if safe_url(media_url) in known: continue
          try:
            response = await context.request.get(media_url, headers={
              "User-Agent": sdk_headers["User-Agent"],
              "Referer": "https://odysee.com/",
              "Origin": "https://odysee.com",
              "Range": "bytes=0-1023",
              "Accept": "*/*"
            }, timeout=30000)
            data = await response.body()
            report.setdefault("media_tests", []).append({
              "route": "observed_unsigned_mp4_" + str(index + 1),
              "url": safe_url(media_url), "status": response.status,
              "headers": {k:v for k,v in response.headers.items() if k.lower() in
                          ("content-type","content-length","content-range","accept-ranges","location")},
              "bytes_received": len(data), "first_bytes_hex": data[:24].hex()
            })
          except Exception as e:
            report.setdefault("media_tests", []).append({
              "route": "observed_unsigned_mp4_" + str(index + 1),
              "url": safe_url(media_url), "error": str(e)[:1000]
            })
        report["unsigned_mp4_discovery_count"] = len(set(discovered_mp4))
        if rss_url:
          try:
            rss_response = await context.request.get(rss_url, headers={
              "User-Agent": sdk_headers["User-Agent"],
              "Referer": "https://odysee.com/",
              "Origin": "https://odysee.com",
              "Range": "bytes=0-1023",
              "Accept": "video/mp4,application/octet-stream,*/*"
            }, timeout=30000, max_redirects=0)
            rss_bytes = await rss_response.body()
            report.setdefault("media_tests", []).append({
              "route": "odysee_rss_media",
              "url": safe_url(rss_url),
              "status": rss_response.status,
              "headers": {k:v for k,v in rss_response.headers.items() if k.lower() in
                           ("content-type","content-length","content-range","accept-ranges","location")},
              "bytes_received": len(rss_bytes),
              "first_bytes_hex": rss_bytes[:24].hex()
            })
          except Exception as e:
            report.setdefault("media_tests", []).append({
              "route": "odysee_rss_media", "url": safe_url(rss_url), "error": str(e)[:1000]
            })
        for label,media_url in (("jsonld_v3",jsonld_url),("resolved_v3",content_url),("v6_mp4",v6_url),
                                ("signed_hls",signed_hls_url),("v6_hls",v6_hls_url),
                                ("v4_hls",v4_hls_url),("v4_mp4",v4_mp4_url)):
          if not media_url: continue
          try:
            media_headers={"User-Agent":sdk_headers["User-Agent"],"Referer":"https://odysee.com/",
                           "Origin":"https://odysee.com","Accept":"*/*"}
            if not label.endswith("_hls"): media_headers["Range"]="bytes=0-1023"
            response=await context.request.get(media_url,headers=media_headers,timeout=30000)
            data=await response.body()
            item={
              "route":label,"url":safe_url(media_url),"status":response.status,
              "headers":{k:v for k,v in response.headers.items() if k.lower() in
                         ("content-type","content-length","content-range","accept-ranges","location")},
              "bytes_received":len(data),"first_bytes_hex":data[:24].hex()}
            if label.endswith("_hls") and response.status == 200:
              playlist=data.decode("utf-8",errors="replace")
              lines=[line.strip() for line in playlist.splitlines() if line.strip()]
              item["playlist_header"]=lines[:8]
              uri_line=next((line for line in lines if not line.startswith("#")),None)
              base_url=str(response.url)
              if uri_line:
                child_url=urljoin(base_url,uri_line)
                if ".m3u8" in urlsplit(child_url).path.lower():
                  child=await context.request.get(child_url,headers=media_headers,timeout=30000)
                  child_data=await child.body()
                  item["variant_playlist"]={
                    "url":safe_url(str(child.url)),"status":child.status,
                    "content_type":child.headers.get("content-type",""),
                    "bytes_received":len(child_data),"first_bytes_hex":child_data[:24].hex()}
                  child_lines=[line.strip() for line in child_data.decode("utf-8",errors="replace").splitlines() if line.strip()]
                  uri_line=next((line for line in child_lines if not line.startswith("#")),None)
                  base_url=str(child.url)
                if uri_line and ".m3u8" not in urlsplit(urljoin(base_url,uri_line)).path.lower():
                  segment_url=urljoin(base_url,uri_line)
                  segment=await context.request.get(segment_url,headers={**media_headers,"Range":"bytes=0-1023"},timeout=30000)
                  segment_data=await segment.body()
                  item["first_segment"]={
                    "url":safe_url(str(segment.url)),"status":segment.status,
                    "headers":{k:v for k,v in segment.headers.items() if k.lower() in
                               ("content-type","content-length","content-range","accept-ranges")},
                    "bytes_received":len(segment_data),"first_bytes_hex":segment_data[:32].hex()}
            report.setdefault("media_tests",[]).append(item)
          except Exception as e:
            report.setdefault("media_tests",[]).append({"route":label,"url":safe_url(media_url),"error":str(e)[:1000]})
      else:
        report["episode_iframe"] = None
        await snapshot(page.main_frame, "episode")
    except Exception as e:
      report["navigation_error"] = str(e)[:1000]
      for frame in page.frames: await snapshot(frame, "episode_fallback")
    if signed_stream_url:
      try:
        signed_response = await context.request.get(signed_stream_url, headers={
          "User-Agent": sdk_headers["User-Agent"],
          "Referer": "https://odysee.com/",
          "Origin": "https://odysee.com",
          "Range": "bytes=0-1023",
          "Accept": "*/*"
        }, timeout=30000)
        signed_bytes = await signed_response.body()
        report.setdefault("media_tests", []).append({
          "route": "sdk_signed_secure_odycdn",
          "url": safe_url(signed_stream_url),
          "status": signed_response.status,
          "headers": {k:v for k,v in signed_response.headers.items() if k.lower() in
                       ("content-type","content-length","content-range","accept-ranges","location")},
          "bytes_received": len(signed_bytes),
          "first_bytes_hex": signed_bytes[:24].hex()
        })
      except Exception as e:
        report.setdefault("media_tests", []).append({
          "route": "sdk_signed_secure_odycdn",
          "url": safe_url(signed_stream_url),
          "error": str(e)[:1000]
        })
    report["request_count"] = len(report["requests"])
    report["response_count"] = len(report["responses"])
    report["frame_count"] = len(report["frames"])
    (OUT/"report.json").write_text(json.dumps(report,indent=2),encoding="utf-8")
    print(json.dumps({k:v for k,v in report.items() if k not in ("requests","responses")},indent=2))
    print("Captured",len(report["requests"]),"requests and",len(report["responses"]),"responses")
    await browser.close()

if __name__ == "__main__":
    asyncio.run(main())
