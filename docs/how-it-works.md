# How Parda works

<picture><source media="(max-width: 600px)" srcset="pictures/how-it-works-phone.webp"><img src="pictures/how-it-works.webp" alt="Your Mac shares the films you choose. They travel over your home Wi-Fi and stay at home. Your TV plays the original file, up to 4K." width="100%"></picture>

Parda is two apps and a small movie server. The server is a plain Node program that lives inside the Mac app.

```mermaid
flowchart LR
  films[("Films on the Mac")] --> server
  window["Mac window<br>(SwiftUI)"] -- "add, group, allow" --> server
  ffmpeg["ffmpeg"] <-- "only for lower qualities" --> server
  server["Movie server<br>(Node)"] -- "list and pictures" --> screens["TV screens<br>(Compose)"]
  server -- "the film" --> player["TV player<br>(Media3)"]
```

## Finding each other

The Mac app announces itself on the home network with Bonjour, as `_parda._tcp`. The TV listens for that. Some routers block it, so if the TV hears nothing it also tries port 8787 on each address of its own network.

The server starts on port 8787, or on one of the ten after it if that one is taken.

## Letting a TV in

A new TV asks to join. The server makes a four-digit number, and both screens show it. When you click **Allow**, the TV gets a key of its own, which it sends with every request from then on. You can remove a TV on the Mac at any time, and its key stops working.

Changing the library is a separate door. It only opens to requests from the same Mac that carry a secret made fresh each time the app starts.

## Playing a film

In original quality the server sends the bytes of the file, whichever part the player asks for. Nothing is converted, so the Mac has very little to do and the picture is exactly what is in the file.

The TV's own video chip decodes it. For sound the TV can't handle, such as DTS on many models, the TV app falls back to a software decoder. The player keeps up to three minutes of film loaded, as far as the TV's memory allows, so a short dip in the Wi-Fi goes unnoticed. If the connection drops, the player tries to reconnect for about half a minute and carries on from the same spot.

## Lower qualities

A file recorded at 60 Mbps doesn't fit through 20 Mbps of Wi-Fi. For that there are 1080p, 720p and 480p.

The server describes the film as a list of 4-second pieces (HLS). ffmpeg makes the pieces while you watch, using the Mac's video hardware. It works up to a minute ahead and then waits. When you jump, it starts again from there. Pieces you have already seen are deleted, and everything stops 90 seconds after the TV goes quiet.

## Pictures and subtitles

When you add a film, ffmpeg takes a few stills from it, trims the black bars, and keeps the most detailed one. Later, in the background and at low priority, it makes the small pictures you see while moving through a film (one for every 10 seconds) and copies the text subtitles out, because they are needed separately in lower qualities.

## Staying awake

macOS lets any app ask the Mac not to sleep while the lid is open. With the lid closed, only an administrator can switch sleep off, so Parda asks macOS to run a small helper with your permission. The helper switches sleep off and then watches: as soon as you turn the switch off, Parda quits or crashes, or the battery is down to 15%, it switches sleep back on.

## What is stored where

| Where | What |
|---|---|
| Mac: `~/Library/Application Support/Parda/library.json` | The list of films, your groups, and the TVs you allowed |
| Mac: `.../Parda/extras` | Pictures and copied subtitles |
| Mac: `.../Parda/pieces` | Pieces of the film being converted right now |
| TV: the app's private storage | The Macs it may use, your place in each film, and your choices |

Your films, their names and what you watch never leave your home network. There are no accounts and no statistics.

The only thing Parda asks the internet for is the number of its newest version: once a day, from the Mac, to GitHub. The request says "Parda" and nothing about you, this Mac, your films or your TVs. Like any website, GitHub can see your internet address. **Tell Me About New Versions** in the Parda menu switches it off.

## The server's addresses

| Address | What it gives | Who may ask |
|---|---|---|
| `GET /health` | The name of this Mac | Anyone on the network |
| `POST /join`, `GET /join/<id>` | Asks to be let in, then waits for the answer | Anyone on the network |
| `GET /library` | Films and groups | TVs you allowed |
| `GET /stream/<film>` | The original file, or any part of it | TVs you allowed |
| `GET /convert/<film>/<quality>/<sound>/index.m3u8` | A lower quality | TVs you allowed |
| `GET /image/<film>/…` | Pictures | TVs you allowed |
| `GET /subs/<film>/…` | Subtitles | TVs you allowed |
| `/control/…` | Everything the Mac window does | Only the Mac app itself |

## Finding your way around the code

| Folder | What is in it |
|---|---|
| [`server/`](../server) | `server.mjs` answers requests, `hls.mjs` makes lower qualities, `extras.mjs` makes pictures and subtitles. It uses no npm packages |
| [`mac/`](../mac) | The Mac app. `App.swift` and `Groups.swift` are the window, `Library.swift` runs the server and talks to it, `KeepAwake.swift` handles sleep, `Updates.swift` looks for a newer version |
| [`tv/`](../tv) | The TV app. `MainActivity.kt` has the screens, `Player.kt` the player, `Look.kt` the type, buttons and motion, `Laptops.kt` finds Macs, `Store.kt` remembers things |
| [`test/`](../test) | Tests for the server and for staying awake |
