# When something doesn't work

## The TV can't find the Mac

Go through these in order:

1. Parda is open on the Mac, and the bottom of its window says **Ready on your Wi-Fi**.
2. The Mac and the TV are on the same network. A guest network usually keeps devices apart.
3. Parda may use the local network. On macOS 15 and later, that is a switch in **System Settings > Privacy & Security > Local Network**.
4. If the Mac's firewall is on, it lets Parda accept connections: **System Settings > Network > Firewall > Options**.
5. A VPN on the Mac is switched off, at least for a try.
6. On the TV, choose **Look again**. This checks every address on the network, which helps with routers that block automatic discovery.

## The film keeps stopping to load

Open the film's page and choose **Check Wi-Fi**. It compares your connection with what the film needs.

- Big 4K files need a strong connection. Use 5 GHz Wi-Fi, or a network cable for the TV or the Mac.
- Move the Mac closer to the router. Both the Mac and the TV use the Wi-Fi, so the film travels through the air twice.
- Choose 1080p under **Quality**.

## "This TV couldn't play the film in this quality"

The TV has no decoder for that kind of video. Choose **Watch in 1080p**: the Mac converts the film into something every TV can play.

## There is no sound

Try another track under **Audio**. If only one track is silent, please [open an issue](https://github.com/pragunbhatt/parda/issues/new/choose) and mention what **More > Playback details** says about the sound.

## HDR looks grey, too dark or oddly coloured

Not every TV can show every kind of HDR. Choose 1080p under **Quality**: the Mac turns HDR into normal colours.

## The film stops when I close the Mac

Switch on **Keep Mac awake** and give your Mac password when macOS asks. Without the password it only works while the lid is open.

## "Sleep is still switched off on this Mac"

This appears if the Mac was shut down while **Keep Mac awake** was on. Click **Turn sleep back on**.

## "File not found"

The film was moved, renamed or deleted, or its drive is unplugged. Put it back, or remove the film and add it again from its new place.

## macOS won't open Parda

See step 4 of [Installing Parda](install.md#on-the-mac).

## Still stuck?

[Open an issue](https://github.com/pragunbhatt/parda/issues/new/choose) and say which Mac, which TV and which version of Parda you have.

There is a log in `~/Library/Application Support/Parda/server.log`. It can contain the names of your films, so look through it before you share it.
