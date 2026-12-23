<p align="center"><img src="docs/banner.jpg" alt="Parda" width="100%"></p>

<p align="center">
  <b>Your own films on your own TV, straight from your Mac.</b><br>
  Full 4K over your home Wi-Fi. No account, no cloud, no subscription.
</p>

<p align="center">
  <a href="https://github.com/pragunbhatt/parda/releases/latest/download/Parda-mac.dmg"><picture><source media="(prefers-color-scheme: dark)" srcset="docs/download-mac-dark.png"><img src="docs/download-mac-light.png" alt="Download for Mac" height="46"></picture></a>
  &nbsp;
  <a href="https://github.com/pragunbhatt/parda/releases/latest/download/Parda-tv.apk"><picture><source media="(prefers-color-scheme: dark)" srcset="docs/download-tv-dark.png"><img src="docs/download-tv-light.png" alt="Download for Android TV" height="46"></picture></a>
</p>

<p align="center">
  <a href="https://github.com/pragunbhatt/parda/releases/latest"><img src="https://img.shields.io/github/v/release/pragunbhatt/parda?label=release&color=2b4483" alt="Latest release"></a>
  <a href="https://github.com/pragunbhatt/parda/actions/workflows/build.yml"><img src="https://github.com/pragunbhatt/parda/actions/workflows/build.yml/badge.svg?branch=main" alt="Build"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/licence-GPL--3.0-2b4483" alt="Licence: GPL 3.0"></a>
</p>

<img src="docs/hero.jpg" alt="Parda on a TV, showing a row of films called Family night. In front of it is the Mac app with the same films." width="100%">

Parda is two small apps. One runs on your Mac and shares the films you choose. The other runs on your Android TV and plays them, with the controls you know from streaming apps. The films never leave your home.

*Parda* (पर्दा) is Hindi for curtain, and for the screen in a cinema.

If Parda is useful to you, please give it a star. It helps other people find it.

## What it does

**On the TV**

- **Plays the original file.** 4K stays 4K. The TV's own video chip does the work, and HDR plays if your TV has it.
- **Steps down when the Wi-Fi can't keep up.** Choose 1080p, 720p or 480p, and the Mac converts the film while you watch.
- **Sound and subtitles in every language the film has**, including subtitle files next to it. Four sizes, four looks.
- **Plays sound that many TVs can't**, such as DTS.
- **Remembers your place** in every film, and the languages you like.
- **Shows you where you're going**, with small pictures while you move through a film. There are chapters, playback speed and a sleep timer too.
- **Tells you before you start** whether your Wi-Fi is fast enough for this film.

<p align="center">
  <img src="docs/tv-film.jpg" alt="A film's page on the TV, with Play, Mark as watched and Check Wi-Fi." width="49%">
  <img src="docs/tv-player.jpg" alt="Moving through a film on the TV. A small picture shows the scene you're heading for." width="49%">
</p>

**On the Mac**

- **Drop films onto the window.** A few seconds later they're on the TV. Files stay where they are and are never copied or changed.
- **Make your own shelves.** Comedy, Family night, anything. Each group is a row on the TV.
- **Close the lid and keep watching.** One switch keeps the Mac awake, and sleep comes back by itself if you quit or the battery runs low.
- **You decide who watches.** A new TV has to ask. Compare the number on both screens and click Allow.

<p align="center">
  <img src="docs/mac.png" alt="The Mac app: a list of films, two groups on the left, and the Keep Mac awake switch at the top." width="82%">
</p>

## Get started

1. **On the Mac,** download [Parda-mac.dmg](https://github.com/pragunbhatt/parda/releases/latest/download/Parda-mac.dmg), open it, and drag Parda to Applications. The first time, macOS asks you to confirm in **System Settings > Privacy & Security**, because Parda isn't registered with Apple.
2. **On the TV,** install [Parda-tv.apk](https://github.com/pragunbhatt/parda/releases/latest/download/Parda-tv.apk). The easiest way is the free **Downloader** app from the Play Store.
3. **Open both** on the same Wi-Fi, choose your Mac on the TV, and click **Allow** on the Mac.
4. **Drop a film** onto the Mac window, and press Play.

[Installing Parda](docs/install.md) has every step, and three other ways to get the app onto a TV.

| You need | |
|---|---|
| **Mac** | Apple silicon (M1 or newer), macOS 14 or later |
| **TV** | Android TV or Google TV, Android 7 or later |
| **Network** | Both at home on the same network. For big 4K files, use 5 GHz Wi-Fi or a cable |

## Guides

- [Installing Parda](docs/install.md): Mac, TV, updates, and how to remove it
- [Using Parda](docs/guide.md): films, groups, the remote, quality, subtitles
- [When something doesn't work](docs/troubleshooting.md): the TV can't find the Mac, films that pause, missing sound
- [How Parda works](docs/how-it-works.md): what happens between the Mac and the TV
- [Building Parda](docs/building.md): build and test both apps, and make a release

## Good to know

- Parda works at home only. It isn't made for watching from somewhere else, and [shouldn't be opened to the internet](SECURITY.md).
- Pictures come from the films themselves. Parda doesn't look films up online, so there are no posters or descriptions.
- Once a day the Mac app asks GitHub if there is a newer Parda. It sends nothing about you or your films, and you can [switch it off](docs/install.md#update).
- An episode of a series shows up like any other film. There are no seasons yet.
- The Mac app needs Apple silicon. There is no version for Windows or Linux.

If you want to watch away from home, or need a big catalogue with series and user accounts, look at [Jellyfin](https://jellyfin.org). It is free and does all of that.

## Help out

Found a problem or have an idea? [Open an issue](https://github.com/pragunbhatt/parda/issues/new/choose). If you'd like to change the code, start with [CONTRIBUTING.md](CONTRIBUTING.md).

## Licence

Parda is free software under the [GNU GPL, version 3](LICENSE), © 2026 Pragun Bhatt. It stands on [Node.js, FFmpeg, Media3 and other open projects](THIRD-PARTY.md).

The films in the pictures are open films by the [Blender Foundation](https://studio.blender.org/films/). Their licences are listed [here](THIRD-PARTY.md#films-in-the-pictures).
