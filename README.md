# accessibiliTV

accessibiliTV is an app for Google TV that holds down sudden loud sounds in videos and advertisements. It can also write subtitles over whatever is playing. It is made for people who find loud or sudden sound hard to bear.

![The page "Protection" says that sudden loud sounds are held down](docs/pictures/protection.png)

## What it does

| | |
| --- | --- |
| Holds loud sounds down | A limiter sits in the sound path of the TV. It works inside the sound and not after it, and it needs no network |
| Turns loud advertisements down | They come down close to the level of speech within about two seconds. Some apps show when an advertisement plays. There it is quieter from the start |
| Gets to know what comes again | Advertisements and jingles repeat. Once it knows one, the TV is turned down shortly before its loud part, and not only when it is loud already. Recognising one takes two to three seconds |
| Watches itself | When the sound of an app goes past the protection, it says so and turns the TV down for as long |
| Lists loud moments | When it was, in which app, how loud it was and what was left of it |
| Writes subtitles | The TV itself understands enough English for the gist. [A computer in your home](hub/README.md) does it far better, and in more languages |
| Understands wishes | "The adverts in YouTube are too loud." Claude or a language model in your home makes settings out of that. It asks first when something could get louder |

Subtitles and the assistant are off until you switch them on. The rest works from the start. The app never makes anything louder than it was, unless you ask for it.

## How well it works

Ten decibels more sound about twice as loud. This is how far sounds stand out above the speech around them, with the strength "Standard":

| | Without the app | With it |
| --- | --- | --- |
| A sudden tone | 23 dB | 1 to 3 dB, its first moment 2 to 8 dB |
| A sudden noise | 22 dB | 3 to 5 dB, its first moment 6 to 10 dB |
| An advertisement that is 10 dB louder than the film | 10 dB | 4 dB for two seconds, then about 2 dB on average |
| 2,000 recordings of everyday sounds ([ESC-50](https://github.com/karolpiczak/ESC-50)), loudest 0.4 seconds | 17 dB for half of them, 20 dB at most | 1 dB for half of them, 6 dB at most |
| The sharpest hundredth of a second in the same recordings | 22 dB for half of them, 29 dB at most | 6 dB for half of them, 8 dB at most |

The first three rows were measured on virtual TVs with Android 10, 11, 12, 13, 14 and 16. The recordings went through a simulation with Android's own sound engine. Nobody has tried the app on a real TV yet, or judged it by ear.

Sounds that come again were tried in a simulation as well, with advertisements made of the same recordings. At first the app only watches whether it is right. After that, about three of four loud moments were turned down before they began from the third time on, and came out about 4 dB quieter still. That leaves out whatever is loud within the first three seconds of an advertisement, because the app has to recognise it first. In twenty hours of programmes without advertisements, the TV was turned down for nothing about five times, for a few seconds each and almost only in music that repeats itself. With advertisements in between, about one in twenty of these reductions was for nothing, mostly in the advertisements themselves. It happens more often on a channel that is quieter than an app with the same advertisements, for one to five seconds each time. For somebody who often changes the channel, it was ready for about half of the loud moments. When it was wrong too often, it only goes on with those sounds that came as expected three times in a row.

## What you need

- A TV, box or stick with Google TV or Android TV, Android 10 or later.
- Once, for the set-up: a computer in the same network.

## Install it

1. On the TV, open Settings > System > About and press OK seven times on "Android TV OS build". On some TVs it is Settings > Device Preferences > About, and the line is called "Build". Go back, open "Developer options" and switch on "USB debugging" or "Network debugging".
2. Find the address of the TV under Settings > Network & Internet. It looks like `192.168.1.50`.
3. On the computer, install Google's `adb`. On a Mac this is `brew install android-platform-tools`, on Ubuntu `sudo apt install adb curl`, and on Windows `winget install Google.PlatformTools`. If your Mac does not know `brew`, download [the file for the Mac](https://developer.android.com/tools/releases/platform-tools) and unpack it. Then begin with `export PATH="$HOME/Downloads/platform-tools:$PATH"` in each new terminal window.
4. Then, with the address of your TV:

   ```sh
   curl -fsSLO https://raw.githubusercontent.com/dan-petty/accessibiliTV/main/scripts/setup-tv.sh
   ```

   ```sh
   bash setup-tv.sh 192.168.1.50
   ```

   On Windows, use Git Bash for these two lines (`winget install Git.Git`). The TV asks whether this computer may connect. Choose "Always allow".

5. Turn the TV down, because loud sounds are only held down in apps whose sound goes through the protection. Then play something in each app that you use, for a few minutes. The page "Apps" in accessibiliTV shows which ones do.
6. You can switch debugging off again. What the script has allowed stays. Only a computer that is to do something on the TV needs it, for example to update the app.

The script downloads the newest [release](https://github.com/dan-petty/accessibiliTV/releases), installs it, allows what it needs and switches surround sound off, because that goes past the protection. As long as there is no release, it tells you so, and you can take a test version. At its end it lists what works and what does not. Run it again at any time, also to update the app.

### Try a test version

GitHub builds a test version from every change and keeps it for 90 days.

1. Open the list of [finished builds](https://github.com/dan-petty/accessibiliTV/actions/workflows/ci.yml?query=event%3Apush+is%3Asuccess), sign in to GitHub and choose the build at the top.
2. Under "Artifacts", download `accessibilitv-debug` and unpack it. Move the file `app-debug.apk` from it into the folder in which `setup-tv.sh` is.
3. Install the file:

   ```sh
   bash setup-tv.sh 192.168.1.50 app-debug.apk
   ```

A test version cannot be updated. Before you install another one, or a release, uninstall it on the TV under Settings > Apps.

### When something does not work

The page "Set-up" in the app shows what is missing, and so does this:

```sh
bash setup-tv.sh 192.168.1.50 --check
```

If Android 14 switches the protection off again right after you have switched it on, run the script without `--check`, because only a computer can allow that.

If nothing helps, [open an issue](https://github.com/dan-petty/accessibiliTV/issues). Say which TV and which app it is, and add what this prints while the problem is there:

```sh
adb shell dumpsys activity service accessibilitv
```

### Remove it

Uninstall it on the TV under Settings > Apps, like any other app. What the script allowed is gone with it. Only surround sound stays off, until you switch it on again in the sound settings.

## What it cannot do

- **The first instant of a sudden sound still stands out a little.** The app cannot measure how loud it is in your room, and it is no hearing protection.
- **In a film with quiet voices, loud sounds stand out more at first.** When you turn the TV up for the voices, the loud sounds come up as well. The app needs a few seconds to notice if you do that during the film. Otherwise it takes some minutes, and ten or more in a film that is loud most of the time. Then it holds loud sounds down by up to 6 dB more, but only by about 2 or 3 in a film that is loud most of the time. If that is not enough, raise "Extra care" on the page "Protection".
- **After such a film, turn the TV back down.** What you watch next starts out up to 6 dB quieter, so it may sound right at first. In another app, it is as loud as the TV is set once people have talked for a minute or two. In the same app, that takes about three minutes where people talk most of the time, and a quarter of an hour or more in a film with long scenes without talk.
- **The volume can go down by itself in a pause, and still sound the same.** When a quieter video follows a loud one, it starts out too quiet. If you turn the TV up then, only the quieter one gets louder, and later loud videos stay as loud as they were. In the next pause, the app puts the volume back to about the number that it had before. That only goes for as much as the app had turned the loud one down, and for 12 dB at most. If you turn the TV up further, for example because the voices are very quiet, later loud videos get louder as well. Then turn the TV back down after the quieter one.
- **On a soundbar, the next loud video can be louder once.** The app cannot put the number of a soundbar back, nor that of a few TVs. So if you turn the volume up there for a quieter video, the next loud one gets louder as well. Turn it back down then and leave it there. From then on, both are as loud as you want them.
- **Some sound goes past it.** Surround sound does, and so do some films in Netflix. The app notices most of that, and then turns the TV itself down for as long.
- **It cannot hold down the TV's own channels and HDMI inputs.** On most TVs, no app gets hold of their sound. If you used the set-up script, the app usually notices when you watch one. After about seven seconds it asks the TV to turn down, and a message on the screen says so. Not every TV does that for channels and HDMI inputs. If it stays loud, turn it down yourself. If you turn the TV back up, it usually stays like that for twelve hours. Virtual TVs have no such inputs, so this was only tried in simulations. Without the script, the app often notices nothing, and then nothing warns you.
  - While the TV records a channel in the background, the app may take it for one that you watch, turn the TV down and say so.
  - Many TVs have an automatic volume of their own in their sound settings, and many soundbars a night mode. Some makers say that theirs also works for channels and HDMI inputs, often only with the speakers of the TV. They even out what is loud and quiet, but makers do not promise that they catch sudden sounds.
  - If the box on an HDMI input runs Android TV or Google TV, install this app there as well.
- **Surround sound has to stay off.** While subtitles are on, or a computer in your home says what loud sounds were, films with Dolby or DTS sound may otherwise not start at all.
- **Some TVs end the protection in standby, after a restart or after an update.** Some apps that clean up do that as well, and so does "Force stop" in the settings of the TV. The app keeps looking whether the protection still runs. If you used the set-up script, it usually brings it back within a minute or two, sometimes only after a quarter of an hour. With Android 10, that may take another restart of the TV. Without the script, it often cannot. Then it turns the TV down a little, and a short message on the screen says that the protection has stopped. Android 13 and later only show that if you have allowed notifications, so also look into the app when the TV is quieter than usual. And whenever the TV has started, the protection needs a few seconds until it works.
- **It may undo it when you switch it off in the settings of the TV,** because it cannot always tell that from a TV that ends it. To switch the protection off, use "Hold loud sounds down" in the app.
- **Setting up another app can switch it off.** The guides of some apps have you type a line with `enabled_accessibility_services` on a computer. That switches everything else of this kind off. If you used the set-up script, this app usually switches itself back on. If it does not, a short message on the screen says so. Then open accessibiliTV and switch the protection on again.
- **After "Force stop", it cannot always look.** If you used neither the set-up script nor step 3 on the page "Set-up", nothing is held down then until you open accessibiliTV and switch the protection on again.
- **It only works in the profile in which it was set up.** When somebody changes to another profile of the TV, for example one for a child, nothing is held down there, and nothing warns you. To have it there as well, change to that profile and run the set-up script again.
- **It cannot turn every soundbar down.** It tries to when sound goes past it. But when the remote control changes the volume of the soundbar directly, many soundbars take no orders from an app. The app asks once, and says so if it cannot tell whether that helped.
- **A box or stick often leaves the volume to the TV.** Loud sounds are held down there as well. But the app cannot turn the TV down then, not even for sound that goes past it, and it does not notice when you press the volume keys. So when you have turned the TV up for a quieter video, turn it back down before the next loud one.
- **New wireless headphones can start out too quiet.** The app first has to find out who sets their volume, the TV or the headphones themselves. That usually takes seconds. If you have turned the TV up by then, its volume may once go down to a lower number, and sounds the same.
- **A few wireless headphones set their volume themselves one day and leave it to the TV the next.** The first time that happens, a film that starts right after they have connected is not protected until nothing has played for about 20 seconds. Once the app knows them, it holds everything down until it is sure, so they can start out too quiet each time. If you used the set-up script, it is usually sure within two seconds.
- **It has no sure sign for advertisements.** Prime Video gives them away on most TVs, YouTube only on some. Netflix, Pluto TV and Tubi do not. Without such a sign, advertisements are held down like everything else.
- **Many paid streaming apps keep their sound to themselves.** Android hands out silence then, and there are no subtitles. The app says so. The protection still works. The TV's own channels and HDMI inputs never have subtitles of this app either.
- **After the TV restarts, subtitles and the names of loud sounds may need your permission again.** The set-up script takes care of this on most TVs.

## What it may do on the TV

| Permission | What for |
| --- | --- |
| Accessibility service | Keeps the protection running and shows subtitles over other apps. It cannot read the screen |
| Record audio | Android asks for this before it shows how loud the TV is. The app never listens to the room |
| Access to notifications | Only with it does Android show what other apps say about the thing that they are playing, which gives advertisements away. The app does not look at the notifications themselves, and from Android 12 on they never reach it. It also lets the app come back after something has ended all of it, such as "Force stop" |
| Notifications (`POST_NOTIFICATIONS`) | Android 13 and later ask for this before the app may say on the screen that the protection has stopped. While it hears what other apps play, Android also shows a silent notification |
| Change secure settings (`WRITE_SECURE_SETTINGS`) | Switches the protection back on after the TV has dropped it, and surround sound off |
| Read system reports (`DUMP`) | Shows where Android sends the sound of each app, and when the TV shows one of its own channels or HDMI inputs. It covers reports of all parts of Android, and this app reads only these two |
| Hear what other apps play (`PROJECT_MEDIA`) | For subtitles, and to find out what loud sounds were. Only while one of the two is on. Connecting a computer in your home with a code switches the second one on, and its page in the app switches it off. The same permission would allow it to record the screen, which this app never does. Android 13 and later show a small sign at the top of the screen for as long |

The last three can only be given for good by a computer. The app also works without them. But then the app often cannot bring the protection back when the TV has dropped it, and you have to switch it on again. You also have to check each app yourself, nothing may warn you of channels and HDMI inputs, and you have to give your permission for subtitles after every restart.

The script also takes the app out of Android's power saving. Otherwise Android 11 and 12 let it look after the protection less often when you have not opened it for some days.

## What leaves the TV

Nothing, unless you set up a computer in your home or an assistant.

| Who | Gets what |
| --- | --- |
| The computer in your home | The sound of the TV while it makes subtitles, and a few seconds around each loud moment if it says what they were. If a language model there is your assistant, it also gets everything that Claude would get. Nothing encrypts this inside your network |
| Claude, if you choose it | Your wishes, your settings, the names of your apps, the list of loud moments, and lines of subtitles that it repairs or translates. Never any sound |

The app is free, and so is everything at home. Anthropic bills your account for what Claude is asked. By our estimate, with the prices of December 2026, a wish costs about 4 cents, and repairing or translating an hour of subtitles less than 10 cents. Wishes go to Claude Opus 5.6 and subtitles to Claude Haiku 5.5, unless you choose other models. Anthropic keeps what Opus 5.6 was sent for 30 days.

Keys and passwords are stored encrypted on the TV. The password for the computer in your home goes there unencrypted, like the sound. You type them on your phone, on a page that the TV itself serves in your home.

Of a loud moment that comes again, the TV keeps a rough outline of pitch and loudness, and no recording. It forgets what has not come for sixty days, and all of it when you switch this off. Nothing of this app goes into Android's backup in the cloud, so a new TV starts with fresh settings.

## How it is built

| Folder | Contents |
| --- | --- |
| `core/` | Everything that decides something: loudness, the guard, subtitles, settings, and what an assistant may do. Plain Kotlin that knows nothing of Android |
| `connect/` | Talks to other computers: Claude, language models and speech servers at home, and the phone |
| `app/` | The Android app: the guard, the subtitle service and the screens |
| `hub/` | Sets up the computer in your home |
| `virtual-tv/` | Tries the app out on a virtual TV and measures what comes out |
| `scripts/` | Sets a TV up, and makes the key for releases |

The guard runs in a process of its own. It puts Android's own compressor and limiter on everything that the TV mixes, and Android then works inside the sound without any help from the app. Twenty times a second, the guard reads how loud the TV is and steers the limiter, and once a second it checks that the limiter is still there. If the guard dies, the rest of the app turns the TV down and brings it back. If the TV ends the whole app, Android usually starts it again within two minutes for the same.

A language model is never part of this. It can only propose settings, and the app decides what it may change: anything that could let more sound through needs your yes.

## Test it

You need JDK 21 or 25, or the dev container.

```sh
./gradlew :core:test :connect:test
```

With the Android SDK, this also tests the app and draws a picture of each screen into `app/build/pictures`:

```sh
./gradlew :app:testDebugUnitTest
```

GitHub does both for every change. Its job "Try it on a virtual TV" installs the app on virtual TVs with different versions of Android, plays speech and loud sounds there, and measures what comes out of Android's mixer with and without the protection.

The dev container has JDK 25, `adb` and shellcheck. Open the folder in it, for example with Docker and VS Code. The build of the dev container accepts Google's [license of the Android SDK](https://developer.android.com/studio/terms) for you, and Gradle then gets the parts of the SDK that it needs. Google makes the Linux version of these tools only for x86-64 processors, so the dev container builds only on a computer with such a processor. The virtual TV does not run in the dev container.

## Make a release

Run this once, on your own computer. It makes the key that signs every release and gives it to GitHub:

```sh
scripts/make-release-key.sh
```

From then on, a tag makes a release:

```sh
git tag v0.1.0
```

```sh
git push origin v0.1.0
```

## License

[MIT](LICENSE). What others have made is listed in [THIRD_PARTY_NOTICES.md](app/src/main/assets/THIRD_PARTY_NOTICES.md).
