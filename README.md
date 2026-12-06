# crazyslasher12 CloudStream Extensions

A single CloudStream repository for donghua and anime providers maintained by **crazyslasher12**.

## Add this repository to CloudStream

Open **Settings → Extensions → Add Repository** and paste:

`https://raw.githubusercontent.com/crazyslasher12/cloudstream-extensions-crazyslasher12/builds/repo.json`

## Native plugins

- **DonghuaNation** — DonghuaNation catalogue and its bundled companion anime sources. Version 1.0.9 is the established playback baseline.

## Additional indexed providers

The repository also indexes the existing upstream Animexin, Anizone, Anichi, Animenosub, and AnimePahe packages. Their binaries remain maintained by their original upstream authors.

## Build and diagnostics

GitHub Actions builds the native DonghuaNation plugin and publishes the CloudStream repository index to the `builds` branch. A weekly scheduled check verifies that DonghuaNation responds with listing content and that the extension still compiles.

Website checks and successful compilation do not prove that a video mirror will play or that audio works in CloudStream. Those parts still require an in-app test.
