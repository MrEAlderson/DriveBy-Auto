<div align="center">

<img src="docs/icon.png" height="112" alt="">

# DriveBy Auto

An app that brings Android Auto's apps to your device, as normal apps.<br />
Tap Google Maps, Spotify or WhatsApp and it opens, with the interface it has in the car.

[![Latest release](https://img.shields.io/github/v/release/MrEAlderson/DriveBy-Auto?label=release)](https://github.com/MrEAlderson/DriveBy-Auto/releases/latest)
[![Downloads](https://img.shields.io/github/downloads/MrEAlderson/DriveBy-Auto/total)](https://github.com/MrEAlderson/DriveBy-Auto/releases)
[![Android 9 or newer](https://img.shields.io/badge/Android-9%2B-3DDC84?logo=android&logoColor=white)](#requirements)

[Download](https://github.com/MrEAlderson/DriveBy-Auto/releases) · [Features](#features) · [Setup](#setup)

<a href="https://cdn.jsdelivr.net/gh/MrEAlderson/DriveBy-Auto@master/docs/video.mp4"><img src="docs/screenshots/video.webp" alt="Play the video: Google Maps navigating in its car interface" /></a><br />

</div>

## It's just an app
* You install it like any other app. No new firmware, no dongle, no extra launcher. It only needs [root](#requirements)
* Everything runs on the device itself. No phone projection and no cable needed, and not even Android Auto has to be installed either

<table>
  <tr>
    <td width="50%" align="center"><a href="docs/screenshots/home.webp"><img alt="A home screen with Maps and Spotify in their car version next to normal apps" src="docs/screenshots/preview/home.webp" /></a><br />Open them from your home screen</td>
    <td width="50%" align="center"><a href="docs/screenshots/side-by-side.webp"><img alt="Spotify and a running navigation next to each other in a launcher" src="docs/screenshots/preview/side-by-side.webp" /></a><br />Or side by side in a car launcher</td>
  </tr>
  <tr>
    <td width="50%" align="center"><a href="docs/screenshots/player.webp"><img alt="Spotify's player with large buttons" src="docs/screenshots/preview/player.webp" /></a><br />Your music, made for the car</td>
    <td width="50%" align="center"><a href="docs/screenshots/switcher.webp"><img alt="The app switcher on top of a running navigation" src="docs/screenshots/preview/switcher.webp" /></a><br />Switch apps from anywhere</td>
  </tr>
  <tr>
    <td width="50%" align="center"><a href="docs/screenshots/assistant.webp"><img alt="Gemini listening on top of a running navigation" src="docs/screenshots/preview/assistant.webp" /></a><br />Gemini, as in Android Auto</td>
    <td width="50%" align="center"><a href="docs/screenshots/fuel.webp"><img alt="Fuelio listing nearby gas stations with their prices next to a map" src="docs/screenshots/preview/fuel.webp" /></a><br />Fuel prices, parking and more</td>
  </tr>
</table>

<p align="center"><sub>Click an image to enlarge it</sub></p>

<div align="center">

### Upright screen? Works too

<a href="docs/screenshots/portrait.webp"><img width="85%" src="docs/screenshots/portrait.webp" alt="Navigation, player and music library on an upright screen" /></a>

</div>

## Features

### Apps
* **Navigation:** Google Maps with its real Android Auto interface, OsmAnd and others
* **Music:** Spotify, YouTube Music and other players, with library, search and queue
* **Messages:** WhatsApp's car interface. Other messengers work through their notifications: listen to messages and reply
* **Everything else** made for Android Auto, such as fuel prices, parking and charging
* Any normal Android app can be added to the app switcher as well, each with its own size

### Made for your screen
* Adapts to wide, small and upright screens
* Works inside car launchers that show several apps next to each other
* Install a car app as an app of its own, or use the universal app that reopens what you used last
* Group apps into lists, so that music only switches to music
* Reorder the player's buttons by dragging them
* Light, dark and OLED black. Optional sidebar like in Android Auto

### Voice
* Gemini in its Android Auto look: navigate, play music, call, or have your messages read out
* What you ask for opens in the car app on your screen, not in the phone version
* Voice search understands several languages and recognizes which one you speak
* Alarms, timers and text messages can go to your phone, using [Insane NotifSync](https://github.com/MrEAlderson/Insane-NotifSync)

### Extras for Google Maps
* Smooth map that uses your screen's full refresh rate, not just 30 FPS
* Hide or reorder the buttons on the map
* Navigation keeps running when you leave the map
* Other apps can read the next turn, for example to show it in the instrument cluster

### FYT / DUDU headunits
* The assistant calls through the headunit's Bluetooth phone and knows your phone's contacts
* Radio, Bluetooth music and the dialer adapt to your screen, with larger controls

## Requirements
* Android 9 or newer. A headunit is not a must, phones and tablets work too
* Root, with [Vector](https://github.com/JingMatrix/Vector) (LSPosed) installed
* The apps you want to use, installed on the same device
* For the assistant: the Google app and Gemini, signed in

## Setup
1. Download and install the APK of the [latest release](https://github.com/MrEAlderson/DriveBy-Auto/releases/latest). **FYT / DUDU headunit? Take the `arm` file**
2. Open it and allow root access
3. Let it install and activate **AA Spoof**. This included module makes apps believe that they are talking to Android Auto
4. Tap an app to open it. Its menu puts it on your home screen or installs it as an app

### Which file?
| File | For |
| --- | --- |
| `arm` | **FYT / DUDU headunits**, and every other headunit, phone or tablet. Take this one if you're not sure |
| `x86` | Only emulators and devices with an Intel or AMD processor |

### Updates
The app looks for new versions when you open it and installs them if you want. You can turn this off under **Settings > Updates**.

<br />

<p align="center"><sub>Not affiliated with Google. Android Auto, Google Maps and Gemini are trademarks of Google LLC.<br />Use it at your own risk, and keep your eyes on the road.</sub></p>
