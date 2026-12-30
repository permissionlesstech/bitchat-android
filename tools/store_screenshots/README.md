# Google Play graphics

Rebuilds every image of the store listing from the real app with made-up people, messages and places.
The content comes from the debug-only `StoreDemoSeeder` (phone) and `WearStoreDemoSeeder` (watch).

1. Make two emulators. **Never use a real phone or watch**: the script clears the app's data.
   - phone: a `google_apis` image (it needs `adb root`), 1280 x 2856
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

The project `README.md` shows six of the phone screenshots. Copy them again after a rebuild:

```sh
while read -r from to; do
  cp "fastlane/metadata/android/en-US/images/phoneScreenshots/$from.png" "docs/screenshots/readme-$to.png"
done <<< "1_chat mesh-chat
2_radar crew-radar
3_walkie walkie-talkie
4_globe geohash-globe
5_dm private-chat
8_themes themes"
```

The media in `media/` is generated, not photographed or recorded.
