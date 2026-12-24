# Installing Parda

You need two things on the same home network:

- a **Mac** with Apple silicon (M1 or newer) and macOS 14 or later
- an **Android TV or Google TV** with Android 7 or later

## On the Mac

1. Download [Parda-mac.dmg](https://github.com/pragunbhatt/parda/releases/latest/download/Parda-mac.dmg) and open it.
2. Drag **Parda** onto the **Applications** folder.
3. Open Parda from Applications. macOS says it can't check the app. That is because Parda is a free project and isn't registered with Apple. Click **Done**.
4. Open **System Settings > Privacy & Security**, scroll down, and click **Open Anyway** next to Parda. You only do this once.
5. If macOS asks whether Parda may find devices on your local network, click **Allow**. Without that, your TV can't find this Mac.

There is nothing else to install. Everything Parda needs is inside the app.

## On the TV

Parda isn't in the Play Store, so the file has to reach the TV another way. Pick whichever is easiest for you.

### With the Downloader app

1. On the TV, install **Downloader by AFTVnews** from the Play Store.
2. Open it and type this address:

   ```
   github.com/pragunbhatt/parda/releases/latest/download/Parda-tv.apk
   ```

3. The TV asks whether Downloader may install apps. Open the settings it offers, switch Downloader on, go back, and choose **Install**.

### With your phone

1. Install **Send files to TV** from the Play Store on both the phone and the TV.
2. On the phone, download [Parda-tv.apk](https://github.com/pragunbhatt/parda/releases/latest/download/Parda-tv.apk) and send it to the TV.
3. On the TV, open the file and allow the app you opened it with to install apps.

### With a USB stick

Copy `Parda-tv.apk` onto a USB stick, put it in the TV, and open the file with any file manager app.

### With a computer

If you have Android's `adb` tool, switch on developer options and network debugging on the TV, then:

```sh
adb connect <the TV's address>
adb install -r Parda-tv.apk
```

If the TV says the app is unknown or unsafe, that is Google's warning for any app from outside its store. Choose **More details**, then **Install anyway**.

> [!NOTE]
> Google is starting to ask the makers of all Android apps to register with it, and [plans to do so everywhere in 2027](https://developer.android.com/developer-verification). If your TV refuses to install Parda one day, that may be why. Try the `adb` way above.

## Connect the two

1. Open Parda on the Mac and on the TV.
2. On the TV, choose your Mac. A four-digit number appears.
3. The Mac shows the same number. Compare them and click **Allow**.

<img src="pictures/say-yes.webp" alt="The TV shows the number 2224. The Mac asks whether the Living Room TV may play films, and shows the same number." width="600">

You do this once for each TV. After that the TV finds the Mac by itself.

Now [drop a film onto the Mac window](guide.md#adding-films), and press Play.

## Check the files you downloaded

Every release comes with a `SHA256SUMS.txt`. In the folder with your downloads, run:

```sh
shasum -a 256 -c SHA256SUMS.txt --ignore-missing
```

## Update

When a new version is out, the Mac app shows a line at the top of its window. **See What's New** opens the page with both downloads.

- **Mac:** open the new disk image and drag Parda over the old one. Your films, groups and TVs stay.
- **TV:** install the new file over the old app. Your places in films stay. Don't uninstall first, because that erases them.

To find out, the Mac app asks GitHub once a day for the number of the newest version. It sends nothing about you, your films or your TVs. If you'd rather it didn't ask, open the **Parda** menu and untick **Tell Me About New Versions**.

## Remove

- **Mac:** quit Parda and drag it to the Trash. Its list of films and pictures is in `~/Library/Application Support/Parda`, which you can delete too. Your film files are somewhere else and stay untouched.
- **TV:** go to **Settings > Apps > Parda** and choose **Uninstall**.
