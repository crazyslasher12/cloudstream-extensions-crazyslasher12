package com.crazyslasher.donghuaworld
import android.util.Base64
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Element
import java.net.URI
import java.net.URLEncoder
class DonghuaWorldProvider : MainAPI() {
 private fun Element.isCommunityElement():Boolean = closest(
  "#comments,.comments-area,.commentlist,.comment-list,.comment,.comment-body,.comment-author,.avatar,.profile,.user-profile,.user-avatar,.author-avatar,img.avatar,img[class*='avatar'],img[id*='avatar'],img[class*='profile'],img[class*='author'],img[class*='user'],img[src*='gravatar'],img[data-src*='gravatar'],img[src*='avatar'],img[data-src*='avatar'],.sidebar,.widget_recent_comments,nav,footer"
 ) != null

    private fun Element.isPlayerNoise(): Boolean = closest(
        "#comments,.comments-area,.commentlist,.comment-list,.comment,.comment-body,.comment-author,.comment-meta,.comment-content,.comment-form,.wpdiscuz,#wpdcom,.disqus,.avatar,.profile,.user-profile,.user-avatar,.author-avatar,img.avatar,img[class*='avatar'],img[id*='avatar'],img[class*='profile'],img[class*='author'],img[class*='user'],img[src*='gravatar'],img[data-src*='gravatar'],img[src*='avatar'],img[data-src*='avatar'],.sidebar,.widget_recent_comments,footer"
    ) != null

 override var mainUrl="https://donghuaworld.live"
 override var name="DonghuaWorld"
 override var lang="en"
 override val hasMainPage=true
 override val hasQuickSearch=true
 override var sequentialMainPage = true
 override var sequentialMainPageDelay = 250L
 override var sequentialMainPageScrollDelay = 200L
 override val supportedTypes=setOf(TvType.Anime,TvType.OVA,TvType.Movie)
 override val mainPage=mainPageOf(
        "" to "Latest Release",
        "anime/?order=update" to "All Donghua",
        "anime/?order=popular" to "Popular"
 )
 private fun abs(raw:String,base:String=mainUrl):String? {
  val v=raw.trim().replace("&amp;","&")
  if(v.isBlank()||v.startsWith("#")||v.startsWith("javascript:",true)||v.startsWith("data:",true)) return null
  return runCatching { URI(base).resolve(v).toString() }.getOrNull()?.takeIf { it.startsWith("http") }
 }
 private fun cleanSeriesTitle(raw:String):String {
  val value=raw
   .replace(Regex("""(?i)^\s*(?:(?:anime|donghua)\s*)?(?:ep(?:isode)?\.?\s*#?\s*\d+)\s*[-|:]?\s*"""), "")
   .replace(Regex("""(?i)^\s*(?:\(\s*\d{3,4}p?\s*\)|4k)\s*"""), "")
   .replace(Regex("""(?i)^\s*(?:multi-)?sub(?:titles?)?\s*[-|:]?\s*"""), "")
   .trim()
  return value.replace(
   Regex("""(?i)\s*[-|:]?\s*(?:episode|ep\.?)\s*#?\s*\d+(?:\.\d+)?(?:\s*\(\s*(?:\d{3,4}p?|4k)\s*\))?(?:\s+multi-subtitles?)?\s*$"""),
   ""
  ).trim().ifBlank { raw.trim() }
 }
 private fun title(e:Element):String {
  val raw=e.selectFirst(".tt,.entry-title,.post-title,h2,h3")?.text()?.trim()?.takeIf { it.isNotBlank() }
   ?: e.selectFirst("img")?.let { it.attr("alt").ifBlank { it.attr("title") } }?.takeIf { it.isNotBlank() }
   ?: e.selectFirst("a[title]")?.attr("title")?.takeIf { it.isNotBlank() }
   ?: e.selectFirst("a")?.text()?.trim().orEmpty()
  return cleanSeriesTitle(raw)
 }
 private fun poster(e:Element,b:String):String? {
  val i=e.select("img").firstOrNull { !it.isCommunityElement() }?:return null
  return abs(listOf("data-src","data-lazy-src","data-original","src").map { i.attr(it) }.firstOrNull { it.isNotBlank() }.orEmpty(),b)
 }
 private fun cards(html:String,page:String):List<SearchResponse>{
  val d=org.jsoup.Jsoup.parse(html,page); val out=linkedMapOf<String,SearchResponse>()
  // Only inspect the site's actual catalogue cards. A page-wide anchor fallback
  // can turn comment authors, avatars, and sidebar links into fake anime results.
  val selectors=listOf(".listupd > article",".listupd article.bs",".listupd .bs",".listupd .bsx",".listupd .item",".anime-list article",".anime-card")
  val cards=selectors.firstNotNullOfOrNull { selector -> d.select(selector).takeIf { it.isNotEmpty() } } ?: d.select("a[href*='/series/'],a[href*='-episode-']").mapNotNull { it.parent() }
  for(e in cards){
    if(e.isCommunityElement()) continue
   val a=e.selectFirst("a.tip[href],a.bsx[href],a[href*='/series/'],a[href*='-episode-'],a[href]")?:continue
   if(a.isCommunityElement()) continue
    val u=abs(a.attr("href"),page)?:continue
   if(u==mainUrl||u.contains("/genre")||u.contains("/page/")||u.contains("/tag/")||u.contains("/author/")||u.contains("/category/")) continue
   if(!u.contains("/series/") && !Regex("""-episode-\d+/?$""").containsMatchIn(URI(u).path.orEmpty())) continue
   val t=title(e).ifBlank { a.attr("title").ifBlank { a.text().trim() } }
   if(t.isBlank()||t.length>180) continue
   out.putIfAbsent(u,newAnimeSearchResponse(t,u){ posterUrl=poster(e,page); addDubStatus(dubExist=false,subExist=true) })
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
  val rawTitle=d.selectFirst("h1.entry-title,h1.post-title,h1")?.text()?.trim()?.takeIf { it.isNotBlank() }
   ?:d.selectFirst("meta[property=og:title]")?.attr("content")?.trim()?.takeIf { it.isNotBlank() }?:return null
  // Some theme templates append the newest episode number to the series heading.
  // Keep that marker out of the anime title shown in CloudStream.
  val isCategoryPage=runCatching { URI(u).path.orEmpty().contains("/series/") }.getOrDefault(false)
  val seriesAnchor=if(isCategoryPage) null else {
   d.select("a[href*='/series/']").firstOrNull { a ->
    cleanSeriesTitle(a.text().trim()).equals(cleanSeriesTitle(rawTitle),true)
   } ?: d.select("a[href*='/series/']").firstOrNull()
  }
  val t=cleanSeriesTitle(seriesAnchor?.text()?.trim()?.takeIf { it.isNotBlank() } ?: rawTitle)
  val p=abs(d.selectFirst("meta[property=og:image]")?.attr("content").orEmpty(),u)
  val plot=d.selectFirst("meta[property=og:description]")?.attr("content")
   ?:d.selectFirst(".entry-content,.description,.desc,.synopsis")?.text()
  // Only episode-list entries and URLs with an explicit episode path are valid.
  // Never parse .listupd anime cards as episodes: they can contaminate or truncate
  // the actual episode list with unrelated catalogue titles.
  // DonghuaWorld.live stores the series archive under /series/<series>/.
  // Episode posts link back to that archive; its pagination is separate from the
  // post's short related-episode list. Follow every archive page so 52-episode
  // series do not silently stop at the first 50 or at one archive page.
  val currentPath=runCatching { URI(u).path.orEmpty() }.getOrDefault("")
  val categoryUrl=if(currentPath.contains("/series/")) u.trimEnd('/')
   else abs(seriesAnchor?.attr("href").orEmpty(),u)?.trimEnd('/') ?: u
  val archiveDoc=if(categoryUrl==u.trimEnd('/')) d
   else runCatching { app.get(categoryUrl,referer=u).document }.getOrNull() ?: d
  val archivePageCount=archiveDoc.select("a[href*='/page/']").mapNotNull { a ->
   Regex("""/page/(\d+)""").find(a.attr("href"))?.groupValues?.getOrNull(1)?.toIntOrNull()
  }.maxOrNull()?.coerceAtMost(30) ?: 1
  val episodeDocs=mutableListOf(archiveDoc)
  for(pageNo in 2..archivePageCount) {
   val pageUrl="$categoryUrl/page/$pageNo/"
   val pageDoc=runCatching { app.get(pageUrl,referer=categoryUrl).document }.getOrNull() ?: break
   if(pageDoc.select("a[href*='-episode-'],a[href*='/episode/'],a[href*='/watch/']").isEmpty()) break
   episodeDocs.add(pageDoc)
  }
  val nodes=episodeDocs.flatMap { doc ->
   doc.select(
    ".eplister li a[href],.episodelist li a[href],.episodes-list li a[href]," +
    ".episode-list a[href],.episodes a[href],.list-episode a[href],.ep-list a[href]," +
    "a[href*='-episode-'],a[href*='/episode-'],a[href*='/episode/'],a[href*='/watch/']"
   )
  }
  val ownHost=runCatching { URI(u).host.orEmpty().lowercase().removePrefix("www.") }.getOrDefault("")
  val categorySlug=if(categoryUrl.contains("/series/")) categoryUrl.substringAfterLast('/').lowercase() else ""
  fun belongsToSeries(href:String):Boolean {
   if(categorySlug.isBlank()) return true
   val slug=runCatching { URI(href).path.orEmpty().substringAfterLast('/').lowercase() }.getOrDefault("")
   return slug.startsWith("$categorySlug-") &&
    Regex("""(?i)(?:episode|ep)[-_]?\d+""").containsMatchIn(slug)
  }
  val eps=nodes.mapNotNull { a ->
   if(a.isCommunityElement()) return@mapNotNull null
   val href=abs(a.attr("href"),u)?:return@mapNotNull null
   if(!belongsToSeries(href)) return@mapNotNull null
   val uri=runCatching { URI(href) }.getOrNull()?:return@mapNotNull null
   val host=uri.host.orEmpty().lowercase().removePrefix("www.")
   if(host.isNotBlank() && ownHost.isNotBlank() && host!=ownHost) return@mapNotNull null
   if(href==u || href.contains("/genre") || href.contains("/page/") ||
      href.contains("/tag/") || href.contains("/author/") || href.contains("/category/")) return@mapNotNull null
   val path=uri.path.orEmpty()
   val label=a.selectFirst(".epl-title,.ep-title,.title,h3,h4")?.text()?.trim()
    ?.takeIf { it.isNotBlank() } ?: a.attr("title").ifBlank { a.text() }.trim()
   val numberMatch=Regex("""(?i)(?:episode|ep\.?)[^0-9]*(\d+(?:\.\d+)?)""")
    .find(label+" "+path)
    ?: Regex("""(?i)(?:-episode-|/episode/)(\d+(?:\.\d+)?)""").find(path)
   val number=numberMatch?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.toInt()
    ?: listOf("data-num","data-episode","data-ep").asSequence()
     .mapNotNull { attr -> a.attr(attr).toDoubleOrNull()?.toInt() }.firstOrNull()
    ?: return@mapNotNull null
   val episodeName=label
    .replace(Regex("(?i)^"+Regex.escape(t)+"\\s*[-|:]?\\s*"), "")
    .replace(Regex("(?i)\\s*[-|:]?\\s*"+Regex.escape(t)+"$"), "")
    .replace(Regex("""(?i)^ep(?:isode)?\.?\s*#?\s*\d+(?:\.\d+)?\s*[-|:]?\s*"""), "")
    .trim()
   val cleanEpisodeName=episodeName
    .replace(Regex("""(?i)^\s*(?:(?:donghua|anime)\s*)?(?:ep(?:isode)?\.?\s*#?\s*\d+(?:\.\d+)?|\d+(?:\.\d+)?)\s*[-|:]?\s*"""),"")
    .replace(Regex("""(?i)^\s*(?:\(\s*(?:\d{3,4}p?|4k)\s*\)|4k)\s*"""),"")
    .replace(Regex("""(?i)^\s*(?:multi-)?sub(?:titles?)?\s*[-|:]?\s*"""),"")
    .replace(Regex("""(?i)\s+multi-subtitles?\s*$"""),"")
    .trim()
   val displayName=cleanEpisodeName.takeIf {
    it.isNotBlank() && !it.equals(t,true) && !it.contains(t,true) &&
     !it.matches(Regex("""(?i)(?:\d+(?:\.\d+)?|4k|sub|multi-subtitles?)""")) && it.length<=120
   } ?: "Episode $number"
   newEpisode(href){name="Episode $number";episode=number}
  }.distinctBy { it.data }
  if(eps.isNotEmpty())return newTvSeriesLoadResponse(t,u,TvType.Anime,eps.sortedBy { it.episode ?: Int.MAX_VALUE }){posterUrl=p;this.plot=plot}
  return newMovieLoadResponse(t,u,TvType.Movie,u){posterUrl=p;this.plot=plot}
 }
 private fun findUrls(v:String,b:String):Set<String>{
  val o=linkedSetOf<String>();abs(v,b)?.let(o::add)
  val dec=runCatching { String(Base64.decode(v,Base64.DEFAULT)) }.getOrDefault("")
  Regex("""(?:https?:)?//[^\s"'<>]+""").findAll(dec).forEach { abs(it.value,b)?.let(o::add) }
  Regex("""https?://[^\s"'<>]+""").findAll(v).forEach { abs(it.value,b)?.let(o::add) };return o
 }
 override suspend fun loadLinks(data:String,isCasting:Boolean,subtitleCallback:(SubtitleFile)->Unit,callback:(ExtractorLink)->Unit):Boolean{
  val u=abs(data)?:return false;val d=app.get(u,referer=mainUrl).document;val mirrors=linkedSetOf<String>()
  // Donghua World exposes several independent server choices (DM Player,
  // Dark Server and AV Player). Some theme versions store the embed payload
  // in data-em or select-option values instead of a visible iframe.
  d.select(
   "iframe[src],iframe[data-src],video[src],source[src],a[href],button,select option,"+
    ".mirror a,.server a,.servers a,.player-list a,[data-em],[data-src],[data-url],"+
    "[data-embed],[data-hash],[data-link],[data-iframe],[data-video],[data-server],"+
    "[data-embed-url],[data-player],[data-host],[onclick]"
  ).filterNot { it.isPlayerNoise() }.forEach { e ->
   val label=(e.text()+" "+e.attr("title")+" "+e.attr("aria-label")).lowercase()
   val playerAttrs=listOf("data-em","data-link","data-iframe","data-video","data-server","data-embed-url","data-player","data-host")
   val inServerMenu=e.parents().any { parent ->
    parent.hasClass("mirror") || parent.hasClass("server") || parent.hasClass("servers") || parent.hasClass("player-list")
   }
   val relevant=e.tagName() in listOf("iframe","video","source","option") || inServerMenu ||
    listOf("server","dailymotion","ok.ru","rumble","gdrive","player","dark","av").any { label.contains(it) } ||
    playerAttrs.any { e.hasAttr(it) }
   if(relevant)listOf("src","data-src","data-url","data-embed","data-hash","data-em","data-link","data-iframe","data-video","data-server","data-embed-url","data-player","data-host","href","onclick","value")
    .map { e.attr(it) }.filter { it.isNotBlank() }.forEach { mirrors.addAll(findUrls(it,u)) }
  }
  d.select("script").forEach { script ->
   val scriptText=script.data().ifBlank { script.html() }.replace("\\/","/").replace("&amp;","&")
   if(Regex("""(?i)(dailymotion\.com|dai\.ly|rumble\.com|ok\.ru|odnoklassniki|filemoon|streamwish|streamtape|vidhide|vidmoly|filelions|mp4upload|dood|mixdrop|voe\.sx|streamsb|streamhub|gdriveplayer|googlevideo|mega\.nz|uqload|vidplay|mycloud|vidguard|streamruby)""").containsMatchIn(scriptText))
    mirrors.addAll(findUrls(scriptText,u))
  }
  var found=false
  for(m in mirrors){if(m.contains("youtube.com")||m.contains("disqus.com"))continue
   try{if(Regex("""\.(?:m3u8|mp4)(?:$|[?#])""",RegexOption.IGNORE_CASE).containsMatchIn(m)){
    callback(newExtractorLink(name,name,m,if(m.contains(".m3u8"))ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO){referer=u});found=true
   }else if(loadExtractor(m,referer=u,subtitleCallback,callback))found=true}catch(_:Exception){}
  };return found
 }
}
