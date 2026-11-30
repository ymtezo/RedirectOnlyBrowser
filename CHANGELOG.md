# Changelog

All notable changes to RedirectOnly are documented here. Versions follow the
`versionName` in [`app/build.gradle.kts`](app/build.gradle.kts). In the
focus-detox-suite monorepo they are tagged `redirectonly-v<versionName>` (the
`redirectonly-` prefix keeps package tags from colliding).

## [Unreleased]

- WebView feature gaps closed: file picker (`<input type=file>`),
  `window.open`/`target=_blank` routed back into the single surface, HTML
  fullscreen video, geolocation and camera/mic permission prompts (asked
  in-app, then runtime permission), Custom Tabs service endpoint so apps
  using `CustomTabsIntent` can open links here.
- New settings: "Dark mode for web pages" toggle (algorithmic darkening on
  API 33+, force-dark below) and "Clear browsing data" (cookies, site
  storage, cache, history).
- `compileSdk`/`targetSdk` 35.
- CI moved to the monorepo root: `redirectonly-ci.yml` (unit tests + debug APK +
  emulator instrumented tests) and `redirectonly-release.yml` (tag `redirectonly-v*`
  -> signed APK -> GitHub Release).
- Signing key: new keystore for the monorepo (`C:\Users\ymtno\keys`). It is a
  different key than the one used on the archived `ymtezo/RedirectOnlyBrowser`
  repo, so old installs cannot update in place - uninstall first.

## [0.1.0] - unreleased

First release.

- Link-only browser: no launcher entry, no address bar, no search box. Opens
  only URLs handed over by other apps (`VIEW`, `SEND`, `WEB_SEARCH`).
- Blocks search engines and recommendation feeds with editable rules
  (glob / bare host / `@@` exceptions / `/regex/`), applied to navigations and
  subresources.
- Three strictness presets: loose, standard (default), strict.
- Cosmetic (CSS) filtering to strip "related content" sections.
- Non-HTTPS support: plain `http` (optionally upgraded to `https` first),
  `ftp`, `data`, `about`. `tel:`, `mailto:`, `geo:`, `market:`, `intent://`
  are handed to the app that handles them. `file://` and `content://` are
  rejected unless enabled in settings.
