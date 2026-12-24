# Security

Parda is made for a home network you trust.

- Every TV has to be allowed on the Mac first. The Mac and the TV show the same four-digit number, and each TV gets its own key, which you can remove at any time.
- Only the Mac app itself can add or remove movies.
- Movies travel over plain HTTP on your own network. Someone else on that network with the right tools could see them. Don't use Parda on public Wi-Fi, and don't open its port (8787) to the internet.
- Once a day the Mac app asks GitHub for the number of the newest Parda. It sends nothing about you, your movies or your TVs. Like any website, GitHub can see your internet address. The Parda menu can switch it off.
- "Copy Link for VLC" makes a link that contains your library's key. Treat it like a password.
- "Keep Mac awake" with the lid closed needs your Mac password, because macOS only lets an administrator change that setting. The password goes to macOS, never to Parda.

## Reporting a problem

Please use **Report a vulnerability** on this repository's [Security page](https://github.com/pragunbhatt/parda/security) instead of opening a public issue.
