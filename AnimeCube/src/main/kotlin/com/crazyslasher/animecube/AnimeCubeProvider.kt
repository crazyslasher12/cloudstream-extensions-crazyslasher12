package com.crazyslasher.animecube
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Element
import java.net.URI
import java.net.URLEncoder

class AnimeCubeProvider : MainAPI() {
 override var mainUrl="https://animecube.live"; override var name="AnimeCube"; override var lang="en"
 override val hasMainPage=true; override val hasQuickSearch=true
 override val supportedTypes=setOf(TvType.Anime,TvType.AnimeMovie)
 override val mainPage=listOf(MainPageData("Recently Updated","latest"),MainPageData("Weekly Schedule","schedule"),MainPageData("Hot This Week","hot"),MainPageData("Top Rated","top"),MainPageData("All Donghua","catalogue"))
 private val headers get()=mapOf("User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36","Referer" to "$mainUrl/")
 private fun abs(s:String,b:String=mainUrl):String?{val v=s.trim().replace("&amp;","&").replace("\\/","/");if(v.isBlank()||v.startsWith("#")||v.startsWith("javascript:",true)||v.startsWith("data:",true))return null;return runCatching{URI(b).resolve(v).toString()}.getOrNull()?.takeIf{it.startsWith("http")}}
 private fun Element.img(b:String):String?{val i=if(tagName()=="img")this else selectFirst("img")?:return null;val v=listOf("data-src","data-lazy-src","data-original","src","srcset").firstNotNullOfOrNull{i.attr(it).takeIf(String::isNotBlank)}?:return null;return abs(v.substringBefore(",").substringBefore(" "),b)}
 private fun Element.cardTitle():String=selectFirst("h2,h3,h4,.title,[class*=title]")?.text()?.trim().orEmpty().ifBlank{selectFirst("img[alt]")?.attr("alt").orEmpty()}.ifBlank{selectFirst("a[title]")?.attr("title").orEmpty()}.ifBlank{selectFirst("a")?.text()?.trim().orEmpty()}.replace(Regex("\\s+")," ").trim()
 private fun cards(root:Element,b:String):List<SearchResponse>{val out=linkedMapOf<String,SearchResponse>();for(a in root.select("a[href]")){val u=abs(a.attr("href"),b)?:continue;val path=runCatching{URI(u).path.orEmpty()}.getOrDefault("");if(!(path.contains("/anime/")||path.contains("/watch/")))continue;val card=a.closest("article,li,.card,.anime-card,.group,.grid-item,[class*=card]")?:a.parent()?:a;val t=card.cardTitle().ifBlank{a.attr("title")}.ifBlank{a.text().trim()};if(t.isBlank()||t.length>160)continue;val canonical=u;val key=canonical.substringBefore("?");out.putIfAbsent(key,newAnimeSearchResponse(t,canonical,TvType.Anime){posterUrl=card.img(b)?:a.img(b);addDubStatus(dubExist=false,subExist=true)})};return out.values.toList()}
 private fun route(d:String,p:Int)=when(d){"latest","schedule","hot","top"->if(p==1)"$mainUrl/" else "$mainUrl/?page=$p";else->"$mainUrl/anime"+if(p>1)"?page=$p" else ""}
 private fun section(doc:org.jsoup.nodes.Document,labels:List<String>):org.jsoup.nodes.Element {
  val heading=doc.select("h1,h2,h3,h4").firstOrNull{h->labels.any{h.text().contains(it,true)}}?:return doc
  var node:org.jsoup.nodes.Element?=heading
  var found:org.jsoup.nodes.Element?=null
  repeat(6){node=node?.parent();if(found==null&&node!=null&&node!!.select("a[href*='/anime/'],a[href*='/watch/']").size>=2)found=node}
  return found?:doc
 }
 override suspend fun getMainPage(page:Int,request:MainPageRequest):HomePageResponse {
  val u=route(request.data,page)
  val d=app.get(u,headers=headers,timeout=25).document
  val root=when(request.data) {
   "latest"->section(d,listOf("Recently Updated"))
   "schedule"->section(d,listOf("Schedule"))
   "hot"->section(d,listOf("Hot this week","Hot This Week"))
   "top"->section(d,listOf("Top rated","Top Rated"))
   else->d
  }
  val items=cards(root,u)
  return newHomePageResponse(request.name,items,hasNext=d.selectFirst("a[rel=next],button[aria-label*=Next],a[aria-label*=Next]")!=null)
 }
 override suspend fun search(query:String):List<SearchResponse> {
  if(query.isBlank())return emptyList()
  val q=URLEncoder.encode(query.trim(),"UTF-8")
  val candidates=listOf("$mainUrl/search?q=$q","$mainUrl/?s=$q","$mainUrl/anime?search=$q")
  for(u in candidates){val d=runCatching{app.get(u,headers=headers,timeout=20).document}.getOrNull()?:continue;val result=cards(d,u);if(result.isNotEmpty())return result}
  val sitemap=runCatching{app.get("$mainUrl/sitemap.xml",headers=headers,timeout=20).text}.getOrNull().orEmpty()
  val tokens=query.lowercase().split(Regex("\\s+")).filter{it.length>1}
  return Regex("""<loc>(https?://[^<]+/anime/[^<]+)</loc>""").findAll(sitemap).mapNotNull{m->
   val link=m.groupValues[1]
   val slug=link.substringAfterLast("/").replace("-"," ").lowercase()
   if(tokens.all{slug.contains(it)})newAnimeSearchResponse(slug.split(" ").joinToString(" "){it.replaceFirstChar(Char::uppercase)},link,TvType.Anime) else null
  }.take(30).toList()
 }
 override suspend fun quickSearch(query:String)=search(query)

 private data class RscEpisode(val code:String,val number:Int,val title:String,val season:Int?)
 private fun decodeRsc(html:String):String =
  html.replace("\\\"", "\"").replace("\\n", "\n").replace("\\/", "/")
 private fun rscAnimeTitle(html:String):String? {
  val decoded=decodeRsc(html)
  return Regex("\"animeCode\":\"[^\"]+\",\"title\":\"([^\"]+)\"").find(decoded)?.groupValues?.get(1)
 }
 private fun rscAnimePoster(html:String):String? {
  val decoded=decodeRsc(html)
  return Regex("\"animeCode\":\"[^\"]+\",\"title\":\"[^\"]+\",\"coverImage\":\"([^\"]+)\"").find(decoded)?.groupValues?.get(1)
 }
 private fun rscEpisodes(html:String):List<RscEpisode> {
  val decoded=decodeRsc(html)
  val episodePattern=Regex("\"episodeCode\":\"([A-Za-z0-9_-]+)\",\"number\":(\\\\d+),\"title\":\"([^\"]*)\"")
  val out=linkedMapOf<String,RscEpisode>()
  val groupPattern=Regex("\"officialSeasonNumber\":\"([^\"]*)\".*?\"episodes\":\\\\[(.*?)\\\\]",setOf(RegexOption.DOT_MATCHES_ALL))
  for(group in groupPattern.findAll(decoded)) {
   val season=group.groupValues[1].toIntOrNull()
   for(match in episodePattern.findAll(group.groupValues[2])) {
    val code=match.groupValues[1]
    val number=match.groupValues[2].toIntOrNull()?:continue
    val title=match.groupValues[3].replace("\\\\u0026","&")
    out.putIfAbsent(code,RscEpisode(code,number,title,season))
   }
  }
  if(out.isEmpty()) {
   for(match in episodePattern.findAll(decoded)) {
    val code=match.groupValues[1]
    val number=match.groupValues[2].toIntOrNull()?:continue
    out.putIfAbsent(code,RscEpisode(code,number,match.groupValues[3],null))
   }
  }
  return out.values.sortedWith(compareBy<RscEpisode>({it.season?:0},{it.number},{it.code}))
 }
 private fun episodeNo(s:String):Int?=Regex("(?i)(?:episode|ep)\\s*#?\\s*(\\d{1,4})").find(s)?.groupValues?.get(1)?.toIntOrNull()
 override suspend fun load(url:String):LoadResponse? {
  val response=app.get(url,headers=headers,timeout=25)
  val doc=response.document
  val html=response.text
  fun titleOf(d:org.jsoup.nodes.Document):String=d.selectFirst("h1")?.text()?.trim()?.ifBlank{null}?:d.title().substringBefore(" | ").substringBefore(" - ").trim()
  fun posterOf(d:org.jsoup.nodes.Document,b:String):String? {
   val raw=d.selectFirst("meta[property=og:image]")?.attr("content")?:d.selectFirst("img[alt]")?.let{it.attr("src").ifBlank{it.attr("data-src")}}
   return raw?.let{abs(it,b)}
  }
  fun episodeAnchors(d:org.jsoup.nodes.Document,b:String):List<Triple<String,String,Int?>> {
   val found=mutableListOf<Triple<String,String,Int?>>()
   d.select("a[href*='/watch/']").forEach{a->
    val h=abs(a.attr("href"),b)?:return@forEach
    val label=a.text().trim().ifBlank{a.attr("aria-label")}.ifBlank{a.attr("title")}
    found.add(Triple(h,label,episodeNo(label+" "+h)))
   }
   d.select("button,[role=button]").forEach{button->
    val label=button.text().trim()
    val number=episodeNo(label)?:label.toIntOrNull()?:Regex("^\\s*(\\d+)\\s*[-–]\\s*\\d+\\s*$").find(label)?.groupValues?.get(1)?.toIntOrNull()
    if(number==null)return@forEach
    val raw=listOf("data-watch-url","data-episode-url","data-href","data-url","href").firstNotNullOfOrNull{button.attr(it).takeIf(String::isNotBlank)}
    val id=listOf("data-watch-id","data-episode-id","data-episode","data-episode-code","data-id").firstNotNullOfOrNull{button.attr(it).takeIf(String::isNotBlank)}
    val click=button.attr("onclick")
    val clickUrl=Regex("""[\'"]([^\'"]*/watch/[^\'"]+)[\'"]""").find(click)?.groupValues?.get(1)
    val h=raw?.let{abs(it,b)}?:clickUrl?.let{abs(it,b)}?:id?.takeIf{it.matches(Regex("[A-Za-z0-9_-]{4,}"))}?.let{"$mainUrl/watch/$it"}?:return@forEach
    if(h.contains("/watch/"))found.add(Triple(h,label,number))
   }
   val scripts=d.select("script").joinToString("\n"){it.data().ifBlank{it.html()}}
   Regex("""(?i)["'](?:href|url|watchUrl|episodeUrl)["']\s*:\s*["']([^"']*/watch/[^"']+)["']""").findAll(scripts).forEach{m->
    val h=abs(m.groupValues[1],b)?:return@forEach
    val n=episodeNo(m.groupValues[1])
    found.add(Triple(h,n?.let{"Episode "+it}?: "Episode",n))
   }
   return found.distinctBy{it.first}.sortedWith(compareBy({it.third?:Int.MAX_VALUE},{it.first}))
  }
  val isWatch=url.contains("/watch/")
  val rscTitle=rscAnimeTitle(html)
  val title=if(isWatch)rscTitle?:titleOf(doc) else titleOf(doc).ifBlank{rscTitle.orEmpty()}
  val poster=posterOf(doc,url)?:rscAnimePoster(html)?.let{abs(it,url)}
  val plot=doc.selectFirst("meta[name=description]")?.attr("content")?:doc.selectFirst(".description,.synopsis")?.text()
  val structured=rscEpisodes(html)
  val anchors=episodeAnchors(doc,url)
  if(structured.isNotEmpty()) {
   val episodes=structured.map{ep->newEpisode("$mainUrl/watch/"+ep.code) {
    name=ep.title.ifBlank{"Episode "+ep.number}
    episode=ep.number
    season=ep.season
    posterUrl=poster
   }}
   return newTvSeriesLoadResponse(title,url,TvType.Anime,episodes){posterUrl=poster;this.plot=plot}
  }
  if(anchors.isNotEmpty()) {
   val episodes=anchors.map{(h,label,n)->newEpisode(h){name=label.ifBlank{n?.let{"Episode "+it}?:"Episode"};episode=n;posterUrl=poster}}
   return newTvSeriesLoadResponse(title,url,TvType.Anime,episodes){posterUrl=poster;this.plot=plot}
  }
  if(isWatch) {
   val n=episodeNo(title+" "+url)
   val clean=title.replace(Regex("(?i)\\s*(?:episode|ep)\\s*#?\\s*\\d+.*$"),"").trim().ifBlank{title}
   return newTvSeriesLoadResponse(clean,url,TvType.Anime,listOf(newEpisode(url){name=n?.let{"Episode "+it}?:title;episode=n;posterUrl=poster})){posterUrl=poster;this.plot=plot}
  }
  return null
 }
 private suspend fun emit(raw:String,ref:String,cb:(ExtractorLink)->Unit){val u=raw.replace("\\/","/").replace("&amp;","&").trim().removeSurrounding(34.toChar().toString()).removeSurrounding(39.toChar().toString());if(!u.startsWith("http"))return;val q=Regex("(2160|1440|1080|720|540|480)").find(u)?.groupValues?.get(1)?.toIntOrNull()?:Qualities.Unknown.value;val type=if(u.substringBefore("?").contains(".m3u8",true))ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO;cb(newExtractorLink(name,"AnimeCube "+if(q>0)q.toString()+"p" else "Auto",u,type){referer=ref;quality=q;headers=mapOf("Referer" to ref,"User-Agent" to this@AnimeCubeProvider.headers.getValue("User-Agent"))})}
 override suspend fun loadLinks(data:String,isCasting:Boolean,subtitleCallback:(SubtitleFile)->Unit,callback:(ExtractorLink)->Unit):Boolean{val p=abs(data)?:return false;val r=app.get(p,headers=headers,timeout=30);val d=r.document;val html=r.text;var count=0
 com.crazyslasher.common.SiteSubtitleDiscovery.emitFromHtml(html,p,subtitleCallback)
 suspend fun sub(raw:String,label:String){val u=abs(raw,p)?:return;if(!u.substringBefore("?").matches(Regex("(?i).*\\.(vtt|srt|ass|ssa)$")))return;subtitleCallback(newSubtitleFile(label.ifBlank{if(u.contains("en",true))"English" else "Subtitle"},u){headers=mapOf("Referer" to p)})}
 d.select("track[src],track[data-src],track[kind=subtitles]").forEach{t->sub(t.attr("src").ifBlank{t.attr("data-src")},t.attr("label").ifBlank{t.attr("srclang")})}
 val subRegex=Regex("""(?is)["'](?:file|url|src)["']\s*[:=]\s*["']([^"']+\.(?:vtt|srt|ass|ssa)(?:\?[^"']*)?)["']""")
 subRegex.findAll(html).forEach{m->sub(m.groupValues[1],if(m.groupValues[1].contains("en",true))"English" else "Subtitle")}
 val decoded=runCatching{java.net.URLDecoder.decode(html.replace("+","%2B"),"UTF-8")}.getOrDefault(html)
 val media=Regex("""(?i)https?:\\?/\\?/[^"'\s<>]+?\.(?:m3u8|mp4|pmp4)(?:\?[^"'\s<>]*)?""")
 (media.findAll(html)+media.findAll(decoded)).map{it.value}.distinct().forEach{emit(it,p,callback);count++}
 val frames=d.select("iframe[src],iframe[data-src],video source[src],source[src]").mapNotNull{abs(it.attr("src").ifBlank{it.attr("data-src")},p)}.distinct()
 for(f in frames){if(f.contains(".m3u8",true)||f.contains(".mp4",true)){emit(f,p,callback);count++}else runCatching{loadExtractor(f,p,subtitleCallback){link->callback(link);count++}}}
 val jsonPlayers=Regex("""(?i)["'](?:embedUrl|videoUrl|streamUrl|playUrl|sourceUrl)["']\s*:\s*["']([^"']+)["']""").findAll(decoded).mapNotNull{abs(it.groupValues[1],p)}.distinct()
 for(x in jsonPlayers){if(x.contains(".m3u8",true)||x.contains(".mp4",true)){emit(x,p,callback);count++}else if(x!=p)runCatching{loadExtractor(x,p,subtitleCallback){link->callback(link);count++}}}
 return count>0}
}