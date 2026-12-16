## Mirror app 1.3.2

A fix for the 1.3.1 address fix: on most mirrors it never fired.

- **Home Assistant's new address reaches the mirror, for real this time.** A mirror that draws panes itself (the native renderer, on by default) never told Home Assistant it couldn't reach it, so Home Assistant never sent its new address and the mirror sat on the loading screen. It now counts every failed connect until the first pane is up, and a page load that never finishes counts too.

### Install

On the mirror's page in the builder, update the Mirror app to 1.3.2. It wants integration 1.3.1 or newer.

If the mirror is already stuck on the old address, it can't fetch the update. Open the mirror's page in the builder, then **Connection > Pair again… > Show a code on the mirror**, and pair with Home Assistant's address under **Advanced**. Then update.

### Known limits

- A mirror that was already showing a pane when Home Assistant moved keeps that pane on screen and doesn't ask for the new address. Restart the mirror and it will.
