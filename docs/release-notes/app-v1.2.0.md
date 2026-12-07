## Mirror app 1.2.0

Mirror app 1.2.0 brings the new start-up screen and the app side of the fixes in [v1.2.0](v1.2.0.md), plus some work to make the mirror use less memory.

- The start-up screen shows the lemon tree logo and a loading bar, with words only when a step is slow. Turn the logo off with the **Start-up logo** switch, or **Logo while starting** on the mirror's Settings page, and you just get the bar.
- Weather forecasts and sticky notes now come through Lemon Glass Panes 1.2.0. Before, the mirror's read-only login asked Home Assistant's service directly, got refused, and Home Assistant logged it as a failed login.
- Sports shows the break in a live game ("End of 2nd", "Halftime") instead of the period number, and a game in progress just shows its period ("3rd") without "Live".
- Sports rows with the headline on top: two games that haven't started ("vs" rows) line up even when one headline is longer than the other.
- Sports team logos are shrunk smoothly to the size they're drawn at, so they're not jagged on the native renderer anymore.
- Entity value and Table show a state with line breaks in it on one line, like the builder and the web player, instead of spilling into the widgets below.
- Uploaded pictures get new links after Home Assistant restarts, so they don't stay broken until you turn the mirror off and on.
- Less memory and data. The browser engine no longer starts its crash reporter (nothing on the mirror read its reports; turn it back on with `/engine/tune?crash_helper=1`) or its separate GPU process. On the tested mirror, a pane with a heavy snow browser box kept 15 MB more free with the GPU process off and drew as fast or faster (turn it back on with `/engine/tune?gpu_process=1`). A browser box over a widget stops drawing while the screen is off, and the native renderer asks Home Assistant only for newly shown entities and redraws only what changed.
- A browser box writes its frame rate to the mirror's log (`island_fps`), so widgets the native renderer can't draw yet can be measured too.

### Install

Update the integration to 1.2.0 first. Then, on the mirror's page in the builder, update the Mirror app to 1.2.0.

### Known limits

- With an integration older than 1.2.0, the app still asks Home Assistant's service directly for forecasts.
