# crazyslasher12 CloudStream Extensions

A single CloudStream repository for donghua and anime providers maintained by **crazyslasher12**.

## Add this repository to CloudStream

Open **Settings → Extensions → Add Repository** and paste:

`https://raw.githubusercontent.com/crazyslasher12/cloudstream-extensions-crazyslasher12/builds/repo.json`

## Native plugins

- **DonghuaNation** — DonghuaNation catalogue and its bundled companion anime sources. Version 9 is the established playback baseline.
- **DonghuaZone** — latest episode listings, search, episode pages, and advertised external player extraction from DonghuaZone.

Each native plugin is published separately, so you can install DonghuaNation and DonghuaZone independently from this one repository.

## Additional indexed providers

The repository also indexes the existing upstream Animexin, Anizone, Anichi, Animenosub, and AnimePahe packages. Their binaries remain maintained by their original upstream authors.

## Build and diagnostics

GitHub Actions builds both native plugins and publishes the CloudStream repository index to the `builds` branch. A weekly scheduled check verifies that both source websites respond with listing content and that both extensions still compile.

Website checks and successful compilation do not prove that a video mirror will play or that audio works in CloudStream. Those parts still require an in-app test.
