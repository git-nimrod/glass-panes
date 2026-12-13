# Custom widgets

You can add your own widgets to Lemon Glass Panes without changing the integration. Each one lives in a folder in Home Assistant's config folder, and an update from HACS never touches it.

```
config/
  glass_panes/
    widgets/
      forecast_card/
        widget.json    what the builder needs: name, entities, options, starting size
        widget.js      the code that draws it
```

Once the folder is there, open the builder, go to **Add > Widgets > Custom** and press **Look again**. Your widget shows up next to the built-in ones, and you add it, bind its entities and set its options the same way. Restarting or reloading the integration also reads the folder. An agent or automation can call the `glass_panes.reload_widgets` action.

In a pane, the widget's type is `custom:<folder name>`, for example `custom:forecast_card`.

## Only add code you trust

`widget.js` runs on the mirror's page and in the builder with the same access the built-in widgets have, which includes the mirror's Home Assistant login. Treat a widget from someone else the way you treat a HACS card: read it first, or get it from someone you trust.

Files in the folder are served without a login at `/glass_panes/widgets/...`, the same way `config/www` is served at `/local/`. Only `.js`, `.css`, `.json`, pictures and fonts are served from it. Never put passwords or tokens there.

## widget.json

```json
{
  "label": "Forecast card",
  "description": "The weather now, then the next days as small columns.",
  "group": "home",
  "slots": {
    "weather": { "label": "Weather entity", "kind": "entity", "domains": ["weather"], "required": true }
  },
  "options": {
    "days": { "type": "integer", "minimum": 2, "maximum": 4, "default": 4, "description": "How many columns to show." },
    "unit": { "type": "string", "maxLength": 4, "default": "°" }
  },
  "defaults": { "w": 560, "h": 240, "style": { "size": 30 } },
  "looks": [
    { "id": "two", "label": "Two days", "options": { "days": 2 } }
  ],
  "basics": ["days"]
}
```

| Field | Needed | What it does |
|---|---|---|
| `label` | yes | The name in the builder (up to 40 characters). |
| `description` | yes | One line under the name in the Add panel (up to 300). |
| `group` | no | Which chip it also shows under: `words`, `home` (default), `media`, `fun`, `sky` or `decorations`. Every custom widget is under **Custom** too. |
| `slots` | no | The entities it takes. `kind` is `entity` (one) or `entities` (a list). `domains` limits the entity picker, for example `["sensor", "input_number"]`. `required: true` makes the builder ask for it straight away. A slot name can't start with `when_`, because those belong to Show when rules. |
| `needs` | no | The "Needs ..." line in the Add panel. Made from the first required slot's label if you leave it out. |
| `options` | no | One JSON Schema per option. These keywords are read: `type`, `enum`, `const`, `default`, `description`, `minimum`, `maximum`, `multipleOf`, `minLength`, `maxLength`, `pattern`, `items`, `minItems`, `maxItems`, `uniqueItems`, `properties`, `required`, `additionalProperties`, `oneOf`, `allOf`. `$ref` and any other keyword make the folder be skipped. The builder's **More options** form and the agent tools are made from this. |
| `defaults` | no | What a new widget starts with: `w` and `h` (default 480 x 240), `auto_height`, `style` and `options`. |
| `looks` | no | Named presets shown as cards in the inspector: `id`, `label`, and the `options` and `style` each one sets. |
| `basics` | no | Option names to show near the top of the inspector. |

A folder whose `widget.json` has a mistake is skipped. The **Custom** chip lists what was skipped and why, and the reason is also in Home Assistant's log. The other widgets still load.

The folder name is lowercase letters, digits and `_`, starting with a letter. Folders that start with `.` or `_` are ignored, so you can park an old version as `_forecast_card_old`.

## widget.js

An ES module that exports `render(ctx)` (a default export works too):

```js
export function render(ctx) {
  const entity = ctx.slots.weather;
  ctx.refresh(async () => {
    const s = entity ? await ctx.data.state(entity) : null;
    ctx.root.textContent = s ? Math.round(s.attributes.temperature) + (ctx.opts.unit ?? '°') : '';
  }, [entity], 30 * 60000);
}
```

`ctx` is the same object the built-in widgets get:

| | |
|---|---|
| `ctx.root` | The widget's box. Draw into it. |
| `ctx.opts`, `ctx.style` | The widget's options and style from the pane. Options aren't checked against your `widget.json` when a pane is saved, so treat them like a card's config: expect a missing or odd value. |
| `ctx.slots` | The bound entities, by slot name (a string, or a list for `entities`). |
| `ctx.w`, `ctx.h` | The box size in canvas pixels (the canvas is 1080 x 1920). |
| `ctx.refresh(fn, ids, ms)` | Run `fn` now, again when one of the entity ids changes, and every `ms` (0 for never). Use this rather than your own timers so everything stops when the pane changes. |
| `ctx.every(ms, fn)` | Run `fn` now and every `ms`. |
| `ctx.onDestroy(fn)` | Clean up (for example a listener of your own) when the pane is replaced. |
| `ctx.alive()` | False once the pane is gone. Check it after an `await`. |
| `ctx.data.state(id)` | An entity's state: `{ state, attributes, last_changed, last_updated }`. |
| `ctx.data.calendar(id, start, end)` | Calendar events between two dates. |
| `ctx.data.service('weather', 'get_forecasts', { entity_id, type })` | A forecast (`daily`, `hourly` or `twice_daily`), shaped like Home Assistant's answer. `ctx.data.service('todo', 'get_items', { entity_id, status: 'needs_action' })` gives a to-do list's items. These two are the only actions `ctx.data` can call. |
| `ctx.time` | Time helpers in the mirror's time zone. |
| `ctx.kiosk` | True on a mirror, false in the builder and a desktop browser. |

The player's own helpers can be imported too, for example `import { el, clear } from '/glass_panes/player/util.js';`. They are not a fixed API and may change between releases.

In the builder, the preview uses made-up data until you bind real entities, the same as for built-in widgets.

## On the mirror

- **Mirror 1.1 (Linux kiosk) and the web player:** custom widgets draw like any other widget.
- **Original Mirror (the Android app):** the app draws its built-in widgets itself and puts a custom widget in a small browser box over its spot, the same way it handles anything it can't draw. No newer app is needed. A custom widget with `auto_height` sends the whole pane to the web player, because a browser box can't report its height.

A mirror loads a widget's code once per page. After you change `widget.js`, press **Look again** in the builder, then the mirror's **Reload page** button.

## If the folder goes away

A pane that uses a custom widget stays valid if you rename or remove its folder. The mirror shows an empty box in its place, and the builder shows a note saying the widget isn't installed. Put the folder back and it draws again.
