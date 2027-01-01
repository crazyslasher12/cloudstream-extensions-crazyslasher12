package com.crazyslasher.naruldonghua
import com.lagradost.cloudstream3.extractors.Mp4Upload
import android.util.Base64
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jsoup.nodes.Element
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder
class NarulDonghuaProvider : MainAPI() {
 private suspend fun loadByseJikuar(
  url: String,
  pageReferer: String,
  subtitleCallback: (SubtitleFile) -> Unit,
  callback: (ExtractorLink) -> Unit
 ): Boolean {
  return try {
   val parsedUrl = URI(url)
   val base = "${parsedUrl.scheme}://${parsedUrl.host}"
   val code = parsedUrl.path.trimEnd('/').substringAfterLast('/')
   if (code.isBlank()) return false

   val detailsUrl = "$base/api/videos/$code/embed/details"
   val details = JSONObject(app.get(detailsUrl, referer=pageReferer, timeout=15).text)
   val embedFrameUrl = details.optString("embed_frame_url")
   if (embedFrameUrl.isBlank()) return false

   val embedFrame = URI(embedFrameUrl)
   val embedBase = "${embedFrame.scheme}://${embedFrame.host}"
   val embedCode = embedFrame.path.trimEnd('/').substringAfterLast('/')
   if (embedCode.isBlank()) return false

   val playbackUrl = "$embedBase/api/videos/$embedCode/embed/playback"
   val playbackHeaders = mapOf(
    "Accept" to "*/*",
    "Accept-Language" to "en-US,en;q=0.5",
    "Referer" to embedFrameUrl,
    "X-Embed-Parent" to url
   )
   val playbackRoot = JSONObject(app.get(playbackUrl, headers=playbackHeaders, timeout=15).text)
   val playback = playbackRoot.optJSONObject("playback") ?: return false
   val keyParts = playback.optJSONArray("key_parts") ?: return false
   if (keyParts.length() < 2) return false

   fun decodeUrlBase64(value: String): ByteArray {
    val fixed = value.replace('-', '+').replace('_', '/')
    val padded = fixed + "=".repeat((4 - fixed.length % 4) % 4)
    return Base64.decode(padded, Base64.DEFAULT)
   }

   val key = decodeUrlBase64(keyParts.getString(0)) + decodeUrlBase64(keyParts.getString(1))
   val iv = decodeUrlBase64(playback.optString("iv"))
   val encrypted = decodeUrlBase64(playback.optString("payload"))
   if (key.isEmpty() || iv.isEmpty() || encrypted.isEmpty()) return false

   val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
   val keySpec = javax.crypto.spec.SecretKeySpec(key, "AES")
   val gcmSpec = javax.crypto.spec.GCMParameterSpec(128, iv)
   cipher.init(javax.crypto.Cipher.DECRYPT_MODE, keySpec, gcmSpec)
   val decrypted = cipher.doFinal(encrypted).toString(Charsets.UTF_8).removePrefix("\uFEFF")
   val media = JSONObject(decrypted)
   val sourceArray = media.optJSONArray("sources") ?: return false
   // Keep every real source advertised by the decrypted payload, not only its first URL.
   val sourceEntries = (0 until sourceArray.length()).mapNotNull { index ->
    val source = sourceArray.optJSONObject(index) ?: return@mapNotNull null
    val streamUrl = listOf("url", "file", "src").firstNotNullOfOrNull { key ->
     source.optString(key).takeIf { it.startsWith("https://") || it.startsWith("http://") }
    } ?: return@mapNotNull null
    val sourceLabel = listOf("label", "name", "quality", "resolution")
     .map { source.optString(it).trim() }
     .firstOrNull { it.isNotBlank() }
     .orEmpty()
    streamUrl to sourceLabel
   }.distinctBy { it.first }
   if (sourceEntries.isEmpty()) return false

   // Caption metadata is optional. Never invent English when a track has no language label.
   val emittedSubtitleUrls = mutableSetOf<String>()
   val languageKeys = setOf(
    "en", "eng", "english", "id", "indonesian", "ja", "japanese", "zh", "chinese",
    "pt", "portuguese", "es", "spanish", "fr", "french", "vi", "vietnamese",
    "th", "thai", "bn", "bengali", "tr", "turkish"
   )
   val subtitleExtension = Regex("""(?i)\.(?:vtt|srt|ass|ssa|ttml)(?:$|[?#])""")
   suspend fun collectSubtitleTracks(value: Any?, inheritedLabel: String = "", contextKey: String = "") {
    when (value) {
     is JSONObject -> {
      val kind = value.optString("kind").ifBlank { value.optString("type") }
      val explicitLabel = listOf("label", "language", "srclang", "lang", "title", "name")
       .map { value.optString(it).trim() }
       .firstOrNull { it.isNotBlank() }
       .orEmpty()
      val label = explicitLabel.ifBlank { inheritedLabel }
      val subtitleContext = kind.contains("sub", true) || kind.contains("caption", true) ||
       contextKey.contains("sub", true) || contextKey.contains("caption", true) ||
       label.lowercase() in languageKeys
      val candidate = listOf("file", "src", "url", "source").firstNotNullOfOrNull { key ->
       value.optString(key).takeIf { it.startsWith("https://") || it.startsWith("http://") }
      }
      if (candidate != null && subtitleContext &&
       (subtitleExtension.containsMatchIn(candidate) || kind.contains("sub", true) || kind.contains("caption", true))) {
       if (emittedSubtitleUrls.add(candidate)) {
        subtitleCallback(newSubtitleFile(label.ifBlank { "Subtitles" }, candidate))
       }
      }
      val keys = value.keys()
      while (keys.hasNext()) {
       val key = keys.next()
       val child = value.opt(key)
       if (child is JSONObject || child is org.json.JSONArray || child is String) {
        val childLabel = when {
         key.lowercase() in languageKeys -> key
         kind.contains("sub", true) || kind.contains("caption", true) ||
          contextKey.contains("sub", true) || contextKey.contains("caption", true) -> label
         label.lowercase() in languageKeys -> label
         else -> inheritedLabel
        }
        collectSubtitleTracks(child, childLabel, key)
       }
      }
     }
     is org.json.JSONArray -> for (index in 0 until value.length()) {
      collectSubtitleTracks(value.opt(index), inheritedLabel, contextKey)
     }
     is String -> {
      if (inheritedLabel.isNotBlank() && subtitleExtension.containsMatchIn(value) &&
       (value.startsWith("https://") || value.startsWith("http://")) && emittedSubtitleUrls.add(value)) {
       subtitleCallback(newSubtitleFile(inheritedLabel, value))
      }
     }
    }
   }
   collectSubtitleTracks(media)

   var emittedAny = false
   for ((streamUrl, sourceLabel) in sourceEntries) {
    val linkName = if (sourceLabel.isBlank()) "Byse Jikuar" else "Byse Jikuar - $sourceLabel"
    val links = M3u8Helper.generateM3u8(
     linkName,
     streamUrl,
     base,
     headers = mapOf("Referer" to embedBase)
    )
    if (links.isNotEmpty()) {
     links.forEach(callback)
     emittedAny = true
    }
   }
   emittedAny
  } catch (e: kotlinx.coroutines.CancellationException) {
   throw e
  } catch (_: Exception) {
   false
  }
 }

 private fun Element.isCommunityElement():Boolean = closest(
  "#comments,.comments-area,.commentlist,.comment-list,.comment,.comment-body,.comment-author,.avatar,.profile,.user-profile,.user-avatar,.author-avatar,img.avatar,img[class*='avatar'],img[id*='avatar'],img[class*='profile'],img[class*='author'],img[class*='user'],img[src*='gravatar'],img[data-src*='gravatar'],img[src*='avatar'],img[data-src*='avatar'],.sidebar,.widget_recent_comments,nav,footer"
 ) != null


    private fun Element.isPlayerNoise(): Boolean = closest(
        "#comments,.comments-area,.commentlist,.comment-list,.comment,.comment-body,.comment-author,.comment-meta,.comment-content,.comment-form,.wpdiscuz,#wpdcom,.disqus,.avatar,.profile,.user-profile,.user-avatar,.author-avatar,img.avatar,img[class*='avatar'],img[id*='avatar'],img[class*='profile'],img[class*='author'],img[class*='user'],img[src*='gravatar'],img[data-src*='gravatar'],img[src*='avatar'],img[data-src*='avatar'],.sidebar,.widget_recent_comments,footer"
    ) != null
 override var mainUrl="https://naruldonghua.com"
 private val homeHtmlMutex = Mutex()
 @Volatile private var cachedHomeHtml:Pair<Long,String>?=null
 private suspend fun getCachedHomeHtml():String = homeHtmlMutex.withLock {
  val cached=cachedHomeHtml
  if(cached!=null && System.currentTimeMillis()-cached.first<15_000L) return@withLock cached.second
  val html=app.get("$mainUrl/",referer=mainUrl,timeout=15).text
  cachedHomeHtml=System.currentTimeMillis() to html
  html
 }
 override var name="NarulDonghua"
 override var lang="en"
 override val hasMainPage=true
 override val hasQuickSearch=true
 // Shared homepage sections are coalesced before allowing concurrent loading.
 override var sequentialMainPage = false
 override val supportedTypes=setOf(TvType.Anime,TvType.OVA,TvType.Movie)
 override val mainPage=mainPageOf(
        "featured" to "Featured Series",
        "popular-today" to "Popular Today",
        "latest-release" to "Latest Release",
        "comic" to "Comic",
        "recommendation" to "Recommendation",
        "popular-donghua-weekly" to "Popular Donghua Weekly",
        "popular-donghua-monthly" to "Popular Donghua Monthly",
        "popular-donghua-alltime" to "Popular Donghua All-Time",
        "anime/?status=&type=&order=update" to "Latest Catalogue",
        "anime/?status=completed&type=&order=update" to "Completed Catalogue"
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
  val cards=selectors.firstNotNullOfOrNull { selector -> d.select(selector).takeIf { it.isNotEmpty() } } ?: emptyList()
  for(e in cards){
   if(e.isCommunityElement()) continue
   val a=e.selectFirst("a.tip[href],a.bsx[href],a[href]")?:continue
   if(a.isCommunityElement()) continue
   val u=abs(a.attr("href"),page)?:continue
   if(u==mainUrl||u.contains("/genre")||u.contains("/page/")||u.contains("/tag/")||u.contains("/author/")||u.contains("/category/")) continue
   val t=title(e).ifBlank { a.attr("title").ifBlank { a.text().trim() } }
   if(t.isBlank()||t.length>180) continue
   out.putIfAbsent(u,newAnimeSearchResponse(t,u){ posterUrl=poster(e,page); addDubStatus(dubExist=false,subExist=true) })
  }
  return out.values.toList()
 }
 private fun featuredCards(doc:org.jsoup.nodes.Document,base:String):List<SearchResponse>{
  val out=linkedMapOf<String,SearchResponse>()
  for(watch in doc.select("a[href]").filter { it.text().trim().equals("Watch Now",true) }){
   val card=watch.parents().firstOrNull { it.selectFirst("h2 a[href],h3 a[href],h4 a[href]")!=null }?:watch.parent()?:watch
   val a=card.selectFirst("h2 a[href],h3 a[href],h4 a[href]")?:watch
   val u=abs(a.attr("href"),base)?:continue
   val t=title(card).ifBlank { a.attr("title").ifBlank { a.text().trim() } }
   if(t.isBlank()||t.length>180)continue
   out.putIfAbsent(u,newAnimeSearchResponse(t,u){posterUrl=poster(card,base);addDubStatus(dubExist=false,subExist=true)})
  }
  return out.values.toList()
 }
 private fun rankingCards(doc:org.jsoup.nodes.Document,base:String,range:String):List<SearchResponse>{
  val out=linkedMapOf<String,SearchResponse>()
  for(card in doc.select("#wpop-items .wpop-$range li")){
   val a=card.selectFirst("a[href*='/anime/'],a[href*='/donghua/'],a[href]")?:continue
   val u=abs(a.attr("href"),base)?:continue
   val raw=title(card).ifBlank { a.attr("title").ifBlank { a.text().trim() } }
   val clean=cleanSeriesTitle(raw)
   if(clean.isBlank()||clean.length>180)continue
   out.putIfAbsent(u,newAnimeSearchResponse(clean,u){
    posterUrl=poster(card,base)
    addDubStatus(dubExist=false,subExist=true)
   })
  }
  return out.values.toList()
 }
 override suspend fun getMainPage(page:Int,request:MainPageRequest):HomePageResponse{
  val p=request.data.trim('/')
  if(p=="featured"){
   val doc=org.jsoup.Jsoup.parse(getCachedHomeHtml(), "$mainUrl/")
   return newHomePageResponse(request.name,featuredCards(doc,mainUrl),false)
  }
  val homeHeading=when(p){
   "popular-today"->"Popular Today"
   "latest-release"->"Latest Release"
   "comic"->"Comic"
   "recommendation"->"Recommendation"
   "popular-donghua-weekly","popular-donghua-monthly","popular-donghua-alltime"->"Popular Donghua"
   else->null
  }
  val range=when(p){
   "popular-donghua-weekly"->"weekly"
   "popular-donghua-monthly"->"monthly"
   "popular-donghua-alltime"->"alltime"
   else->null
  }
  if(homeHeading!=null&&page>1)return newHomePageResponse(request.name,emptyList(),false)
  val u=when {
   homeHeading!=null->"$mainUrl/"
   page<=1&&p.isBlank()->"$mainUrl/"
   page<=1->"$mainUrl/$p"
   p.isBlank()->"$mainUrl/anime/?order=update&status=&type=&page=$page"
   p.contains("?")->"$mainUrl/${p.substringBefore("?")}?${p.substringAfter("?")}&page=$page"
   else->"$mainUrl/$p/page/$page/"
  }
  val d=if(homeHeading!=null) org.jsoup.Jsoup.parse(getCachedHomeHtml(), "$mainUrl/") else app.get(u,referer=mainUrl).document
  val items=if(homeHeading!=null){
   if(range!=null) rankingCards(d,u,range)
   else {
    val section=d.select("div.bixbox,div.section").firstOrNull { box ->
     box.selectFirst("h2,h3")?.text()?.contains(homeHeading,true)==true
    }
    section?.let { cards(it.toString(),u) }.orEmpty()
   }
  } else cards(d.toString(),u)
  val hasNext=homeHeading==null&&d.selectFirst("a.next,a[rel=next]")!=null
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
  val u=abs(url)?:return null; val d=app.get(u,referer=mainUrl).document
  val rawTitle=d.selectFirst("h1.entry-title,h1.post-title,h1")?.text()?.trim()?.takeIf { it.isNotBlank() }
   ?:d.selectFirst("meta[property=og:title]")?.attr("content")?.trim()?.takeIf { it.isNotBlank() }?:return null
  // Narul episode-post headings include the series name plus "Episode N ...".
  // Keep the series title clean while preserving the actual episode URLs and labels.
  val t=rawTitle.replace(Regex("""(?i)\s+(?:episode|ep\.?)\s*[-:#]?\s*\d+(?:\s*[-–]\s*\d+)?(?:\s+.*)?$"""), "").trim()
   .ifBlank { rawTitle }
  val p=abs(d.selectFirst("meta[property=og:image]")?.attr("content").orEmpty(),u)
  val plot=d.selectFirst("meta[property=og:description]")?.attr("content")?:d.selectFirst(".entry-content,.description,.desc,.synopsis")?.text()
  // Parse actual episode rows, then use the URL-based fallback proven in MisterDonghua.
  // Narul slugs use hyphens after "episode"; some rows expose only a numeric label.
  fun episodeNumberText(url:String,label:String,rowNumber:String=""):String? {
   val text=listOf(rowNumber,label).filter { it.isNotBlank() }.joinToString(" ")
   return Regex("""(?i)(?:episode|ep\.?)[^0-9]*(\d+(?:\.\d+)?)""").find(text)?.groupValues?.getOrNull(1)
    ?: Regex("""(?i)(?:-episode-|/episode/)(\d+(?:\.\d+)?)""").find(url)?.groupValues?.getOrNull(1)
    ?: Regex("""^\s*(\d+(?:\.\d+)?)\s*$""").find(label)?.groupValues?.getOrNull(1)
  }
  fun episodeSortValue(episode:Episode):Double =
   Regex("""(?i)episode\s+(\d+(?:\.\d+)?)""").find(episode.name.orEmpty())
    ?.groupValues?.getOrNull(1)?.toDoubleOrNull()
    ?: episode.episode?.toDouble() ?: Double.POSITIVE_INFINITY
  // Do not reject a site episode list merely because its theme wraps it in <nav>.
  fun isEpisodeNoise(e:Element):Boolean = e.closest(
   "#comments,.comments-area,.commentlist,.comment-list,.comment,.comment-body,.comment-author,.comment-meta,.comment-content,.comment-form,.wpdiscuz,#wpdcom,.disqus,.avatar,.profile,.user-profile,.user-avatar,.author-avatar,img.avatar,img[class*='avatar'],img[id*='avatar'],img[class*='profile'],img[class*='author'],img[class*='user'],img[src*='gravatar'],img[data-src*='gravatar'],img[src*='avatar'],img[data-src*='avatar'],.sidebar,.widget_recent_comments,footer"
  ) != null
  // Episode URLs append "-episode-N"; use the base series slug, not the full post slug.
  val pageSlug=runCatching { URI(u).path.orEmpty().trim('/').substringAfterLast('/') }.getOrDefault("")
  val seriesSlug=pageSlug.substringBefore("-episode-").substringBefore("-ep-")
  val rowNodes=d.select(".eplister li,.episodelist li,.episodes-list li,.episode-list li,.episodes li,.list-episode li,.ep-list li")
  val rowEpisodes=rowNodes.mapNotNull { row ->
   if(isEpisodeNoise(row)) return@mapNotNull null
   val a=row.selectFirst("a[href]")?:return@mapNotNull null
   if(isEpisodeNoise(a)) return@mapNotNull null
   val href=abs(a.attr("href"),u)?:return@mapNotNull null
   val host=runCatching { URI(href).host.orEmpty().lowercase() }.getOrDefault("")
   val own=runCatching { URI(mainUrl).host.orEmpty().lowercase() }.getOrDefault("")
   if(host.isNotBlank()&&own.isNotBlank()&&host.removePrefix("www.")!=own.removePrefix("www.")) return@mapNotNull null
   val path=runCatching { URI(href).path.orEmpty().lowercase() }.getOrDefault("")
   if(!(path.contains("-episode-")||path.contains("/episode/")||path.contains("/watch/"))) return@mapNotNull null
   if(seriesSlug.isNotBlank() && path.contains("-episode-") && !path.trim('/').substringAfterLast('/').startsWith("$seriesSlug-episode-")) return@mapNotNull null
   val label=listOf(a.attr("title"),a.text(),row.text()).firstOrNull { it.isNotBlank() }?.trim().orEmpty()
   val numberText=episodeNumberText(href,label,row.selectFirst(".epl-num")?.text().orEmpty())?:return@mapNotNull null
    val number=numberText.toDoubleOrNull()?.toInt()?:return@mapNotNull null
   newEpisode(href){name="Episode $numberText";episode=number}
  }
  val fallbackEpisodes=d.select("a[href*='-episode-'],a[href*='/episode/'],a[href*='/watch/']").mapNotNull { a ->
   if(isEpisodeNoise(a)) return@mapNotNull null
   val href=abs(a.attr("href"),u)?:return@mapNotNull null
   val host=runCatching { URI(href).host.orEmpty().lowercase() }.getOrDefault("")
   val own=runCatching { URI(mainUrl).host.orEmpty().lowercase() }.getOrDefault("")
   if(host.isNotBlank()&&own.isNotBlank()&&host.removePrefix("www.")!=own.removePrefix("www.")) return@mapNotNull null
   val path=runCatching { URI(href).path.orEmpty().lowercase() }.getOrDefault("")
   if(!(path.contains("-episode-")||path.contains("/episode/")||path.contains("/watch/"))) return@mapNotNull null
   val slug=path.trim('/').substringAfterLast('/')
   if(seriesSlug.isNotBlank() && path.contains("-episode-") && !slug.startsWith("$seriesSlug-episode-")) return@mapNotNull null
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
   .find(candidate)?.groupValues?.getOrNull(1) ?: return false
  val playerId=Regex("""(?i)geo\.dailymotion\.com/player/([^/?#]+)\.html""")
   .find(candidate)?.groupValues?.getOrNull(1)
  val playerReferer=if(playerId!=null)
   "https://geo.dailymotion.com/player/$playerId.html?video=$videoId"
   else "https://www.dailymotion.com/embed/video/$videoId"
  val metadataUrl="https://www.dailymotion.com/player/metadata/video/$videoId"
  val body=com.crazyslasher.common.cancellableRunCatching { app.get(metadataUrl,referer=playerReferer,timeout=10).text }
   .getOrNull()?.takeIf { it.isNotBlank() }
  val metadata=body?.let { runCatching { JSONObject(it) }.getOrNull() }
  var found=false
  val qualities=metadata?.optJSONObject("qualities")?.optJSONArray("auto")
  if(qualities!=null) {
   for(index in 0 until qualities.length()) {
    val item=qualities.optJSONObject(index) ?: continue
    val stream=item.optString("url").takeIf { it.startsWith("https://") || it.startsWith("http://") } ?: continue
    val streamType=when {
     stream.contains(".m3u8",true)->ExtractorLinkType.M3U8
     Regex("""(?i)\.(?:pmp4|mp4)(?:$|[?#])""").containsMatchIn(stream)->ExtractorLinkType.VIDEO
     else->continue
    }
    val headers=linkedMapOf("Referer" to playerReferer)
    Regex("""[?&]dmV1st=([^&]+)""").find(stream)?.groupValues?.getOrNull(1)
     ?.takeIf { it.isNotBlank() }?.let { headers["Cookie"]="v1st=$it" }
    callback(newExtractorLink(name,"Dailymotion · Auto",stream,streamType) {
     referer=playerReferer
     this.headers=headers
     quality=Qualities.Unknown.value
    })
    found=true
   }
  }
  val subtitleData=metadata?.optJSONObject("subtitles")?.optJSONObject("data")
  if(subtitleData!=null) {
   val keys=subtitleData.keys()
   while(keys.hasNext()) {
    val language=keys.next()
    val entry=subtitleData.optJSONObject(language) ?: continue
    val urls=entry.optJSONArray("urls") ?: continue
    for(index in 0 until urls.length()) {
     val subtitleUrl=urls.optString(index)
     if(subtitleUrl.startsWith("https://") || subtitleUrl.startsWith("http://")) {
      subtitleCallback(newSubtitleFile(cleanSubtitleLabel(entry.optString("label").ifBlank { language }),subtitleUrl))
     }
    }
   }
  }
  if(found) return true
  val canonicalUrl="https://www.dailymotion.com/video/$videoId"
  return runCatching { loadExtractorWithEmission(canonicalUrl,referer=playerReferer,subtitleCallback,callback) }.getOrDefault(false)
 }

 private fun cleanSubtitleLabel(raw: String): String = raw
    .replace(Regex("(?i)\\benglish\\s+(?:subtitles?|subs?)\\b"), "English")
    .replace(Regex("(?i)\\beng\\s+sub\\b"), "English")
    .replace(Regex("(?i)\\bmulti\\s+subtitles?\\b"), "Multi")
    .replace(Regex("\\s+"), " ").trim()
    .ifBlank { "English" }

override suspend fun loadLinks(data:String,isCasting:Boolean,subtitleCallback:(SubtitleFile)->Unit,callback:(ExtractorLink)->Unit):Boolean {
  val start = abs(data) ?: return false
  var privateIdResolved = false
  val playerHosts = listOf("dailymotion.com","dai.ly","rumble.com","ok.ru","odnoklassniki","filemoon","hlswish","streamwish","streamplay","gdriveplayer","drive.google","vidhide","mp4upload","dood","doodstream","streamtape","mixdrop","vidmoly","filelions","streamsb","streamhub","voe.sx","googlevideo","mega.nz","mega.co.nz","vidplay","mycloud","vidguard","streamruby","uqload","streamup","streamvid","upstream","bysejikuar.com","abyssplayer.com")
  fun isPlayer(raw:String):Boolean {
   val host = runCatching { URI(raw).host.orEmpty().lowercase() }.getOrDefault("")
   return raw.contains(".m3u8",true) || raw.contains(".mp4",true) || playerHosts.any { host.contains(it) || raw.contains(it,true) }
  }
  fun urlsFrom(raw:String,base:String):Set<String> {
   val out = linkedSetOf<String>()
   val decoded = runCatching { String(Base64.decode(raw,Base64.DEFAULT),Charsets.UTF_8) }.getOrElse { runCatching { String(Base64.decode(raw,Base64.URL_SAFE or Base64.DEFAULT),Charsets.UTF_8) }.getOrDefault("") }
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
   val doc = com.crazyslasher.common.cancellableRunCatching { app.get(page,referer=if(page==start) mainUrl else start,timeout=12).document }.getOrNull() ?: return out
   com.crazyslasher.common.SiteSubtitleDiscovery.emitFromHtml(doc.html(), page, subtitleCallback)

privateIdResolved = com.crazyslasher.common.DailymotionPrivateIdResolver.resolveFromHtml(doc.html(), page, subtitleCallback, callback) || privateIdResolved
   doc.select("iframe,video,source,embed,object,track,select option,[data-em],[data-embed],[data-url],[data-link],[data-server],[data-player],[data-iframe],[data-video],[data-embed-url],[data-host],[data-id],[data-index],[data-type],[data-post],[data-hash],[onclick],a[href],button,[role=tab]").forEach { el ->
    if(el.isPlayerNoise()) return@forEach
    val attrs = (listOf("src","data-src","data-lazy-src","data-url","data-embed","data-em","data-link","data-iframe","data-video","data-server","data-embed-url","data-player","data-host","data-id","data-index","data-type","data-post","data-hash","data-content","value","href","onclick","content") + el.attributes().map { it.key }.filter { it.startsWith("data-") }).distinct()
    val playerContext = (listOf(el) + el.parents()).any { parent ->
     parent.id().lowercase() in setOf("player","embed","embed_holder","pembed") ||
      parent.classNames().any { it.lowercase() in setOf("player","player-embed","video-player","server","servers","mirror","player-list","mobius","embed") }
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
    candidate.contains("bysejikuar.com",true) || candidate.contains("ok.ru",true) ||
     candidate.contains("odnoklassniki",true) || candidate.contains("rumble.com",true) ||
     candidate.contains("mp4upload.com",true) -> 0
    candidate.contains("dailymotion.com",true) || candidate.contains("dai.ly",true) -> 2
    else -> 1
   }
  })
  val found = com.crazyslasher.common.CloudStreamLinkResolver.resolveCandidatesBounded(
   orderedCandidates,
   subtitleCallback,
   callback,
   maxConcurrent = 4,
   timeoutMs = 30_000L
  ){ embed,subtitles,links ->
   kotlinx.coroutines.withTimeoutOrNull(30_000L) {
    try {
     val lower = embed.lowercase()
     val directType = when {
      Regex("""\.m3u8(?:$|[?#])""").containsMatchIn(lower) -> ExtractorLinkType.M3U8
      Regex("""\.(?:pmp4|mp4|mkv|webm)(?:$|[?#])""").containsMatchIn(lower) -> ExtractorLinkType.VIDEO
      else -> null
     }
     if (directType != null) {
      links(newExtractorLink(name,name,embed,directType) { referer = start })
      true
     } else if (lower.contains("bysejikuar.com")) {
      // Keep the stable ByseSX resolver; it is not consistently supported by the bundled extractor.
      val byseCode = Regex("""(?i)/d/([a-z0-9]+)/?""").find(embed)?.groupValues?.getOrNull(1)
      val byseUrl = byseCode?.let { "https://bysejikuar.com/d/$it" } ?: embed
      loadByseJikuar(byseUrl, start, subtitles, links)
     } else if (lower.contains("mp4upload.com")) {
      val directLinks = com.crazyslasher.common.cancellableRunCatching { Mp4Upload().getUrl(embed, start) }.getOrNull().orEmpty()
      if (directLinks.isNotEmpty()) {
       directLinks.forEach(links)
       true
      } else {
       loadExtractorWithEmission(embed,referer=start,subtitleCallback=subtitles,callback=links)
      }
     } else if (lower.contains("dailymotion.com") || lower.contains("dai.ly")) {
      val resolved = loadDailymotionLinks(embed,subtitles,links)
      resolved || loadExtractorWithEmission(embed,referer=start,subtitleCallback=subtitles,callback=links)
     } else if (!lower.contains("youtube.com")) {
      loadExtractorWithEmission(embed,referer=start,subtitleCallback=subtitles,callback=links)
     } else false
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
     throw cancelled
    } catch (_: Exception) {
     false
    }
   } ?: false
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
