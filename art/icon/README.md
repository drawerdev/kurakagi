<!-- SPDX-License-Identifier: GPL-3.0-or-later -->
# App icon

`kurakagi-icon.svg` is the master (108 x 108 grid). The icon is one storehouse key, white with a soft relief, on a blue gradient (`#4A78E8` to `#1B3788`). The end of the key is bent into a square hook: keep that hook open and easy to see, because it is what sets this key apart from other key icons.

| File | What |
|---|---|
| `kurakagi-icon.svg` | Master |
| `kurakagi-icon-tile.svg` | The same picture on a rounded tile |
| `kurakagi-master-1024.png` | The master, 1024 x 1024 |
| `kurakagi-layer-bg-1024.png`, `kurakagi-layer-fg-1024.png` | The two adaptive icon layers, 1024 x 1024. The key stays inside the launcher's safe zone (the middle 66 %) |
| `kurakagi-icon-512.png` | The tile, 512 px, for download pages and app stores |
| `fastlane/metadata/android/*/images/icon.png` | The same as `kurakagi-icon-512.png` |
| `app/src/main/res/mipmap-*/ic_launcher.png` | Android 7.1 and older: the tile. mdpi 48, hdpi 72, xhdpi 96, xxhdpi 144, xxxhdpi 192 px |
| `app/src/main/res/drawable*/ic_launcher.png` | The same PNGs. The main screen shows `@drawable/ic_launcher` (title bar and the empty list), so keep them |
| `app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml` | Android 8.0 and newer: adaptive icon |
| `app/src/main/res/drawable-nodpi/ic_launcher_foreground.png` | Adaptive icon foreground, 432 x 432 (the relief needs a PNG) |
| `app/src/main/res/drawable-v26/ic_launcher_background.xml` | Adaptive icon background: the gradient |
| `app/src/main/res/drawable-v26/ic_launcher_monochrome.xml` | Themed icon layer (Android 13 and newer): the same picture in one colour, without the relief |
| `old/` | Earlier icons, kept for the record |

## Changing the icon

Change the master first, then make every other file from it. Render the SVG with a web browser (it uses SVG filters) at a large size and scale it down. Do not run `old/make-icons.sh`: it was written for an older icon and would overwrite the current files. Do not add a vector `ic_launcher_foreground.xml`: Android picks it over the PNG.
