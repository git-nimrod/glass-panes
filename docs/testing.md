# How Lemon Glass Panes is tested

Lemon Glass Panes controls what a screen in your home shows and creates Home Assistant logins, so every release goes through automated checks in four groups. The test code is not published; this page lists what the checks cover.

## Inside a real Home Assistant

The integration runs inside a real Home Assistant core. The checks cover:

- **Who may do what.** Signing in is required, only administrators can change anything, and a mirror's login can read but never change anything in the house: the one thing it may set is which pane its own mirror shows.
- **Your data.** Panes, displays, bindings and uploads survive a reload and an update, and are kept when the integration is removed.
- **Entities.** Each display gets its `select` entity and pane buttons, switching works through each route (select, button, service), and removing a display removes its entities.
- **Refusing bad input.** An invalid pane, display, address or upload is refused with a plain reason, and nothing is changed.
- **Secrets.** A mirror's key and a display's token are never returned by anything, and never appear in logs.

## The pane rules

Panes are checked against a written schema plus layout rules: widgets stay on the canvas, ids are unique, flows never loop, and "show when" rules never wait on each other.

## The builder in a real browser

A real browser opens the builder the way Home Assistant does, then clicks through it: adding, moving, resizing and aligning widgets, uploading pictures, themes and fonts, the vinyl and CD looks, "show when" rules, the mirror settings and the Mirror view, on desktop, tablet and phone sizes. It also checks that nothing logs an error.

## Agents

Everything an agent can do is held to the same rules as the builder: every step is checked, a refused step changes nothing, drafts stay private until finished, and only administrators can use the tools.

## On every change

Home Assistant's own validators (hassfest) and HACS's validation run on every push to this repository, and the app is built and signed by CI.

To report a problem the checks missed, open a [GitHub issue](https://github.com/git-nimrod/glass-panes/issues/new/choose).
