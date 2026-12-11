package com.crazyslasher.ongoingdonghua
import android.util.Base64
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.network.WebViewResolver
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Element
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder
class OngoingDonghuaProvider : MainAPI() {
 override var mainUrl="https://ongoingdonghua.odoo.com"
 override var name="OngoingDonghua"
 override var lang="en"
 override val hasMainPage=true
 override val hasQuickSearch=true
 override val supportedTypes=setOf(TvType.Anime,TvType.OVA,TvType.Movie)
 override val mainPage=mainPageOf(
        "" to "Home",
        "ongoing" to "Ongoing",
        "movies-ovas" to "Movies & OVAs",
        "donghua-list" to "Full Catalogue (A–Z)"
 )
 private fun abs(raw:String,base:String=mainUrl):String? {
  val v=raw.trim().replace("&amp;","&")
  if(v.isBlank()||v.startsWith("#")||v.startsWith("javascript:",true)||v.startsWith("data:",true)) return null
  return runCatching { URI(base).resolve(v).toString() }.getOrNull()?.takeIf { it.startsWith("http") }
 }
 private fun isContentPageUrl(raw:String):Boolean {
  val uri=runCatching { URI(raw) }.getOrNull()?:return false
  val ownHost=runCatching { URI(mainUrl).host.orEmpty() }.getOrDefault("")
  if(!uri.scheme.equals("https",true)&&!uri.scheme.equals("http",true)) return false
  if(!uri.host.equals(ownHost,true)) return false
  val path=uri.path.orEmpty().lowercase().trimEnd('/')
  if(path.isBlank()||path=="/") return false
  if(path.startsWith("/blog/")||path.startsWith("/web/")||path.startsWith("/my/")||
   path.startsWith("/profile/")||path.startsWith("/author/")||path.startsWith("/forum/")||
   path.startsWith("/shop/")||path.startsWith("/tag/")||path.startsWith("/category/")) return false
  if(path in setOf("/ongoing","/movies-ovas","/donghua-list","/contactus","/about-us","/privacy-policy","/terms-and-conditions","/login","/signup","/search")) return false
  // OngoingDonghua's series and episode pages are single-slug Odoo routes.
  // Reject nested account, blog, comment, and utility paths rather than
  // turning profile avatars or community posts into catalogue entries.
  return path.count { it=='/' }==1
 }
 private fun title(e:Element):String = e.selectFirst(".tt,.entry-title,.post-title,h2,h3")?.text()?.trim()?.takeIf { it.isNotBlank() }
  ?: e.selectFirst("img")?.let { it.attr("alt").ifBlank { it.attr("title") } }?.takeIf { it.isNotBlank() }
  ?: e.selectFirst("a[title]")?.attr("title")?.takeIf { it.isNotBlank() } ?: e.selectFirst("a")?.text()?.trim().orEmpty()
 private fun poster(e:Element,b:String):String? {
  val i=e.selectFirst("img")?:return null
  return abs(listOf("data-src","data-lazy-src","data-original","src").map { i.attr(it) }.firstOrNull { it.isNotBlank() }.orEmpty(),b)
 }
 private fun cards(html:String,page:String):List<SearchResponse>{
  val d=org.jsoup.Jsoup.parse(html,page); val out=linkedMapOf<String,SearchResponse>()
  for(e in d.select("article.bs,article,.item,.swiper-slide,.anime-card,.series-item,.post,.listupd > div")){
   val a=e.selectFirst("a[href]")?:continue; val u=abs(a.attr("href"),page)?:continue
   if(!isContentPageUrl(u)) continue
   val t=title(e).ifBlank { a.text().trim() }; if(t.isBlank()||t.length>180) continue
   out.putIfAbsent(u,newAnimeSearchResponse(t,u){ posterUrl=poster(e,page); addDubStatus(dubExist=false,subExist=true) })
  }
  if(out.isEmpty()) for(a in d.select("a[href]")){
   val u=abs(a.attr("href"),page)?:continue; val t=a.text().trim().ifBlank { a.attr("title") }
   if(t.length in 2..150 && isContentPageUrl(u))
    out.putIfAbsent(u,newAnimeSearchResponse(t,u){addDubStatus(dubExist=false,subExist=true)})
  }
  return out.values.toList()
 }
 override suspend fun getMainPage(page:Int,request:MainPageRequest):HomePageResponse{
  val p=request.data.trim('/'); val u=when {page<=1&&p.isBlank()->"$mainUrl/";page<=1->"$mainUrl/$p";p.isBlank()->"$mainUrl/page/$page/";else->"$mainUrl/$p/page/$page/"}
  val d=app.get(u,referer=mainUrl).document; val items=cards(d.toString(),u)
  return newHomePageResponse(request.name,items,d.selectFirst("a.next,a[rel=next],.pagination a")!=null||items.size>=12)
 }
 override suspend fun search(query:String):List<SearchResponse>{
  if(query.isBlank())return emptyList(); val q=URLEncoder.encode(query.trim(),"UTF-8")
  for(u in listOf("$mainUrl/?s=$q","$mainUrl/search?q=$q","$mainUrl/?search=$q")){
   val r=runCatching { cards(app.get(u,referer=mainUrl).text,u) }.getOrDefault(emptyList())
   if(r.isNotEmpty())return r.distinctBy { it.url }
  }; return emptyList()
 }
 override suspend fun quickSearch(query:String)=search(query)
 override suspend fun load(url:String):LoadResponse?{
  val u=abs(url)?:return null; val d=app.get(u,referer=mainUrl).document
  val t=d.selectFirst("h1.entry-title,h1.post-title,h1")?.text()?.trim()?.takeIf { it.isNotBlank() }
   ?:d.selectFirst("meta[property=og:title]")?.attr("content")?.trim()?.takeIf { it.isNotBlank() }?:return null
  val p=abs(d.selectFirst("meta[property=og:image]")?.attr("content").orEmpty(),u)
  val plot=d.selectFirst("meta[property=og:description]")?.attr("content")?:d.selectFirst(".entry-content,.description,.desc,.synopsis")?.text()
  val nodes=d.select(".eplister li,.episodelist li,.episodes-list li,.episode-list a,.episodes a,.list-episode a,.ep-list a,.listupd article.bs,a[href*='/watch/'],a[href*='-episode-'],a[href*='/episode-']")
  val eps=nodes.mapNotNull { n ->
   val a=if(n.tagName()=="a")n else n.selectFirst("a[href]")?:return@mapNotNull null
   val href=abs(a.attr("href"),u)?:return@mapNotNull null
   if(href==u||href.contains("/genre")||href.contains("/page/"))return@mapNotNull null
   val nm=n.selectFirst(".epl-title,.ep-title,.title,h3,h4")?.text()?.trim()?.takeIf { it.isNotBlank() }?:a.attr("title").ifBlank { a.text() }.trim()
   val num=Regex("""(?i)(?:episode|ep\.?|e)\s*0*(\d+(?:\.\d+)?)""").find(nm+" "+href)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
   newEpisode(href){name=nm.ifBlank { "Episode" };episode=num?.toInt();posterUrl=p}
  }.distinctBy { it.data }
  if(eps.isNotEmpty())return newTvSeriesLoadResponse(t,u,TvType.Anime,eps.sortedByDescending { it.episode?:0 }){posterUrl=p;this.plot=plot}
  return newMovieLoadResponse(t,u,TvType.Movie,u){posterUrl=p;this.plot=plot}
 }
 private fun decodeEmbedUrl(raw:String,base:String):String? {
  val resolved=abs(raw,base)?:return null
  if(!resolved.contains("/stream/embed/")) return resolved
  val token=resolved.substringAfter("/stream/embed/").substringBefore("?").trimEnd('/')
  if(token.isBlank()) return null
  return runCatching {
   val normalized=token.replace('-','+').replace('_','/')
   val padded=normalized+"=".repeat((4-normalized.length%4)%4)
   val decoded=String(Base64.decode(padded,Base64.DEFAULT),Charsets.UTF_8)
   val target=JSONObject(decoded).optString("u")
   abs(target,resolved)
  }.getOrNull()
 }
 private suspend fun loadRumbleLinks(candidate:String,callback:(ExtractorLink)->Unit):Boolean {
  val embedId=Regex("""rumble\.com/embed/(v[a-z0-9]+)""",RegexOption.IGNORE_CASE)
   .find(candidate)?.groupValues?.getOrNull(1)?:return false
  val endpoint="https://rumble.com/embedJS/u3/?request=video&ver=2&v="+URLEncoder.encode(embedId,"UTF-8")
  val response=runCatching { app.get(endpoint,referer="https://rumble.com/").text.trim() }
   .getOrNull()?.takeIf { it.isNotBlank() && it!="false" && !it.startsWith("<") }?:return false
  val root=runCatching { JSONObject(response) }.getOrNull()?:return false
  val streams=linkedMapOf<String,String>()
  val variants=root.optJSONObject("ua")?.optJSONObject("hls")
  if(variants!=null) {
   val keys=variants.keys()
   while(keys.hasNext()) {
    val key=keys.next()
    val stream=variants.optJSONObject(key)?.optString("url").orEmpty()
    if(stream.startsWith("https://")||stream.startsWith("http://")) streams.putIfAbsent(key.ifBlank { "Rumble" },stream)
   }
  }
  val fallback=root.optJSONObject("u")?.optJSONObject("hls")?.optString("url").orEmpty()
  if(fallback.startsWith("https://")||fallback.startsWith("http://")) streams.putIfAbsent("Rumble",fallback)
  var emitted=false
  for((label,stream) in streams) {
   callback(newExtractorLink(name,"Rumble $label",stream) {
    type=ExtractorLinkType.M3U8
    referer="https://rumble.com/"
    quality=Qualities.Unknown.value
   })
   emitted=true
  }
  return emitted
 }
 override suspend fun loadLinks(data:String,isCasting:Boolean,subtitleCallback:(SubtitleFile)->Unit,callback:(ExtractorLink)->Unit):Boolean {
  val start = abs(data) ?: return false
  val pages = listOf(start)
  val playerHosts = listOf("dailymotion.com","dai.ly","rumble.com","ok.ru","odnoklassniki.ru")
  fun isPlayer(raw:String):Boolean {
   val host = runCatching { URI(raw).host.orEmpty().lowercase() }.getOrDefault("")
   return raw.contains(".m3u8",true) || raw.contains(".mp4",true) || playerHosts.any { host.contains(it) || raw.contains(it,true) }
  }
  fun urlsFrom(raw:String,base:String):Set<String> {
   val out = linkedSetOf<String>()
   val decoded = runCatching { String(Base64.decode(raw,Base64.DEFAULT),Charsets.UTF_8) }.getOrNull().orEmpty()
   fun add(value:String) {
    val candidate = abs(value.trim().trimEnd(')',',',';','\\'),base) ?: return
    val host = runCatching { URI(candidate).host.orEmpty().lowercase() }.getOrDefault("")
    val ownHost = runCatching { URI(mainUrl).host.orEmpty().lowercase() }.getOrDefault("")
    val ignored = listOf("doubleclick","googlesyndication","google-analytics","facebook.com","instagram.com","telegram.me","t.me","youtube.com","youtu.be","twitter.com","x.com")
    val staticFile = Regex("""(?i)\.(jpg|jpeg|png|gif|webp|svg|css|js|woff2?|ttf)(?:$|[?#])""").containsMatchIn(candidate)
    if (host.isNotBlank() && host != ownHost && ignored.none { host == it || host.endsWith(".$it") } && !staticFile) out.add(candidate)
   }
   for (value in listOf(raw,decoded).filter { it.isNotBlank() }) {
    val cleaned = value.trim().replace("\\/","/").replace("&amp;","&").replace("&#038;","&")
    val parsed = org.jsoup.Jsoup.parse(cleaned,base)
    parsed.select("iframe,video,source,embed,object,meta[itemprop=embedUrl],a[href]").forEach { el ->
     for (key in listOf("src","data-src","data-lazy-src","data-url","data-embed","data","content","value","href")) {
      val attr = el.attr(key)
      if (attr.isNotBlank()) add(attr)
     }
    }
    Regex("""(?i)(?:https?:)?//[^\s"'<>\\]+""").findAll(cleaned).forEach { add(it.value) }
    Regex("""(?i)(?:src|href|url|file|embed|player|link)\s*[:=]\s*['"]([^'"]+)['"]""").findAll(cleaned).forEach { add(it.groupValues[1]) }
   }
   return out
  }
  suspend fun scanPage(page:String):Set<String> {
   val out = linkedSetOf<String>()
   val doc = runCatching { app.get(page,referer=if(page==start) mainUrl else start).document }.getOrNull() ?: return out
   doc.select("iframe,video,source,embed,object,track,select option,button,[data-em],[data-embed],[data-url],[data-link],[data-server],[data-player],[data-src],[data-href],[data-video],[data-video-id],[data-id],[onclick],a[href]").forEach { el ->
    val attrs = listOf("src","data-src","data-lazy-src","data-url","data-embed","data-em","data-link","data-href","data-iframe","data-video","data-video-id","data-id","data-server","data-embed-url","data-player","data-host","value","href","onclick","content")
    for (key in attrs) {
     val raw = el.attr(key).trim()
     if (raw.isNotBlank()) out.addAll(urlsFrom(raw,page))
    }
    // Odoo pages often expose a player as an ordinary outbound link rather than
    // an iframe. Try external links from the page content with CloudStream's
    // registered extractors; unsupported hosts simply return no link.
    if (el.tagName() == "iframe" || el.tagName() == "embed" || el.tagName() == "object") {
     val raw = listOf("src","data-src","data-url","data-embed","data").firstNotNullOfOrNull {
      el.attr(it).trim().takeIf(String::isNotBlank)
     }
     val candidate = raw?.let { abs(it,page) }
     if (candidate != null) {
      val host = runCatching { URI(candidate).host.orEmpty().lowercase() }.getOrDefault("")
      if (host.isNotBlank() && host != URI(mainUrl).host.lowercase() &&
       !host.contains("doubleclick") && !host.contains("googlesyndication")) out.add(candidate)
     }
    }
    val href = el.attr("href").trim()
    if (href.isNotBlank()) {
     val resolved = abs(href,page)
     if (resolved != null && isPlayer(resolved)) out.add(resolved)
     else if (resolved != null && el.tagName() == "a") {
      val host = runCatching { URI(resolved).host.orEmpty().lowercase() }.getOrDefault("")
      val ignored = listOf("ongoingdonghua.odoo.com","t.me","telegram.me","facebook.com",
       "instagram.com","youtube.com","youtu.be","twitter.com","x.com")
      if (host.isNotBlank() && ignored.none { host == it || host.endsWith(".$it") }) out.add(resolved)
     }
    }
   }
   doc.select("script").forEach { script ->
    val body = script.data().ifBlank { script.html() }.replace("\\/","/").replace("&amp;","&")
    out.addAll(urlsFrom(body,page))
   }
   return out
  }
  // OngoingDonghua's visible server buttons may point to a JSON config
  // endpoint rather than exposing the embed URL in the page markup. Follow the
  // same proven data-player-config-url flow used by our working DonghuaNation
  // provider; let CloudStream's native extractors resolve the returned host.
  val configuredPlayers = linkedSetOf<String>()
  val playerButtons = runCatching {
   app.get(start,referer=mainUrl).document.select(
    "button[data-player-config-url],a[data-player-config-url]"
   ).filter { it.text().trim().isNotBlank() }
  }.getOrDefault(emptyList())
  var found = false
  for(button in playerButtons) {
   val configUrl=abs(button.attr("data-player-config-url"),start)?:continue
   val serverName=button.text().trim().ifBlank { "Server" }
   val configText=runCatching {
    app.get(configUrl,headers=mapOf("Accept" to "application/json"),referer=start).text
   }.getOrNull()?:continue
   val config=runCatching { JSONObject(configText) }.getOrNull()?:continue
   if(!config.optBoolean("ok",true)) continue
   val provider=config.optString("provider").lowercase()
   val rawEmbed=config.optString("embed_url").trim()
   val embed=if(rawEmbed.isNotBlank()) decodeEmbedUrl(rawEmbed,configUrl)
    else if(provider=="dailymotion" && config.optString("video_id").isNotBlank())
     "https://www.dailymotion.com/video/"+config.optString("video_id").trim()
    else null
   if(embed.isNullOrBlank() || !configuredPlayers.add(embed)) continue
   val loaded=runCatching {
    loadExtractor(embed,referer=start,subtitleCallback,callback)
   }.getOrDefault(false)
   if(loaded) {
    found=true
   } else if(embed.contains("rumble.com/embed/",true) && loadRumbleLinks(embed,callback)) {
    found=true
   }
  }
  val candidates = linkedSetOf<String>()
  val candidateReferers = linkedMapOf<String,String>()
  for (page in pages) {
   val pageCandidates = scanPage(page)
   for (candidate in pageCandidates) {
    candidates.add(candidate)
    candidateReferers.putIfAbsent(candidate,page)
   }
  }
  for (embed in candidates.filter(::isPlayer)) {
   try {
    val lower = embed.lowercase()
    // Route every discovered player URL through CloudStream's registered
    // extractor pipeline first. This lets CloudStream identify the host,
    // resolve its mirrors, subtitles and stream variants using native logic.
    val playerReferer = candidateReferers[embed] ?: start
    val extracted = !lower.contains("youtube.com") &&
     loadExtractor(embed,referer=playerReferer,subtitleCallback,callback)
    if (extracted) {
     found = true
    } else {
     // Rumble is a known CloudStream extractor gap in our working providers.
     // If native extraction cannot resolve its embed, use Rumble's own
     // embedJS metadata endpoint to expose HLS variants with the correct referer.
     val rumbleLoaded = lower.contains("rumble.com/embed/") && loadRumbleLinks(embed,callback)
     if (rumbleLoaded) {
      found = true
     } else {
      // Only true media-file URLs bypass host extraction as a last-resort fallback.
      val directType = when {
       Regex("""\.m3u8(?:$|[?#])""").containsMatchIn(lower) -> ExtractorLinkType.M3U8
       Regex("""\.(?:mp4|mkv|webm)(?:$|[?#])""").containsMatchIn(lower) -> ExtractorLinkType.VIDEO
       else -> null
      }
      if (directType != null) {
       callback(newExtractorLink(name,name,embed,directType) { referer = candidateReferers[embed] ?: start })
       found = true
      }
     }
    }
   } catch (_:Exception) { }
  }
  // Odoo creates the real player URLs only after JavaScript handles a
  // server-button click. Static HTTP parsing cannot see those requests.
  // Execute the page in CloudStream's WebViewResolver, observe the resulting
  // player requests, and delegate the discovered URLs to native extractors.
  if (!found) {
   val buttonDoc = runCatching { app.get(start,referer=mainUrl).document }.getOrNull()
   val playerLabels = buttonDoc?.select("button,a,[role=button]")?.mapNotNull { el ->
    val label = el.text().trim().replace(Regex("""\s+""")," ")
    if (label.isNotBlank() && label.length <= 48 &&
     Regex("""(?i)(dailymotion|rumble|ok\.?ru|odysee|server)""").containsMatchIn(label)) label
    else null
   }?.distinct().orEmpty()
   for ((index, serverName) in playerLabels.withIndex()) {
    val clickScript = """
      (function() {
        if (window.__csOngoingDonghuaClick === $index) return;
        window.__csOngoingDonghuaClick = $index;
        setTimeout(function() {
          var buttons = Array.from(document.querySelectorAll('button,a,[role="button"]'))
            .filter(function(el) {
              return /dailymotion|rumble|ok\.?ru|odysee|server/i.test((el.innerText || el.textContent || '').trim());
            });
          if (buttons[$index]) buttons[$index].click();
        }, 1200);
      })();
    """.trimIndent()
    val resolver = WebViewResolver(
     interceptUrl = Regex("""(?i)\.(m3u8|mp4)(?:[?#]|$)"""),
     additionalUrls = listOf(Regex("""(?i)(dailymotion\.com|dai\.ly|rumble\.com|ok\.ru|odnoklassniki\.ru|odysee\.com)""")),
     useOkhttp = false,
     script = clickScript,
     timeout = 12_000L
    )
    val observed = runCatching {
     resolver.resolveUsingWebView(start,referer=mainUrl)
    }.getOrNull() ?: continue
    val playerUrls = linkedSetOf<String>()
    observed.second.forEach { request ->
     val candidate = request.url.toString()
     if (isPlayer(candidate)) playerUrls.add(candidate)
    }
    for (playerUrl in playerUrls) {
     val loaded = runCatching {
      loadExtractor(playerUrl,referer=start,subtitleCallback,callback)
     }.getOrDefault(false)
     if (loaded) found = true
     else if (playerUrl.contains("rumble.com/embed/",true) && loadRumbleLinks(playerUrl,callback)) found = true
    }
    val mediaRequest = observed.first
    if (mediaRequest != null) {
     val mediaUrl = mediaRequest.url.toString()
     val mediaType = when {
      Regex("""(?i)\.m3u8(?:[?#]|$)""").containsMatchIn(mediaUrl) -> ExtractorLinkType.M3U8
      Regex("""(?i)\.mp4(?:[?#]|$)""").containsMatchIn(mediaUrl) -> ExtractorLinkType.VIDEO
      else -> null
     }
     if (mediaType != null) {
      callback(newExtractorLink(name,"$serverName direct",mediaUrl,mediaType) {
       referer = mediaRequest.header("Referer") ?: start
      })
      found = true
     }
    }
   }
  }
  return found
}
}
