#!/usr/bin/env python3
"""Focused live AnimeCube route, catalogue, and player-API diagnostic."""
from __future__ import annotations
import base64, hashlib, json, os, re, secrets, sys
from concurrent.futures import ThreadPoolExecutor
from html import unescape
from html.parser import HTMLParser
from urllib.error import HTTPError, URLError
from urllib.parse import urljoin, urlsplit
from urllib.request import Request, urlopen

BASE = "https://animecube.live"
UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36"
ROUTES = {
    "home": BASE + "/",
    "catalog": BASE + "/catalog",
    "sitemap": BASE + "/sitemap.xml",
    "title_sample": BASE + "/title/2m47gzmafc",
    "watch_sample": BASE + "/watch/ku4bd3t",
    "soul_land_2_ep178_watch": BASE + "/watch/scnz676",
}

class Links(HTMLParser):
    def __init__(self):
        super().__init__(); self.hrefs=[]; self.scripts=[]
    def handle_starttag(self, tag, attrs):
        a=dict(attrs)
        if tag=="a" and a.get("href"): self.hrefs.append(a["href"])
        if tag=="script" and a.get("src"): self.scripts.append(a["src"])

def get(url, extra=None, limit=3_000_000):
    headers={"User-Agent":UA,"Accept":"text/html,application/xhtml+xml,application/xml,application/json,*/*",
             "Accept-Language":"en-US,en;q=0.9","Cache-Control":"no-cache","Referer":BASE+"/"}
    headers.update(extra or {})
    try:
        with urlopen(Request(url,headers=headers),timeout=22) as r:
            body=r.read(limit).decode("utf-8","replace")
            return {"status":r.status,"url":r.geturl(),"headers":dict(r.headers.items()),"body":body,"error":""}
    except HTTPError as e:
        return {"status":e.code,"url":e.geturl(),"headers":dict(e.headers.items()),
                "body":e.read(500_000).decode("utf-8","replace"),"error":str(e)}
    except (URLError,TimeoutError,OSError) as e:
        return {"status":0,"url":url,"headers":{},"body":"","error":str(e)}

def rsc_decode(html):
    out=[]
    for m in re.finditer(r'self\.__next_f\.push\(\[1,"(.*?)"\]\)',html,re.S):
        try: out.append(json.loads('"'+m.group(1)+'"'))
        except (ValueError,TypeError): pass
    return "\n".join(out)

def object_after(text, marker):
    i=text.find(marker)
    if i<0: return None
    start=i+len(marker)-1
    depth=0; quoted=False; escaped=False
    for pos in range(start,len(text)):
        c=text[pos]
        if escaped: escaped=False; continue
        if c=="\\": escaped=True; continue
        if c=='"': quoted=not quoted; continue
        if not quoted:
            if c=="{": depth+=1
            elif c=="}":
                depth-=1
                if depth==0:
                    try: return json.loads(text[start:pos+1])
                    except ValueError: return None
    return None

def summarize_page(name, result):
    html=result["body"]; parser=Links(); parser.feed(html)
    decoded=rsc_decode(html)
    dto=object_after(decoded,'"dto":{')
    if dto is None: dto=object_after(decoded,'"data":{')
    anime=dto.get("anime",{}) if isinstance(dto,dict) else {}
    groups=dto.get("episodeGroups",[]) if isinstance(dto,dict) else []
    eps=[]
    for group in groups if isinstance(groups,list) else []:
        for ep in group.get("episodes",[]) if isinstance(group,dict) else []:
            eps.append({"episodeCode":ep.get("episodeCode"),"number":ep.get("number"),"title":ep.get("title")})
    routes=sorted({urljoin(result["url"],h) for h in parser.hrefs
                   if any(x in urlsplit(urljoin(result["url"],h)).path.lower()
                          for x in ("/watch/","/anime/","/series/","/title/","/catalog"))})
    slugs=sorted({m.group(1) for u in routes
                  if (m:=re.search(r"/(?:anime|series|title)/([^/?#]+)",urlsplit(u).path,re.I))})
    return {
        "status":result["status"],"final_url":result["url"],"bytes":len(html),
        "error":result["error"],"page_title":(re.search(r"<title[^>]*>(.*?)</title>",html,re.I|re.S).group(1).strip() if re.search(r"<title[^>]*>(.*?)</title>",html,re.I|re.S) else ""),
        "anchor_count":len(parser.hrefs),"script_paths":parser.scripts,
        "content_routes":routes[:120],"candidate_series_slugs":slugs,
        "rsc_bytes":len(decoded),"dto_keys":sorted(dto.keys()) if isinstance(dto,dict) else [],
        "anime_title":anime.get("title"),"anime_code":anime.get("animeCode"),
        "episode_count_in_dto":len(eps),"current_episode_code":dto.get("currentEpisodeCode") if isinstance(dto,dict) else None,
        "episodes_sample":eps[:5],"episodes_last":eps[-3:],
        "rsc_route_hints": sorted(set(re.findall(r"""["'](?:href|url|slug|path)["']\s*:\s*["']([^"']+)["']""", decoded, re.I)))[:100],
    }

def main():
    os.makedirs("animecube-diagnostic",exist_ok=True)
    results={}
    with ThreadPoolExecutor(max_workers=5) as pool:
        futures={pool.submit(get,url):name for name,url in ROUTES.items()}
        raw={name:f.result() for f,name in [(f,n) for f,n in futures.items()]}
    for name,res in raw.items():
        if name in ("sitemap",):
            locs=re.findall(r"<loc>\s*(https?://[^<]+)\s*</loc>",res["body"],re.I)
            results[name]={"status":res["status"],"bytes":len(res["body"]),"error":res["error"],
                           "loc_count":len(locs),"locations":locs[:100]}
        else:
            results[name]=summarize_page(name,res)
            if res["status"]==200:
                with open(f"animecube-diagnostic/{name}.html","w",encoding="utf-8") as f: f.write(res["body"])

    # Fetch the exact Next.js bundles loaded by the watch route. The page keeps
    # the player resolver in client code, so HTML-only extraction is insufficient.
    watch_parser=Links()
    for watch_name in ("watch_sample","soul_land_2_ep178_watch"):
        watch_parser.feed(raw[watch_name]["body"])
    script_urls=list(dict.fromkeys(urljoin(BASE,p) for p in watch_parser.scripts
                                   if p.startswith("/") and "_next/static/chunks/" in p))
    os.makedirs("animecube-diagnostic/scripts",exist_ok=True)
    def scan_script(url):
        response=get(url,limit=4_000_000)
        body=response["body"].replace("\\/","/").replace("\\u0026","&")
        name=re.sub(r"[^a-zA-Z0-9._-]+","_",urlsplit(url).path.rsplit("/",1)[-1])
        if response["status"]==200:
            with open("animecube-diagnostic/scripts/"+name,"w",encoding="utf-8") as f: f.write(body)
        api_paths=sorted(set(re.findall(r"""["'](/api/[^"'\s]+)["']""",body)))
        hints=[]
        for term in ("dailymotion","videoId","primaryTabId","episodeId","sources","player","fetch("):
            for match in list(re.finditer(re.escape(term),body,re.I))[:5]:
                hints.append({"term":term,"context":body[max(0,match.start()-220):match.start()+650]})
        return {"url":url,"status":response["status"],"bytes":len(body),
                "api_paths":api_paths[:100],"hints":hints[:30]}
    with ThreadPoolExecutor(max_workers=8) as pool:
        bundle_results=list(pool.map(scan_script,script_urls))
    results["watch_client_bundles"]=bundle_results
    results["watch_client_bundle_count"]=len(bundle_results)

    obf=secrets.token_hex(16)
    versions=get(BASE+"/api/anime-sources-versions",{"X-Obf":obf,"Accept":"application/json"})
    version_info={"status":versions["status"],"error":versions["error"],
                  "etag":versions["headers"].get("X-Registry-ETag") or versions["headers"].get("x-registry-etag"),
                  "content_type":versions["headers"].get("Content-Type"),
                  "body_prefix":versions["body"][:1200]}
    try:
        envelope=json.loads(versions["body"])
        version_info["envelope_keys"]=sorted(envelope) if isinstance(envelope,dict) else []
        encrypted=envelope.get("d") if isinstance(envelope,dict) else None
        etag=version_info["etag"]
        if encrypted and etag:
            try:
                from cryptography.hazmat.primitives.ciphers.aead import AESGCM
                rawbytes=base64.b64decode(encrypted)
                key=hashlib.sha256((obf+"|"+etag).encode()).digest()
                decoded=AESGCM(key).decrypt(rawbytes[:12],rawbytes[12:],None).decode()
                data=json.loads(decoded)
                version_info["decrypted"]=True
                version_info["version_root_keys"]=sorted(data) if isinstance(data,dict) else []
                version_info["bySeason_keys"]=sorted(data.get("bySeason",{}))[:100] if isinstance(data,dict) else []
                with open("animecube-diagnostic/source-versions.json","w") as f: json.dump(data,f,indent=2)
            except Exception as e:
                version_info["decrypt_error"]=str(e)
    except Exception as e:
        version_info["json_error"]=str(e)
    results["source_versions_api"]=version_info

    # Probe the live replacement API used by the current client bundle.
    obf_watch=secrets.token_hex(16)
    api_headers={"X-Obf":obf_watch,"Accept":"application/json"}
    catalog_api=get(BASE+"/api/catalog",{"Accept":"application/json"})
    context_api=get(BASE+"/api/watch/ku4bd3t/context",{"Accept":"application/json"})
    sources_api=get(BASE+"/api/watch/ku4bd3t/sources",api_headers)
    def api_summary(res):
        item={"status":res["status"],"url":res["url"],"error":res["error"],
              "content_type":res["headers"].get("Content-Type"),
              "core_state":res["headers"].get("X-Anime-Core-State"),
              "release_id":res["headers"].get("X-Anime-Core-Release-Id"),
              "core_version":res["headers"].get("X-Anime-Core-Version"),
              "body_prefix":res["body"][:1800]}
        try:
            data=json.loads(res["body"])
            item["json_keys"]=sorted(data) if isinstance(data,dict) else []
            if isinstance(data,dict):
                payload=data.get("data",data)
                if isinstance(payload,dict):
                    item["payload_keys"]=sorted(payload)
                    catalog_items=payload.get("items",[])
                    if isinstance(catalog_items,list):
                        item["catalog_item_count"]=len(catalog_items)
                        item["catalog_items_sample"]=catalog_items[:5]
                    item["sources"]=payload.get("sources")
                    item["encrypted_d_present"]=bool(payload.get("d"))
        except Exception as e: item["json_error"]=str(e)
        return item
    results["catalog_api"]=api_summary(catalog_api)
    results["watch_context_api"]=api_summary(context_api)
    results["watch_sources_api"]=api_summary(sources_api)
    try:
        catalog_items=json.loads(catalog_api["body"]).get("data",{}).get("items",[])
        os.makedirs("animecube-diagnostic",exist_ok=True)
        with open("animecube-diagnostic/catalog-items.json","w",encoding="utf-8") as f:
            json.dump(catalog_items,f,indent=2)
        by_watch={}
        for item in catalog_items:
            for key in ("primaryWatchEpisodeCode","latestWatchEpisodeCode"):
                if item.get(key): by_watch[item[key]]=item.get("title")
        home_codes=[u.rsplit("/",1)[-1] for u in results["home"].get("content_routes",[]) if "/watch/" in u]
        results["homepage_catalog_mapping"]=[
            {"episode_code":code,"title":by_watch.get(code)} for code in home_codes
        ]
        unmatched=[code for code in home_codes if code not in by_watch]
        def probe_unmatched(code):
            response=get(BASE+"/api/watch/"+code+"/context",{"Accept":"application/json"})
            try:
                data=json.loads(response["body"]).get("data",{})
                anime=data.get("anime",{})
                return {"episode_code":code,"status":response["status"],
                        "anime_code":anime.get("animeCode"),"title":anime.get("title"),
                        "current_episode_code":data.get("currentEpisodeCode")}
            except Exception as e:
                return {"episode_code":code,"status":response["status"],"error":str(e)}
        with ThreadPoolExecutor(max_workers=4) as pool:
            results["unmatched_home_contexts"]=list(pool.map(probe_unmatched,unmatched))
    except Exception as e:
        results["homepage_mapping_error"]=str(e)
    try:
        ctx=json.loads(context_api["body"]).get("data",{})
        results["watch_context_api"]["anime_title"]=ctx.get("anime",{}).get("title")
        results["watch_context_api"]["anime_code"]=ctx.get("anime",{}).get("animeCode")
        results["watch_context_api"]["episode_groups"]=[
            {"label":g.get("label"),"season":g.get("officialSeasonNumber"),
             "count":len(g.get("episodes",[])),
             "first":g.get("episodes",[])[:2],"last":g.get("episodes",[])[-2:]}
            for g in ctx.get("episodeGroups",[]) if isinstance(g,dict)
        ]
        results["watch_context_api"]["current_episode_code"]=ctx.get("currentEpisodeCode")
    except Exception as e:
        results["watch_context_api"]["dto_error"]=str(e)
    try:
        envelope=json.loads(sources_api["body"])
        encrypted=envelope.get("data",{}).get("d")
        if encrypted:
            from cryptography.hazmat.primitives.ciphers.aead import AESGCM
            rawbytes=base64.b64decode(encrypted)
            key=hashlib.sha256(obf_watch.encode()).digest()
            decoded=AESGCM(key).decrypt(rawbytes[:12],rawbytes[12:],None).decode()
            payload=json.loads(decoded)
            results["watch_sources_api"]["decrypted"]=True
            results["watch_sources_api"]["payload_keys"]=sorted(payload) if isinstance(payload,dict) else []
            results["watch_sources_api"]["payload"]=payload
    except Exception as e:
        results["watch_sources_api"]["decrypt_error"]=str(e)

    # Exact user-reported regression: Soul Land 2 episode 178.
    # Resolve the current episode code from the live catalogue/context rather
    # than guessing a slug, then inspect the same encrypted sources API used
    # by the site client and the real Dailymotion GEO metadata.
    try:
        catalog_items=json.loads(catalog_api["body"]).get("data",{}).get("items",[])
        target=next((item for item in catalog_items
                     if item.get("animeCode")=="h3fzbh6r6k"
                     or any("soul land 2" in str(alias).lower()
                            for alias in item.get("aliases",[]))),None)
        target_result={"found":bool(target)}
        if target:
            target_result.update({
                "anime_code":target.get("animeCode"),
                "title":target.get("title"),
                "latest_watch_code":target.get("latestWatchEpisodeCode"),
                "available_episode_count":target.get("availableEpisodeCount")
            })
            latest=target.get("latestWatchEpisodeCode") or target.get("primaryWatchEpisodeCode")
            ctx_response=get(BASE+"/api/watch/"+latest+"/context",{"Accept":"application/json"})
            target_result["context_status"]=ctx_response["status"]
            ctx=json.loads(ctx_response["body"]).get("data",{})
            target_result["context_title"]=ctx.get("anime",{}).get("title")
            target_result["episode_groups"]=[]
            episode178=None
            for group in ctx.get("episodeGroups",[]) if isinstance(ctx.get("episodeGroups"),list) else []:
                eps=group.get("episodes",[]) if isinstance(group,dict) else []
                target_result["episode_groups"].append({
                    "label":group.get("label"),"season":group.get("officialSeasonNumber"),
                    "count":len(eps),
                    "first":eps[:2],"last":eps[-2:]
                })
                for ep in eps:
                    if str(ep.get("number"))=="178":
                        episode178=ep
            target_result["episode_178"]=episode178
            if episode178 and episode178.get("episodeCode"):
                code=episode178["episodeCode"]
                target_result["episode_178_watch_url"]=BASE+"/watch/"+code
                obf178=secrets.token_hex(16)
                src_response=get(BASE+"/api/watch/"+code+"/sources",
                                 {"X-Obf":obf178,"Accept":"application/json"})
                target_result["sources_status"]=src_response["status"]
                target_result["sources_error"]=src_response["error"]
                try:
                    envelope=json.loads(src_response["body"])
                    encrypted=envelope.get("data",{}).get("d")
                    payload=envelope.get("data",{})
                    if encrypted:
                        from cryptography.hazmat.primitives.ciphers.aead import AESGCM
                        rawbytes=base64.b64decode(encrypted)
                        key=hashlib.sha256(obf178.encode()).digest()
                        payload=json.loads(AESGCM(key).decrypt(rawbytes[:12],rawbytes[12:],None).decode())
                    target_result["sources_decrypted"]=bool(encrypted)
                    target_result["source_payload_keys"]=sorted(payload) if isinstance(payload,dict) else []
                    target_result["sources"]=payload.get("sources",[]) if isinstance(payload,dict) else []
                    target_result["capability"]=payload.get("capability") if isinstance(payload,dict) else None
                    dm_sources=[x for x in target_result["sources"] if isinstance(x,dict)
                                and (x.get("platform")=="dailymotion" or x.get("privateId") or x.get("private_id"))]
                    target_result["dailymotion_candidates"]=dm_sources
                    dm_reports=[]
                    for source in dm_sources:
                        private_id=source.get("privateId") or source.get("private_id") or source.get("videoId")
                        if not private_id: continue
                        metadata=get("https://www.dailymotion.com/player/metadata/video/"+private_id,
                                     {"Accept":"application/json"})
                        item={"id":private_id,"status":metadata["status"],"error":metadata["error"]}
                        try:
                            meta=json.loads(metadata["body"])
                            qualities=meta.get("qualities",{})
                            auto=qualities.get("auto",[]) if isinstance(qualities,dict) else []
                            item["auto_streams"]=[{"type":q.get("type"),"url":q.get("url")}
                                                  for q in auto if isinstance(q,dict)]
                            subs=meta.get("subtitles",{}).get("data",{})
                            item["subtitle_tracks"]=[
                                {"label":v.get("label"),"urls":v.get("urls",[])}
                                for v in subs.values() if isinstance(v,dict)
                            ] if isinstance(subs,dict) else []
                            for stream in item["auto_streams"]:
                                media_url=stream.get("url")
                                if media_url and ".m3u8" in media_url:
                                    playlist=get(media_url,{"Accept":"application/vnd.apple.mpegurl"})
                                    lines=playlist["body"].splitlines()
                                    item["master_playlist"]={
                                        "status":playlist["status"],
                                        "has_audio_group":any("#EXT-X-MEDIA:" in line and "TYPE=AUDIO" in line for line in lines),
                                        "variant_count":sum(line.startswith("#EXT-X-STREAM-INF") for line in lines),
                                        "audio_group_lines":[line for line in lines if "#EXT-X-MEDIA:" in line and "TYPE=AUDIO" in line][:8]
                                    }
                        except Exception as e:
                            item["metadata_error"]=str(e)
                            item["body_prefix"]=metadata["body"][:1000]
                        dm_reports.append(item)
                    target_result["dailymotion_reports"]=dm_reports
                    # Probe the site's embed-authorized GEO endpoint (the
                    # exact path used by the provider) separately from the
                    # public metadata endpoint. Check actual English tracks
                    # and whether the returned master manifest retains audio.
                    geo_reports=[]
                    for source in dm_sources:
                        private_id=source.get("privateId") or source.get("private_id") or source.get("videoId")
                        if not private_id: continue
                        from urllib.parse import quote
                        embedder=BASE+"/watch/"+code
                        geo_url=("https://geo.dailymotion.com/video/"+quote(private_id,safe="")+
                                 ".json?legacy=true&embedder="+quote(embedder,safe=""))
                        geo_response=get(geo_url,{"Accept":"application/json",
                                                  "Referer":"https://geo.dailymotion.com/"})
                        geo_item={"id":private_id,"status":geo_response["status"],
                                  "error":geo_response["error"]}
                        try:
                            geo=json.loads(geo_response["body"])
                            geo_item["error_payload"]=geo.get("error")
                            subtitle_envelope=geo.get("subtitles") or {}
                            subtitle_data=subtitle_envelope.get("data") if isinstance(subtitle_envelope,dict) else None
                            if not isinstance(subtitle_data,dict):
                                subtitle_data=subtitle_envelope if isinstance(subtitle_envelope,dict) else {}
                            tracks=[]
                            for language,entry in subtitle_data.items():
                                if not isinstance(entry,dict): continue
                                label=str(entry.get("label") or entry.get("language") or language)
                                urls=entry.get("urls") or ([entry["url"]] if entry.get("url") else [])
                                tracks.append({"language_key":language,"label":label,
                                               "urls":[u for u in urls if isinstance(u,str) and u.startswith("http")]})
                            geo_item["subtitle_enabled"]=subtitle_envelope.get("enable") if isinstance(subtitle_envelope,dict) else None
                            geo_item["subtitle_tracks"]=tracks
                            geo_item["subtitle_labels"]=[track["label"] for track in tracks]
                            geo_item["english_subtitles"]=[
                                track for track in tracks
                                if "english" in track["label"].lower() or track["language_key"].lower() in ("en","eng")
                            ]
                            auto=(((geo.get("qualities") or {}).get("auto") or [{}])[0])
                            master=auto.get("url") if isinstance(auto,dict) else None
                            geo_item["master_url_present"]=bool(master)
                            if master:
                                playlist=get(master,{"Accept":"application/vnd.apple.mpegurl",
                                                     "Referer":"https://geo.dailymotion.com/",
                                                     "User-Agent":UA})
                                lines=playlist["body"].splitlines()
                                geo_item["master_playlist"]={
                                    "status":playlist["status"],
                                    "content_type":playlist["headers"].get("Content-Type"),
                                    "has_audio_group":any("#EXT-X-MEDIA:" in line and "TYPE=AUDIO" in line for line in lines),
                                    "variant_count":sum(line.startswith("#EXT-X-STREAM-INF") for line in lines),
                                    "audio_group_lines":[line for line in lines if "#EXT-X-MEDIA:" in line and "TYPE=AUDIO" in line][:8],
                                    "body_prefix":playlist["body"][:1200] if playlist["status"]!=200 else ""
                                }
                        except Exception as e:
                            geo_item["parse_error"]=str(e)
                            geo_item["body_prefix"]=geo_response["body"][:1200]
                        geo_reports.append(geo_item)
                    target_result["dailymotion_geo_reports"]=geo_reports
                except Exception as e:
                    target_result["sources_parse_error"]=str(e)
                    target_result["sources_body_prefix"]=src_response["body"][:1400]
        results["soul_land_2_episode_178"]=target_result
    except Exception as e:
        results["soul_land_2_episode_178"]={"error":str(e)}

    # Search all fetched page markup for actual player/API hints without treating
    # translated labels such as "Dailymotion quality" as a player URL.
    hints=[]
    for name in ("watch_sample","soul_land_2_ep178_watch","title_sample","catalog"):
        body=raw[name]["body"]
        decoded=rsc_decode(body)
        for term in ("dailymotion","videoId","primaryTabId","episodeId","/api/","sources","player"):
            for m in list(re.finditer(re.escape(term),decoded,re.I))[:8]:
                hints.append({"page":name,"term":term,"context":decoded[max(0,m.start()-180):m.start()+520]})
    results["client_data_hints"]=hints[:100]
    try:
        sources=results["watch_sources_api"].get("payload",{}).get("sources",[])
        probes=[]
        for source in sources:
            if source.get("platform")!="dailymotion": continue
            for field in ("videoId","privateId"):
                value=source.get(field)
                if not value: continue
                test_urls=[
                    "https://www.dailymotion.com/video/"+value,
                    "https://geo.dailymotion.com/player/x1h6z6.html?video="+value
                ]
                for test_url in test_urls:
                    response=get(test_url,{"Accept":"text/html"})
                    probes.append({"field":field,"value":value,"url":test_url,
                                   "status":response["status"],"final_url":response["url"],
                                   "bytes":len(response["body"]),"error":response["error"]})
        results["dailymotion_embed_probes"]=probes
        # Match CloudStream's built-in Dailymotion extractor exactly: it requests
        # /player/metadata/video/{id}, then emits auto HLS and subtitle tracks.
        metadata_probes=[]
        for source in sources:
            if source.get("platform")!="dailymotion": continue
            for field in ("videoId","privateId"):
                value=source.get(field)
                if not value: continue
                response=get("https://www.dailymotion.com/player/metadata/video/"+value,
                             {"Accept":"application/json"})
                item={"field":field,"id":value,"status":response["status"],"error":response["error"]}
                try:
                    meta=json.loads(response["body"])
                    qualities=meta.get("qualities",{})
                    auto=qualities.get("auto",[]) if isinstance(qualities,dict) else []
                    item["auto_streams"]=[{"type":q.get("type"),"url":q.get("url")} for q in auto if isinstance(q,dict)]
                    subs=meta.get("subtitles",{}).get("data",{})
                    item["subtitle_tracks"]=[
                        {"label":v.get("label"),"urls":v.get("urls",[])}
                        for v in subs.values() if isinstance(v,dict)
                    ] if isinstance(subs,dict) else []
                except Exception as e:
                    item["json_error"]=str(e)
                    item["body_prefix"]=response["body"][:1200]
                metadata_probes.append(item)
        results["dailymotion_metadata_probes"]=metadata_probes
        for item in results["dailymotion_embed_probes"]:
            if item["status"] == 200 and item["url"].startswith("https://www.dailymotion.com/video/"):
                response=get(item["url"],{"Accept":"text/html"})
                title=re.search(r"<title[^>]*>(.*?)</title>",response["body"],re.I|re.S)
                item["page_title"]=unescape(title.group(1)).strip() if title else ""

    except Exception as e:
        results["dailymotion_embed_probe_error"]=str(e)
    with open("animecube-diagnostic/report.json","w",encoding="utf-8") as f: json.dump(results,f,indent=2)
    print(json.dumps(results,indent=2))
    statuses=[v.get("status",0) for k,v in results.items() if isinstance(v,dict) and "status" in v]
    if not statuses or all(s==0 for s in statuses): return 1
    return 0

if __name__=="__main__":
    sys.exit(main())
