# crazyslasher12 CloudStream Extensions

A single CloudStream repository for donghua and anime providers maintained by **crazyslasher12**.

## Add this repository to CloudStream

Open **Settings → Extensions → Add Repository** and paste:

`https://raw.githubusercontent.com/crazyslasher12/cloudstream-extensions-crazyslasher12/builds/repo.json`

## Native plugins

- **DonghuaNation** — established Chinese animation catalogue and playback provider.
- **Mister Donghua** — English-subbed donghua provider.
- **LMAnime** — LMANIME catalogue with site-matched homepage sections, episode navigation, and Dailymotion player extraction.
- **ChineseAnime** — ChineseAnime.in catalogue with English-subbed episodes and GeoDailymotion extraction; playback requires in-app verification.
- **DonghuaZone** — Blogger-based DonghuaZone catalogue with English and Multi Sub player choices; playback requires in-app verification.

## Additional indexed providers

The repository also indexes the existing upstream Animexin, Anizone, Anichi, Animenosub, and AnimePahe packages. Their binaries remain maintained by their original upstream authors.

## Build and diagnostics

GitHub Actions builds the native plugins and publishes the CloudStream repository index to the `builds` branch. A weekly scheduled check verifies that the native extensions compile and that the source websites respond with listing content.

Website checks and successful compilation do not prove that a video mirror will play or that audio works in CloudStream. Those parts still require an in-app test.
