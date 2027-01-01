package com.crazyslasher.chineseanimetv
import android.util.Base64
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jsoup.nodes.Element
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder
class ChineseAnimeTVProvider : MainAPI() {
 private fun Element.isCommunityElement():Boolean = closest(
  "#comments,.comments-area,.commentlist,.comment-list,.comment,.comment-body,.comment-author,.avatar,.profile,.user-profile,.user-avatar,.author-avatar,img.avatar,img[class*='avatar'],img[id*='avatar'],img[class*='profile'],img[class*='author'],img[class*='user'],img[src*='gravatar'],img[data-src*='gravatar'],img[src*='avatar'],img[data-src*='avatar'],.sidebar,.widget_recent_comments,nav,footer"
 ) != null

    private fun Element.isPlayerNoise(): Boolean = closest(
        "#comments,.comments-area,.commentlist,.comment-list,.comment,.comment-body,.comment-author,.comment-meta,.comment-content,.comment-form,.wpdiscuz,#wpdcom,.disqus,.avatar,.profile,.user-profile,.user-avatar,.author-avatar,img.avatar,img[class*='avatar'],img[id*='avatar'],img[class*='profile'],img[class*='author'],img[class*='user'],img[src*='gravatar'],img[data-src*='gravatar'],img[src*='avatar'],img[data-src*='avatar'],.sidebar,.widget_recent_comments,footer"
    ) != null

 override var mainUrl="https://chineseanimetv.com"
 private val homeHtmlMutex = Mutex()
 private var cachedHomeHtml:Pair<Long,String>?=null
 private suspend fun getCachedHomeHtml():String = homeHtmlMutex.withLock {
  val cached=cachedHomeHtml
  if(cached!=null && System.currentTimeMillis()-cached.first<15_000L) return@withLock cached.second
  val html=app.get("$mainUrl/",referer=mainUrl,timeout=15).text
  cachedHomeHtml=System.currentTimeMillis() to html
  html
 }
 override var name="ChineseAnimeTV"
 override var lang="en"
 override val hasMainPage=true
 override val hasQuickSearch=true
 // Single-flight cache makes shared homepage rows safe to load concurrently.
 override var sequentialMainPage = false
 override val supportedTypes=setOf(TvType.Anime,TvType.OVA,TvType.Movie)
 override val mainPage=mainPageOf(
        "featured" to "Featured Series",
        "latest-episodes" to "Latest Episodes",
        "popular-week" to "Popular This Week",
        "popular-series" to "Popular Series",
        "recently-added" to "Recently Added Donghua",
        "most-watched" to "Most Watched Chinese Anime",
        "recently-added-hindi-stories" to "Recently Added Hindi Stories",
        "completed-chinese-drama" to "Completed Chinese Drama",
        "all-donghua" to "All Donghua"
 )
 private fun abs(raw:String,base:String=mainUrl):String? {
  val v=raw.trim().replace("&amp;","&")
  if(v.isBlank()||v.startsWith("#")||v.startsWith("javascript:",true)||v.startsWith("data:",true)) return null
  return runCatching { URI(base).resolve(v).toString() }.getOrNull()?.takeIf { it.startsWith("http") }
 }
 private fun cleanSubtitleLabel(raw:String):String = raw
  .replace(Regex("(?i)\\benglish\\s+(?:subtitles?|subs?)\\b"),"English")
  .replace(Regex("\\s+")," ").trim().ifBlank { "English" }
 private fun cleanTitle(raw:String):String = raw
  // The site has used both prefix and suffix poster-label variants in card text.
  .replace(Regex("""(?i)^\s*(?:3D\s+)?donghua\s+poster\s*(?:[-|:–—]\s*)?"""),"")
  .replace(Regex("""(?i)\s*(?:[-|:–—]\s*)?(?:\d\s*)?3D\s+d[o]nghua\s+poster.*$"""),"")
  .replace(Regex("""(?i)\s*(?:[-|:–—]\s*)?donghua\s+poster.*$"""),"")
  .replace(Regex("""(?i)\s+\d+\s*•\s*(?:ongoing|completed).*$"""),"")
  .replace(Regex("""(?i)\s*[-|:–—]?\s*(?:Episode|Ep\.?)\s*#?\s*\d+(?:\.\d+)?(?:\s+(?:English|Multi|Subtitles?|Sub).*)?$"""),"")
  .replace(Regex("""(?i)^\s*(?:Episode|Ep\.?)\s*#?\s*\d+\s*[-|:]?\s*"""),"")
  .replace(Regex("""\s+""")," ").trim()
 private fun canonicalSeriesUrl(raw:String,base:String):String? {
  val resolved=seriesUrl(raw,base) ?: abs(raw,base) ?: return null
  return runCatching {
   val uri=URI(resolved)
   val host=uri.host?.lowercase()?.removePrefix("www.") ?: return@runCatching null
   val path=uri.path.orEmpty().trimEnd('/').ifBlank { "/" }
   URI("https",host,path,null,null).toString().removeSuffix("/")
  }.getOrNull()
 }
 private fun title(e:Element):String = cleanTitle(
  e.selectFirst(".tt,.entry-title,.post-title,h2,h3")?.text()?.trim()?.takeIf { it.isNotBlank() }
   ?: e.selectFirst("a[title]")?.attr("title")?.takeIf { it.isNotBlank() }
   ?: e.selectFirst("a")?.text()?.trim()?.takeIf { it.isNotBlank() }
   ?: e.selectFirst("img")?.let { it.attr("alt").ifBlank { it.attr("title") } }?.takeIf { it.isNotBlank() }.orEmpty()
 )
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
   val u=canonicalSeriesUrl(a.attr("href"),page)?:continue
   val path=runCatching { URI(u).path.orEmpty().trimEnd('/') }.getOrDefault("")
   if(!path.startsWith("/anime/")||path=="/anime"||path=="/anime-list") continue
   val t=cleanTitle(a.text().trim().ifBlank { a.attr("title").ifBlank { a.attr("aria-label") } })
   if(t.isBlank()||t.length>180||terms.isNotEmpty()&&!terms.all { t.lowercase().contains(it) }) continue
   val card=a.parent()?:a
   out.putIfAbsent(u,newAnimeSearchResponse(t,u){ posterUrl=poster(card,page); addDubStatus(dubExist=false,subExist=true) })
  }
  return out.values.toList()
 }
 private fun seriesUrl(raw:String,base:String):String? {
  val resolved=abs(raw,base)?:return null
  val path=runCatching { URI(resolved).path.orEmpty().trimEnd('/') }.getOrDefault("")
  if(path.startsWith("/anime/")) return resolved.substringBefore("?").substringBefore("#").trimEnd('/')
  if(path.startsWith("/watch/")){
   val segments=path.trim('/').split('/').filter { it.isNotBlank() }
   val last=segments.lastOrNull().orEmpty()
   val slug=if(Regex("""^\d+(?:\.\d+)?$""").matches(last)) segments.getOrNull(segments.lastIndex-1).orEmpty() else last
    .replace(Regex("""(?i)-episode-\d+(?:-.*)?$"""),"").trim('/')
   if(slug.isNotBlank()) return "$mainUrl/anime/$slug"
  }
  return null
 }
 private fun featuredCards(html:String,page:String):List<SearchResponse>{
  val d=org.jsoup.Jsoup.parse(html,page)
  val out=linkedMapOf<String,SearchResponse>()
  for(card in d.select(".hero__content")){
   val a=card.selectFirst("a[href*='/anime/'],a[href*='/watch/']")?:continue
   val u=seriesUrl(a.attr("href"),page)?:continue
   val t=title(card).ifBlank { cleanTitle(a.attr("title").ifBlank { a.text().trim() }) }
   if(t.isBlank()||t.length>180) continue
   out.putIfAbsent(u.lowercase(),newAnimeSearchResponse(t,u){
    posterUrl=poster(card,page)
    addDubStatus(dubExist=false,subExist=true)
   })
  }
  return out.values.toList()
 }
 private fun sectionCards(html:String,page:String,sectionTitle:String):List<SearchResponse>{
  val d=org.jsoup.Jsoup.parse(html,page)
  val heading=d.select("h1,h2,h3,h4,.section-title,.widget-title").firstOrNull {
   it.text().trim().contains(sectionTitle,true)
  }?:return emptyList()
  var container:Element?=heading
  var anchors:List<Element> = emptyList()
  while(container!=null){
   val candidates=container.select("a[href*='/anime/'],a[href*='/watch/']").filterNot { it.isCommunityElement() }
   val headings=container.select("h1,h2,h3,h4,.section-title,.widget-title").size
   if(candidates.isNotEmpty()&&candidates.size<=100&&headings<=1){anchors=candidates;break}
   container=container.parent()
  }
  val out=linkedMapOf<String,SearchResponse>()
  for(a in anchors){
   val u=seriesUrl(a.attr("href"),page)?:continue
   val canonical=u.substringBefore("?").substringBefore("#").trimEnd('/').lowercase()
   if(canonical.isBlank()) continue
   val card=a.closest("article")?:a.parent()?.parent()?:a.parent()?:a
   val rawTitle=title(card).ifBlank { cleanTitle(a.attr("title").ifBlank { a.text().trim() }) }
   val clean=cleanTitle(rawTitle)
    .replace(Regex("""(?i)^\s*EP\s*\d+\s*"""),"")
    .replace(Regex("""(?i)\s*3D\s*""")," ")
    .replace(Regex("""\s+\d+(?:\.\d+)?\s*[•·].*$"""),"")
    .replace(Regex("""\s+""")," ").trim()
   if(clean.isBlank()) continue
   out.putIfAbsent(canonical,newAnimeSearchResponse(clean,u){
    posterUrl=poster(card,page)
    addDubStatus(dubExist=false,subExist=true)
   })
  }
  return out.values.toList()
 }
 private fun episodeNumberText(url:String,label:String):String? =
  Regex("""(?i)(?:episode|ep)[^0-9]*(\d+(?:\.\d+)?)""").find(label)
   ?.groupValues?.getOrNull(1)
   ?: Regex("""(?i)(?:-episode-|/episode/)(\d+(?:\.\d+)?)""").find(url)
    ?.groupValues?.getOrNull(1)
   ?: Regex("""/(\d+(?:\.\d+)?)/?$""").find(runCatching { URI(url).path.orEmpty() }.getOrDefault(""))
    ?.groupValues?.getOrNull(1)
   ?: Regex("""^\s*(\d+(?:\.\d+)?)\s*$""").find(label)
    ?.groupValues?.getOrNull(1)
 private fun episodeNumber(url:String,label:String):Int? =
  episodeNumberText(url,label)?.toDoubleOrNull()?.toInt()
 private fun episodeSortValue(episode:Episode):Double =
  Regex("""(?i)episode\s+(\d+(?:\.\d+)?)""").find(episode.name.orEmpty())
   ?.groupValues?.getOrNull(1)?.toDoubleOrNull()
   ?: episode.episode?.toDouble() ?: Double.POSITIVE_INFINITY
 override suspend fun getMainPage(page:Int,request:MainPageRequest):HomePageResponse{
  if(page>1) return newHomePageResponse(request.name,emptyList(),false)
  val homeUrl="$mainUrl/"
  val homeHtml=if(request.data=="all-donghua") "" else getCachedHomeHtml()
  val results=when(request.data){
   "featured" -> featuredCards(homeHtml,homeUrl)
   "latest-episodes" -> sectionCards(homeHtml,homeUrl,"Latest Episodes")
   // Reuse the same cached homepage response for each row. CloudStream requests
   // each MainPageRequest independently, so fetching the homepage again here caused
   // four identical network round-trips while the HTML is already cached above.
   "popular-week" -> sectionCards(homeHtml.ifBlank { getCachedHomeHtml() },homeUrl,"Popular This Week")
   "popular-series" -> sectionCards(homeHtml.ifBlank { getCachedHomeHtml() },homeUrl,"Popular Series")
   "recently-added" -> sectionCards(homeHtml.ifBlank { getCachedHomeHtml() },homeUrl,"Recently Added Donghua")
   "most-watched" -> sectionCards(homeHtml.ifBlank { getCachedHomeHtml() },homeUrl,"Most Watched Chinese Anime")
   "recently-added-hindi-stories" -> sectionCards(homeHtml.ifBlank { getCachedHomeHtml() },homeUrl,"Recently Added Hindi Stories")
   "completed-chinese-drama" -> sectionCards(homeHtml.ifBlank { getCachedHomeHtml() },homeUrl,"Completed Chinese Drama")
   "all-donghua" -> {
    val catalogueUrl="$mainUrl/anime-list"
    catalogueSearch(app.get(catalogueUrl,referer=mainUrl).text,catalogueUrl,"")
   }
   else -> emptyList()
  }
  return newHomePageResponse(request.name,results,false)
 }
 override suspend fun search(query:String):List<SearchResponse>{
  if(query.isBlank())return emptyList(); val q=URLEncoder.encode(query.trim(),"UTF-8")
  for(u in listOf("$mainUrl/?s=$q","$mainUrl/search?q=$q","$mainUrl/?search=$q")){
   val r=com.crazyslasher.common.cancellableRunCatching { cards(app.get(u,referer=mainUrl).text,u) }.getOrDefault(emptyList())
   if(r.isNotEmpty())return r.distinctBy { it.url }
  }
  // The current site publishes its full catalogue at /anime-list. Use it as
  // a safe fallback when the site's newer search markup is not recognized.
  val catalogue=com.crazyslasher.common.cancellableRunCatching { app.get("$mainUrl/anime-list",referer=mainUrl).text }.getOrDefault("")
  return catalogueSearch(catalogue,"$mainUrl/anime-list",query).distinctBy { it.url }
 }
 override suspend fun quickSearch(query:String)=search(query)
 override suspend fun load(url:String):LoadResponse?{
  val u=abs(url)?:return null; val d=app.get(u,referer=mainUrl).document
  val t=cleanTitle(d.selectFirst("h1.entry-title,h1.post-title,h1")?.text()?.trim()?.takeIf { it.isNotBlank() }
   ?:d.selectFirst("meta[property=og:title]")?.attr("content")?.trim()?.takeIf { it.isNotBlank() }?:return null)
  val p=abs(d.selectFirst("meta[property=og:image]")?.attr("content").orEmpty(),u)
  val plot=d.selectFirst("meta[property=og:description]")?.attr("content")?:d.selectFirst(".entry-content,.description,.desc,.synopsis")?.text()
  val episodeAnchors=d.select("a[href*='/watch/'],a[href*='-episode-'],a[href*='/episode/']")
   .filterNot { it.isCommunityElement() }
  val pathSegments=runCatching { URI(u).path.orEmpty().trim('/').split('/').filter { it.isNotBlank() } }.getOrDefault(emptyList())
  val lastSegment=pathSegments.lastOrNull().orEmpty()
  val numericTail=Regex("""^\d+(?:\.\d+)?$""").matches(lastSegment)
  val seriesSlug=when {
   numericTail -> pathSegments.getOrNull(pathSegments.lastIndex-1).orEmpty().substringBefore(".html")
   pathSegments.size>=2 && pathSegments[pathSegments.lastIndex-1].equals("anime",true) -> lastSegment
   else -> lastSegment.substringBefore("-episode-").substringBefore("-ep-").substringBefore(".html")
  }
  fun belongsToSeries(href:String):Boolean {
   val segments=runCatching { URI(href).path.orEmpty().trim('/').split('/').filter { it.isNotBlank() } }.getOrDefault(emptyList())
   val last=segments.lastOrNull().orEmpty()
   // The current site's series archive is /anime/<slug>, while its episode
   // posts are /watch/<slug>.html/<number>. Match both forms from either page.
   val watchIndex=segments.indexOf("watch")
   if(watchIndex>=0 && watchIndex+2<segments.size) {
    val watchSlug=segments[watchIndex+1].substringBefore(".html")
    val watchNumber=segments[watchIndex+2]
    return watchSlug.equals(seriesSlug,true) && Regex("""^\d+(?:\.\d+)?$""").matches(watchNumber)
   }
   return last.startsWith("$seriesSlug-episode-") || last.startsWith("$seriesSlug-ep-")
  }
  val eps=episodeAnchors.mapNotNull { a ->
   val href=abs(a.attr("href"),u)?:return@mapNotNull null
   if(!belongsToSeries(href)) return@mapNotNull null
   val host=runCatching { URI(href).host.orEmpty().lowercase() }.getOrDefault("")
   val own=runCatching { URI(mainUrl).host.orEmpty().lowercase() }.getOrDefault("")
   if(host.isNotBlank()&&own.isNotBlank()&&host.removePrefix("www.")!=own.removePrefix("www.")) return@mapNotNull null
   val label=a.attr("title").ifBlank { a.text() }.trim()
   val numText=episodeNumberText(href,label)?:return@mapNotNull null
   val num=numText.toDoubleOrNull()?.toInt()?:return@mapNotNull null
   newEpisode(href){name="Episode $numText";episode=num}
  }.distinctBy { it.data }.sortedBy { episodeSortValue(it) }
  val declaredMovie=Regex("(?i)\\bMovie\\b").containsMatchIn(
   d.select(".type,.anime-type,.typez,.post-meta,.info").text()
  ) || runCatching { URI(u).path.orEmpty().contains("/movie/",true) }.getOrDefault(false)
  // Keep ambiguous detail pages as series; a temporarily missing episode widget
  // must not turn a donghua season into a one-off movie entry.
  if(eps.isNotEmpty() || !declaredMovie)return newTvSeriesLoadResponse(t,u,TvType.Anime,eps.sortedBy { episodeSortValue(it) }){posterUrl=p;this.plot=plot}
  return newMovieLoadResponse(t,u,TvType.Movie,u){posterUrl=p;this.plot=plot}
 }
 private fun findUrls(v:String,b:String):Set<String>{
  val o=linkedSetOf<String>();abs(v,b)?.let(o::add)
  val dec=runCatching { String(Base64.decode(v,Base64.DEFAULT)) }.getOrElse { runCatching { String(Base64.decode(v,Base64.URL_SAFE or Base64.DEFAULT)) }.getOrDefault("") }
  Regex("""(?:https?:)?//[^\s"'<>]+""").findAll(dec).forEach { abs(it.value,b)?.let(o::add) }
  Regex("""https?://[^\s"'<>]+""").findAll(v).forEach { abs(it.value,b)?.let(o::add) };return o
 }
 private fun isExternalPlayerUrl(raw:String):Boolean {
  val host=runCatching { URI(raw).host.orEmpty().lowercase() }.getOrDefault("")
  val own=runCatching { URI(mainUrl).host.orEmpty().lowercase() }.getOrDefault("")
  return host.isNotBlank() && host!=own && listOf("doubleclick","googlesyndication","google-analytics","facebook","instagram","twitter","disqus","gravatar","adservice","adsystem").none { host.contains(it) }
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
  val body=com.crazyslasher.common.cancellableRunCatching {
   app.get(metadataUrl,headers=mapOf(
    "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36",
    "Accept" to "application/json, text/plain, */*",
    "Accept-Language" to "en-US,en;q=0.9",
    "Origin" to if(playerId!=null) "https://geo.dailymotion.com" else "https://www.dailymotion.com"
   ),referer=referer).text
  }.getOrNull()?.takeIf { it.isNotBlank() }?:return false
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
 private suspend fun loadRumbleLinks(candidate:String,callback:(ExtractorLink)->Unit):Boolean {
  val embedId=Regex("""rumble\.com/embed/(v[a-z0-9]+)""",RegexOption.IGNORE_CASE)
   .find(candidate)?.groupValues?.getOrNull(1)?:return false
  val endpoint="https://rumble.com/embedJS/u3/?request=video&ver=2&v="+URLEncoder.encode(embedId,"UTF-8")
  val body=com.crazyslasher.common.cancellableRunCatching { app.get(endpoint,referer="https://rumble.com/").text.trim() }
   .getOrNull()?.takeIf { it.isNotBlank() && it!="false" && !it.startsWith("<") }?:return false
  val root=runCatching { JSONObject(body) }.getOrNull()?:return false
  val streams=linkedMapOf<String,String>()
  val variants=root.optJSONObject("ua")?.optJSONObject("hls")
  if(variants!=null){
   val keys=variants.keys()
   while(keys.hasNext()){
    val key=keys.next()
    val stream=variants.optJSONObject(key)?.optString("url").orEmpty()
    if(stream.startsWith("https://")||stream.startsWith("http://")) streams.putIfAbsent(key.ifBlank { "Rumble" },stream)
   }
  }
  val fallback=root.optJSONObject("u")?.optJSONObject("hls")?.optString("url").orEmpty()
  if(fallback.startsWith("https://")||fallback.startsWith("http://")) streams.putIfAbsent("Rumble",fallback)
  var emitted=false
  for((label,stream) in streams){
   callback(newExtractorLink(name,"Rumble $label",stream){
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
  var privateIdResolved = false
  val playerHosts = listOf("dailymotion.com","dai.ly","youtube.com","youtu.be","youtube-nocookie.com","rumble.com","ok.ru","odnoklassniki","filemoon","hlswish","streamwish","streamplay","gdriveplayer","drive.google","vidhide","mp4upload","dood","doodstream","streamtape","mixdrop","vidmoly","filelions","streamsb","streamhub","voe.sx","googlevideo","mega.nz","mega.co.nz","vidplay","mycloud","vidguard","streamruby","uqload","streamup","streamvid","upstream")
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
   val doc = com.crazyslasher.common.cancellableRunCatching { app.get(page,referer=if(page==start) mainUrl else start,timeout=15).document }.getOrNull() ?: return out
   com.crazyslasher.common.SiteSubtitleDiscovery.emitFromHtml(doc.html(), page, subtitleCallback)

privateIdResolved = com.crazyslasher.common.DailymotionPrivateIdResolver.resolveFromHtml(doc.html(), page, subtitleCallback, callback) || privateIdResolved

com.crazyslasher.common.DailymotionPrivateIdResolver.resolveFromHtml(doc.html(), page, subtitleCallback, callback)
   doc.select("iframe,video,source,embed,object,track,select option,[data-em],[data-embed],[data-url],[data-link],[data-server],[data-player],[data-iframe],[data-video],[data-embed-url],[data-host],[data-content],[data-src],[data-id],[data-index],[data-post],[data-nume],[data-type],[data-hash],[data-server-id],[data-player-id],[onclick],a[href],button,[role=tab]").forEach { el ->
    if(el.isPlayerNoise()) return@forEach
    val attrs = (listOf("src","data-src","data-lazy-src","data-url","data-embed","data-em","data-link","data-iframe","data-video","data-server","data-embed-url","data-player","data-host","data-id","data-index","data-post","data-nume","data-type","data-hash","data-server-id","data-player-id","data-content","value","href","onclick","content") + el.attributes().map { it.key }.filter { it.startsWith("data-") }).distinct()
    val playerContext = (listOf(el) + el.parents()).any { parent ->
     val id = parent.id().lowercase()
     id in setOf("player","embed","embed_holder","pembed") ||
      listOf("player","server","mirror","embed","watch-option","watch-option","video-container")
       .any { token -> id.contains(token) } ||
      parent.classNames().any { className ->
       val token = className.lowercase()
       token in setOf("player","player-embed","video-player","server","servers","mirror","player-list","player-options","server-tabs","watch-options","mobius","embed") ||
        listOf("player","server","mirror","embed","watch-option","video-container")
         .any { part -> token.contains(part) }
      }
    }
    for (key in attrs) {
     val raw = el.attr(key).trim()
     if (raw.isNotBlank()) {
      out.addAll(urlsFrom(raw,page))
      val isFrame = el.tagName() in setOf("iframe","video","source","embed","object")
      val isServerChoice = el.tagName()=="option" || ((el.tagName()=="a" || el.tagName()=="button" || el.attr("role")=="tab") && playerContext)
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
  val candidates = scanPage(start)
  val orderedCandidates = candidates.sortedWith(compareBy<String> { candidate ->
   when {
    candidate.contains("gdriveplayer", true) -> 0
    candidate.contains("dailymotion.com", true) || candidate.contains("dai.ly", true) -> 2
    else -> 1
   }
  })
  val found = com.crazyslasher.common.CloudStreamLinkResolver.resolveCandidatesBounded(
   orderedCandidates,subtitleCallback,callback,maxConcurrent=4
  ){ embed,subtitles,links ->
   val lower=embed.lowercase()
   val directType=when{
    Regex("""\.m3u8(?:$|[?#])""").containsMatchIn(lower) -> ExtractorLinkType.M3U8
    Regex("""\.(?:pmp4|mp4|mkv|webm)(?:$|[?#])""").containsMatchIn(lower) -> ExtractorLinkType.VIDEO
    else -> null
   }
   if(directType!=null){
    links(newExtractorLink(name,name,embed,directType){referer=start})
    true
   }else{
    val isDailymotion=lower.contains("dailymotion.com")||lower.contains("dai.ly")
    val isRumble=lower.contains("rumble.com")
    val resolved=when{
     isDailymotion -> loadDailymotionLinks(embed,subtitles,links)
     isRumble -> loadRumbleLinks(embed,links)
     else -> false
    }
    if(resolved) true
    else if(!lower.contains("youtube.com")){
     val videoId=Regex("""(?i)(?:[?&]video=|/(?:video|embed/video|crawler/video)/)([kx][A-Za-z0-9]+)""")
      .find(embed)?.groupValues?.getOrNull(1)
     val fallback=if(isDailymotion&&videoId!=null) "https://www.dailymotion.com/video/$videoId" else embed
     loadExtractorWithEmission(fallback,referer=start,subtitleCallback=subtitles,callback=links)
    }else false
   }
  }

  return found || privateIdResolved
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
