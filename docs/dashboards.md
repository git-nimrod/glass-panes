# Show a Home Assistant dashboard on the mirror

A pane can show one of your Home Assistant dashboards: a whole dashboard view with all its cards, including cards from HACS. Use it for a whole pane, or put a view in a box next to Lemon Glass Panes widgets.

## Make a dashboard pane

1. Open **Lemon Glass Panes** in the sidebar and go to **Panes > +**.
2. Type a name. Under **Start from**, choose **A dashboard**.
3. Pick the **Dashboard** and the **View**.
4. Optional: **Hide Home Assistant's top bar** and **Dark cards**.
5. Press **Create**. The new pane holds one dashboard widget that fills it, with **Fit the whole view on the pane** on.

## Add a dashboard next to other widgets

1. Open the pane and press **Edit**.
2. Press **Add**, and on the **Widgets** tab add **Home Assistant dashboard**.
3. In the panel on the right, pick the **Dashboard** and **View**, or type the end of the dashboard's address (the part after the host, such as `lovelace/0` or `dashboard-mirror/kitchen`).
4. Size the box and press **Save**.

## Show one card

To show a single card (a Mushroom chip, a mini-graph, a button-card, a power flow) instead of a whole view:

1. Open the pane and press **Edit**.
2. Press **Add**, and on the **Widgets** tab add **Home Assistant card**.
3. The first time, press **Set up cards**. This makes a dashboard called **Lemon Glass Panes cards** in **Settings > Dashboards**, hidden from the sidebar. Every card widget is one view in it, so Home Assistant draws the card with your HACS cards, theme and card-mod. Lemon Glass Panes keeps that dashboard up to date: change the cards in the builder, not there. If someone does edit it, Lemon Glass Panes leaves it alone and asks what to do under **Settings > System > Repairs**. Until you choose, new card changes don't reach the mirror.
4. Under **Pick from a dashboard**, choose the dashboard, the view and the card, then press **Use this card**. A button-card or decluttering-card brings the templates it uses along.
   Or open **Or paste a card** and paste the card's code (in Home Assistant, open the card's editor and choose **Show code editor**).
5. Size the box and press **Save**. The card fits itself to the box. A card that keeps its own shape (a square button-card) gets narrower, centred in the box, when the box is too short for it.

card-mod styles show only when card-mod is installed the way its README says (as a frontend extra module in `configuration.yaml`); loaded only as a dashboard resource, it often misses the card.

On a 2AO mirror the app draws many cards itself (built-in cards, Mushroom, mini-graph-card, button-card without JavaScript, bubble-card basics and more); the builder says when a card will show in a browser box instead.

## Options

| Option | What it does |
|---|---|
| **Fit the whole view on the pane** | Picks the biggest size at which the whole view fits the box, and checks again every 10 minutes |
| **Hide Home Assistant's top bar** | Leaves out the dashboard's title and tab row |
| **See-through background** | No page background behind the cards, so the pane's background shows. Cards keep their own |
| **Dark cards** | Draws the cards in a dark style |

If the builder says **Does not fit**, even at 75 % the view is taller than its box and the bottom is cut off. Make the box taller, pick a shorter view, or give the view a whole pane.

## The mirror's login must be able to see it

The mirror signs in to Home Assistant with its own login, not yours. That login is not an administrator, so it can't open a dashboard marked admin-only. In **Settings > Dashboards**, open the dashboard and make sure **Admin only** is off.

If the widget says "this display has no login yet", pair the mirror first (**Mirrors > Add mirror > Pair with a code**).

## How each mirror draws it

- **2AO mirror (Mirror app 1.0.0 or newer):** the app draws the cards itself, sharp at the glass's resolution, without the browser engine. It signs in with the mirror's login and follows only the entities the view shows. If the view has a card the app can't draw, or Home Assistant makes the dashboard up by itself (a dashboard you never edited, with no saved layout), the whole view shows Home Assistant's own frontend in a browser box over the widget instead. That uses more memory.
- **VPY mirror, other screens and the builder:** the view loads Home Assistant's own frontend in the widget's box, so every card looks as it does in a browser. Expect tens of megabytes more memory for each dashboard widget, and a few seconds' wait when switching to a pane with one.

To keep the 2AO mirror light, use built-in Home Assistant cards where you can, and one dashboard widget per pane. [Keep the mirror running smoothly](performance.md) has more.

## Good to know

- A dashboard pane switches like any other pane: from its pane button, the display's pane selector, or an automation.
- The mirror's login is read-only: the dashboard shows your devices, but the mirror can't control them.
