package com.crazyslasher.donghuafun
import android.util.Base64
import org.json.JSONObject
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Element
import java.net.URI
import java.net.URLEncoder
class DonghuaFunProvider : MainAPI() {
 override var mainUrl="https://donghuafun.com"; override var name="DonghuaFun"; override var lang="en"
 override val hasMainPage=true; override val hasQuickSearch=true
 override val supportedTypes=setOf(TvType.Anime,TvType.AnimeMovie)
 override val mainPage=listOf(MainPageData("Trending Donghua","trending-home"),MainPageData("Today's Ranking","today"),MainPageData("Weekly Ranking","weekly"),MainPageData("Monthly Ranking","monthly"),MainPageData("All-Time Ranking","alltime"),MainPageData("Weekly Schedule","schedule"),MainPageData("Latest Updates","updated"),MainPageData("Donghua Catalogue","catalogue"))
 private val headers get()=mapOf("User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36","Referer" to "$mainUrl/")
 private fun abs(raw:String,base:String=mainUrl):String? { val v=raw.trim().replace("&amp;","&").replace("\\/","/"); if(v.isBlank()||v.startsWith("#")||v.startsWith("javascript:",true)||v.startsWith("data:",true))return null;return runCatching{URI(base).resolve(v).toString()}.getOrNull()?.takeIf{it.startsWith("http")} }
 private fun Element.poster(base:String):String? {val i=selectFirst("img")?:return null;val raw=listOf("data-original","data-src","data-lazy-src","data-image","src").firstNotNullOfOrNull{i.attr(it).takeIf(String::isNotBlank)}?:return null;return abs(raw,base)}
 private fun Element.titleText():String=selectFirst(".module-poster-item-title,.module-card-item-title,.video-title,.title,h3,h2")?.text()?.trim().orEmpty().ifBlank{selectFirst("a[title]")?.attr("title").orEmpty()}.ifBlank{selectFirst("img[alt]")?.attr("alt").orEmpty()}.ifBlank{selectFirst("a")?.text()?.trim().orEmpty()}.replace(Regex("\\s+")," ").trim()
 private fun cards(root:Element,base:String):List<SearchResponse>{val out=linkedMapOf<String,SearchResponse>();for(a in root.select("a[href*='/vod/detail/']")){val u=abs(a.attr("href"),base)?:continue;val c=a.closest("li,article,.module-poster-item,.module-card-item,.stui-vodlist__box,.module-item")?:a.parent()?:a;val t=c.titleText().ifBlank{a.attr("title")}.ifBlank{a.text().trim()};if(t.isBlank()||t.length>180)continue;out.putIfAbsent(u.substringBefore("?"),newAnimeSearchResponse(t,u,TvType.Anime){posterUrl=c.poster(base)?:a.poster(base);addDubStatus(dubExist=false,subExist=true)})};return out.values.toList()}
 private fun trendingHomeCards(doc:org.jsoup.nodes.Document,base:String):List<SearchResponse>{
  val out=linkedMapOf<String,SearchResponse>()
  // The live homepage starts with seven explicitly ranked Trending Donghua cards.
  // Keep this scoped to that first block instead of scraping schedule/news links.
  val anchors=doc.select("a[href*='/vod/detail/']").filter { a ->
   val card=a.closest("li,article,.module-poster-item,.module-card-item,.module-item")?:a.parent()?:a
   card.text().contains("Trending Donghua",true) && Regex("(?i)TOP\\s*\\d+").containsMatchIn(card.text())
  }.distinctBy { it.attr("href") }.take(7)
  for(a in anchors){
   val u=abs(a.attr("href"),base)?:continue
   val card=a.closest("li,article,.module-poster-item,.module-card-item,.module-item")?:a.parent()?:a
   val t=card.titleText().ifBlank{a.attr("title")}.ifBlank{a.text().trim()}
   if(t.isBlank()||t.length>180)continue
   out.putIfAbsent(u.substringBefore("?"),newAnimeSearchResponse(t,u,TvType.Anime){
    posterUrl=card.poster(base)?:a.poster(base)
    addDubStatus(dubExist=false,subExist=true)
   })
  }
  return out.values.toList()
 }
 private fun pageUrl(d:String,p:Int)=when(d){"trending-home"->"$mainUrl/";"today","weekly","monthly","alltime"->"$mainUrl/index.php/label/rank.html";"schedule"->"$mainUrl/index.php/label/weekday.html";"updated"->"$mainUrl/";else->"$mainUrl/index.php/vod/type/id/20"+if(p>1)"/page/$p.html" else ".html"}
 private fun section(doc:org.jsoup.nodes.Document,label:String):org.jsoup.nodes.Element {
  val heading=doc.select("h1,h2,h3,h4").firstOrNull{it.text().contains(label,true)}?:return doc
  var node:org.jsoup.nodes.Element?=heading
  var found:org.jsoup.nodes.Element?=null
  repeat(6){node=node?.parent();if(found==null&&node!=null&&node!!.select("a[href*='/vod/detail/']").size>=3)found=node}
  return found?:doc
 }
 override suspend fun getMainPage(page:Int,request:MainPageRequest):HomePageResponse {
  val u=pageUrl(request.data,page)
  val d=app.get(u,headers=headers,timeout=20).document
  val root=when(request.data) {
   "today"->section(d,"Today")
   "weekly"->section(d,"Weekly")
   "monthly"->section(d,"Monthly")
   "alltime"->section(d,"All")
   "updated"->section(d,"Last Update")
   else->d
  }
  val items=if(request.data=="trending-home") trendingHomeCards(d,u) else cards(root,u)
  return newHomePageResponse(request.name,items,hasNext=request.data!="trending-home" && d.selectFirst("a.page-next,a[rel=next],.page-link.next")!=null)
 }
 override suspend fun search(query:String):List<SearchResponse>{if(query.isBlank())return emptyList();val u="$mainUrl/index.php/vod/search/wd/"+URLEncoder.encode(query.trim(),"UTF-8")+".html";return cards(app.get(u,headers=headers,timeout=20).document,u)}
 override suspend fun quickSearch(query:String)=search(query)
 private fun isIndonesianOnly(a:org.jsoup.nodes.Element):Boolean {
  val group=a.closest(".module-play-list,.module-play-list-content,.stui-content__playlist,.playlist,.play-list,.module-tab-content")?:return false
  val label=group.selectFirst(".module-play-list-title,.playlist-title,.title,h3,h4")?.text().orEmpty().ifBlank{group.ownText()}
  return (label.contains("indo",true)||label.contains("indonesia",true)) && !label.contains("english",true) && !label.contains("eng",true)
 }
 private fun epNo(s:String):Int?=Regex("(?i)(?:episode|ep|第)\\s*[-:#]?\\s*(\\d{1,4})").find(s)?.groupValues?.get(1)?.toIntOrNull()?:Regex("/nid/(\\d+)").find(s)?.groupValues?.get(1)?.toIntOrNull()
 override suspend fun load(url:String):LoadResponse?{val d=app.get(url,headers=headers,timeout=20).document;val t=d.selectFirst("h1,.page-title")?.text()?.trim()?:d.title().substringBefore(" - ").trim();if(t.isBlank())return null;val raw=d.selectFirst("meta[property=og:image]")?.attr("content")?:d.selectFirst(".module-info-poster img,img")?.let{it.attr("data-original").ifBlank{it.attr("data-src")}.ifBlank{it.attr("src")}};val poster=raw?.let{abs(it,url)};val plot=d.selectFirst(".module-info-content,.content,.vod_content,.description")?.text()?.trim();val eps=d.select("a[href*='/vod/play/']").filterNot{isIndonesianOnly(it)}.mapNotNull{a->val h=abs(a.attr("href"),url)?:return@mapNotNull null;Triple(h,a.text().trim().ifBlank{a.attr("title")},epNo(a.text()+" "+h))}.distinctBy{it.first}.sortedWith(compareBy({it.third?:Int.MAX_VALUE},{it.first}));if(eps.isEmpty()){val p=url.takeIf{it.contains("/vod/play/")}?:return null;return newMovieLoadResponse(t,p,TvType.AnimeMovie,p){posterUrl=poster;this.plot=plot}};val grouped=eps.groupBy{it.third?.toString()?:Regex("/nid/(\\d+)").find(it.first)?.groupValues?.get(1)?:it.first}.values
 val episodes=grouped.map{group->val (h,l,n)=group.first();val payload=group.joinToString("|||"){it.first};newEpisode(payload){name=l.ifBlank{n?.let{"Episode $it"}?:"Episode"};episode=n;posterUrl=poster}}.sortedBy{it.episode?:Int.MAX_VALUE};return newTvSeriesLoadResponse(t,url,TvType.Anime,episodes){posterUrl=poster;this.plot=plot}}
 private suspend fun direct(raw:String,ref:String,cb:(ExtractorLink)->Unit){val u=raw.replace("\\/","/").replace("&amp;","&").trim().trim('"','\'');if(!u.startsWith("http"))return;val q=Regex("(2160|1440|1080|720|540|480)").find(u)?.groupValues?.get(1)?.toIntOrNull()?:Qualities.Unknown.value;val type=if(u.substringBefore("?").endsWith(".m3u8",true))ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO;cb(newExtractorLink(name,"DonghuaFun "+if(q>0)q.toString()+"p" else "Auto",u,type){referer=ref;quality=q;headers=mapOf("Referer" to ref,"User-Agent" to this@DonghuaFunProvider.headers.getValue("User-Agent"))})}
 override suspend fun loadLinks(data:String,isCasting:Boolean,subtitleCallback:(SubtitleFile)->Unit,callback:(ExtractorLink)->Unit):Boolean {
  val pages=data.split("|||").mapNotNull{abs(it)}.distinct()
  if(pages.isEmpty())return false
  var emitted=0
  var attempted=false
  for(p in pages) {
   val response=runCatching{app.get(p,headers=headers,timeout=25)}.getOrNull()?:continue
   attempted=true
   val doc=response.document
   val html=response.text
   if (com.crazyslasher.common.DailymotionPrivateIdResolver.resolveFromHtml(html,p,subtitleCallback,callback)) emitted++
   // MacCMS nests vod_data inside player_aaaa and omits a semicolon; scan balanced braces safely.
   val playerConfigStart=Regex("""var\s+player_aaaa\s*=\s*""").find(html)?.range?.last?.plus(1)
   val playerConfigBrace=playerConfigStart?.let{html.indexOf('{',it)}?:-1
   var playerConfigDepth=0
   var playerConfigQuoted=false
   var playerConfigEscaped=false
   var playerConfigJson:String?=null
   if(playerConfigBrace>=0) {
    for(index in playerConfigBrace until html.length) {
     val char=html[index]
     if(playerConfigQuoted) {
      if(playerConfigEscaped) playerConfigEscaped=false
      else if(char=='\\') playerConfigEscaped=true
      else if(char=='"') playerConfigQuoted=false
     } else {
      if(char=='"') playerConfigQuoted=true
      else if(char=='{') playerConfigDepth++
      else if(char=='}') {
       playerConfigDepth--
       if(playerConfigDepth==0) {
        playerConfigJson=html.substring(playerConfigBrace,index+1)
        break
       }
      }
     }
    }
   }
   val config=playerConfigJson?.let{runCatching{JSONObject(it)}.getOrNull()}
   if(config!=null) {
     val from=config.optString("from").lowercase()
     val encrypted=config.optString("url")
     val decoded=runCatching {
      when(config.optInt("encrypt",0)) {
       1 -> String(runCatching { Base64.decode(encrypted,Base64.DEFAULT) }.getOrElse { Base64.decode(encrypted,Base64.URL_SAFE or Base64.NO_WRAP) },Charsets.UTF_8)
       2 -> java.net.URLDecoder.decode(encrypted,"UTF-8")
       else -> encrypted
      }
     }.getOrDefault(encrypted).replace("\\/","/")
     val iframe=Regex("""(?is)<iframe[^>]+src=["']([^"']+)""").find(decoded)?.groupValues?.get(1)
     val resolved=when {
      iframe!=null -> abs(iframe,p)
      decoded.startsWith("http",true) -> abs(decoded,p)
      decoded.startsWith("//") -> "https:$decoded"
      from.contains("dailymotion") && decoded.isNotBlank() -> "https://www.dailymotion.com/embed/video/$decoded"
      from.contains("rumble") && decoded.isNotBlank() -> "https://rumble.com/embed/$decoded"
      from.contains("youtube") && decoded.isNotBlank() -> "https://www.youtube.com/watch?v=$decoded"
      from.contains("okru") || from=="ok" -> if(decoded.isNotBlank())"https://ok.ru/video/$decoded" else null
      else -> null
     }
     if(!resolved.isNullOrBlank()) {
      if(resolved.contains(".m3u8",true)||resolved.contains(".mp4",true)||resolved.contains(".pmp4",true)) {
       direct(resolved,p,callback);emitted++
      } else runCatching{loadExtractor(resolved,p,subtitleCallback){link->callback(link);emitted++}}
     }
    }
   com.crazyslasher.common.SiteSubtitleDiscovery.emitFromHtml(html,p,subtitleCallback)
   Regex("""(?is)(?:file|src|url)\s*[:=]\s*["']([^"']+\.(?:vtt|srt|ass|ssa|sub|ttml)(?:\?[^"']*)?)["']""").findAll(html).forEach{m->
    abs(m.groupValues[1],p)?.let{subtitleCallback(newSubtitleFile(if(it.contains("eng",true))"English" else "Subtitle",it){headers=mapOf("Referer" to p)})}
   }
   doc.select("track[src],track[data-src]").forEach{t->abs(t.attr("src").ifBlank{t.attr("data-src")},p)?.let{sub->subtitleCallback(newSubtitleFile(t.attr("label").ifBlank{t.attr("srclang").ifBlank{"Subtitle"}},sub){headers=mapOf("Referer" to p)})}}
   val decoded=runCatching{java.net.URLDecoder.decode(html.replace("+","%2B"),"UTF-8")}.getOrDefault(html)
   val media=Regex("""(?i)https?:\\?/\\?/[^"'\s<>]+?\.(?:m3u8|mp4|pmp4)(?:\?[^"'\s<>]*)?""")
   (media.findAll(html)+media.findAll(decoded)).map{it.value}.distinct().forEach{direct(it,p,callback);emitted++}
   val frames=doc.select("iframe[src],iframe[data-src],video source[src],source[src]").mapNotNull{abs(it.attr("src").ifBlank{it.attr("data-src")},p)}.distinct()
   for(frame in frames) {
    if(frame.contains(".m3u8",true)||frame.contains(".mp4",true)||frame.contains(".pmp4",true)){direct(frame,p,callback);emitted++}
    else runCatching{loadExtractor(frame,p,subtitleCallback){link->callback(link);emitted++}}
   }
   val players=Regex("""(?i)["'](?:url|src|link|playurl)["']\s*[:=]\s*["']([^"']+)["']""").findAll(decoded).mapNotNull{abs(it.groupValues[1],p)}.distinct()
   for(player in players) {
    if(player.contains(".m3u8",true)||player.contains(".mp4",true)||player.contains(".pmp4",true)){direct(player,p,callback);emitted++}
    else if(player!=p)runCatching{loadExtractor(player,p,subtitleCallback){link->callback(link);emitted++}}
   }
  }
  return emitted>0
 }
}