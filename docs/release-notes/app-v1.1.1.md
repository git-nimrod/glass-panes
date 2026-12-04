## Mirror app 1.1.1

Mirror app 1.1.1 fixes the app code issues listed in [v1.1.1](v1.1.1.md).

### Install

Update the integration to 1.1.1 first. Then, on the mirror's page in the builder, update the Mirror app to 1.1.1.

### Known limits

- When Home Assistant can't be reached, the mirror uses its saved swipe list as it is.
- The room for descenders applies to text whose box grows with it. In a widget with a fixed height that fits its text exactly, the tails may still be cut off. Making the widget a few pixels taller avoids it.
