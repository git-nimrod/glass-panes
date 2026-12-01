// Fade in (a mirror's "Fade in" setting): while the screen is dark (brightness 0 or the screen switched off) the pane waits, invisible,
// and when the light comes on it fades in over the chosen time instead of appearing at once. Typical case: someone walks up, the
// presence automation turns the brightness up, and the pane rises out of the glass. Loaded only for a display that has the setting.
//
// The light is read from the display's Brightness and Screen entities. Home Assistant updates them the moment it changes the light;
// a change made on the mirror itself reaches Home Assistant at its next status read (30 s), so when "someone there" turns on and the
// light still reads dark after WAIT_MS, the pane fades in anyway. Anything unknown (no entity, unavailable) counts as lit: the pane is
// never hidden by a missing reading.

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

export function startFadeIn(stage, client, ents) {
  let hidden = false, timer = null, waiting = null;
  const ids = [ents.fade_in, ents.brightness, ents.screen, ents.someone_there].filter(Boolean);
  client.track(ids);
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

  const check = async () => {
    const [mode, light, screen, here] = await Promise.all([get(ents.fade_in), get(ents.brightness), get(ents.screen), get(ents.someone_there)]);
    const ms = FADE_MS[mode && mode.state] || 0, present = !!here && here.state === 'on';
    if (!present) { clearTimeout(waiting); waiting = null; }      // they left before the light came up: no fallback fade
    apply(nextStep({ ms, dark: isDark(light, screen), present, hidden }), ms);
  };

  client.onChange((id) => { if (id === null || ids.includes(id)) check(); });
  return check();
}
