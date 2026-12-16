## Linux kiosk 0.1.6

A small fix to the Mirror 1.1 camera tool. Use it with Lemon Glass Panes 1.3.1 or newer.

### Fixed

- **`fix-ov5645-camera.sh --check` no longer prints a gpioset error on a mirror that is already fixed.** Once the camera driver runs, it holds the camera's power pin itself, so the tool now reads the sensor without asking for the pin. Reported by tonyvan222 ([#46](https://github.com/git-nimrod/glass-panes/issues/46)).

### Also in the repository

- **Mirror 1.1 RAM recovery over Wi-Fi** by tonyvan222 ([#50](https://github.com/git-nimrod/glass-panes/issues/50)), in [mirror-linux/recovery](https://github.com/git-nimrod/glass-panes/blob/main/mirror-linux/recovery/README.md) under his MIT licence. It is a separate, experimental tool and isn't part of the kiosk install.

### Install

Press **Install** on the mirror's update entity in Home Assistant, or run the one-line install from [Installing Lemon Glass Panes on a Mirror 1.1](https://github.com/git-nimrod/glass-panes/blob/main/docs/mirror-linux/install.md) again.

### Known limits

- Running the fix itself (without `--check`) on a stock VPY image is still untested.
- The RAM recovery's setup scripts haven't been run end to end as they are; only the partition layout they build was used on one unit.
