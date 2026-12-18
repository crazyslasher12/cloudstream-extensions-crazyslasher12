package com.crazyslasher.animecube
import android.util.Base64
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Element
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class AnimeCubeProvider : MainAPI() {
 override var mainUrl="https://animecube.live"; override var name="AnimeCube"; override var lang="en"
 override val hasMainPage=true; override val hasQuickSearch=true
 override val supportedTypes=setOf(TvType.Anime,TvType.AnimeMovie)
 override val mainPage=listOf(MainPageData("Recently Updated","latest"),MainPageData("Weekly Schedule","schedule"),MainPageData("Hot This Week","hot"),MainPageData("Top Rated","top"),MainPageData("All Donghua","catalogue"))
 private val headers get()=mapOf("User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36","Referer" to "$mainUrl/")
 private fun abs(s:String,b:String=mainUrl):String?{val v=s.trim().replace("&amp;","&").replace("\\/","/");if(v.isBlank()||v.startsWith("#")||v.startsWith("javascript:",true)||v.startsWith("data:",true))return null;return runCatching{URI(b).resolve(v).toString()}.getOrNull()?.takeIf{it.startsWith("http")}}
 private fun Element.img(b:String):String?{val i=if(tagName()=="img")this else selectFirst("img")?:return null;val v=listOf("data-src","data-lazy-src","data-original","src","srcset").firstNotNullOfOrNull{i.attr(it).takeIf(String::isNotBlank)}?:return null;return abs(v.substringBefore(",").substringBefore(" "),b)}
 private fun Element.cardTitle():String=selectFirst("h2,h3,h4,.title,[class*=title]")?.text()?.trim().orEmpty().ifBlank{selectFirst("img[alt]")?.attr("alt").orEmpty()}.ifBlank{selectFirst("a[title]")?.attr("title").orEmpty()}.ifBlank{selectFirst("a")?.text()?.trim().orEmpty()}.replace(Regex("\\s+")," ").trim()
 private fun cards(root:Element,b:String):List<SearchResponse>{
  // Catalogue cards must point to title/detail pages. Watch URLs are episode/player
  // routes and were previously being mistaken for additional catalogue entries.
  val out=linkedMapOf<String,SearchResponse>()
  for(a in root.select("a[href]")){
   val u=abs(a.attr("href"),b)?:continue
   val uri=runCatching{URI(u)}.getOrNull()?:continue
   val path=uri.path.orEmpty().replace(Regex("/{2,}"),"/").trimEnd('/')
   if(!path.matches(Regex("(?i)^/anime/[^/]+$")))continue
   val card=a.closest("article,li,.card,.anime-card,.group,.grid-item,[class*=card]")?:a.parent()?:a
   val t=card.cardTitle().ifBlank{a.attr("title")}.ifBlank{a.text().trim()}
    .replace(Regex("\\s+")," ").trim()
   if(t.isBlank()||t.length>160)continue
   // URL identity avoids collapsing two genuinely distinct titles that happen
   // to share a display name. Query/tracking variants and duplicate anchors
   // still collapse to one canonical detail route.
   val key=uri.host.orEmpty().lowercase()+path.lowercase()
   out.putIfAbsent(key,newAnimeSearchResponse(t,u,TvType.Anime){
    posterUrl=card.img(b)?:a.img(b)
    addDubStatus(dubExist=false,subExist=true)
   })
  }
  return out.values.toList()
 }
 private fun route(d:String,p:Int)=when(d){"latest","schedule","hot","top"->if(p==1)"$mainUrl/" else "$mainUrl/?page=$p";else->"$mainUrl/catalog"+if(p>1)"?page=$p" else ""}
 private var animeCubeCatalogueCache:List<String>?=null
 private var animeCubeCatalogueCacheAt=0L
 private fun titleFromCatalogueSlug(slug:String):String=slug.replace('-', ' ').split(' ').filter{it.isNotBlank()}.joinToString(" "){it.replaceFirstChar{c->c.uppercase()}}
 private suspend fun animeCubeCatalogueSlugs():List<String> {
  val now=System.currentTimeMillis()
  animeCubeCatalogueCache?.takeIf{now-animeCubeCatalogueCacheAt<6*60*60*1000L}?.let{return it}
  val root=runCatching{app.get("$mainUrl/sitemap.xml",headers=headers,timeout=25).text}.getOrDefault("")
  val sitemapUrls=Regex("""<loc>\s*(https?://[^<]+)\s*</loc>""",RegexOption.IGNORE_CASE)
   .findAll(root).map{it.groupValues[1].trim()}
   .filter{it.endsWith(".xml",true)||it.contains("sitemap",true)}
   .filter{runCatching{URI(it).host.equals(URI(mainUrl).host,true)}.getOrDefault(false)}
   .distinct().toList()
  val payloads=mutableListOf(root)
  for(sitemap in sitemapUrls) {
   val body=runCatching{app.get(sitemap,headers=headers,timeout=25).text}.getOrNull()
   if(!body.isNullOrBlank())payloads.add(body)
  }
  val pattern=Regex("""https?://(?:www\.)?animecube\.live/anime/([a-z0-9-]+)(?:[/?#<]|$)""",RegexOption.IGNORE_CASE)
  val slugs=payloads.flatMap{body->pattern.findAll(body).map{it.groupValues[1].lowercase()}.toList()}
   .filter{it.isNotBlank()&&it!="anime"&&!it.contains("episode")}
   .distinct()
  if(slugs.isNotEmpty()){animeCubeCatalogueCache=slugs;animeCubeCatalogueCacheAt=now}
  return slugs
 }
 private fun animeCubeRscCatalogueMetadata(html:String):Map<String,Pair<String,String?>> {
  val joined=buildString{rscPushRegex.findAll(html).forEach{append(unescapeRscString(it.groupValues[2]))}}
  val out=linkedMapOf<String,Pair<String,String?>>()
  val cardPattern=Regex("""\{[^{}]*?"slug":"[a-z0-9-]+"[^{}]*?\\}""",RegexOption.IGNORE_CASE)
  for(match in cardPattern.findAll(joined)) {
   val node=runCatching{animeCubeJson.readTree(match.value)}.getOrNull()?:continue
   val slug=node.path("slug").asText().lowercase()
   if(slug.isBlank())continue
   val title=node.path("title").asText().ifBlank{titleFromCatalogueSlug(slug)}
   val image=node.path("coverImage").asText().ifBlank{node.path("poster").asText()}
   out.putIfAbsent(slug,title to image.takeIf{it.startsWith("http")||it.startsWith("/")})
  }
  return out
 }
 private suspend fun animeCubeCatalogue(html:String,base:String):List<SearchResponse> {
  val slugs=animeCubeCatalogueSlugs().ifEmpty{
   Regex("""(?i)/anime/([a-z0-9-]+)""").findAll(html).map{it.groupValues[1].lowercase()}.distinct().toList()
  }
  if(slugs.isEmpty())return emptyList()
  val metadata=animeCubeRscCatalogueMetadata(html)
  return slugs.mapNotNull{slug->
   if(!slug.matches(Regex("[a-z0-9-]+"))||slug=="anime"||slug.contains("episode"))return@mapNotNull null
   val meta=metadata[slug]
   val title=meta?.first?.takeIf{it.isNotBlank()}?:titleFromCatalogueSlug(slug)
   val poster=meta?.second?.let{abs(it,base)}
   newAnimeSearchResponse(title,"$mainUrl/anime/$slug",TvType.Anime){
    posterUrl=poster
    addDubStatus(dubExist=false,subExist=true)
   }
  }.distinctBy{it.url.substringBefore('?').trimEnd('/').lowercase()}
 }
 private fun section(doc:org.jsoup.nodes.Document,labels:List<String>):org.jsoup.nodes.Element {
  val heading=doc.select("h1,h2,h3,h4").firstOrNull{h->labels.any{h.text().contains(it,true)}}?:return doc
  var node:org.jsoup.nodes.Element?=heading
  var found:org.jsoup.nodes.Element?=null
  repeat(6){node=node?.parent();if(found==null&&node!=null&&node!!.select("a[href*='/anime/']").size>=2)found=node}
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
  val allDirectory=if(request.data=="catalogue")animeCubeCatalogue(d.html(),u) else emptyList()
  val items=if(request.data=="catalogue")allDirectory.drop((page-1).coerceAtLeast(0)*24).take(24) else cards(root,u)
  fun pageParam(uri:URI?):Int?=uri?.rawQuery?.split("&")?.firstNotNullOfOrNull{part->
   val pair=part.split("=",limit=2)
   if(pair.size==2&&pair[0]=="page")pair[1].toIntOrNull() else null
  }
  val current=runCatching{URI(u)}.getOrNull()
  val currentPage=pageParam(current)?:page
  val nextLinks=d.select("a[rel=next][href],a[aria-label*=Next][href],a[title*=Next][href]")
  val hasNext=if(request.data=="catalogue")allDirectory.size>page*24 else nextLinks.any{a->
   val next=abs(a.attr("href"),u)?:return@any false
   val nextUri=runCatching{URI(next)}.getOrNull()?:return@any false
   val nextPage=pageParam(nextUri)
   next!=u && (nextPage==null || nextPage>currentPage)
  }
  return newHomePageResponse(request.name,items,hasNext=hasNext)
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

 private data class RscEpisode(val code:String,val number:Int,val title:String,val season:Int?,val tabId:String="primary-1",val seasonId:String="tab-1")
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
 private val rscPushRegex=Regex("""self\.__next_f\.push\(\[(\d+),\s*"((?:[^"\\]|\\.)*)"\]\)""")
 private fun unescapeRscString(value:String):String {
  val out=StringBuilder(value.length);var i=0
  while(i<value.length) {
   val c=value[i]
   if(c=='\\'&&i+1<value.length) {
    when(val n=value[i+1]) {
     '"'->{out.append('"');i+=2}
     '\\'->{out.append('\\');i+=2}
     '/'->{out.append('/');i+=2}
     'b'->{out.append('\b');i+=2}
     'f'->{out.append('\u000C');i+=2}
     'n'->{out.append('\n');i+=2}
     'r'->{out.append('\r');i+=2}
     't'->{out.append('\t');i+=2}
     'u'->{if(i+5<value.length){val code=value.substring(i+2,i+6).toIntOrNull(16);if(code!=null){out.append(code.toChar());i+=6}else{out.append(c);i++}}else{out.append(c);i++}}
     else->{out.append(n);i+=2}
    }
   } else {out.append(c);i++}
  }
  return out.toString()
 }
 private fun rscAnimeNode(html:String):JsonNode? {
  val joined=buildString { rscPushRegex.findAll(html).forEach{append(unescapeRscString(it.groupValues[2]))} }
  val marker="\"anime\":{"
  var cursor=0
  while(cursor<joined.length) {
   val idx=joined.indexOf(marker,cursor);if(idx<0)break
   val begin=idx+marker.length-1
   var depth=0;var quoted=false;var escaped=false;var finish=-1
   for(i in begin until joined.length) {
    val c=joined[i]
    if(escaped){escaped=false;continue}
    if(c=='\\'){escaped=true;continue}
    if(c=='"'){quoted=!quoted;continue}
    if(!quoted){if(c=='{')depth++ else if(c=='}'){depth--;if(depth==0){finish=i+1;break}}}
   }
   if(finish>begin) {
    val node=runCatching{animeCubeJson.readTree(joined.substring(begin,finish))}.getOrNull()
    if(node!=null&&node.isObject)return node
    cursor=finish
   } else cursor=idx+marker.length
  }
  return null
 }
 private fun rscEpisodes(html:String):List<RscEpisode> {
  val anime=rscAnimeNode(html)?:return emptyList()
  val out=linkedMapOf<String,RscEpisode>()
  val tabs=anime.path("primaryTabs")
  if(tabs.isArray) for(tab in tabs) {
   val tabId=tab.path("id").asText("primary-1").ifBlank{"primary-1"}
   val seasons=tab.path("seasons")
   if(seasons.isArray) for(seasonNode in seasons) {
    val seasonId=seasonNode.path("id").asText("tab-1").ifBlank{"tab-1"}
    val season=seasonNode.path("officialSeasonNumber").asText().toIntOrNull()
    val episodes=seasonNode.path("episodes")
    if(episodes.isArray) for(ep in episodes) {
     val id=ep.path("id").asText().ifBlank{ep.path("episodeCode").asText()}
     val number=ep.path("number").asDouble(-1.0).toInt()
     if(id.isBlank()||number<0)continue
     val title=ep.path("title").asText().replace("\\u0026","&")
     out.putIfAbsent(id,RscEpisode(id,number,title,season,tabId,seasonId))
    }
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
   val slug=runCatching{URI(url).path.substringAfterLast("/")}.getOrDefault("")
   val episodes=structured.map{ep->
    val epUrl="$mainUrl/anime/"+slug+"?primaryTabId="+URLEncoder.encode(ep.tabId,"UTF-8")+
     "&seasonId="+URLEncoder.encode(ep.seasonId,"UTF-8")+
     "&episodeId="+URLEncoder.encode(ep.code,"UTF-8")
    newEpisode(epUrl) {
     name=ep.title.ifBlank{"Episode "+ep.number}
     episode=ep.number
     season=ep.season
     posterUrl=poster
    }
   }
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

 private val animeCubeJson=ObjectMapper()
 private var animeCubeVersions:JsonNode?=null
 private var animeCubeVersionsAt=0L
 private fun animeCubeObf():String {
  val bytes=ByteArray(16);SecureRandom().nextBytes(bytes)
  return bytes.joinToString(""){"%02x".format(it)}
 }
 private fun animeCubeDecrypt(value:String,keyMaterial:String):String {
  val key=MessageDigest.getInstance("SHA-256").digest(keyMaterial.toByteArray(Charsets.UTF_8))
  val raw=Base64.decode(value,Base64.DEFAULT)
  require(raw.size>28)
  val cipher=Cipher.getInstance("AES/GCM/NoPadding")
  cipher.init(Cipher.DECRYPT_MODE,SecretKeySpec(key,"AES"),GCMParameterSpec(128,raw.copyOfRange(0,12)))
  return String(cipher.doFinal(raw.copyOfRange(12,raw.size)),Charsets.UTF_8)
 }
 private suspend fun animeCubeVersion(slug:String,tab:String,season:String):String? {
  val now=System.currentTimeMillis()
  if(animeCubeVersions==null||now-animeCubeVersionsAt>180000L) {
   val obf=animeCubeObf()
   val response=runCatching{app.get("$mainUrl/api/anime-sources-versions",headers=headers+mapOf("X-Obf" to obf,"Accept" to "application/json"),timeout=30)}.getOrNull()
   if(response!=null) {
    val raw=response.text
    val etag=response.headers["X-Registry-ETag"]?:response.headers["x-registry-etag"]
    val envelope=runCatching{animeCubeJson.readTree(raw)}.getOrNull()
    val encrypted=envelope?.path("d")?.asText()?.takeIf{it.isNotBlank()}
    val decoded=if(encrypted!=null&&!etag.isNullOrBlank())runCatching{animeCubeDecrypt(encrypted,obf+"|"+etag)}.getOrNull() else raw
    val parsed=decoded?.let{runCatching{animeCubeJson.readTree(it)}.getOrNull()}
    if(parsed?.path("bySeason")?.isObject==true){animeCubeVersions=parsed;animeCubeVersionsAt=now}
   }
  }
  return animeCubeVersions?.path("bySeason")?.path(slug)?.path(tab)?.path(season)?.asText()?.takeIf{it.isNotBlank()}
 }
 private suspend fun animeCubeApiPlayers(page:String,embeds:MutableSet<String>) {
  val uri=runCatching{URI(page)}.getOrNull()?:return
  if(!uri.path.startsWith("/anime/"))return
  val parts=uri.path.split("/").filter{it.isNotBlank()}
  val slug=parts.getOrNull(1)?:return
  fun query(name:String,default:String):String {
   return uri.rawQuery.orEmpty().split("&").firstNotNullOfOrNull{part->
    val pair=part.split("=",limit=2)
    if(pair.size==2&&pair[0]==name)runCatching{java.net.URLDecoder.decode(pair[1],"UTF-8")}.getOrNull() else null
   }?:default
  }
  val tab=query("primaryTabId","primary-1")
  val season=query("seasonId","tab-1")
  val episode=query("episodeId","")
  if(episode.isBlank())return
  var version=animeCubeVersion(slug,tab,season)?:return
  suspend fun fetchSources(v:String):JsonNode? {
   val obf=animeCubeObf()
   val api="$mainUrl/api/anime/"+slug+"/episode/"+episode+"/sources?v="+URLEncoder.encode(v,"UTF-8")+
    "&primaryTabId="+URLEncoder.encode(tab,"UTF-8")+"&seasonId="+URLEncoder.encode(season,"UTF-8")
   val response=runCatching{app.get(api,headers=headers+mapOf("Referer" to "$mainUrl/anime/"+slug,"X-Obf" to obf,"Accept" to "application/json"),timeout=30)}.getOrNull()?:return null
   val raw=response.text
   val envelope=runCatching{animeCubeJson.readTree(raw)}.getOrNull()?:return null
   val encrypted=envelope.path("d").asText().takeIf{it.isNotBlank()}
   val decoded=if(encrypted!=null)runCatching{animeCubeDecrypt(encrypted,obf+"|"+v)}.getOrNull() else raw
   val root=decoded?.let{runCatching{animeCubeJson.readTree(it)}.getOrNull()}?:envelope
   return root.path("sources").takeIf{it.isArray}
  }
  var sources=fetchSources(version)
  if(sources==null||sources.isEmpty) {
   animeCubeVersions=null;animeCubeVersionsAt=0L
   version=animeCubeVersion(slug,tab,season)?:return
   sources=fetchSources(version)
  }
  if(sources==null||!sources.isArray)return
  for(source in sources) {
   val platform=source.path("platform").asText("dailymotion").lowercase()
   val video=source.path("videoId").asText()
   val privateId=source.path("privateId").asText()
   when(platform) {
    "dailymotion",""->{val id=privateId.ifBlank{video};if(id.isNotBlank())embeds.add("https://geo.dailymotion.com/player/x1h6z6.html?video="+URLEncoder.encode(id,"UTF-8"))}
    "rumble"->{if(video.isNotBlank())embeds.add("https://rumble.com/embed/"+(if(video.startsWith("v",true))video else "v"+video))}
    "youtube"->{if(video.isNotBlank())embeds.add("https://www.youtube.com/watch?v="+URLEncoder.encode(video,"UTF-8"))}
   }
  }
 }
 private suspend fun emit(raw:String,ref:String,cb:(ExtractorLink)->Unit){val u=raw.replace("\\/","/").replace("&amp;","&").trim().removeSurrounding(34.toChar().toString()).removeSurrounding(39.toChar().toString());if(!u.startsWith("http"))return;val q=Regex("(2160|1440|1080|720|540|480)").find(u)?.groupValues?.get(1)?.toIntOrNull()?:Qualities.Unknown.value;val type=if(u.substringBefore("?").contains(".m3u8",true))ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO;cb(newExtractorLink(name,"AnimeCube "+if(q>0)q.toString()+"p" else "Auto",u,type){referer=ref;quality=q;headers=mapOf("Referer" to ref,"User-Agent" to this@AnimeCubeProvider.headers.getValue("User-Agent"))})}
 override suspend fun loadLinks(data:String,isCasting:Boolean,subtitleCallback:(SubtitleFile)->Unit,callback:(ExtractorLink)->Unit):Boolean {
  val page=abs(data)?:return false
  val response=app.get(page,headers=headers,timeout=30)
  val doc=response.document
  val html=response.text
  com.crazyslasher.common.SiteSubtitleDiscovery.emitFromHtml(html,page,subtitleCallback)

  val direct=linkedSetOf<String>()
  val embeds=linkedSetOf<String>()
  // AnimeCube's Dailymotion IDs are returned by its encrypted sources API, not page HTML.
  animeCubeApiPlayers(page,embeds)
  fun candidate(raw:String?) {
   val value=raw?.trim()?.replace("\\/", "/")?.replace("&amp;","&")?.removeSurrounding("\"")?.removeSurrounding("'")?:return
   if(value.isBlank()||value.startsWith("data:",true)||value.startsWith("javascript:",true))return
   val resolved=abs(value,page)?:return
   if(resolved.substringBefore("?").matches(Regex("(?i).+\\.(?:m3u8|mp4|pmp4)$"))) direct.add(resolved)
   else if(resolved.startsWith("http://")||resolved.startsWith("https://")) embeds.add(resolved)
  }

  // Preserve every player exposed through iframe, embed, object, video, and lazy attributes.
  doc.select("iframe[src],iframe[data-src],iframe[data-lazy-src],iframe[data-url],iframe[data-embed],embed[src],object[data],video[src],video source[src],video source[data-src],source[src],source[data-src],a[data-embed],a[data-url]").forEach { el ->
   listOf("src","data-src","data-lazy-src","data-url","data-embed","data-embed-url","data-video","data-file","data-href","data-link","data-player","data-source","href","data").forEach { key ->
    el.attr(key).takeIf { it.isNotBlank() }?.let { candidate(it) }
   }
  }

  // Player tabs are often plain anchors whose visible label (for example "DM Player")
  // is the only indication that the href is a selectable mirror.
  doc.select("a[href],button,[role=button],[data-player-id],[data-server]").forEach { el ->
   val label=listOf(el.text(),el.attr("aria-label"),el.attr("title"),el.attr("data-name"),el.attr("data-title"),el.attr("data-player"),el.attr("data-server"))
    .filter(String::isNotBlank).joinToString(" ")
   if(Regex("""(?i)\b(?:dm|dailymotion|player|server|source|mirror|watch)\b""").containsMatchIn(label)) {
    listOf("href","src","data-href","data-url","data-src","data-embed","data-embed-url","data-player-url","data-video-url","data-video","data-file","data-player","data-server","data-id","data-video-id","onclick").forEach { key ->
     val value=el.attr(key)
     if(value.isNotBlank()) {
      candidate(value)
      Regex("""(?i)(?:https?:)?//[^\s"'<>]+""").findAll(value).forEach { candidate(it.value) }
     }
    }
    el.select("iframe[src],iframe[data-src],source[src],video[src],[data-embed-url],[data-player-url]").forEach { nested ->
     listOf("src","data-src","data-embed-url","data-player-url").forEach { key -> nested.attr(key).takeIf(String::isNotBlank)?.let(::candidate) }
    }
   }
  }
  // Also inspect non-labelled player configuration attributes.
  doc.select("[onclick],[data-embed-url],[data-player-url],[data-video-url],[data-source],[data-video-id]").forEach { el ->
   listOf("onclick","data-embed-url","data-player-url","data-video-url","data-source").forEach { key ->
    val value=el.attr(key)
    Regex("""(?i)(?:https?:)?//[^\s"'<>]+""").findAll(value).forEach { candidate(it.value) }
   }
  }
  val scriptText=doc.select("script").joinToString("\n"){it.data().ifBlank{it.html()}}
   .replace("\\/","/").replace("\\u0026","&").replace("&amp;","&")
  val urlPattern=Regex("""(?i)(?:https?:)?//[^\s"'<>\\]+|(?:https?:)?\\/\\/[^\s"'<>]+""")
  urlPattern.findAll(scriptText).forEach { candidate(it.value) }
  val playerValuePattern=Regex("""(?i)["'](?:embedUrl|embed_url|iframe|iframeUrl|playerUrl|player_url|videoUrl|streamUrl|playUrl|sourceUrl|file|src|url)["']\s*[:=]\s*["']([^"']+)["']""")
  playerValuePattern.findAll(scriptText).forEach { candidate(it.groupValues[1]) }

  // Older and custom Dailymotion embeds may expose only a DM.player() video ID.
  // Resolve that ID to the site's actual Dailymotion embed route for CloudStream's extractor.
  val dmPlayerIdPattern=Regex("""(?is)DM\.player\s*\([^,]+,\s*\{.*?["']?video["']?\s*:\s*["']?([0-9A-Za-z]+)""")
  dmPlayerIdPattern.findAll(scriptText).forEach { match ->
   candidate("https://www.dailymotion.com/embed/video/"+match.groupValues[1])
  }
  // Some legacy pages store the Dailymotion embed URL in a named input value.
  doc.select("#dmcloudUrlEmissionSelect,input[id*=dmcloudUrlEmissionSelect]").forEach { input ->
   input.attr("value").takeIf(String::isNotBlank)?.let(::candidate)
  }

  // Dailymotion player URLs may be escaped in server-rendered state.
  val dailymotionPattern=Regex("""(?i)(?:https?:)?(?:\\/|/){2}(?:www\.)?(?:dailymotion\.com|geo\.dailymotion\.com|dai\.ly)[^"'\s<>\\]*""")
  dailymotionPattern.findAll(html).forEach { candidate(it.value) }
  dailymotionPattern.findAll(scriptText).forEach { candidate(it.value) }

  var emitted=0
  for(url in direct) emit(url,page) { link -> callback(link); emitted++ }
  val resolved=com.crazyslasher.common.CloudStreamLinkResolver.loadExtractorsBounded(
   urls=embeds.toList(),
   referer=page,
   subtitleCallback=subtitleCallback,
   callback={link->callback(link);emitted++},
   maxConcurrent=3,
   timeoutMs=35_000L
  )
  return emitted>0 || resolved
 }
}
