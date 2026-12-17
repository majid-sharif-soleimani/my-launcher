# My Launcher

A minimal, text-first Android launcher in the spirit of Before Launcher:
true black background, white text, no colorful icon grid on the home screen.

## Pages

The launcher has three pages. It starts on the center (home) page.

- **Home (center)** — clock and date at the top, then only your chosen
  favorite apps as large centered white names, no icons. Defaults, when
  installed, are Chrome, Gmail, BankID, ChatGPT, Maps, Messages and Phone.
  Tap **Edit** (or long-press) to choose which apps appear; the choice is
  saved and survives restarts.
- **Swipe right from Home → All apps** — a searchable list of every
  launchable app with icon and name, all rows left-aligned. Your home
  favorites are pinned at the top, then a divider, then the remaining apps
  in alphabetical order (labeled "All apps"; real recency would need the
  usage-stats permission, so it is not faked). Tap the round search button
  at the bottom right to search; the list filters as you type. **Settings**
  at the top right opens the favorites picker.
- **Swipe left from Home → Widgets** — tap **+ Add** to pick a standard
  Android home-screen widget from your phone. Binding permission and the
  widget's own configuration screen are handled when the widget needs them.
  Widgets are restored on launch; long-press a widget to remove it.

Back returns to the home page, and pressing Home returns there too.

## Download the APK

Every push to `main` runs the **Build APK** GitHub Actions workflow.
Open the repository's **Actions** tab, open the latest successful run, and
download the **my-launcher-debug-apk** artifact; inside it is
`app-debug.apk`. You can also start a build manually with
**Run workflow** (`workflow_dispatch`).

Install the APK on your phone (allow installs from your browser/files app
if Android asks), then set it as the default home app:
**Settings → Apps → Default apps → Home app → My Launcher**
(wording varies by manufacturer). Pressing Home for the first time may also
offer the choice directly.

## Notes and limitations

- No weather on the home screen in v1: real weather needs a data source
  and location permission, and fake weather would be worse than none.
  Clock and date only, for now.
- The debug APK is signed with the standard debug key; it is meant for
  personal use, not Play Store distribution.
- Built with Kotlin and framework APIs only (no AndroidX), minSdk 26.
