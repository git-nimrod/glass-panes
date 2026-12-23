# Vitro inside the Mirror Kiosk app

The app's build compiles this folder as part of the app (`app/build.gradle.kts`, sourceSets). Vitro is the native Lovelace renderer
made by the Glassworks project (github.com/GlassworksHQ/glassworks, `engines/engine-vitro` on `main`, commit `e4592a4`, Dec 11, 2026;
before that `1f60b68` on `exp/vitro`, then `34cca89` and `fa85636`). It draws Home Assistant dashboards with plain Android views
instead of a browser.

What is here:

- `src/main/java/dev/glassworks/engine/vitro/**`: Vitro's renderer, MPL-2.0 (most files say so; the few without a header,
  such as `ui/NativeCut.kt`, are MPL-2.0 too, since Glassworks licenses all of `engines/`, `core/` and `pane-api/` under it). Unchanged except the lines marked
  "Glass Panes" (listed below). Four of Vitro's files are left out: `VitroEngine.kt`, `VitroDrawing.kt`, `VitroSignIn.kt` and
  `VitroUrls.kt`, which connect Vitro to the Glassworks app's own engine switching, page loading and panel sign-in. The Mirror Kiosk
  app puts Vitro's view on a pane itself and gives it its session (`PaneDashboard.kt`).
- `src/main/resources/dev/glassworks/engine/vitro/**`, `src/main/assets/vitro-mdi.tsv.gz`, `src/main/res/values/ids.xml`: Vitro's
  translations, theme variables, island scripts, Material Design Icons table and view ids, unchanged except where listed below.
- From Glassworks' core and `pane-api`, unchanged except where marked: `platform/Platform.kt`, `web/HaPageData.kt`, `web/HaPageStorage.kt`, `web/Http.kt`
  (no `ConcurrentHashMap.newKeySet`, which is Android 7), `web/WebSocket.kt`, `net/HappyEyeballs.kt`, `ui/Inter.kt` (its resource
  import). MPL-2.0, like the rest of Glassworks core. Vitro's WebSocket client (`dev.glassworks.sendspin.WsClient`) comes from `../sendspin`,
  with the Music Assistant player it belongs to (see that folder's README).
- Written for Glass Panes (not from Glassworks), with the names Vitro calls so its files stay as they are:
  - `engine/Page.kt`: the page and island-card types Vitro names (`Page`, `CardInBrowser`). The app's pages for Vitro's islands are
    GeckoView sessions (`PaneIsland.VitroPages`, at most four on the mirror, none while memory stays critical); a view that needs more,
    or a card only HA's frontend draws, goes in the app's own browser box (`PaneIsland.Box`).
  - `auth/Shims.kt`: the sign-in names Vitro uses: `OAuth.origin` and `HaThreadClient.websocketUrl` as Glassworks writes them,
    `HaSocket`, and an `HaAuth` that never has a panel sign-in (the mirror hands Vitro its own login; only the left-out
    `VitroEngine.kt` asked `HaAuth`).
- `src/main/res/font/inter.ttf`: the Inter font, OFL-1.1.

Glass Panes changes inside Vitro's own files (each marked in the code):

- `ui/VitroView.kt`: `layoutWidthOverridePx` / `layoutWidthPx()` (lay out for the pane's width, so a dashboard on a pane gets HA's
  column count for that width and stays sharp), `contentHeightPx()` (for fitting a dashboard to its pane), and `seeThrough` (no page
  background over the mirror). Also `islandBudgetNow`: the island pages a view may open, read as each view opens, so the app can share
  its four pages between every dashboard on the mirror.
- The width reads that set HA's columns and conditions use `layoutWidthPx()` instead of the screen's width: `ui/VitroView.kt`
  (building a view), `ui/VitroCardBuilder.kt` (visibility conditions, twice), `ui/IslandCoordinator.kt` (island sizes),
  `ui/SectionsViewChrome.kt` (the sections column check: reading another width than the build would rebuild the view forever) and
  `ui/VitroViewBuilders.kt` (the subview back row).
- `ui/VitroSession.kt`: `islandLook` (class `IslandLook`), used by `cards/WebIslandPage.kt`: an island page is drawn at the dashboard's own
  zoom (`viewportContent`), a full-screen island fits its card to its box (`resources/.../island/island-fit.js`, ours), and a see-through
  dashboard's pages paint the pane's background instead of the theme's.
- `ui/VitroViewRouting.kt`: `applyBackdrop` draws nothing when `seeThrough`.
- `resources/.../island/island-shims.js`: one comment no longer names the folder Web Awesome keeps drag.js in (the publish check refuses
  that folder name in published files).
- `ui/ActionGestures.kt`, `ui/VitroCardBuilder.kt`, `cards/SheetSwipe.kt`, `cards/MoreInfoVacuum.kt`: their resource import or
  reference (the app's `R`, which holds `res/values/ids.xml`).
- `cards/MoreInfoControls.kt`: one line rewritten for this project's Kotlin version (an annotation on a destructuring).

Java's newer library (java.time, used by the energy dashboard and the clock) works on Android 6 because the app's build desugars it
(`isCoreLibraryDesugaringEnabled`, `desugar_jdk_libs`), as Glassworks builds Vitro; `AndroidSixTest` checks that stays on. Vitro's
SVG pictures need `com.caverock:androidsvg-aar` (Apache-2.0), also in the app's build.

Licences: `LICENSE-glassworks-MIT.txt`, `LICENSE-MPL-2.0.txt`, `LICENSE-OFL-1.1-inter-font.txt`. Under MPL-2.0, changes to Vitro's own
files stay MPL-2.0 and their source stays available; Glass Panes' own files keep their own licence.

Thank you to the Glassworks project, and to @aguilaair for sharing Vitro with us.

To update: in a Glassworks checkout, take `engines/engine-vitro/src/main` at the new commit and the one before it, and three-way
merge them with this folder (old upstream as the base, so the "Glass Panes" lines above come along), leaving out the four files
above. Copy `core`'s and `pane-api`'s files listed above at the same commit. Then check: new `dev.glassworks.*` names outside
`engine.vitro` that Vitro imports (add them to the shims, or take the file from core), new `R.` imports, new reads of
`displayMetrics.widthPixels` that set columns, `ConcurrentHashMap.newKeySet`, new dependencies in `engines/engine-vitro/build.gradle.kts`,
and `VitroSession`'s parameters against `PaneDashboard.kt`. Android compiles only in CI here.
