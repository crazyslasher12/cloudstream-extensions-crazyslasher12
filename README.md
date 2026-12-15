# crazyslasher12 CloudStream Extensions

A single CloudStream repository for donghua providers maintained by **crazyslasher12**.

## Add this repository to CloudStream

`https://raw.githubusercontent.com/crazyslasher12/cloudstream-extensions-crazyslasher12/builds/repo.json`

## Native plugins

DonghuaNation · Mister Donghua · LMAnime · ChineseAnime · DonghuaZone · DonghuaWorld · NarulDonghua · ChineseAnimeTV · MyDonghua · Anime4i · XiaoBhai Donghua · DonghuaStream.

## Player recovery standard

Every provider should expose all genuine player choices advertised by an episode page, including side-by-side tabs/buttons and dropdown/select menus. If the default player is unavailable or blocked, continue resolving the remaining advertised choices rather than stopping at the first failure. Extract player URLs from the page's server controls, linked panels, iframe/embed attributes, and encoded payloads where present. Emit each real provider independently so CloudStream can select it without relying on the website's JavaScript player switcher. Preserve English and Multi Sub options (Multi Sub can contain English), and retain every supported host—not only Dailymotion, GeoDailymotion, Rumble, or Ok.ru. Never fabricate a provider URL.

DonghuaStream is maintained as its own module on the site's current canonical .org host (the legacy .com address redirects there) and resolves the Dark Player path without registering an Odysee extractor.

GitHub Actions builds native modules and publishes the CloudStream repository index. Weekly checks compile providers and verify source-site pages. Compilation does not prove playback or audio; those require an in-app CloudStream test.
