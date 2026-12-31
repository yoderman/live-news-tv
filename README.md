# Live TV

An Android TV app for free live streams and your own playlists, with a guide for your favorites. For private use. It was called Live News, and its app id still is `app.livenews.tv`.

- `app` is the app. `linktest` plays every candidate link in turn and records which ones work.
- `tools/rank.py` turns the test results into the app's channel list. Raise `version` in it to send a new list to installed apps.
- `tools/guide.py` boils public TV listings down to one small file. The "TV guide" workflow posts it to the `guide` release every three hours; the app fetches it from there.
- Every push to `main` builds both and posts a release.

Install: `adb install -r LiveTV.apk`

`test.keystore` is a throwaway signing key.

Your own playlists: add an address in Settings, or copy a file with
`adb push list.m3u /sdcard/Android/data/app.livenews.tv/files/` and reopen the app.

A channel that appears more than once in your playlists shows once, with every copy as a link, best picture first.
My links can be searched, sorted, and narrowed to one category.

Settings has a link check: it reads the start of each of your links and hides channels with none that work.
Pushing to `dev` only builds. Start "Screen check" by hand to run the app on an emulator and get pictures.
