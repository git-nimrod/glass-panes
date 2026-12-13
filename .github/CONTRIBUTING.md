# Contributing

Lemon Glass Panes is built for the **Lululemon Studio mirror**. Reports from real mirrors are the most useful contribution.

## Reports

- **Report your mirror.** Use the **Report your mirror** form on [GitHub Issues](https://github.com/git-nimrod/glass-panes/issues/new/choose) with your board revision, your stock software version and how far you got. It builds the list in [Which mirrors work](../docs/compatibility.md#which-mirrors-work).
- **Report bugs and ideas** with the bug and feature forms. They ask for the version numbers.
- **Try the agent tools** ([Agents and automations](../docs/agents.md)) and report what an agent could not do.

## Ground rules

- **Never paste secrets** into an issue or a pull request: no access tokens, webhook addresses, passwords, mirror serial numbers or Wi-Fi details. Blur entity names you'd rather not share.
- **No personal data in changes.** No IP addresses, entity ids from a real house, names or photos. Shipped panes carry no entity ids.
- **Code an agent can call never handles a token.** Pairing and the builder's **Set up a sign-in link…** button are the only places a token is made.
- **Check Home Assistant's own source before relying on an API**, and say so in your change if you're unsure.

## Pull requests

Small, focused pull requests are welcome. Open an issue first for anything bigger, so the approach can be agreed. Maintainers run the full automated test suite before every release (see [How Lemon Glass Panes is tested](../docs/testing.md)), and may ask for changes based on it.

Pull requests aren't merged here. The code is developed in a separate repository and this one gets a snapshot of each release, so an accepted pull request is merged there, credited to you in the release notes, and comes back here in the next release. The pull request is closed with a note that says which release it's in.

## Versions

The Home Assistant integration, the Android mirror app and the Linux kiosk have separate version numbers, because the apps change less often. [`docs/compatibility.md`](../docs/compatibility.md) says which app version each feature needs.

## Where things are

| Path | What |
|---|---|
| `custom_components/glass_panes/` | The Home Assistant integration (this is what HACS installs) |
| `custom_components/glass_panes/panel/` | The sidebar builder |
| `custom_components/glass_panes/player/` | The page that draws a pane on a display |
| `mirror-app/` | The Android kiosk app for the mirror |
| `mirror-linux/` | The Linux kiosk for the Mirror 1.1 |
| `docs/` | Documentation |
