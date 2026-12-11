package com.crazyslasher.chineseanimetv
import android.util.Base64
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Element
import java.net.URI
import java.net.URLEncoder
class ChineseAnimeTVProvider : MainAPI() {
 private fun Element.isCommunityElement():Boolean = closest(
  "#comments,.comments-area,.commentlist,.comment-list,.comment,.comment-body,.comment-author,.avatar,.profile,.user-profile,.user-avatar,.author-avatar,.sidebar,.widget_recent_comments,nav,footer"
 ) != null

 override var mainUrl="https://chineseanimetv.com"
 override var name="ChineseAnimeTV"
 override var lang="en"
 override val hasMainPage=true
 override val hasQuickSearch=true
 override val supportedTypes=setOf(TvType.Anime,TvType.OVA,TvType.Movie)
 override val mainPage=mainPageOf(
        "" to "Latest Episodes",
        "donghua" to "All Donghua"
 )
 private fun abs(raw:String,base:String=mainUrl):String? {
  val v=raw.trim().replace("&amp;","&")
  if(v.isBlank()||v.startsWith("#")||v.startsWith("javascript:",true)||v.startsWith("data:",true)) return null
  return runCatching { URI(base).resolve(v).toString() }.getOrNull()?.takeIf { it.startsWith("http") }
 }
 private fun title(e:Element):String = e.selectFirst(".tt,.entry-title,.post-title,h2,h3")?.text()?.trim()?.takeIf { it.isNotBlank() }
  ?: e.selectFirst("img")?.let { it.attr("alt").ifBlank { it.attr("title") } }?.takeIf { it.isNotBlank() }
  ?: e.selectFirst("a[title]")?.attr("title")?.takeIf { it.isNotBlank() } ?: e.selectFirst("a")?.text()?.trim().orEmpty()
 private fun poster(e:Element,b:String):String? {
  val i=e.select("img").firstOrNull { !it.isCommunityElement() }?:return null
  return abs(listOf("data-src","data-lazy-src","data-original","src").map { i.attr(it) }.firstOrNull { it.isNotBlank() }.orEmpty(),b)
 }
 private fun cards(html:String,page:String):List<SearchResponse>{
  val d=org.jsoup.Jsoup.parse(html,page); val out=linkedMapOf<String,SearchResponse>()
  // Restrict results to known catalogue-card containers; never fall back to every
  // page anchor, which includes comment authors, avatars, and sidebar widgets.
  val selectors=listOf(".listupd > article",".listupd article.bs",".listupd .bs",".listupd .bsx",".anime-card",".series-item")
  val cards=selectors.firstNotNullOfOrNull { selector -> d.select(selector).takeIf { it.isNotEmpty() } } ?: emptyList()
  for(e in cards){
    if(e.isCommunityElement()) continue
   val a=e.selectFirst("a.tip[href],a.bsx[href],a[href]")?:continue
   val u=abs(a.attr("href"),page)?:continue
   if(u==mainUrl||u.contains("/genre")||u.contains("/page/")||u.contains("/tag/")||u.contains("/author/")||u.contains("/category/")) continue
   val t=title(e).ifBlank { a.attr("title").ifBlank { a.text().trim() } }
   if(t.isBlank()||t.length>180) continue
   out.putIfAbsent(u,newAnimeSearchResponse(t,u){ posterUrl=poster(e,page); addDubStatus(dubExist=false,subExist=true) })
  }
  return out.values.toList()
 }
 private fun catalogueSearch(html:String,page:String,query:String):List<SearchResponse>{
  val d=org.jsoup.Jsoup.parse(html,page); val out=linkedMapOf<String,SearchResponse>()
  val terms=query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotBlank() }
  // Current ChineseAnimeTV exposes its catalogue at /anime-list and series
  // pages under /anime/<slug>. This fallback avoids relying on old card markup.
  for(a in d.select("a[href]")){
   if(a.isCommunityElement()) continue
   val u=abs(a.attr("href"),page)?:continue
   val path=runCatching { URI(u).path.orEmpty().trimEnd('/') }.getOrDefault("")
   if(!path.startsWith("/anime/")||path=="/anime"||path=="/anime-list") continue
   val t=a.text().trim().ifBlank { a.attr("title").ifBlank { a.attr("aria-label") } }
   if(t.isBlank()||t.length>180||terms.isNotEmpty()&&!terms.all { t.lowercase().contains(it) }) continue
   val card=a.parent()?:a
   out.putIfAbsent(u,newAnimeSearchResponse(t,u){ posterUrl=poster(card,page); addDubStatus(dubExist=false,subExist=true) })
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
  }
  // The current site publishes its full catalogue at /anime-list. Use it as
  // a safe fallback when the site's newer search markup is not recognized.
  val catalogue=runCatching { app.get("$mainUrl/anime-list",referer=mainUrl).text }.getOrDefault("")
  return catalogueSearch(catalogue,"$mainUrl/anime-list",query).distinctBy { it.url }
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
    if(n.isCommunityElement()) return@mapNotNull null
   val a=if(n.tagName()=="a")n else n.selectFirst("a[href]")?:return@mapNotNull null
   if(a.isCommunityElement()) return@mapNotNull null
    val href=abs(a.attr("href"),u)?:return@mapNotNull null
   if(href==u||href.contains("/genre")||href.contains("/page/"))return@mapNotNull null
   val nm=n.selectFirst(".epl-title,.ep-title,.title,h3,h4")?.text()?.trim()?.takeIf { it.isNotBlank() }?:a.attr("title").ifBlank { a.text() }.trim()
   val num=Regex("""(?i)(?:episode|ep\.?|e)\s*0*(\d+(?:\.\d+)?)""").find(nm+" "+href)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
   newEpisode(href){name=nm.ifBlank { "Episode" };episode=num?.toInt();posterUrl=p}
  }.distinctBy { it.data }
  if(eps.isNotEmpty())return newTvSeriesLoadResponse(t,u,TvType.Anime,eps.sortedByDescending { it.episode?:0 }){posterUrl=p;this.plot=plot}
  return newMovieLoadResponse(t,u,TvType.Movie,u){posterUrl=p;this.plot=plot}
 }
 private fun findUrls(v:String,b:String):Set<String>{
  val o=linkedSetOf<String>();abs(v,b)?.let(o::add)
  val dec=runCatching { String(Base64.decode(v,Base64.DEFAULT)) }.getOrDefault("")
  Regex("""(?:https?:)?//[^\s"'<>]+""").findAll(dec).forEach { abs(it.value,b)?.let(o::add) }
  Regex("""https?://[^\s"'<>]+""").findAll(v).forEach { abs(it.value,b)?.let(o::add) };return o
 }
 private fun isExternalPlayerUrl(raw:String):Boolean {
  val host=runCatching { URI(raw).host.orEmpty().lowercase() }.getOrDefault("")
  val own=runCatching { URI(mainUrl).host.orEmpty().lowercase() }.getOrDefault("")
  return host.isNotBlank() && host!=own && listOf("doubleclick","googlesyndication","google-analytics","facebook","instagram","twitter","disqus","gravatar","adservice","adsystem").none { host.contains(it) }
 }
 override suspend fun loadLinks(data:String,isCasting:Boolean,subtitleCallback:(SubtitleFile)->Unit,callback:(ExtractorLink)->Unit):Boolean {
  val start = abs(data) ?: return false
  val pages = linkedSetOf(start)
  val playerHosts = listOf("dailymotion.com","dai.ly","rumble.com","ok.ru","odnoklassniki","filemoon","hlswish","streamwish","streamplay","gdriveplayer","drive.google","vidhide","mp4upload","dood","doodstream","streamtape","mixdrop","vidmoly","filelions","streamsb","streamhub","voe.sx","googlevideo","mega.nz","mega.co.nz","vidplay","mycloud","vidguard","streamruby","uqload","streamup","streamvid","upstream")
  fun isPlayer(raw:String):Boolean {
   val host = runCatching { URI(raw).host.orEmpty().lowercase() }.getOrDefault("")
   return raw.contains(".m3u8",true) || raw.contains(".mp4",true) || playerHosts.any { host.contains(it) || raw.contains(it,true) }
  }
  fun urlsFrom(raw:String,base:String):Set<String> {
   val out = linkedSetOf<String>()
   val decoded = runCatching { String(Base64.decode(raw,Base64.DEFAULT),Charsets.UTF_8) }.getOrNull().orEmpty()
   for (value in listOf(raw,decoded).filter { it.isNotBlank() }) {
    val cleaned = value.trim().replace("\\/","/").replace("&amp;","&")
    val direct = abs(cleaned,base)
    if (direct != null && isPlayer(direct)) out.add(direct.trimEnd(')',',',';'))
    val parsed = org.jsoup.Jsoup.parse(cleaned,base)
    parsed.select("iframe,video,source,embed,object,meta[itemprop=embedUrl]").forEach { el ->
     for (key in listOf("src","data-src","data-lazy-src","data-url","data-embed","data","content","value")) {
      val candidate = abs(el.attr(key),base)
      if (candidate != null && isPlayer(candidate)) out.add(candidate.trimEnd(')',',',';'))
     }
    }
    Regex("""(?i)(?:https?:)?//[^\s"'<>\\]+""").findAll(cleaned).forEach { match ->
     val candidate = abs(match.value.trimEnd(')',',',';','\\'),base)
     if (candidate != null && isPlayer(candidate)) out.add(candidate)
    }
   }
   return out
  }
  suspend fun scanPage(page:String):Set<String> {
   val out = linkedSetOf<String>()
   val doc = runCatching { app.get(page,referer=if(page==start) mainUrl else start).document }.getOrNull() ?: return out
   doc.select("iframe,video,source,embed,object,track,select option,[data-em],[data-embed],[data-url],[data-link],[data-server],[data-player],[onclick],a[href]").forEach { el ->
    if(el.isCommunityElement()) return@forEach
    val attrs = listOf("src","data-src","data-lazy-src","data-url","data-embed","data-em","data-link","data-iframe","data-video","data-server","data-embed-url","data-player","data-host","value","href","onclick","content")
    val playerContext = el.parents().any { parent ->
     parent.id().lowercase() in setOf("player","embed","embed_holder","pembed") ||
      parent.classNames().any { it.lowercase() in setOf("player","player-embed","video-player","server","servers","mirror","player-list","mobius","embed") }
    }
    for (key in attrs) {
     val raw = el.attr(key).trim()
     if (raw.isNotBlank()) {
      out.addAll(urlsFrom(raw,page))
      val isFrame = el.tagName() in setOf("iframe","video","source","embed","object")
      val isServerChoice = el.tagName()=="option" || (el.tagName()=="a" && playerContext)
      if (playerContext && (isFrame || isServerChoice)) {
       findUrls(raw,page).filter { isExternalPlayerUrl(it) }.forEach(out::add)
      }
     }
    }
    val href = el.attr("href").trim()
    if (href.isNotBlank()) {
     val resolved = abs(href,page)
     if (resolved != null && isPlayer(resolved)) out.add(resolved)
    }
   }
   doc.select("script").forEach { script ->
    val body = script.data().ifBlank { script.html() }.replace("\\/","/").replace("&amp;","&")
    out.addAll(urlsFrom(body,page))
   }
   return out
  }
  val firstDoc = runCatching { app.get(start,referer=mainUrl).document }.getOrNull() ?: return false
  firstDoc.select("a[href]").forEach { a ->
    if(a.isCommunityElement()) return@forEach
   val href = abs(a.attr("href"),start) ?: return@forEach
   if (href == start || !href.startsWith(mainUrl,true)) return@forEach
   val label = (a.text()+" "+a.attr("title")).trim()
   val episodeLink = href.contains("/watch/",true) ||
    Regex("(?i)(episode|ep)[^0-9]*\\d+").containsMatchIn(label+" "+href) ||
    Regex("/20\\d{2}/\\d{1,2}/\\d{1,2}/").containsMatchIn(href) ||
    label.matches(Regex("\\d{1,4}"))
   if (episodeLink) pages.add(href)
  }
  val candidates = linkedSetOf<String>()
  for (page in pages.take(4)) candidates.addAll(scanPage(page))
  var found = false
  for (embed in candidates) {
   try {
    val lower = embed.lowercase()
    val directType = when {
     Regex("""\.m3u8(?:$|[?#])""").containsMatchIn(lower) -> ExtractorLinkType.M3U8
     Regex("""\.(?:mp4|mkv|webm)(?:$|[?#])""").containsMatchIn(lower) -> ExtractorLinkType.VIDEO
     else -> null
    }
    if (directType != null) {
     callback(newExtractorLink(name,name,embed,directType) { referer = start })
     found = true
    } else if (!lower.contains("youtube.com") && loadExtractor(embed,referer=start,subtitleCallback,callback)) {
     found = true
    }
   } catch (_:Exception) { }
  }
  return found
}
}
