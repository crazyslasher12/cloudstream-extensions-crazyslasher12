package com.crazyslasher.mydonghua
import android.util.Base64
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Element
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
class MyDonghuaProvider : MainAPI() {
 private fun Element.isCommunityElement():Boolean = closest(
  "#comments,.comments-area,.commentlist,.comment-list,.comment,.comment-body,.comment-author,.avatar,.profile,.user-profile,.user-avatar,.author-avatar,img.avatar,img[class*='avatar'],img[id*='avatar'],img[class*='profile'],img[class*='author'],img[class*='user'],img[src*='gravatar'],img[data-src*='gravatar'],img[src*='avatar'],img[data-src*='avatar'],.sidebar,.widget_recent_comments,nav,footer"
 ) != null


    private fun Element.isPlayerNoise(): Boolean = closest(
        "#comments,.comments-area,.commentlist,.comment-list,.comment,.comment-body,.comment-author,.comment-meta,.comment-content,.comment-form,.wpdiscuz,#wpdcom,.disqus,.avatar,.profile,.user-profile,.user-avatar,.author-avatar,img.avatar,img[class*='avatar'],img[id*='avatar'],img[class*='profile'],img[class*='author'],img[class*='user'],img[src*='gravatar'],img[data-src*='gravatar'],img[src*='avatar'],img[data-src*='avatar'],.sidebar,.widget_recent_comments,footer"
    ) != null
 override var mainUrl="https://mydonghua.com"
 private var cachedHomeHtml:Pair<Long,String>?=null
 private suspend fun getCachedHomeHtml():String {
  val cached=cachedHomeHtml
  if(cached!=null && System.currentTimeMillis()-cached.first<15_000L) return cached.second
  val html=withTimeoutOrNull(12_000L) { app.get("$mainUrl/",referer=mainUrl).text } ?: return cached?.second.orEmpty()
  cachedHomeHtml=System.currentTimeMillis() to html
  return html
 }
 override var name="MyDonghua"
 override var lang="en"
 override val hasMainPage=true
 override val hasQuickSearch=true
 override var sequentialMainPage = true
 override var sequentialMainPageDelay = 100L
 override var sequentialMainPageScrollDelay = 100L
 override val supportedTypes=setOf(TvType.Anime,TvType.OVA,TvType.Movie)
 override val mainPage=mainPageOf(
        "hot-anime" to "Hot Anime",
        "latest-release" to "Latest Release",
        "new-series" to "New Series",
        "completed-series" to "Completed Series",
        "trending-series-weekly" to "Trending Series Weekly",
        "trending-series-monthly" to "Trending Series Monthly",
        "trending-series-alltime" to "Trending Series All-Time",
        "ongoing-anime" to "Ongoing Anime",
        "completed-anime" to "Completed Catalogue",
        "az-list" to "All Donghua"
 )
 private fun abs(raw:String,base:String=mainUrl):String? {
  val v=raw.trim().replace("&amp;","&")
  if(v.isBlank()||v.startsWith("#")||v.startsWith("javascript:",true)||v.startsWith("data:",true)) return null
  return runCatching { URI(base).resolve(v).toString() }.getOrNull()?.takeIf { it.startsWith("http") }
 }
 private fun cleanSeriesTitle(raw:String):String {
  val withoutPrefix=raw.replace(Regex("""(?i)^\s*(?:donghua\s+)?(?:episode|ep\.?)\s*[-:#]?\s*\d+(?:\.\d+)?\s*(?:sub|multi\s*sub|english\s*sub)?\s*[-|:–]*\s*"""), "")
  return withoutPrefix.replace(Regex("""(?i)\s+(?:episode|ep\.?)\s*[-:#]?\s*\d+(?:\s*[-–]\s*\d+)?(?:\s+.*)?$"""), "").trim().ifBlank { raw.trim() }
 }
 private fun title(e:Element):String {
  val raw=e.selectFirst(".tt,.entry-title,.post-title,h2,h3")?.text()?.trim()?.takeIf { it.isNotBlank() }
   ?: e.selectFirst("img")?.let { it.attr("alt").ifBlank { it.attr("title") } }?.takeIf { it.isNotBlank() }
   ?: e.selectFirst("a[title]")?.attr("title")?.takeIf { it.isNotBlank() } ?: e.selectFirst("a")?.text()?.trim().orEmpty()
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
  val primary=selectors.firstNotNullOfOrNull { selector -> d.select(selector).takeIf { it.isNotEmpty() } }
  val cards=primary?:d.select("a[href*='/anime/'],a[href*='/category/'],a[href*='/donghua/']").filterNot { it.isCommunityElement() }
   .map { it.closest("article")?:it.parent()?.parent()?:it.parent()?:it }.distinctBy { it.outerHtml() }
  for(e in cards){
   if(e.isCommunityElement()) continue
   val a=if(e.tagName()=="a") e
    else e.selectFirst("a[href*='/anime/']") ?: e.selectFirst("a[href*='/donghua/']") ?: e.selectFirst("a[href*='/category/']") ?: e.selectFirst("a.tip[href],a.bsx[href],a[href]") ?: continue
   if(a.isCommunityElement()) continue
   val u=abs(a.attr("href"),page)?:continue
   if(u==mainUrl||u.contains("/genre")||u.contains("/page/")||u.contains("/tag/")||u.contains("/author/")) continue
   val t=title(e).ifBlank { a.attr("title").ifBlank { a.text().trim() } }
   if(t.isBlank()||t.length>180) continue
   out.putIfAbsent(u,newAnimeSearchResponse(t,u){ posterUrl=poster(e,page); addDubStatus(dubExist=false,subExist=true) })
  }
  return out.values.toList()
 }
 private fun sectionCards(html:String,page:String,heading:String):List<SearchResponse>{
  val d=org.jsoup.Jsoup.parse(html,page)
  val h=d.select("h1,h2,h3,h4,.section-title,.widget-title,.title").firstOrNull {
   it.text().trim().equals(heading,true) || it.text().trim().contains(heading,true)
  }?:return emptyList()
  var node:Element?=h
  var links:List<Element> = emptyList()
  while(node!=null){
   val candidates=node.select("a[href*='/category/'],a[href*='/donghua/'],a[href*='/anime/']").filterNot { it.isCommunityElement() }
   val headings=node.select("h1,h2,h3,h4,.section-title,.widget-title").size
   if(candidates.isNotEmpty()&&candidates.size<=100&&headings<=1){links=candidates;break}
   node=node.parent()
  }
  val out=linkedMapOf<String,SearchResponse>()
  for(a in links){
   val u=abs(a.attr("href"),page)?:continue
   val path=runCatching { URI(u).path.orEmpty().trimEnd('/') }.getOrDefault("")
   if(!path.contains("/category/")&&!path.contains("/donghua/")&&!path.contains("/anime/"))continue
   val canonical=u.substringBefore("?").substringBefore("#").trimEnd('/').lowercase()
   if(canonical.isBlank())continue
   val card=a.closest("article")?:a.parent()?.parent()?:a.parent()?:a
   val t=cleanSeriesTitle(a.text().trim().ifBlank { a.attr("title").ifBlank { title(card) } })
   if(t.isBlank()||t.length>180)continue
   out.putIfAbsent(canonical,newAnimeSearchResponse(t,u){
    posterUrl=poster(card,page)
    addDubStatus(dubExist=false,subExist=true)
   })
  }
  return out.values.toList()
 }
 override suspend fun getMainPage(page:Int,request:MainPageRequest):HomePageResponse{
  val data=request.data.trim('/')
  val homeSections=setOf("hot-anime","latest-release","new-series","completed-series","trending-series-weekly","trending-series-monthly","trending-series-alltime")
  if(data in homeSections){
   if(page>1)return newHomePageResponse(request.name,emptyList(),false)
   val html=getCachedHomeHtml()
   val range=when(data){
    "trending-series-weekly"->"weekly"
    "trending-series-monthly"->"monthly"
    "trending-series-alltime"->"alltime"
    else->null
   }
   if(range!=null){
    val doc=org.jsoup.Jsoup.parse(html,"$mainUrl/")
    val items=doc.select("#wpop-items .wpop-$range li").mapNotNull { card ->
     val a=card.selectFirst("a[href*='/anime/'],a[href*='/donghua/'],a[href]")?:return@mapNotNull null
     val u=abs(a.attr("href"),"$mainUrl/")?:return@mapNotNull null
     val raw=a.text().trim().ifBlank { card.selectFirst(".leftseries h4")?.text().orEmpty() }
      .ifBlank { card.selectFirst("img")?.let { it.attr("alt").ifBlank { it.attr("title") } }.orEmpty() }
     val t=cleanSeriesTitle(raw)
     if(t.isBlank()) return@mapNotNull null
     newAnimeSearchResponse(t,u){ posterUrl=poster(card,"$mainUrl/"); addDubStatus(dubExist=false,subExist=true) }
    }.distinctBy { it.url }
    return newHomePageResponse(request.name,items,false)
   }
   val heading=when(data){
    "hot-anime"->"Hot Anime"
    "latest-release"->"Latest Release"
    "new-series"->"New Series"
    "completed-series"->"Completed Series"
    else->"Trending Series"
   }
   return newHomePageResponse(request.name,sectionCards(html,"$mainUrl/",heading),false)
  }
  val route=when(data){
   "ongoing-anime"->"ongoing-anime"
   "completed-anime"->"completed-anime"
   "az-list"->"az-list"
   else->""
  }
  val u=if(route.isBlank()) "$mainUrl/" else "$mainUrl/$route"
  val d=withTimeoutOrNull(12_000L) { app.get(if(page<=1)u else "$u/page/$page/",referer=mainUrl).document }
   ?: return newHomePageResponse(request.name,emptyList(),false)
  val items=cards(d.toString(),u)
  return newHomePageResponse(request.name,items,d.selectFirst("a.next,a[rel=next],.pagination a")!=null||items.size>=12)
 }
 override suspend fun search(query:String):List<SearchResponse>{
  if(query.isBlank())return emptyList(); val q=URLEncoder.encode(query.trim(),"UTF-8")
  for(u in listOf("$mainUrl/?s=$q","$mainUrl/search?q=$q","$mainUrl/?search=$q")){
   val r=com.crazyslasher.common.cancellableRunCatching { withTimeoutOrNull(10_000L) { cards(app.get(u,referer=mainUrl).text,u) } ?: emptyList() }.getOrDefault(emptyList())
   if(r.isNotEmpty())return r.distinctBy { it.url }
  }; return emptyList()
 }
 override suspend fun quickSearch(query:String)=search(query)
 override suspend fun load(url:String):LoadResponse?{
  val u=abs(url)?:return null
  val d=withTimeoutOrNull(12_000L) { app.get(u,referer=mainUrl).document } ?: return null
  val rawTitle=d.selectFirst("h1.entry-title,h1.post-title,h1")?.text()?.trim()?.takeIf { it.isNotBlank() }
   ?:d.selectFirst("meta[property=og:title]")?.attr("content")?.trim()?.takeIf { it.isNotBlank() }?:return null
  // Episode-post pages are not the series title; strip only a trailing episode label.
  val t=rawTitle.replace(Regex("""(?i)\s+(?:episode|ep\.?)\s*[-:#]?\s*\d+(?:\s*[-–]\s*\d+)?(?:\s+.*)?$"""), "").trim()
   .ifBlank { rawTitle }
  val p=abs(d.selectFirst("meta[property=og:image]")?.attr("content").orEmpty(),u)
  val plot=d.selectFirst("meta[property=og:description]")?.attr("content")?:d.selectFirst(".entry-content,.description,.desc,.synopsis")?.text()
  // The page heading is an episode-post title; derive the shared series slug
  // so neighbouring episode links from other series cannot be misidentified.
  val pathSegments=runCatching { URI(u).path.orEmpty().trim('/').split('/').filter { it.isNotBlank() } }.getOrDefault(emptyList())
  val pageSlug=pathSegments.lastOrNull().orEmpty()
  // MyDonghua uses /watch/<series-slug>.html/<number> for episode posts.
  val numericTail=Regex("""^\d+(?:\.\d+)?$""").matches(pageSlug)
  val seriesSlug=(if(numericTail) pathSegments.getOrNull(pathSegments.lastIndex-1).orEmpty()
   else pageSlug.substringBefore("-episode-").substringBefore("-ep-")).substringBefore(".html")
  fun belongsToSeries(href:String):Boolean {
   if(seriesSlug.isBlank()) return true
   val segments=runCatching { URI(href).path.orEmpty().trim('/').split('/').filter { it.isNotBlank() } }.getOrDefault(emptyList())
   val slug=segments.lastOrNull().orEmpty()
   val watchIndex=segments.indexOf("watch")
   if(watchIndex>=0 && watchIndex+2<segments.size) {
    val watchSlug=segments[watchIndex+1].substringBefore(".html")
    return watchSlug==seriesSlug && Regex("""^\d+(?:\.\d+)?$""").matches(slug)
   }
   if(numericTail) return segments.size>=2 && segments[segments.lastIndex-1].substringBefore(".html")==seriesSlug &&
    Regex("""^\d+(?:\.\d+)?$""").matches(slug)
   return slug.startsWith("$seriesSlug-episode-") || slug.startsWith("$seriesSlug-ep-")
  }
  fun episodeNumberText(url:String,label:String):String? =
   Regex("""(?i)(?:episode|ep\.?)[^0-9]*(\d+(?:\.\d+)?)""").find(label)?.groupValues?.getOrNull(1)
    ?: Regex("""(?i)(?:-episode-|/episode/|/ep/)(\d+(?:\.\d+)?)""").find(url)?.groupValues?.getOrNull(1)
    ?: Regex("""/(\d+(?:\.\d+)?)/?$""").find(runCatching { URI(url).path.orEmpty() }.getOrDefault(""))?.groupValues?.getOrNull(1)
    ?: Regex("""(?i)(?:^|[/_-])ep[-_ ]?(\d+(?:\.\d+)?)(?:[/_.-]|$)""").find(url)?.groupValues?.getOrNull(1)
  fun episodeSortValue(episode:Episode):Double =
   Regex("""(?i)episode\s+(\d+(?:\.\d+)?)""").find(episode.name.orEmpty())
    ?.groupValues?.getOrNull(1)?.toDoubleOrNull()
    ?: episode.episode?.toDouble() ?: Double.POSITIVE_INFINITY
  // MyDonghua paginates episode archives. CloudStream does not paginate a
  // series episode list, so collect every archive page before building it.
  val episodeDocs=mutableListOf(d)
  val categoryPath=runCatching { URI(u).path.orEmpty() }.getOrDefault("")
  if(categoryPath.contains("/category/")) {
   val lastPage=d.select("a[href*='/page/']").mapNotNull { a ->
    Regex("""/page/(\d+)""").find(a.attr("href"))?.groupValues?.getOrNull(1)?.toIntOrNull()
   }.maxOrNull()?.coerceAtMost(30) ?: 1
   for(pageGroup in (2..lastPage).toList().chunked(3)) {
    val pageDocs=coroutineScope {
     pageGroup.map { pageNo -> async {
      val pageUrl="$u/page/$pageNo"
      com.crazyslasher.common.cancellableRunCatching { withTimeoutOrNull(8_000L) { app.get(pageUrl,referer=u).document } }.getOrNull()
     } }.awaitAll()
    }
    var finished=false
    for(nextDoc in pageDocs) {
     if(nextDoc==null || nextDoc.select("a[href*='/watch/']").isEmpty()) {
      finished=true
      break
     }
     episodeDocs.add(nextDoc)
    }
    if(finished) break
   }
  }
  val rowNodes=episodeDocs.flatMap { doc ->
   doc.select(".eplister li,.episodelist li,.episodes-list li,.episode-list li,.episodes li,.list-episode li,.ep-list li")
  }
  val rowEpisodes=rowNodes.mapNotNull { row ->
   if(row.isCommunityElement()) return@mapNotNull null
   val a=row.selectFirst("a[href]")?:return@mapNotNull null
   if(a.isCommunityElement()) return@mapNotNull null
   val href=abs(a.attr("href"),u)?:return@mapNotNull null
   if(!belongsToSeries(href)) return@mapNotNull null
   val host=runCatching { URI(href).host.orEmpty().lowercase() }.getOrDefault("")
   val own=runCatching { URI(mainUrl).host.orEmpty().lowercase() }.getOrDefault("")
   if(host.isNotBlank()&&own.isNotBlank()&&host.removePrefix("www.")!=own.removePrefix("www.")) return@mapNotNull null
   val label=listOf(a.attr("title"),a.selectFirst(".ep-title,.episode-title,.title,.name")?.text().orEmpty(),a.text())
    .firstOrNull { it.isNotBlank() }?.trim().orEmpty()
   val numberText=episodeNumberText(href,label)?:return@mapNotNull null
    val number=numberText.toDoubleOrNull()?.toInt()?:return@mapNotNull null
   // Episode anchors may contain synopsis text; keep the display label deterministic.
   newEpisode(href){name="Episode $numberText";episode=number}
  }
  val fallbackEpisodes=episodeDocs.flatMap { doc ->
   doc.select("a[href*='/watch/'],a[href*='-episode-'],a[href*='/episode/'],a[href*='/ep/']")
  }.mapNotNull { a ->
   if(a.isCommunityElement()) return@mapNotNull null
   val href=abs(a.attr("href"),u)?:return@mapNotNull null
   if(!belongsToSeries(href)) return@mapNotNull null
   val host=runCatching { URI(href).host.orEmpty().lowercase() }.getOrDefault("")
   val own=runCatching { URI(mainUrl).host.orEmpty().lowercase() }.getOrDefault("")
   if(host.isNotBlank()&&own.isNotBlank()&&host.removePrefix("www.")!=own.removePrefix("www.")) return@mapNotNull null
   if(href==u||href.contains("/genre")||href.contains("/page/"))return@mapNotNull null
   val label=a.attr("title").ifBlank { a.text() }.trim()
   val numberText=episodeNumberText(href,label)?:return@mapNotNull null
    val number=numberText.toDoubleOrNull()?.toInt()?:return@mapNotNull null
   newEpisode(href){name="Episode $numberText";episode=number}
  }
  val eps=(rowEpisodes+fallbackEpisodes).distinctBy { it.data }
   .sortedWith(compareBy<Episode> { it.episode ?: Int.MAX_VALUE }.thenBy { it.name ?: "" })
  val declaredMovie=Regex("(?i)\\bMovie\\b").containsMatchIn(
   d.select(".type,.anime-type,.typez,.post-meta,.info").text()
  ) || runCatching { URI(u).path.orEmpty().contains("/movie/",true) }.getOrDefault(false)
  if(eps.isNotEmpty() || !declaredMovie)return newTvSeriesLoadResponse(t,u,TvType.Anime,eps.sortedBy { it.episode ?: Int.MAX_VALUE }){posterUrl=p;this.plot=plot}
  return newMovieLoadResponse(t,u,TvType.Movie,u){posterUrl=p;this.plot=plot}
 }
 private fun findUrls(v:String,b:String):Set<String>{
  val o=linkedSetOf<String>();abs(v,b)?.let(o::add)
  val dec=runCatching { String(Base64.decode(v,Base64.DEFAULT)) }.getOrDefault("")
  Regex("""(?:https?:)?//[^\s"'<>]+""").findAll(dec).forEach { abs(it.value,b)?.let(o::add) }
  Regex("""https?://[^\s"'<>]+""").findAll(v).forEach { abs(it.value,b)?.let(o::add) };return o
 }
 private suspend fun loadDailymotionLinks(
  candidate:String,
  subtitleCallback:(SubtitleFile)->Unit,
  callback:(ExtractorLink)->Unit
 ):Boolean {
  val videoId=Regex("""(?i)(?:[?&]video=|/(?:video|embed/video|crawler/video)/)([kx][A-Za-z0-9]+)""")
   .find(candidate)?.groupValues?.getOrNull(1)?:return false
  val playerId=Regex("""(?i)geo\.dailymotion\.com/player/([^/?#]+)\.html""")
   .find(candidate)?.groupValues?.getOrNull(1)
  val referer=if(playerId!=null) "https://geo.dailymotion.com/player/$playerId.html?video=$videoId"
   else "https://www.dailymotion.com/embed/video/$videoId"
  val metadataUrl="https://www.dailymotion.com/player/metadata/video/$videoId"
  val body=com.crazyslasher.common.cancellableRunCatching { withTimeoutOrNull(10_000L) { app.get(metadataUrl,referer=referer).text } }.getOrNull()
   ?.takeIf { it.isNotBlank() }?:return false
  val metadata=runCatching { JSONObject(body) }.getOrNull()?:return false
  val qualities=metadata.optJSONObject("qualities")?.optJSONArray("auto")?:return false
  var found=false
  for(index in 0 until qualities.length()){
   val item=qualities.optJSONObject(index)?:continue
   val stream=item.optString("url").takeIf { it.startsWith("https://")||it.startsWith("http://") }?:continue
   val streamType=when {
    stream.contains(".m3u8",true)->ExtractorLinkType.M3U8
    Regex("""(?i)\.(?:pmp4|mp4)(?:$|[?#])""").containsMatchIn(stream)->ExtractorLinkType.VIDEO
    else->continue
   }
   val streamHeaders=linkedMapOf("Referer" to referer)
   Regex("""[?&]dmV1st=([^&]+)""").find(stream)
    ?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }
    ?.let { streamHeaders["Cookie"]="v1st=$it" }
   callback(newExtractorLink(name,"Dailymotion · Auto",stream,streamType){
    this.referer=referer
    this.headers=streamHeaders
    quality=Qualities.Unknown.value
   })
   found=true
  }
  val subtitleData=metadata.optJSONObject("subtitles")?.optJSONObject("data")
  if(subtitleData!=null){
   val keys=subtitleData.keys()
   while(keys.hasNext()){
    val language=keys.next()
    val entry=subtitleData.optJSONObject(language)?:continue
    val urls=entry.optJSONArray("urls")?:continue
    for(index in 0 until urls.length()){
     val subtitleUrl=urls.optString(index)
     if(subtitleUrl.startsWith("https://")||subtitleUrl.startsWith("http://")){
      subtitleCallback(newSubtitleFile(cleanSubtitleLabel(entry.optString("label").ifBlank { language }),subtitleUrl))
     }
    }
   }
  }
  return found
 }
 private fun cleanSubtitleLabel(raw: String): String = raw
    .replace(Regex("(?i)\\benglish\\s+(?:subtitles?|subs?)\\b"), "English")
    .replace(Regex("(?i)\\beng\\s+sub\\b"), "English")
    .replace(Regex("(?i)\\bmulti\\s+subtitles?\\b"), "Multi")
    .replace(Regex("\\s+"), " ").trim()
    .ifBlank { "English" }

override suspend fun loadLinks(data:String,isCasting:Boolean,subtitleCallback:(SubtitleFile)->Unit,callback:(ExtractorLink)->Unit):Boolean{
  val u=abs(data)?:return false
  val d=withTimeoutOrNull(12_000L) { app.get(u,referer=mainUrl).document } ?: return false
  com.crazyslasher.common.SiteSubtitleDiscovery.emitFromHtml(d.html(), u, subtitleCallback)
  val mirrors=linkedSetOf<String>()
  d.select("iframe[src],iframe[data-src],video[src],source[src],a[href],button,[data-em],[data-src],[data-url],[data-embed],[data-hash],[data-link],[data-iframe],[data-video],[data-server],[data-embed-url],[data-player],[data-host],[data-index],[onclick]").forEach { e ->
   if(e.isPlayerNoise()) return@forEach
   val label=(e.text()+" "+e.attr("title")+" "+e.attr("aria-label")).lowercase()
   val playerAttrs=listOf("data-em","data-link","data-iframe","data-video","data-server","data-embed-url","data-player","data-host","data-index","data-id","data-type","data-post","data-hash","data-content") + e.attributes().map { it.key }.filter { it.startsWith("data-") }
   val inServerMenu=(listOf(e)+e.parents()).any { parent -> parent.classNames().any { c -> c.contains("mirror",true) || c.contains("server",true) || c.contains("player",true) } }
   val relevant=e.tagName() in listOf("iframe","video","source","option") || inServerMenu ||
    listOf("server","dailymotion","ok.ru","okru","odnoklassniki","rumble","gdrive","player").any { label.contains(it) } ||
    playerAttrs.any { e.hasAttr(it) }
   if(relevant)listOf("src","data-src","data-url","data-embed","data-hash","data-em","data-link","data-iframe","data-video","data-server","data-embed-url","data-player","data-host","data-index","href","onclick","value")
    .map { e.attr(it) }.filter { it.isNotBlank() }.forEach { mirrors.addAll(findUrls(it,u)) }
  }
  d.select("script").forEach { script ->
   val scriptText=script.data().ifBlank { script.html() }.replace("\\/","/").replace("&amp;","&")
   if(Regex("""(?i)(dailymotion\.com|dai\.ly|rumble\.com|ok\.ru|odnoklassniki|filemoon|streamwish|streamtape|vidhide|vidmoly|filelions|mp4upload|dood|mixdrop|voe\.sx|streamsb|streamhub|gdriveplayer|googlevideo|mega\.nz|uqload|vidplay|mycloud|vidguard|streamruby)""").containsMatchIn(scriptText))
    mirrors.addAll(findUrls(scriptText,u))
  }
  val orderedMirrors=mirrors.sortedWith(compareBy<String> { candidate ->
   when {
    candidate.contains("ok.ru",true) || candidate.contains("odnoklassniki",true) ||
     candidate.contains("rumble.com",true) -> 0
    candidate.contains("dailymotion.com",true) || candidate.contains("dai.ly",true) -> 2
    else -> 1
   }
  }).filterNot { it.contains("youtube.com") || it.contains("disqus.com") }
  val found=com.crazyslasher.common.CloudStreamLinkResolver.resolveCandidatesBounded(
   orderedMirrors,subtitleCallback,callback,maxConcurrent=4
  ){ m,subtitles,links ->
   val directType=when{
    Regex("""\.(?:m3u8|pmp4|mp4)(?:$|[?#])""",RegexOption.IGNORE_CASE).containsMatchIn(m) ->
     if(m.contains(".m3u8",true)) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
    else -> null
   }
   if(directType!=null){
    links(newExtractorLink(name,name,m,directType){referer=u})
    true
   }else{
    val isDailymotion=m.contains("dailymotion.com",true)||m.contains("dai.ly",true)
    val resolved=if(isDailymotion) loadDailymotionLinks(m,subtitles,links) else false
    resolved || (!resolved && loadExtractorWithEmission(m,referer=u,subtitleCallback=subtitles,callback=links))
   }
  }

  return found
 }
    /**
     * CloudStream's loadExtractor() may return true when a host is recognised
     * even if it emits no playable ExtractorLink. Only count actual callbacks.
     */
    private suspend fun loadExtractorWithEmission(
        url: String,
        referer: String? = null,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean = com.crazyslasher.common.CloudStreamLinkResolver.loadExtractorWithEmission(
        url, referer, subtitleCallback, callback
    )

}
