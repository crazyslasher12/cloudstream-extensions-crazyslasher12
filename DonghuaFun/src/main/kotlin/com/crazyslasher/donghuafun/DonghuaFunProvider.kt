package com.crazyslasher.donghuafun
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Element
import java.net.URI
import java.net.URLEncoder
class DonghuaFunProvider : MainAPI() {
 override var mainUrl="https://donghuafun.com"; override var name="DonghuaFun"; override var lang="en"
 override val hasMainPage=true; override val hasQuickSearch=true
 override val supportedTypes=setOf(TvType.Anime,TvType.AnimeMovie)
 override val mainPage=listOf(MainPageData("Today's Ranking","today"),MainPageData("Weekly Ranking","weekly"),MainPageData("Monthly Ranking","monthly"),MainPageData("All-Time Ranking","alltime"),MainPageData("Weekly Schedule","schedule"),MainPageData("Latest Updates","updated"),MainPageData("Donghua Catalogue","catalogue"))
 private val headers get()=mapOf("User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36","Referer" to "$mainUrl/")
 private fun abs(raw:String,base:String=mainUrl):String? { val v=raw.trim().replace("&amp;","&").replace("\\/","/"); if(v.isBlank()||v.startsWith("#")||v.startsWith("javascript:",true)||v.startsWith("data:",true))return null;return runCatching{URI(base).resolve(v).toString()}.getOrNull()?.takeIf{it.startsWith("http")} }
 private fun Element.poster(base:String):String? {val i=selectFirst("img")?:return null;val raw=listOf("data-original","data-src","data-lazy-src","data-image","src").firstNotNullOfOrNull{i.attr(it).takeIf(String::isNotBlank)}?:return null;return abs(raw,base)}
 private fun Element.titleText():String=selectFirst(".module-poster-item-title,.module-card-item-title,.video-title,.title,h3,h2")?.text()?.trim().orEmpty().ifBlank{selectFirst("a[title]")?.attr("title").orEmpty()}.ifBlank{selectFirst("img[alt]")?.attr("alt").orEmpty()}.ifBlank{selectFirst("a")?.text()?.trim().orEmpty()}.replace(Regex("\\s+")," ").trim()
 private fun cards(root:Element,base:String):List<SearchResponse>{val out=linkedMapOf<String,SearchResponse>();for(a in root.select("a[href*='/vod/detail/']")){val u=abs(a.attr("href"),base)?:continue;val c=a.closest("li,article,.module-poster-item,.module-card-item,.stui-vodlist__box,.module-item")?:a.parent()?:a;val t=c.titleText().ifBlank{a.attr("title")}.ifBlank{a.text().trim()};if(t.isBlank()||t.length>180)continue;out.putIfAbsent(u.substringBefore("?"),newAnimeSearchResponse(t,u,TvType.Anime){posterUrl=c.poster(base)?:a.poster(base);addDubStatus(dubExist=false,subExist=true)})};return out.values.toList()}
 private fun pageUrl(d:String,p:Int)=when(d){"today","weekly","monthly","alltime"->"$mainUrl/index.php/label/rank.html";"schedule"->"$mainUrl/index.php/label/weekday.html";"updated"->"$mainUrl/";else->"$mainUrl/index.php/vod/type/id/20"+if(p>1)"/page/$p.html" else ".html"}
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
  val items=cards(root,u)
  return newHomePageResponse(request.name,items,hasNext=d.selectFirst("a.page-next,a[rel=next],.page-link.next")!=null)
 }
 override suspend fun search(query:String):List<SearchResponse>{if(query.isBlank())return emptyList();val u="$mainUrl/index.php/vod/search/wd/"+URLEncoder.encode(query.trim(),"UTF-8")+".html";return cards(app.get(u,headers=headers,timeout=20).document,u)}
 override suspend fun quickSearch(query:String)=search(query)
 private fun isIndonesianOnly(a:org.jsoup.nodes.Element):Boolean {
  val group=a.closest(".module-play-list,.module-play-list-content,.stui-content__playlist,.playlist,.play-list,.module-tab-content")?:return false
  val label=group.selectFirst(".module-play-list-title,.playlist-title,.title,h3,h4")?.text().orEmpty().ifBlank{group.ownText()}
  return (label.contains("indo",true)||label.contains("indonesia",true)) && !label.contains("english",true) && !label.contains("eng",true)
 }
 private fun epNo(s:String):Int?=Regex("(?i)(?:episode|ep|第)\\s*[-:#]?\\s*(\\d{1,4})").find(s)?.groupValues?.get(1)?.toIntOrNull()?:Regex("/nid/(\\d+)").find(s)?.groupValues?.get(1)?.toIntOrNull()
 override suspend fun load(url:String):LoadResponse?{val d=app.get(url,headers=headers,timeout=20).document;val t=d.selectFirst("h1,.page-title")?.text()?.trim()?:d.title().substringBefore(" - ").trim();if(t.isBlank())return null;val raw=d.selectFirst("meta[property=og:image]")?.attr("content")?:d.selectFirst(".module-info-poster img,img")?.let{it.attr("data-original").ifBlank{it.attr("data-src")}.ifBlank{it.attr("src")}};val poster=raw?.let{abs(it,url)};val plot=d.selectFirst(".module-info-content,.content,.vod_content,.description")?.text()?.trim();val eps=d.select("a[href*='/vod/play/']").filterNot{isIndonesianOnly(it)}.mapNotNull{a->val h=abs(a.attr("href"),url)?:return@mapNotNull null;Triple(h,a.text().trim().ifBlank{a.attr("title")},epNo(a.text()+" "+h))}.distinctBy{it.first}.sortedWith(compareBy({it.third?:Int.MAX_VALUE},{it.first}));if(eps.isEmpty()){val p=url.takeIf{it.contains("/vod/play/")}?:return null;return newMovieLoadResponse(t,p,TvType.AnimeMovie,p){posterUrl=poster;this.plot=plot}};val episodes=eps.map{(h,l,n)->newEpisode(h){name=l.ifBlank{n?.let{"Episode $it"}?:"Episode"};episode=n;posterUrl=poster}};return newTvSeriesLoadResponse(t,url,TvType.Anime,episodes){posterUrl=poster;this.plot=plot}}
 private fun direct(raw:String,ref:String,cb:(ExtractorLink)->Unit){val u=raw.replace("\\/","/").replace("&amp;","&").trim().trim('"','\'');if(!u.startsWith("http"))return;val q=Regex("(2160|1440|1080|720|540|480)").find(u)?.groupValues?.get(1)?.toIntOrNull()?:Qualities.Unknown.value;val type=if(u.substringBefore("?").endsWith(".m3u8",true))ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO;cb(newExtractorLink(name,"DonghuaFun "+if(q>0)q.toString()+"p" else "Auto",u,type){referer=ref;quality=q;headers=mapOf("Referer" to ref,"User-Agent" to this@DonghuaFunProvider.headers.getValue("User-Agent"))})}
 override suspend fun loadLinks(data:String,isCasting:Boolean,subtitleCallback:(SubtitleFile)->Unit,callback:(ExtractorLink)->Unit):Boolean{val p=abs(data)?:return false;val r=app.get(p,headers=headers,timeout=25);val d=r.document;val h=r.text;var emitted=0
 com.crazyslasher.common.SiteSubtitleDiscovery.emitFromHtml(h,p,subtitleCallback)
 Regex("""(?is)(?:file|src|url)\s*[:=]\s*["']([^"']+\.(?:vtt|srt|ass)(?:\?[^"']*)?)["']""").findAll(h).forEach{m->abs(m.groupValues[1],p)?.let{subtitleCallback(newSubtitleFile(if(it.contains("eng",true))"English" else "Subtitle",it))}}
 d.select("track[src],track[data-src]").forEach{it.let{x->abs(x.attr("src").ifBlank{x.attr("data-src")},p)?.let{s->subtitleCallback(newSubtitleFile(x.attr("label").ifBlank{x.attr("srclang").ifBlank{"Subtitle"}},s))}}}
 val decoded=runCatching{java.net.URLDecoder.decode(h.replace("+","%2B"),"UTF-8")}.getOrDefault(h)
 val re=Regex("""(?i)https?:\\?/\\?/[^"'\\s<>]+?\.(?:m3u8|mp4|pmp4)(?:\?[^"'\\s<>]*)?""")
 (re.findAll(h)+re.findAll(decoded)).map{it.value}.distinct().forEach{direct(it,p,callback);emitted++}
 val frames=d.select("iframe[src],iframe[data-src],video source[src],source[src]").mapNotNull{abs(it.attr("src").ifBlank{it.attr("data-src")},p)}.distinct()
 for(f in frames){if(f.contains(".m3u8",true)||f.contains(".mp4",true)){direct(f,p,callback);emitted++}else runCatching{loadExtractor(f,p,subtitleCallback,callback)}}
 val players=Regex("""(?i)["'](?:url|src|link|playurl)["']\s*[:=]\s*["']([^"']+)["']""").findAll(decoded).mapNotNull{abs(it.groupValues[1],p)}.distinct()
 for(x in players){if(x.contains(".m3u8",true)||x.contains(".mp4",true)){direct(x,p,callback);emitted++}else if(x!=p)runCatching{loadExtractor(x,p,subtitleCallback,callback)}}
 return emitted>0||frames.isNotEmpty()||players.isNotEmpty()}
}