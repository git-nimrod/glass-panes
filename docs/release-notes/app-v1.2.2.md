## Mirror app 1.2.2

A hotfix for mirrors that reach Home Assistant over HTTPS, plus a voice fix.

- **Pane changes reach the screen again when Home Assistant uses a Let's Encrypt certificate** ([#36](https://github.com/git-nimrod/glass-panes/issues/36)). The app already added the Let's Encrypt root that Android 6 is missing, but only for normal downloads. The live connection to Home Assistant opened its own secure socket and never got it, so it failed with "Trust anchor for certification path not found" every minute. The pane loaded at start, pictures showed up, and then nothing changed when you switched panes. That connection now trusts the same roots as everything else in the app.
- **The voice assistant goes back to idle after it answers** ([#37](https://github.com/git-nimrod/glass-panes/issues/37)). After a spoken answer, the mirror's assist satellite entity stayed on "responding" until the app reconnected or an announcement played. Home Assistant waits for the satellite to say the answer finished playing, and the app only said that after announcements. It now says it after every answer too, so automations that watch the satellite's state see it go back to idle.

### Install

On the mirror's page in the builder, update the Mirror app to 1.2.2. No integration update needed.

If you paired with `http://<ip>:8123` to get around this, you can pair with your HTTPS address again after updating.

### Known limits

- Video plays in software on the 2AO mirror right now. If your video is slow or stuttery, [open an issue](https://github.com/git-nimrod/glass-panes/issues/new/choose) and I'll personally reach out.
