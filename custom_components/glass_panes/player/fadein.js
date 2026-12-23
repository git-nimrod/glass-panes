// Fade in (a mirror's "Fade in" setting): while the screen is dark (brightness 0 or the screen switched off) the pane waits, invisible,
// and when the light comes on it fades in over the chosen time instead of appearing at once. Typical case: someone walks up, the
// presence automation turns the brightness up, and the pane rises out of the glass. Loaded only for a display that has the setting.
//
// The light is read from the display's Brightness and Screen entities. Home Assistant updates them the moment it changes the light;
// a change made on the mirror itself reaches Home Assistant at its next status read (30 s), so when "someone there" turns on and the
// light still reads dark after WAIT_MS, the pane fades in anyway. Anything unknown (no entity, unavailable) counts as lit: the pane is
// never hidden by a missing reading.
//
// On a mirror whose kiosk has /light (capability pane_fade) the kiosk's own answer is used instead of the entities: it knows at once
// when its light goes dark or comes on, including when it lights itself because someone walked up (it then puts the backlight straight
// on and leaves the fade to this). Each call waits on the kiosk until the light changes.

export const FADE_MS = { off: 0, half: 500, s1: 1000, s2: 2000, s3: 3000 };
export const WAIT_MS = 3000;     // someone there but the light still reads dark: how long to wait for the automation to turn it up

/** Is the screen dark? From the Brightness and Screen entity states (null when missing). */
export function isDark(brightness, screen) {
  if (screen && screen.state === 'off') return true;
  return !!brightness && brightness.state !== '' && Number(brightness.state) === 0;
}

/** What the stage should do now: 'hide', 'show' (at once), 'fade', 'wait' (fade after WAIT_MS unless the light comes on first) or 'none'. */
export function nextStep({ ms, dark, present, hidden }) {
  if (!ms) return hidden ? 'show' : 'none';           // the setting is off: never keep the pane hidden
  if (!dark) return hidden ? 'fade' : 'none';         // the light came on: fade in
  if (present) return hidden ? 'wait' : 'none';       // someone there, light not up yet: give the automation a moment
  return hidden ? 'none' : 'hide';
}

export const WAIT_S = 25;          // a /light call waits this long for the light to change before it answers anyway

/** The kiosk's /light answer (capability pane_fade), or null when it has none: {dark, fadeMs, lit}. */
export function readLight(answer) {
  if (!answer || answer.ok !== true || typeof answer.dark !== 'boolean') return null;
  return { dark: answer.dark, fadeMs: Number.isInteger(answer.fade_ms) && answer.fade_ms > 0 ? answer.fade_ms : 0, lit: Number.isInteger(answer.lit) ? answer.lit : 0 };
}

/**
 * The mirror's own light, from the kiosk on the mirror (/light, Linux kiosk and Mirror app with capability pane_fade): fresher than
 * Home Assistant's Brightness entity, which hears of a change the mirror made itself only at its next status read. When someone walks
 * up to a dark mirror, the kiosk puts the light straight on at its level and this fades the pane in from 0 to 100 % (Discord,
 * Dec 16, 2026). Each call after the first waits on the kiosk (wait=25 with the dark and lit it last got) and comes back as soon as
 * the light changes: about one call per 25 s at rest. A kiosk without /light (404, no `dark`) is asked once and then left alone.
 */
export function watchKioskLight(appUrl, onLight, fetchFn = (u) => fetch(u, { mode: 'cors', cache: 'no-store' }), timers = { setTimeout: (fn, ms) => setTimeout(fn, ms), clearTimeout: (t) => clearTimeout(t) }) {      // wrapped: a browser refuses its own setTimeout called on another object
  let timer = null, stopped = false, last = null;
  const tick = () => fetchFn(appUrl + '/light' + (last ? '?wait=' + WAIT_S + '&dark=' + (last.dark ? 1 : 0) + '&lit=' + last.lit : ''))
    .then((r) => (r.status === 404 ? null : r.json()))
    .then((answer) => {
      const light = readLight(answer);
      if (!light) { stopped = true; return; }                      // an older kiosk: Home Assistant's entities alone, as before
      last = light;
      onLight(light);
      if (!stopped) timer = timers.setTimeout(tick, 0);
    })
    .catch(() => { if (!stopped) timer = timers.setTimeout(tick, 5000); });   // the kiosk restarting: try again a little later
  tick();
  return () => { stopped = true; timers.clearTimeout(timer); };
}

/** Put the stage to rest or wake it: gp-resting (player.css) holds the animations, and the page's own videos wait on their frame. */
export function rest(stage, on) {
  if (stage.classList.contains('gp-resting') === on) return;
  stage.classList.toggle('gp-resting', on);
  stage.querySelectorAll('video').forEach((v) => {
    if (v.srcObject) return;                                       // a live camera has no frame to wait on: camera.js decides
    if (on) v.pause(); else if (v.autoplay) v.play().catch(() => {});
  });
}

export function startFadeIn(stage, client, ents, kiosk = null) {
  let hidden = false, timer = null, waiting = null;
  const ids = [ents.fade_in, ents.brightness, ents.screen, ents.someone_there].filter(Boolean);
  client.track(ids);
  // a video that starts while the screen is dark (the pane changed) waits too. `playing` does not bubble, so it is caught going down.
  stage.addEventListener('playing', (e) => {
    if (stage.classList.contains('gp-resting') && e.target.pause && !e.target.srcObject) e.target.pause();
  }, true);
  const get = (id) => (id ? Promise.resolve(client.state(id)).catch(() => null) : Promise.resolve(null));

  const apply = (step, ms) => {
    if (step === 'wait') {
      if (!waiting) waiting = setTimeout(() => { waiting = null; if (hidden) apply('fade', ms); }, WAIT_MS);
      return;
    }
    if (step !== 'none') { clearTimeout(waiting); waiting = null; }
    if (step === 'none') return;
    clearTimeout(timer);
    if (step === 'hide') {
      hidden = true;
      stage.style.transition = 'none';
      stage.style.opacity = '0';
    } else if (step === 'show' || step === 'fade') {
      hidden = false;
      if (step === 'fade') {
        void stage.offsetWidth;                                   // start the transition from 0, not from wherever a style change left it
        stage.style.transition = 'opacity ' + ms + 'ms ease-out';
      } else stage.style.transition = 'none';
      stage.style.opacity = '1';
      timer = setTimeout(() => { stage.style.transition = ''; stage.style.opacity = ''; }, (step === 'fade' ? ms : 0) + 100);
    }
  };

  let own = null;                                                  // the kiosk's /light answer: when known it says what is dark
  const check = async () => {
    const [mode, light, screen, here] = await Promise.all([get(ents.fade_in), get(ents.brightness), get(ents.screen), get(ents.someone_there)]);
    const ms = FADE_MS[mode && mode.state] || (own ? own.fadeMs : 0);
    const present = !own && !!here && here.state === 'on';         // the kiosk's own answer needs no waiting for Home Assistant
    if (!present) { clearTimeout(waiting); waiting = null; }      // they left before the light came up: no fallback fade
    const dark = own ? own.dark : isDark(light, screen);
    // a dark screen, whatever the Fade in setting: what moves on its own waits (player.css gp-resting), so a pane nobody can see is
    // not redrawn 60 times a second. Not while someone is there: Home Assistant's reading of the light can be 30 s behind.
    rest(stage, dark && !present);
    apply(nextStep({ ms, dark, present, hidden }), ms);
  };

  client.onChange((id) => { if (id === null || ids.includes(id)) check(); });
  if (kiosk && kiosk.appUrl) {
    (kiosk.watch || watchKioskLight)(kiosk.appUrl, (l) => { const changed = !own || own.dark !== l.dark || own.fadeMs !== l.fadeMs; own = l; if (changed) check(); });
  }
  return check();
}
