# Live News TV

An Android TV app for free live news streams, for private use.

- `app` is the app. `linktest` plays every candidate link in turn and records which ones work.
- `tools/rank.py` turns the test results into the app's channel list. Raise `version` in it to send a new list to installed apps.
- Every push to `main` builds both and posts a release.

Install: `adb install -r LiveNews.apk`

`test.keystore` is a throwaway signing key.
