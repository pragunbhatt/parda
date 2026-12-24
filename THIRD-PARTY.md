# Third-party software

Parda is licensed under the [GNU GPL, version 3](LICENSE). It includes the work of these projects.

## In the Mac app

| Project | Version | Licence | Source |
|---|---|---|---|
| Node.js | 26.15.1 | MIT and others | [nodejs.org](https://nodejs.org/dist/v26.15.1/) |
| FFmpeg | 9.1 | GPL 2 or later | [ffmpeg.org](https://ffmpeg.org/releases/ffmpeg-9.1.tar.xz) |
| dav1d | 1.5.5 | BSD 2-clause | [videolan.org](https://downloads.videolan.org/pub/videolan/dav1d/1.5.5/) |

Node.js is the official build. FFmpeg and dav1d are unmodified and built by [`mac/helpers.sh`](mac/helpers.sh), which lists every build option. The full licence texts are inside the app, in `Contents/Resources/Licences`.

## In the TV app

| Project | Version | Licence | Source |
|---|---|---|---|
| nextlib, with FFmpeg and libass | 1.11.1-0.19.0 | GPL 3.0 | [anilbeesetti/nextlib](https://github.com/anilbeesetti/nextlib) |
| Media3 | 1.11.1 | Apache 2.0 | [androidx/media](https://github.com/androidx/media) |
| AndroidX and Jetpack Compose | 2026.03.00 | Apache 2.0 | [androidx/androidx](https://github.com/androidx/androidx) |
| Kotlin and kotlinx.coroutines | 2.3.20 | Apache 2.0 | [JetBrains/kotlin](https://github.com/JetBrains/kotlin) |
| OkHttp | 5.3.2 | Apache 2.0 | [square/okhttp](https://github.com/square/okhttp) |
| Coil | 3.6.3 | Apache 2.0 | [coil-kt/coil](https://github.com/coil-kt/coil) |
| Anek typeface | | SIL Open Font License 1.1 | [EkType/Anek](https://github.com/EkType/Anek) |
| Mukta typeface | | SIL Open Font License 1.1 | [EkType/Mukta](https://github.com/EkType/Mukta) |

The full licence texts are in [`licences`](licences), and inside the app in `assets/licences`.

## Films in the pictures

The pictures and the clip in this repository show parts of open films, cropped and partly tinted by Parda.

| Film | Credit | Licence |
|---|---|---|
| Big Buck Bunny | © 2008 Blender Foundation, [bigbuckbunny.org](https://www.bigbuckbunny.org) | [CC BY 3.0](https://creativecommons.org/licenses/by/3.0/) |
| Sintel | © Blender Foundation, [durian.blender.org](https://durian.blender.org) | [CC BY 3.0](https://creativecommons.org/licenses/by/3.0/) |
| Tears of Steel | © Blender Foundation, [mango.blender.org](https://mango.blender.org) | [CC BY 3.0](https://creativecommons.org/licenses/by/3.0/) |
| Caminandes: Gran Dillama | © Blender Foundation, [Caminandes 2](https://studio.blender.org/projects/caminandes-2/) | [CC BY-SA 3.0](https://creativecommons.org/licenses/by-sa/3.0/) |

Because of the last one, every picture in `docs/pictures` that shows Caminandes, the clip included, may be reused under CC BY-SA 3.0 as well.
