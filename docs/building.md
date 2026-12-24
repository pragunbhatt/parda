# Building Parda

You need a Mac with Apple silicon and:

| For | You need |
|---|---|
| The Mac app | Xcode or its command line tools (`xcode-select --install`), and Python 3 |
| The TV app | JDK 17 and the Android SDK |
| The tests | `ffmpeg` (`brew install ffmpeg`), which makes the short clips they play |

## The Mac app

```sh
mac/build.sh
open build/mac.noindex/Parda.app
```

The first build takes a few minutes longer. It downloads Node and builds ffmpeg from source, checks both against known checksums, and keeps them in `vendor/`.

`mac/build.sh dmg` also makes the disk image.

To try something without touching your own library, start the app with another folder. Quit Parda first, because only one copy runs at a time.

```sh
PARDA_APP_DATA=/tmp/parda-try build/mac.noindex/Parda.app/Contents/MacOS/Parda
```

## The TV app

```sh
tv/build.sh Preview
adb install -r tv/app/build/outputs/apk/preview/app-preview.apk
```

**Preview** installs as a second app beside the real one, so your own Parda and your places in films stay as they are. `tv/build.sh` without a word makes the release version.

If Gradle can't find the Android SDK, set `ANDROID_HOME`, or write its place in `tv/local.properties`:

```properties
sdk.dir=/path/to/android/sdk
```

## The tests

```sh
test/all.sh
```

This starts private copies of the server with clips made on the spot, and plays, converts, groups and removes them. Then it checks that the Mac always gets its sleep back, with stand-ins for the battery and the power settings. It takes about a minute and never touches your films.

Run `mac/build.sh` first: the tests use the Node and ffmpeg that are inside the app.

GitHub builds both apps and runs these tests whenever the code changes. It is sometimes short of Macs. If **Mac app and tests** is cancelled before its first step, nothing was tested yet, and it needs another run.

## Making a release

Android only installs an update if it is signed with the same key as the app it replaces. The key isn't in this repository and must never be. `tv/local.properties` says where it is:

```properties
parda.signing=/path/to/signing.properties
```

That file has three lines: `file`, `alias` and `password`. Without it the TV app is signed with Android's test key, which is fine for your own TV.

1. Put the new number in [`VERSION`](../VERSION). Both apps take it from there.
2. Describe the changes at the top of [`CHANGELOG.md`](../CHANGELOG.md).
3. Run `./release.sh`. It builds both apps, checks the signature, runs the tests, and puts three files in `build/release`.
4. Install both apps and watch something.
5. Commit, tag, and publish:

   ```sh
   git tag v0.4.0
   git push origin main v0.4.0
   gh release create v0.4.0 build/release/* --title "Parda 0.4.0" --notes "What changed"
   ```

The download links in the README always lead to the latest release, so they don't need to change.
