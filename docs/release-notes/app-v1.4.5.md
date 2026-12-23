## Mirror app 1.4.5

For the Gen 1. Use it with Lemon Glass Panes 1.4.5.

### Fixes

- **The speakers have bass.** Android was treating them like a phone's speakers and cutting out the low end. I also picked an EQ curve for them by ear. No sound at all after updating? [Troubleshooting](https://github.com/git-nimrod/glass-panes/blob/main/docs/troubleshooting.md) has the way back.
- **Home Assistant cards that run in a small browser page** are the right size, fit their box and use the pane's background. They were half size before. They also stop drawing while the screen is off.
- **Cards set to fit their box no longer blink every 10 minutes.**
- **The camera stays off when you turn it off.** It could come back on if you switched presence and swipes off while it was restarting.
- **Swipes work better after dark with presence off.** They kept using the room's brightness from when presence was last on.
- **Letters don't get cut off.** The tails of y and g were missing when the text was taller than its box.
- **Thin text no longer sends a pane to the browser.** That used about 100 MB of memory.
- **A swipe loads the new pane once.** It was doing it twice.

### Testing

I've been running the speaker, camera, card, text and swipe fixes on my Gen 1 in test builds. The bass and EQ come back on their own after a full power cut. I haven't tried swiping in the dark with presence off yet.

### Install

On the mirror's page in the builder, update the Mirror app to 1.4.5. Update the integration too.
