## Mirror app 1.4.2

Team logos after a power cut, less redrawing, and two features for panes the app draws itself. Use it with Lemon Glass Panes 1.4.2.

### Fixes

- **Team logos and other web pictures after a power cut.** The mirror has no clock battery, so it starts in 1970 and refused every secure web address until Android got the time. The app now checks certificates against Home Assistant's time while the mirror's own clock is behind. This needs Home Assistant to be reachable at an `http` address.
- **A team logo that fails is asked for again**, after 15 seconds and then less often. Before, it stayed a coloured circle until the pane was built again.
- **Now playing uses less of the processor.** Its little bars redrew on every screen frame while anything played, even in a hidden pane. They now move ten steps a second and stop when the pane is hidden or the screen is off. A spinning record or CD is drawn once and then only turned.
- See-through widgets no longer restart their fade each time the pane's layout changes.
- A record starts turning again when you switch **Update style** back from Still.

### New

- **Widgets that share a spot** ([#64](https://github.com/git-nimrod/glass-panes/issues/64)). A widget whose "show when" rule uses only entity, time and days conditions is built when its rule first holds and taken down when it stops. Before, a hidden widget stayed built out of sight: a radar kept fetching map tiles and a video kept its decoder. Thanks to zarif98, who wrote this part.
- **Refresh a picture** ([#65](https://github.com/git-nimrod/glass-panes/issues/65)). An Image widget fetches its picture again as soon as `glass_panes.refresh_picture` names its entity, instead of at its next `refresh_s`.

### Install

On the mirror's page in the builder, update the Mirror app to 1.4.2.

### Known limits

- The logo fix was checked on one Gen 1 mirror, in a test build. The two new features haven't been tried on a mirror yet.
