# Integrations that work with Lemon Glass Panes

<!-- Made from custom_components/glass_panes/schema/works_with.json. Edit that file, not this page. -->

Most widgets read an entity you already have. This page lists integrations that give a widget something to show, for when you don't have one yet. The same links are on each widget's card in the builder (**Add > Widgets**).

**Built into Home Assistant** means you add it under **Settings > Devices & services > Add integration**. **HACS** means a community integration: install [HACS](https://hacs.xyz/) first, then find the integration in HACS, download it, restart Home Assistant and add it under **Settings > Devices & services**. HACS integrations are made by other people, not by this project; read their own pages before you install one.

Every link was checked against the integration's own page when it was added. Something missing or out of date? Open an [issue](https://github.com/git-nimrod/glass-panes/issues/new/choose).

## Sports

Needs Team Tracker sensors.

| Integration | Where it comes from | What it gives the widget |
|---|---|---|
| [Team Tracker](https://github.com/vasqued2/ha-teamtracker) | HACS | one sensor per team: live score, opponent and the next game |

## News headlines

Needs Feedreader event entities.

| Integration | Where it comes from | What it gives the widget |
|---|---|---|
| [Feedreader](https://www.home-assistant.io/integrations/feedreader/) | Built into Home Assistant | an event entity per RSS or Atom feed |

## Image

| Integration | Where it comes from | What it gives the widget |
|---|---|---|
| [Generic Camera](https://www.home-assistant.io/integrations/generic/) | Built into Home Assistant | a camera from any picture address |

## Weather

Needs a weather entity.

| Integration | Where it comes from | What it gives the widget |
|---|---|---|
| [Met.no](https://www.home-assistant.io/integrations/met/) | Built into Home Assistant | a weather entity with a forecast, anywhere in the world |

## Calendar agenda

Needs one or more calendar entities.

| Integration | Where it comes from | What it gives the widget |
|---|---|---|
| [Local Calendar](https://www.home-assistant.io/integrations/local_calendar/) | Built into Home Assistant | a calendar kept in Home Assistant |
| [Google Calendar](https://www.home-assistant.io/integrations/google/) | Built into Home Assistant | your Google calendars |

## To-do list

Needs a to-do list entity.

| Integration | Where it comes from | What it gives the widget |
|---|---|---|
| [Local To-do](https://www.home-assistant.io/integrations/local_todo/) | Built into Home Assistant | a to-do list kept in Home Assistant |

## Now playing

Needs one or more media player entities.

| Integration | Where it comes from | What it gives the widget |
|---|---|---|
| [Music Assistant](https://www.home-assistant.io/integrations/music_assistant/) | Built into Home Assistant | a media player for every speaker it finds, including the mirror's own |

## People

Needs person or device tracker entities.

| Integration | Where it comes from | What it gives the widget |
|---|---|---|
| [Home Assistant Companion app](https://www.home-assistant.io/integrations/mobile_app/) | Built into Home Assistant | a phone's location for each person |

## Lights summary

Needs a light or a light group.

| Integration | Where it comes from | What it gives the widget |
|---|---|---|
| [Group](https://www.home-assistant.io/integrations/group/) | Built into Home Assistant | a light group, so one widget covers a room |

## Weather radar

| Integration | Where it comes from | What it gives the widget |
|---|---|---|
| [Environment Canada](https://www.home-assistant.io/integrations/environment_canada/) | Built into Home Assistant | a radar map camera, rain, snow or precipitation type (Canada; switch the camera entity on first) |
| [Buienradar](https://www.home-assistant.io/integrations/buienradar/) | Built into Home Assistant | a rain radar camera (Netherlands and Belgium; switch the camera entity on first) |
| [Generic Camera](https://www.home-assistant.io/integrations/generic/) | Built into Home Assistant | a camera from any picture address, such as your weather service's radar image (a still image URL) |

## Home Assistant card

| Integration | Where it comes from | What it gives the widget |
|---|---|---|
| [Mushroom](https://github.com/piitaya/lovelace-mushroom) | HACS | clean cards for lights, climate, people and chips, drawn by the 2AO app itself |
| [mini-graph-card](https://github.com/kalkih/mini-graph-card) | HACS | small history graphs of any sensor |
| [button-card](https://github.com/custom-cards/button-card) | HACS | fully styled buttons and tiles; its templates come along when you pick the card from its dashboard |
| [Power Flow Card Plus](https://github.com/flixlix/power-flow-card-plus) | HACS | an animated solar, battery and grid flow (shows in a browser box on the 2AO mirror) |
| [card-mod](https://github.com/thomasloven/lovelace-card-mod) | HACS | your own CSS on any card, kept on the mirror (install it the way its README says, as a frontend extra module) |

## Planes overhead

Needs a flight sensor from the FlightRadar24 or Flights Above integration (HACS).

| Integration | Where it comes from | What it gives the widget |
|---|---|---|
| [FlightRadar24](https://github.com/AlexandrErohin/home-assistant-flightradar24) | HACS | a "Current in area" sensor with the planes near home |
| [Flights Above](https://github.com/Tobhs/flights_above) | HACS | a "Flights Overhead" sensor from free ADS-B data, no API key |

## Moon phase

| Integration | Where it comes from | What it gives the widget |
|---|---|---|
| [Moon](https://www.home-assistant.io/integrations/moon/) | Built into Home Assistant | a sensor with tonight's phase name |
| [Lunar Phase](https://github.com/ngocjohn/lunar-phase) | HACS | the phase plus how much is lit, the next full and new moons, and moonrise and moonset |
