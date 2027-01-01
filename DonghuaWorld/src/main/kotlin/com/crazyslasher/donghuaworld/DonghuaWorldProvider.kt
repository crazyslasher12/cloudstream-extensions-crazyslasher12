package com.crazyslasher.donghuaworld
import android.util.Base64
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Element
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder
import java.net.URLDecoder
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
class DonghuaWorldProvider : MainAPI() {
 private fun Element.isCommunityElement():Boolean = closest(
  "#comments,.comments-area,.commentlist,.comment-list,.comment,.comment-body,.comment-author,.avatar,.profile,.user-profile,.user-avatar,.author-avatar,img.avatar,img[class*='avatar'],img[id*='avatar'],img[class*='profile'],img[class*='author'],img[class*='user'],img[src*='gravatar'],img[data-src*='gravatar'],img[src*='avatar'],img[data-src*='avatar'],.sidebar,.widget_recent_comments,nav,footer"
 ) != null

    private fun Element.isPlayerNoise(): Boolean = closest(
        "#comments,.comments-area,.commentlist,.comment-list,.comment,.comment-body,.comment-author,.comment-meta,.comment-content,.comment-form,.wpdiscuz,#wpdcom,.disqus,.avatar,.profile,.user-profile,.user-avatar,.author-avatar,img.avatar,img[class*='avatar'],img[id*='avatar'],img[class*='profile'],img[class*='author'],img[class*='user'],img[src*='gravatar'],img[data-src*='gravatar'],img[src*='avatar'],img[data-src*='avatar'],.sidebar,.widget_recent_comments,footer"
    ) != null

 override var mainUrl="https://donghuaworld.live"
 private val homeHtmlMutex = Mutex()
 private var cachedHomeHtml:Pair<Long,String>?=null
 private suspend fun getCachedHomeHtml():String = homeHtmlMutex.withLock {
  val cached=cachedHomeHtml
  if(cached!=null && System.currentTimeMillis()-cached.first<15_000L) return@withLock cached.second
  val html=app.get("$mainUrl/",referer=mainUrl,timeout=15).text
  cachedHomeHtml=System.currentTimeMillis() to html
  html
 }
 override var name="DonghuaWorld"
 override var lang="en"
 override val hasMainPage=true
 override val hasQuickSearch=true
 // Single-flight cache makes shared homepage rows safe to load concurrently.
 override var sequentialMainPage = false
 override val supportedTypes=setOf(TvType.Anime,TvType.OVA,TvType.Movie)
 override val mainPage=mainPageOf(
        "__home_hot" to "Hot Series Update",
        "__home_latest" to "Latest Release",
        "__home_recommendation" to "Recommendation",
        "__home_weekly" to "Weekly Top Series",
        "__home_monthly" to "Monthly Top Series",
        "__home_alltime" to "All-Time Top Series",
        "anime/?order=popular" to "Popular Catalogue"
 )
 private fun abs(raw:String,base:String=mainUrl):String? {
  val v=org.jsoup.parser.Parser.unescapeEntities(raw.trim(), false).replace("&amp;","&")
  if(v.isBlank()||v.startsWith("#")||v.startsWith("javascript:",true)||v.startsWith("data:",true)) return null
  return runCatching { URI(base).resolve(v).toString() }.getOrNull()?.takeIf { it.startsWith("http") }
 }
 private fun cleanSeriesTitle(raw:String):String {
  val value=raw
   .replace(Regex("""(?i)^\s*(?:(?:anime|donghua)\s*)?(?:ep(?:isode)?\.?\s*#?\s*\d+)\s*[-|:]?\s*"""), "")
   .replace(Regex("""(?i)^\s*(?:\(\s*\d{3,4}p?\s*\)|4k)\s*"""), "")
   .replace(Regex("""(?i)^\s*(?:multi-)?sub(?:titles?)?\s*[-|:]?\s*"""), "")
   .trim()
  val withoutEpisode = value.replace(
   Regex("""(?i)\s*[-|:]?\s*(?:episode|ep\.?)\s*#?\s*\d+(?:\.\d+)?(?:\s*\(\s*(?:\d{3,4}p?|4k)\s*\))?(?:\s+multi-subtitles?)?\s*$"""),
   ""
  ).trim()
  val words = withoutEpisode.split(Regex("""\s+""")).filter { it.isNotBlank() }
  // The homepage can concatenate a poster title and its linked title.
  // Collapse only an exactly repeated multi-word prefix, keeping season suffixes.
  for (length in (words.size / 2) downTo 2) {
   val first = words.take(length).joinToString(" ")
   val second = words.drop(length).take(length).joinToString(" ")
   if (first.equals(second, true)) {
    return (words.take(length) + words.drop(length * 2)).joinToString(" ").trim()
     .ifBlank { raw.trim() }
   }
  }
  return withoutEpisode.ifBlank { raw.trim() }
 }
 private fun title(e:Element):String {
  val raw=e.selectFirst(".tt,.entry-title,.post-title,h2,h3")?.text()?.trim()?.takeIf { it.isNotBlank() }
   ?: e.selectFirst("img")?.let { it.attr("alt").ifBlank { it.attr("title") } }?.takeIf { it.isNotBlank() }
   ?: e.selectFirst("a[title]")?.attr("title")?.takeIf { it.isNotBlank() }
   ?: e.selectFirst("a")?.text()?.trim().orEmpty()
  return cleanSeriesTitle(raw)
 }
 private fun poster(e:Element,b:String):String? {
  val candidates=linkedSetOf<String>()
  val image=e.select("img").firstOrNull { !it.isCommunityElement() }
  if(image!=null) {
   listOf(
    "data-src","data-lazy-src","data-original","data-original-src","data-lazy",
    "data-cfsrc","data-echo","data-image","data-image-url","data-thumb",
    "data-thumb-url","data-poster","data-poster-url","data-cover","data-cover-url",
    "data-img","data-img-src","src"
   ).forEach { key -> image.attr(key).takeIf { it.isNotBlank() }?.let(candidates::add) }
   listOf("data-srcset","data-lazy-srcset","srcset").forEach { key ->
    image.attr(key).split(",").forEach { entry ->
     entry.trim().substringBefore(" ").takeIf { it.isNotBlank() }?.let(candidates::add)
    }
   }
  }
  (listOf(e)+e.select("[style],[data-bg],[data-bg-src],[data-background-image]")).forEach { node ->
   listOf("data-bg","data-bg-src","data-background-image","data-image","data-image-src","style").forEach { key ->
    val raw=node.attr(key).trim()
    if(raw.isNotBlank()) {
     val cssUrl=Regex("""(?i)url\(\s*['"]?([^'")]+)['"]?\s*\)""")
      .find(raw)?.groupValues?.getOrNull(1)
     if(cssUrl!=null) candidates.add(cssUrl)
     else if(key!="style") candidates.add(raw)
    }
   }
  }
  return candidates.firstNotNullOfOrNull { abs(it,b) }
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
 private fun homepageSectionCards(d:org.jsoup.nodes.Document,sectionName:String,pageUrl:String):List<SearchResponse>{
  // The site's home sections are heading-led widgets. Do not pass a broad
  // wrapper through the catalogue selector: the homepage uses a different
  // card nesting from archive/search pages, and the first matching selector
  // can silently return only a subset (or none) of the latest episode cards.
  val heading=d.select("h1,h2,h3,h4,h5,.section-title,.widget-title,.title").firstOrNull {
   it.text().trim().equals(sectionName,true)
  } ?: return emptyList()
  val wrapper=heading.parents().firstOrNull { parent ->
   parent.select("a[href*='-episode-'],a[href*='/series/']").size>=2 &&
    parent.select("h1,h2,h3,h4,h5,.section-title,.widget-title,.title").count {
     it.text().trim().equals(sectionName,true)
    }==1
  } ?: heading.parent() ?: heading
  val anchors=wrapper.select("a[href*='-episode-'],a[href*='/series/']")
  val out=mutableListOf<SearchResponse>()
  // A site may intentionally repeat a recommendation in different cards.
  // Deduplicate the poster/title anchors inside each card, not separate cards
  // that happen to point to the same series.
  val seenCards=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Element,Boolean>())
  for(a in anchors){
   // Exclude heading and "view all" anchors from catalogue cards.
   if(a.closest("h1,h2,h3,h4,h5,.section-title,.widget-title,.title")!=null) continue
   if(a.isCommunityElement()) continue
   val u=abs(a.attr("href"),pageUrl)?:continue
   val path=runCatching { URI(u).path.orEmpty() }.getOrDefault("")
   if(!path.contains("/series/") && !Regex("""-episode-\d+/?$""").containsMatchIn(path)) continue
   val card=a.parents().firstOrNull { parent ->
    (parent.tagName()=="article" || listOf("bs","bsx","item","anime-card","anime-list-item").any { parent.hasClass(it) }) &&
     parent.select("a[href*='-episode-'],a[href*='/series/']").isNotEmpty()
   } ?: a
   if(card.isCommunityElement() || !seenCards.add(card)) continue
   val raw=card.selectFirst(".tt,.entry-title,.post-title,h2,h3")?.text()?.trim()
    ?.takeIf { it.isNotBlank() }
    ?: card.selectFirst("img")?.let { it.attr("alt").ifBlank { it.attr("title") } }
     ?.takeIf { it.isNotBlank() }
    ?: a.attr("title").takeIf { it.isNotBlank() }
    ?: a.text().trim()
   val clean=cleanSeriesTitle(raw)
   // A broad section wrapper can be selected when the theme has no distinct
   // card container. Never turn the widget heading into an anime result.
   if(clean.isBlank() || clean.length>180 ||
      clean.equals(sectionName,true) ||
      clean.equals("Latest Releases",true) ||
      clean.equals("Latest Release",true) ||
      clean.equals("Hot Series Update",true) ||
      clean.equals("Recommendation",true)) continue
   out.add(newAnimeSearchResponse(clean,u){
    posterUrl=poster(card,pageUrl)
    addDubStatus(dubExist=false,subExist=true)
   })
  }
  return out.distinctBy { it.url }
 }
 private fun homepageRankingCards(d:org.jsoup.nodes.Document,range:String,pageUrl:String):List<SearchResponse>{
  // The site's real Weekly / Monthly / All tabs are server-rendered in
  // #wpop-items; keep each tab as its own CloudStream homepage row.
  val out=linkedMapOf<String,SearchResponse>()
  for(card in d.select("#wpop-items .wpop-$range li")){
   val titleAnchor=card.selectFirst(".leftseries h4 a.series[href],h4 a[href],a.series[href]")?:continue
   val u=abs(titleAnchor.attr("href"),pageUrl)?:continue
   val raw=titleAnchor.text().trim().ifBlank {
    card.selectFirst("img")?.let { it.attr("alt").ifBlank { it.attr("title") } }.orEmpty()
   }
   val clean=cleanSeriesTitle(raw)
   if(clean.isBlank()||clean.length>180) continue
   out.putIfAbsent(u,newAnimeSearchResponse(clean,u){
    posterUrl=poster(card,pageUrl)
    addDubStatus(dubExist=false,subExist=true)
   })
  }
  return out.values.toList()
 }
 override suspend fun getMainPage(page:Int,request:MainPageRequest):HomePageResponse{
  val p=request.data.trim('/')
  val section=p.startsWith("__home_")
  val u=if(section) "$mainUrl/" else when {
   page<=1&&p.isBlank()->"$mainUrl/"
   page<=1->"$mainUrl/$p"
   p.isBlank()->"$mainUrl/page/$page/"
   else->{
    // Keep pagination in the path, ahead of query parameters.
    val parts=p.split("?",limit=2)
    val path=parts[0].trimEnd('/')
    val query=parts.getOrNull(1)?.let { "?$it" }.orEmpty()
    "$mainUrl/$path/page/$page/$query"
   }
  }
  val d=if(section) org.jsoup.Jsoup.parse(getCachedHomeHtml(),u) else app.get(u,referer=mainUrl).document
  val items=when(p){
   "__home_hot"->homepageSectionCards(d,"Hot Series Update",u)
   "__home_latest"->homepageSectionCards(d,"Latest Release",u)
   "__home_recommendation"->homepageSectionCards(d,"Recommendation",u)
   "__home_weekly"->homepageRankingCards(d,"weekly",u)
   "__home_monthly"->homepageRankingCards(d,"monthly",u)
   "__home_alltime"->homepageRankingCards(d,"alltime",u)
   else->cards(d.toString(),u)
  }
  val hasNext=if(section) false else d.selectFirst("a.next,a[rel=next],.pagination a")!=null||items.size>=12
  return newHomePageResponse(request.name,items,hasNext)
 }
 override suspend fun search(query:String):List<SearchResponse>{
  if(query.isBlank())return emptyList(); val q=URLEncoder.encode(query.trim(),"UTF-8")
  for(u in listOf("$mainUrl/?s=$q","$mainUrl/search?q=$q","$mainUrl/?search=$q")){
   val r=com.crazyslasher.common.cancellableRunCatching { cards(app.get(u,referer=mainUrl).text,u) }.getOrDefault(emptyList())
   if(r.isNotEmpty())return r.distinctBy { it.url }
  }; return emptyList()
 }
 override suspend fun quickSearch(query:String)=search(query)
 override suspend fun load(url:String):LoadResponse?{
  val u=abs(url)?:return null
  val d=app.get(u,referer=mainUrl).document
  val rawTitle=d.selectFirst("h1.entry-title,h1.post-title,h1")?.text()?.trim()?.takeIf { it.isNotBlank() }
   ?:d.selectFirst("meta[property=og:title]")?.attr("content")?.trim()?.takeIf { it.isNotBlank() }?:return null
  val currentPath=runCatching { URI(u).path.orEmpty() }.getOrDefault("")
  val isSeriesPage=currentPath.contains("/series/",true)
  val episodeNumberText=Regex("""(?i)(?:-episode-|/episode/)(\d+(?:\.\d+)?)""")
   .find(currentPath)?.groupValues?.getOrNull(1)
  val episodeNumber=episodeNumberText?.toDoubleOrNull()?.toInt()
  val seriesAnchor=if(isSeriesPage) null else d.select("a[href*='/series/']").firstOrNull { a ->
   val label=cleanSeriesTitle(a.text().trim())
   label.isNotBlank() && (rawTitle.contains(label,true) || label.contains(cleanSeriesTitle(rawTitle),true))
  } ?: d.select("a[href*='/series/']").firstOrNull()
  // The episode page can omit its series anchor. Reconstruct the site's
  // canonical /series/ archive from its <series>-episode-<number> slug.
  val episodeSlug=currentPath.trimEnd('/').substringAfterLast('/').lowercase()
  val derivedSeriesSlug=Regex("""^(.*?)-episode-\d+(?:\.\d+)?$""")
   .find(episodeSlug)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }
  val derivedSeriesUrl=derivedSeriesSlug?.let { abs("/series/$it/",u)?.trimEnd('/') }
  val categoryUrl=if(isSeriesPage) u.trimEnd('/')
   else abs(seriesAnchor?.attr("href").orEmpty(),u)?.trimEnd('/') ?: derivedSeriesUrl
  val seriesTitle=cleanSeriesTitle(
   seriesAnchor?.text()?.trim()?.takeIf { it.isNotBlank() }
    ?: rawTitle
  )
  val poster=abs(d.selectFirst("meta[property=og:image]")?.attr("content").orEmpty(),u)
  val plot=d.selectFirst("meta[property=og:description]")?.attr("content")
   ?:d.selectFirst(".entry-content,.description,.desc,.synopsis")?.text()
  // The live theme exposes the full episode table on both the /series/ page
  // and the episode page's "All Episodes" panel. Read both; do not depend on
  // the short Prev/Next related-episode strip or a fixed 50-item limit.
  val archiveDoc=if(categoryUrl.isNullOrBlank() || categoryUrl==u.trimEnd('/')) d
   else com.crazyslasher.common.cancellableRunCatching { app.get(categoryUrl,referer=u).document }.getOrNull() ?: d
  val episodeDocs=if(archiveDoc===d) listOf(d) else listOf(d,archiveDoc)
  val categorySlug=categoryUrl?.substringAfterLast('/')?.lowercase().orEmpty()
  val titleSlug=seriesTitle.lowercase()
   .replace(Regex("""[^a-z0-9]+"""),"-").trim('-')
  val ownHost=runCatching { URI(u).host.orEmpty().lowercase().removePrefix("www.") }.getOrDefault("")
  val episodeMap=linkedMapOf<String,Episode>()
  for(doc in episodeDocs){
   val anchors=doc.select(
    ".eplister a[href],.episodelist a[href],.episodes-list a[href],.episode-list a[href],"+
    ".episodes a[href],.list-episode a[href],.ep-list a[href],"+
    "a[href*='-episode-'],a[href*='/episode/']"
   )
   for(a in anchors){
    if(a.isCommunityElement()) continue
    val href=abs(a.attr("href"),u)?:continue
    if(href==u || href.contains("/page/") || href.contains("/genre") ||
       href.contains("/tag/") || href.contains("/author/") || href.contains("/category/")) continue
    val uri=runCatching { URI(href) }.getOrNull()?:continue
    val host=uri.host.orEmpty().lowercase().removePrefix("www.")
    if(host.isNotBlank() && ownHost.isNotBlank() && host!=ownHost) continue
    val path=uri.path.orEmpty().lowercase()
    val slug=path.trimEnd('/').substringAfterLast('/')
    val label=a.selectFirst(".epl-title,.ep-title,.title,h3,h4")?.text()?.trim()
     ?.takeIf { it.isNotBlank() } ?: a.attr("title").ifBlank { a.text() }.trim()
    val belongs=categorySlug.isBlank() ||
     slug.startsWith("$categorySlug-") ||
     slug.startsWith("$titleSlug-") ||
     label.contains(seriesTitle,true)
    if(!belongs) continue
    val numberMatch=Regex("""(?i)(?:episode|ep\.?)[^0-9]*(\d+(?:\.\d+)?)""")
     .find("$label $path")
     ?:Regex("""(?i)(?:-episode-|/episode/)(\d+(?:\.\d+)?)""").find(path)
    val numberText=numberMatch?.groupValues?.getOrNull(1)
     ?:listOf("data-num","data-episode","data-ep").asSequence()
      .mapNotNull { a.attr(it).takeIf { value -> value.isNotBlank() } }.firstOrNull()
     ?:continue
    val number=numberText.toDoubleOrNull()?.toInt()?:continue
    if(number<1) continue
    episodeMap.putIfAbsent(href,newEpisode(href){
     name="Episode $numberText"
     episode=number
     season=1
    })
   }
  }
  // Some recent theme builds render the newest archive entry as a plain
  // title/date anchor rather than inside the older episode-list selectors.
  // Recover only links whose slug is an exact match for this series plus an
  // explicit episode number; this avoids importing unrelated recommendations.
  for(doc in episodeDocs){
   for(a in doc.select("a[href]")){
    if(a.isCommunityElement()) continue
    val href=abs(a.attr("href"),u)?:continue
    val uri=runCatching { URI(href) }.getOrNull()?:continue
    val host=uri.host.orEmpty().lowercase().removePrefix("www.")
    if(host.isNotBlank() && ownHost.isNotBlank() && host!=ownHost) continue
    val slug=uri.path.orEmpty().trimEnd('/').substringAfterLast('/').lowercase()
    val seriesPrefix=when {
     categorySlug.isNotBlank() -> categorySlug
     titleSlug.isNotBlank() -> titleSlug
     else -> continue
    }
    if(!slug.startsWith("$seriesPrefix-episode-")) continue
    val numberText=Regex("""-episode-(\d+(?:\.\d+)?)$""")
     .find(slug)?.groupValues?.getOrNull(1) ?: continue
    val number=numberText.toDoubleOrNull()?.toInt() ?: continue
    if(number<1) continue
    episodeMap.putIfAbsent(href,newEpisode(href){
     name="Episode $numberText"
     episode=number
     season=1
    })
   }
  }
  // An episode post must never be exposed as a movie merely because the theme
  // omitted its episode table in a particular response.
  if(episodeMap.isEmpty() && episodeNumber!=null){
   episodeMap[u]=newEpisode(u){name="Episode " + (episodeNumberText ?: episodeNumber);episode=episodeNumber;season=1}
  }
  val isExplicitMovie=Regex("""(?i)\bmovie\b""").containsMatchIn(
   d.selectFirst(".type,.anime-type,.info")?.text().orEmpty()
  ) && !isSeriesPage && episodeNumber==null
  if(episodeMap.isNotEmpty() || isSeriesPage || episodeNumber!=null || categoryUrl!=null){
   val responseUrl=categoryUrl?.takeIf { it.isNotBlank() } ?: u
   return newTvSeriesLoadResponse(seriesTitle,responseUrl,TvType.Anime,
    episodeMap.values.sortedBy {
      Regex("""(?i)episode\s+(\d+(?:\.\d+)?)""").find(it.name.orEmpty())
       ?.groupValues?.getOrNull(1)?.toDoubleOrNull() ?: it.episode?.toDouble() ?: Double.POSITIVE_INFINITY
     }
   ){posterUrl=poster;this.plot=plot}
  }
  if(!isExplicitMovie){
   return newTvSeriesLoadResponse(seriesTitle,u,TvType.Anime,emptyList()){
    posterUrl=poster;this.plot=plot
   }
  }
  return newMovieLoadResponse(seriesTitle,u,TvType.Movie,u){posterUrl=poster;this.plot=plot}
 }
 private fun findUrls(v:String,b:String):Set<String>{
  val o=linkedSetOf<String>()
  fun inspect(raw:String){
   if(raw.isBlank()) return
   val cleaned=raw.trim().replace("\\/","/").replace("&amp;","&").replace("&#038;","&")
   abs(cleaned,b)?.let(o::add)
   Regex("""(?:https?:)?//[^\s"'<>]+""").findAll(cleaned).forEach {
    abs(it.value.trimEnd(')',',',';','\\'),b)?.let(o::add)
   }
   // Encoded payloads can contain a whole iframe document rather than a URL.
   // Parse it so relative src/value/data attributes are recovered as well.
   runCatching {
    val embedded=org.jsoup.Jsoup.parse(cleaned,b)
    embedded.select("iframe[src],iframe[data-src],frame[src],a[href],source[src],video[src],[value],[data-value],[data-em],[data-url],[data-embed],[data-iframe],[data-player]").forEach { node ->
     listOf("src","data-src","href","value","data-value","data-em","data-url","data-embed","data-iframe","data-player")
      .map { node.attr(it).trim() }.filter { it.isNotBlank() }.forEach { value ->
       abs(value,b)?.let(o::add)
       Regex("""(?:https?:)?//[^\s"'<>]+""").findAll(value).forEach { match ->
        abs(match.value.trimEnd(')',',',';','\\'),b)?.let(o::add)
       }
      }
    }
   }
  }
  inspect(v)
  val decoded=linkedSetOf<String>()
  listOf(Base64.DEFAULT,Base64.URL_SAFE or Base64.DEFAULT).forEach { flags ->
   runCatching { String(Base64.decode(v.trim(),flags),Charsets.UTF_8) }
    .getOrNull()?.takeIf { it.isNotBlank() && it!=v }?.let(decoded::add)
  }
  Regex("""(?i)(?:atob\s*\(\s*['"])?([A-Za-z0-9+/_=-]{32,})""").findAll(v).forEach { match ->
   val token=match.groupValues[1]
   listOf(Base64.URL_SAFE or Base64.DEFAULT,Base64.DEFAULT).forEach { flags ->
    runCatching { String(Base64.decode(token,flags),Charsets.UTF_8) }
     .getOrNull()?.takeIf { it.isNotBlank() && it!=token }?.let(decoded::add)
   }
  }
  decoded.forEach(::inspect)
  return o
 }
 private suspend fun loadOdyseeLinks(
  candidate:String,
  pageUrl:String,
  linkLabel:String,
  subtitleCallback:(SubtitleFile)->Unit,
  callback:(ExtractorLink)->Unit
 ):Boolean {
  // Call the provider-owned resolver directly. This avoids CloudStream's
  // generic Odysee extractor taking precedence over the site-specific
  // signed-embed handling, while retaining the server label from the page.
  val resolvedLinks = mutableListOf<ExtractorLink>()
  fun collectResolvedLink(link: ExtractorLink) {
   resolvedLinks.add(link)
  }
  // Pass the signed embed URL through unchanged. The shared resolver reads
  // its VideoObject contentUrl (including /api/v3/streams/free/) and keeps
  // the original signature, timestamp and referral parameters intact.
  val extractorUrl=candidate
  val extractor=OdyseeExtractor(
   if(extractorUrl.contains("lbry.tv",true)) "https://lbry.tv" else "https://odysee.com"
  )
  com.crazyslasher.common.cancellableRunCatching {
   extractor.getUrl(extractorUrl,pageUrl,subtitleCallback,::collectResolvedLink)
  }
  var found=false
  for (link in resolvedLinks) {
   val displayLabel = if (linkLabel.equals(link.name, ignoreCase = true)) {
    linkLabel
   } else {
    "$linkLabel · ${link.name}"
   }
   callback(newExtractorLink(name,displayLabel,link.url,link.type) {
    referer=link.referer
    headers=link.headers
    quality=link.quality
   })
   found=true
  }
  return found
 }
 private suspend fun loadDailymotionLinks(
  candidate:String,
  pageUrl:String,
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
  val body=com.crazyslasher.common.cancellableRunCatching { app.get(metadataUrl,referer=referer).text }.getOrNull()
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

private suspend fun loadDonghuaWorldDarkPlayer(
  playerUrl:String,
  pageUrl:String,
  subtitleCallback:(SubtitleFile)->Unit,
  callback:(ExtractorLink)->Unit
):Boolean {
  val html=com.crazyslasher.common.cancellableRunCatching { app.get(playerUrl,referer=pageUrl,timeout=15).text }
    .getOrNull()?.replace("\\/", "/") ?: return false
  val rumbleReferer="https://rumble.com/"
  val headers=mapOf("Referer" to rumbleReferer)
  var found=false
  val master=Regex(""""file"\s*:\s*"(https://rumble\.com/hls-vod/[^"]+\.m3u8[^"]*)"""",RegexOption.IGNORE_CASE)
    .find(html)?.groupValues?.getOrNull(1)
  if(!master.isNullOrBlank()) {
    val variants=runCatching {
      M3u8Helper.generateM3u8(
        source=name,
        streamUrl=master,
        referer=rumbleReferer,
        headers=headers,
        name="Dark Player · Rumble"
      )
    }.getOrDefault(emptyList())
    if(variants.isNotEmpty()) {
      for (link in variants) {
        callback(newExtractorLink(name,"Dark Player · Rumble ${link.quality}p",link.url,link.type) {
          referer=rumbleReferer
          this.headers=headers
          quality=link.quality
        })
      }
    } else {
      callback(newExtractorLink(name,"Dark Player · Rumble",master,ExtractorLinkType.M3U8) {
        referer=rumbleReferer
        this.headers=headers
      })
    }
    found=true
  }
  val mp4Pattern=Regex(""""file"\s*:\s*"(https://hugh\.cdn\.rumble\.cloud/[^"]+)"\s*,\s*"type"\s*:\s*"video/mp4"\s*,\s*"label"\s*:\s*"([^"]+)"""",RegexOption.IGNORE_CASE)
  for(match in mp4Pattern.findAll(html)) {
    val url=match.groupValues[1]
    val label=match.groupValues[2]
    callback(newExtractorLink(name,"Dark Player · Rumble ${label}",url,ExtractorLinkType.VIDEO) {
      referer=rumbleReferer
      this.headers=headers
      quality=label.filter { it.isDigit() }.toIntOrNull() ?: Qualities.Unknown.value
    })
    found=true
  }
  val subtitlePattern=Regex("""\{"file"\s*:\s*"(https:[^"]+\.vtt)"\s*,\s*"label"\s*:\s*"([^"]+)"\}""",RegexOption.IGNORE_CASE)
  for(match in subtitlePattern.findAll(html)) {
    subtitleCallback(newSubtitleFile(cleanSubtitleLabel(match.groupValues[2]),match.groupValues[1]))
  }
  return found
}

private suspend fun loadDarkRumbleWrapper(
  wrapperUrl:String,
  subtitleCallback:(SubtitleFile)->Unit,
  callback:(ExtractorLink)->Unit
):Boolean {
  val id=Regex("""(?i)^https?://playi\.donghuaworld\.com/(v[a-z0-9]{4,12})/?(?:[?#].*)?$""")
    .find(wrapperUrl)?.groupValues?.getOrNull(1) ?: return false
  val links=mutableListOf<ExtractorLink>()
  loadExtractorWithEmission(
    "https://rumble.com/embed/$id/",
    referer=wrapperUrl,
    subtitleCallback=subtitleCallback,
    callback={ link -> links.add(link) }
  )
  for(link in links) {
    callback(newExtractorLink(name,"Dark Player · Rumble",link.url,link.type) {
      referer=link.referer
      headers=link.headers
      quality=link.quality
    })
  }
  return links.isNotEmpty()
}

private suspend fun collectNestedPlayerMirrors(
  startUrl:String,
  pageUrl:String,
  maxDepth:Int=3
 ):Set<String>{
  val discovered=linkedSetOf<String>()
  val visited=linkedSetOf<String>()
  suspend fun visit(current:String,referer:String,depth:Int){
   if(depth>maxDepth || visited.size>=24 || !visited.add(current)) return
   val response=com.crazyslasher.common.cancellableRunCatching { app.get(current,referer=referer,timeout=8) }.getOrNull() ?: return
   val html=response.text
   val doc=runCatching { org.jsoup.Jsoup.parse(html,current) }.getOrNull() ?: return
   val childFrames=linkedSetOf<String>()
   doc.select("iframe[src],iframe[data-src],iframe[data-lazy-src],frame[src],[data-iframe],[data-embed-url]").forEach { node ->
    listOf("src","data-src","data-lazy-src","data-iframe","data-embed-url").forEach { key ->
     val raw=node.attr(key).trim()
     if(raw.isNotBlank()){
      findUrls(raw,current).forEach { child ->
       if(child!=current && child !in visited) childFrames.add(child)
      }
     }
    }
   }
   // Some wrappers write their next iframe into inline JavaScript after load.
   doc.select("script").forEach { script ->
    val js=script.data().ifBlank { script.html() }.replace("\\/","/").replace("&amp;","&")
    if(Regex("""(?i)(iframe|odysee|lbry|player|embed)""").containsMatchIn(js)){
     findUrls(js,current).forEach { child ->
      if(child.contains("odysee.com",true)||child.contains("lbry.tv",true)){
       discovered.add(child)
      } else if(child !in visited && child!=current) childFrames.add(child)
     }
    }
   }
   childFrames.take(6).forEach { child ->
    if(child.contains("odysee.com",true)||child.contains("lbry.tv",true)){
     discovered.add(child)
    } else if(depth<maxDepth) {
     // Only follow iframe handoffs, never arbitrary page links. The current
     // wrapper is the Referer for the next hop.
     visit(child,current,depth+1)
    }
   }
   // Also catch a direct Odysee URL present in HTML attributes or encoded data.
   if(Regex("""(?i)(odysee\.com|lbry\.tv)""").containsMatchIn(html)){
    findUrls(html,current).filter {
     it.contains("odysee.com",true)||it.contains("lbry.tv",true)
    }.forEach(discovered::add)
   }
  }
  visit(startUrl,pageUrl,0)
  return discovered
 }
 override suspend fun loadLinks(data:String,isCasting:Boolean,subtitleCallback:(SubtitleFile)->Unit,callback:(ExtractorLink)->Unit):Boolean{
  val u=abs(data)?:return false
  // A remote page failure must not escape as a CloudStream "remote error"
  // and abort the entire episode's player list. Retry once with browser headers.
  val pageResponse=com.crazyslasher.common.cancellableRunCatching {
   app.get(u,referer=mainUrl,timeout=15)
  }.recoverCatching {
   app.get(u,referer=mainUrl,headers=mapOf(
    "User-Agent" to "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36",
    "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"
   ),timeout=20)
  }.getOrNull() ?: return false
  val d=pageResponse.document
  com.crazyslasher.common.SiteSubtitleDiscovery.emitFromHtml(d.html(), u, subtitleCallback)

val privateIdResolved = com.crazyslasher.common.DailymotionPrivateIdResolver.resolveFromHtml(d.html(), u, subtitleCallback, callback)

  val mirrors=linkedSetOf<String>()
  val mirrorLabels=linkedMapOf<String,String>()
  // Donghua World exposes several independent server choices (DM Player,
  // Dark Server and AV Player). Some theme versions store the embed payload
  // in data-em or select-option values instead of a visible iframe.
  d.select(
   "iframe[src],iframe[data-src],video[src],source[src],a[href],button,select option,"+
    ".mirror a,.server a,.servers a,.player-list a,[data-em],[data-src],[data-url],"+
    "[data-embed],[data-hash],[data-link],[data-iframe],[data-video],[data-server],"+
    "[data-embed-url],[data-player],[data-host],[data-id],[data-index],[data-post],[data-nume],[data-type],[data-hash],[data-content],[onclick],[role=tab]"
  ).filterNot { it.isPlayerNoise() }.forEach { e ->
   val label=(e.text()+" "+e.attr("title")+" "+e.attr("aria-label")).lowercase()
   val playerAttrs=listOf("data-em","data-link","data-iframe","data-video","data-server","data-embed-url","data-player","data-host","data-id","data-index","data-post","data-nume","data-type","data-hash","data-content") + e.attributes().map { it.key }.filter { it.startsWith("data-") }
   val inServerMenu=(listOf(e)+e.parents()).any { parent ->
    parent.hasClass("mirror") || parent.hasClass("server") || parent.hasClass("servers") || parent.hasClass("player-list")
   }
   // Some site versions expose Odysee as a plain anchor labelled "iframe".
   // Detect the signed destination by host, not by the visible label.
   val isOdyseeTarget=listOf("href","src","data-src","data-url","data-embed","data-em")
    .any { attribute ->
     val value=e.attr(attribute)
     value.contains("odysee.com",true) || value.contains("lbry.tv",true)
    }
   val relevant=e.tagName() in listOf("iframe","video","source","option") || inServerMenu ||
    listOf("server","dailymotion","ok.ru","rumble","gdrive","player","dark","av","odysee","lbry").any { label.contains(it) } ||
    isOdyseeTarget || playerAttrs.any { e.hasAttr(it) }
   val playerLabel=e.text().trim().ifBlank { e.attr("title").trim() }
    .ifBlank { e.attr("aria-label").trim() }
   if(relevant)listOf("src","data-src","data-url","data-embed","data-hash","data-em","data-link","data-iframe","data-video","data-server","data-embed-url","data-player","data-host","href","onclick","value")
    .map { e.attr(it) }.filter { it.isNotBlank() }.forEach { raw ->
     findUrls(raw,u).forEach { candidate ->
      mirrors.add(candidate)
      val fromServerControl=(listOf(e)+e.parents()).any { parent ->
       parent.hasClass("server-item") || parent.hasClass("server") || parent.hasClass("player-option")
      }
      if((e.tagName()=="option" || fromServerControl) && playerLabel.length in 2..60)
       mirrorLabels.putIfAbsent(candidate,playerLabel)
     }
    }
  }
  d.select("script").forEach { script ->
   val scriptText=script.data().ifBlank { script.html() }.replace("\\/","/").replace("&amp;","&")
   if(Regex("""(?i)(dailymotion\.com|dai\.ly|rumble\.com|odysee\.com|lbry\.tv|ok\.ru|odnoklassniki|filemoon|streamwish|streamtape|vidhide|vidmoly|filelions|mp4upload|dood|mixdrop|voe\.sx|streamsb|streamhub|gdriveplayer|googlevideo|mega\.nz|uqload|vidplay|mycloud|vidguard|streamruby)""").containsMatchIn(scriptText))
    mirrors.addAll(findUrls(scriptText,u))
  }
  // The site's visible player can be only the default iframe. Its server
  // selector is often populated by WordPress AJAX after a server tab is chosen.
  // Recover the selector metadata and ask the same player endpoint for each
  // advertised server instead of treating the first iframe as the only source.
  val ajaxEndpoint=abs("/wp-admin/admin-ajax.php",u)
  val playerNodes=d.select(
   "[data-post],[data-nume],[data-type],[data-player],[data-server],[data-id],[data-nonce],"+
    ".play-box,.play-item,.player-option,.server-item,.server-tab,[onclick],"+
    "select[name*=player],select[name*=server],select[data-post],select[data-id],"+
    ".play-box select,.player select,.servers select,.server select,.player-list select,"+
    "select option,select[data-post] option,select[data-id] option,select[name*=player] option,select[name*=server] option,"+
    ".play-box option,.player option,.servers option,.server option,.player-list option"
  ).filterNot { it.isPlayerNoise() }
  val nonce=Regex("""(?i)(?:nonce|_wpnonce)\s*[:=]\s*['"]([^'"]+)""")
   .find(d.html())?.groupValues?.getOrNull(1).orEmpty()
  for(node in playerNodes.take(60)){
   val label=(node.text()+" "+node.attr("title")+" "+node.attr("class")+" "+node.attr("onclick")).lowercase()
   val ancestors=listOf(node)+node.parents()
   // Some themes keep the post ID on SELECT and the server ID only on OPTION.
   // Resolve both together so a hidden second player is not lost.
   val context=ancestors.firstOrNull { it.hasAttr("data-post") || it.hasAttr("data-id") ||
    it.hasAttr("data-nume") || it.hasAttr("data-server") || it.hasAttr("data-type") } ?: node
   if(label.isBlank() && node.attributes().size()<2 && context===node) continue
   val post=node.attr("data-post").ifBlank { node.attr("data-id") }
    .ifBlank { context.attr("data-post").ifBlank { context.attr("data-id") } }
   val optionValue=if(node.tagName()=="option") node.attr("value") else ""
   val nume=node.attr("data-nume").ifBlank { node.attr("data-server") }
    .ifBlank { context.attr("data-nume").ifBlank { context.attr("data-server") } }
    .ifBlank { optionValue }
   val type=node.attr("data-type").ifBlank { context.attr("data-type") }.ifBlank { if (runCatching { val path=URI(u).path.orEmpty(); path.contains("-episode-",true) || path.contains("/episode/",true) || path.contains("/series/",true) }.getOrDefault(false)) "tv" else "movie" }
   val nodeNonce=node.attr("data-nonce").ifBlank { context.attr("data-nonce") }.ifBlank { nonce }
   val candidateValues=listOf(post,nume,node.attr("data-player"),node.attr("data-server"),optionValue,context.attr("data-player"),context.attr("data-server"))
      candidateValues.filter { it.isNotBlank() }.forEach { mirrors.addAll(findUrls(it,u)) }
   if(ajaxEndpoint!=null && post.isNotBlank() && nume.isNotBlank()){
    val payloads=listOf(
     mapOf("action" to "doo_player_ajax","post" to post,"nume" to nume,"type" to type),
     mapOf("action" to "player_ajax","post" to post,"nume" to nume,"type" to type)
    )
    for(payload in payloads){
     val beforeCount=mirrors.size
     val requestData=if(nodeNonce.isBlank()) payload else payload + ("nonce" to nodeNonce)
     val body=com.crazyslasher.common.cancellableRunCatching {
      app.post(ajaxEndpoint,referer=u,data=requestData,timeout=8).text
     }.getOrDefault("")
     if(body.isBlank()) continue
     val responseDoc=org.jsoup.Jsoup.parse(body,u)
     responseDoc.select("iframe[src],iframe[data-src],video[src],source[src],a[href],[data-src],[data-url],[data-embed]").forEach { candidate ->
      listOf("src","data-src","data-url","data-embed","href").map { candidate.attr(it) }
       .filter { it.isNotBlank() }.forEach { mirrors.addAll(findUrls(it,u)) }
     }
     mirrors.addAll(findUrls(body,u))
     if(mirrors.size>beforeCount) break
    }
   }
  }
  // A visible "Dark Player" can itself be only a wrapper. Walk a small,
  // bounded iframe chain so its actual Odysee child is discovered and resolved.
  val wrapperCandidates=mirrors.filter { candidate ->
   !candidate.contains("odysee.com",true) && !candidate.contains("lbry.tv",true) &&
    !candidate.contains("dailymotion.com",true) && !candidate.contains("dai.ly",true) &&
    !candidate.contains("rumble.com",true) && !candidate.contains("ok.ru",true)
  }.take(6)
  for(wrapper in wrapperCandidates){
   runCatching {
    mirrors.addAll(collectNestedPlayerMirrors(wrapper,u))
   }
  }
  val orderedMirrors = mirrors.sortedWith(compareBy<String> { candidate ->
   val host = runCatching { URI(candidate).host.orEmpty().lowercase() }.getOrDefault("")
   when {
    host == "playing.donghuaworld.in" || host.endsWith(".playing.donghuaworld.in") ||
     host == "playi.donghuaworld.com" -> -1
    candidate.contains("rumble.com",true) || candidate.contains("ok.ru",true) ||
     candidate.contains("odnoklassniki",true) -> 0
    candidate.contains("odysee.com",true) || candidate.contains("lbry.tv",true) -> 1
    candidate.contains("dailymotion.com",true) || candidate.contains("dai.ly",true) -> 2
    else -> 3
   }
  }).filterNot { it.contains("youtube.com") || it.contains("disqus.com") }
  val found = com.crazyslasher.common.CloudStreamLinkResolver.resolveCandidatesBounded(
   orderedMirrors,subtitleCallback,callback,maxConcurrent=4
  ){ m,subtitles,links ->
   try {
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
     val isOdysee=m.contains("odysee.com",true)||m.contains("lbry.tv",true)
     val host=runCatching { URI(m).host.orEmpty().lowercase() }.getOrDefault("")
     val isDarkPlayer=host=="playing.donghuaworld.in" || host.endsWith(".playing.donghuaworld.in") ||
      host=="playi.donghuaworld.com"
     val darkResolved=when {
      host=="playing.donghuaworld.in" || host.endsWith(".playing.donghuaworld.in") ->
       loadDonghuaWorldDarkPlayer(m,u,subtitles,links)
      host=="playi.donghuaworld.com" -> loadDarkRumbleWrapper(m,subtitles,links)
      else -> false
     }
     val resolved=when {
      isDailymotion -> loadDailymotionLinks(m,u,subtitles,links)
      isDarkPlayer -> darkResolved
      isOdysee -> loadOdyseeLinks(m,u,mirrorLabels[m] ?: "Odysee",subtitles,links)
      else -> false
     }
     resolved || (!resolved && !isDarkPlayer &&
      loadExtractorWithEmission(m,referer=u,subtitleCallback=subtitles,callback=links))
    }
   } catch (e: CancellationException) {
    throw e
   } catch (_: Exception) {
    false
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