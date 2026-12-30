# Google Play graphics

Rebuilds every image of the store listing from the real app with made-up people, messages and places.
The content comes from the debug-only `StoreDemoSeeder` (phone) and `WearStoreDemoSeeder` (watch).

1. Make two emulators. **Never use a real phone or watch**: the script clears the app's data.
   - phone: a `google_apis` image (it needs `adb root`), 1280 x 2856;
     the script shows the app in 1280 x 2560, the shape of the phone in the pictures
   - watch: Wear OS, `hw.lcd.width` and `hw.lcd.height` 908, density 640 in the AVD's `config.ini`
2. Make sure no other emulator that runs bitchat is in simulated Bluetooth range.
3. Install the debug builds, then capture and compose:

```sh
./gradlew :app:assembleDebug :wear:assembleDebug
tools/store_screenshots/capture.sh phone emulator-5580 /tmp/store/raw
tools/store_screenshots/capture.sh wear emulator-5582 /tmp/store/raw
adb -s emulator-5580 pull /system/fonts/RobotoFlex-Regular.ttf /tmp/store/
ROBOTO_FLEX=/tmp/store/RobotoFlex-Regular.ttf \
  tools/store_screenshots/compose.py /tmp/store/raw fastlane/metadata/android/en-US/images
```

`compose.py` needs Google Chrome and ImageMagick. Headlines, colors and the order are at its top. The feature
graphic is `feature.html`; to rebuild only that, add `--only featureGraphic`. Look
at every image before you upload it.

| Folder in `images/` | Play Console field | Pixels |
| --- | --- | --- |
| `phoneScreenshots` | Phone | 1440 x 2560 |
| `foldableScreenshots` | Foldable: 1:1 and 4:3 unfolded, 10:16 folded | by ratio |
| `sevenInchScreenshots` | 7-inch tablet | 1440 x 2560 |
| `tenInchScreenshots` | 10-inch tablet | 2560 x 1440 |
| `chromebookScreenshots` | Chromebook | 2560 x 1440 |
| `wearScreenshots` | Wear OS: the bare screen, as Play demands | 908 x 908 |
| `featureGraphic.png` | Feature graphic | 1024 x 500 |

The project `README.md` shows six of the phone screenshots, 270 pixels wide. They are kept small, so that the page
loads fast. Make them again after a rebuild:

```sh
while read -r from to; do
  magick "fastlane/metadata/android/en-US/images/phoneScreenshots/$from.png" -resize 720x -strip \
    -dither None -colors 256 "PNG8:docs/screenshots/readme-$to.png"
done <<< "1_chat mesh-chat
2_globe geohash-globe
3_radar crew-radar
4_walkie walkie-talkie
5_dm private-chat
8_themes themes"
```

`capture.sh` takes a fourth argument with the formats to capture, such as `pm`, so that several emulators can
share the work. Turn off their simulated Bluetooth first, or they find each other.

## Media

The voice note and the clip in `media/` are generated. The photos are free of copyright:

| File | Source |
| --- | --- |
| `stage.jpg` | [StockSnap](https://stocksnap.io/photo/people-party-AWAFB2ZLMS), CC0 |
| `cat.jpg` | [rawpixel](https://www.rawpixel.com/image/3286686/free-photo-image-cat-tiger-cute), CC0 |
| `camp.jpg` | [Joshua Tree National Park](https://www.flickr.com/photos/115357548@N08/51318098888), public domain |
| `ramen.jpg` | [Flickr](https://www.flickr.com/photos/182866455@N04/49972313002), CC0 |
