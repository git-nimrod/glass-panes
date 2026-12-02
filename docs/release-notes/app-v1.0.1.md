## Mirror app 1.0.1

Mirror app 1.0.1 updates Vitro, the native renderer from the Glassworks project, to its Dec 1, 2026 version. It changes how Home Assistant dashboards look on a pane and makes their connection to Home Assistant more reliable. It also carries the new name: Glass Panes is now called **Lemon Glass Panes**. It goes with **Lemon Glass Panes v1.0.1**. Guides for the mirror itself are on [lemon.glass](https://lemon.glass).

### The new name

- The pairing screen says to open **Lemon Glass Panes** in Home Assistant, matching the renamed sidebar entry.
- The mirror's ESPHome name and its entities in Home Assistant stay as they are, so automations and dashboards need no changes.

### Dashboards on a pane

- **Closer to Home Assistant:** cards drawn natively now line up more closely with how Home Assistant's own frontend draws them. This covers Mushroom cards and chips, tile cards, glance cards, entities rows, thermostat and humidifier dials, history and statistics graphs, the weather forecast, plant status, media control, and the heading, Markdown, shortcut and clock cards.
- **Reconnects after a dropped connection:** before, when the connection to Home Assistant ended (a Home Assistant restart, say), a dashboard could stop updating and never reconnect. Now it always reconnects.
- **"Entity not found":** a card whose entity doesn't exist now shows the same "Entity not found" message Home Assistant shows.
- **Which cards get a browser box:** Vitro's list of the card options it draws natively changed, so a few dashboard cards can switch between drawing natively and going into a browser box.
- **Double tap:** a card's `double_tap_action` works natively, with the same timing as Home Assistant.

### Install

> [!NOTE]
> **On the lemon glass panes 2AO image (or mirror-android-3):** press **Install** on the mirror's **Mirror app** update entity in Home Assistant. No cable needed. The 2AO image comes with 1.0.0, so this is its first update.

On image 1 or 2: `adb install -r mirror-kiosk-v1.0.1.apk` installs it over a signed 0.10.3 or newer and keeps your settings. The [update guide](https://github.com/git-nimrod/glass-panes/blob/main/docs/mirror-app/update-app.md) has every step.

### Known limits

- Everything listed under 1.0.0's known limits still applies.
- If Home Assistant tells you to turn the mirror off and on after the update, do it: the update is installed, but the old code is still running.
- This release was tested on one mirror (a RevP21).
