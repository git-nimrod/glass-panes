# Vitro inside the Mirror Kiosk app

The app's build compiles this folder as part of the app (`app/build.gradle.kts`, sourceSets). Vitro is the native Lovelace renderer
made by the Glassworks project (github.com/GlassworksHQ/glassworks, `engines/engine-vitro`, branch `exp/vitro`, commit `1f60b68`,
Dec 1, 2026; before that `34cca89` and `fa85636`). It draws Home Assistant dashboards with plain Android views instead of a browser.

What is here:

- `src/main/java/dev/glassworks/engine/vitro/**`: Vitro's renderer, MPL-2.0 (each file says so). Unchanged except the lines marked
  "Glass Panes" (listed below). Two of Vitro's files are left out: `VitroEngine.kt` and `VitroDrawing.kt`, which connect Vitro to
  the Glassworks app's own engine switching and page loading. The Mirror Kiosk app puts Vitro's view on a pane itself (`PaneDashboard.kt`).
- `src/main/resources/dev/glassworks/engine/vitro/**`, `src/main/assets/vitro-mdi.tsv.gz`: Vitro's translations, theme variables,
  island scripts and Material Design Icons table, unchanged.
- Written for Glass Panes (not from Glassworks), with the names Vitro calls so its files stay as they are:
  - `engine/Page.kt`: the page and island-card types Vitro names (`Page`, `CardInBrowser`). The app gives Vitro no pages; cards it
    can't draw go in the app's own browser boxes (`PaneIsland.kt`).
  - `web/HaPageData.kt`: the names of Vitro's cache folders.
  - `platform/Platform.kt`: the Android-version checks Vitro asks for (Glassworks keeps its own in `pane-api`; add any new
    `Platform.has...` name Vitro starts using).
  - `auth/Shims.kt`: the few sign-in helpers Vitro uses (the mirror already has its Home Assistant address and login).
- From Glassworks' core, unchanged except where marked: `ui/Inter.kt` (its resource import), `net/HappyEyeballs.kt`, `web/Http.kt`
  and `web/WebSocket.kt` (with Glass Panes additions: an answer's `onDone`, a limit on open websockets, `ping()`, and no Android 7
  calls), `sendspin/*.kt`. MIT or MPL-2.0 as each file says.
- `src/main/res/font/inter.ttf`: the Inter font, OFL-1.1.

Glass Panes changes inside Vitro's own files (each marked in the code):

- `ui/VitroView.kt`: `layoutWidthOverridePx` (lay out for the pane's width, so a dashboard on a pane gets HA's column count for that
  width and stays sharp), `contentHeightPx()` (for fitting a dashboard to its pane), and `seeThrough` (no page background over the mirror).
- `cards/HacsParityCards.kt`: calls `haTimeMs`, a Home Assistant time read without `java.time`, which Android 6 doesn't have. The
  function itself is in our own `cards/HaTime.kt`, so unit tests can call it without loading Vitro's colour tables.
- `compat/IslandCardSizes.kt`: a concurrent set made the Android 6 way (`ConcurrentHashMap.newKeySet` is Android 7).
- `cards/MoreInfoSheet.kt`: one line rewritten for this project's Kotlin version.
- `ui/ActionGestures.kt`: its resource import (the app's `R`, which holds `res/values/ids.xml`).

Licences: `LICENSE-glassworks-MIT.txt`, `LICENSE-MPL-2.0.txt`, `LICENSE-OFL-1.1-inter-font.txt`. Under MPL-2.0, changes to Vitro's own
files stay MPL-2.0 and their source stays available; Glass Panes' own files keep their own licence.

Thank you to the Glassworks project, and to @aguilaair for sharing Vitro with us.

To update: check out `engines/engine-vitro` at the new commit, copy `src/main/java/dev/glassworks/engine/vitro` (without the two
files above), `src/main/resources` and `src/main/assets` over these, put back the changes listed above, and build. Upstream builds
with desugaring, which this app doesn't, so look through the new code for Java calls newer than Android 6 (`java.time`,
`ConcurrentHashMap.newKeySet`, `Map.merge`/`putIfAbsent` on a plain map, `Comparator.comparing`).
