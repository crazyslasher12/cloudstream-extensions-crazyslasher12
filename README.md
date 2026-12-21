# crazyslasher12 CloudStream Extensions

A single CloudStream repository for donghua providers maintained by **crazyslasher12**.

## Add this repository to CloudStream

`https://raw.githubusercontent.com/crazyslasher12/cloudstream-extensions-crazyslasher12/builds/repo.json`

## Native plugins

Anime4i · AnimeCube · ChineseAnime · ChineseAnimeTV · Donghive · DonghuaFun · DonghuaNation · DonghuaWorld · DonghuaZone · LMAnime · MisterDonghua · MyDonghua · NarulDonghua · XiaoBhai.

## Provider quality and site fidelity

See [PROVIDER_SITE_FIDELITY_AUDIT.md](PROVIDER_SITE_FIDELITY_AUDIT.md) for the 14-site homepage/catalogue baseline and audit priorities, [CLOUDSTREAM_2_0_PLAN.md](CLOUDSTREAM_2_0_PLAN.md) for the engineering sequence, and [CLOUDSTREAM_2_0_TEST_MATRIX.md](CLOUDSTREAM_2_0_TEST_MATRIX.md) for acceptance status.

## Player recovery standard

Every provider should expose all genuine player choices advertised by an episode page, including side-by-side tabs/buttons and dropdown/select menus. If the default player is unavailable or blocked, continue resolving the remaining advertised choices rather than stopping at the first failure. Extract player URLs from the page's server controls, linked panels, iframe/embed attributes, and encoded payloads where present. Emit each real provider independently so CloudStream can select it without relying on the website's JavaScript player switcher. Preserve English and Multi Sub options (Multi Sub can contain English), and retain every supported host—not only Dailymotion, GeoDailymotion, Rumble, or Ok.ru. Never fabricate a provider URL.

GitHub Actions builds native modules and publishes the CloudStream repository index. Automated source checks verify reachability and observable page/player structures; compilation and source reachability do not prove in-app playback or audio. Those require CloudStream device tests.

## Upstream attributions

See [UPSTREAM_ATTRIBUTIONS.md](UPSTREAM_ATTRIBUTIONS.md) for upstream attribution notices.
