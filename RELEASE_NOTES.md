# Release notes

## Experimental
<!-- Compared with: experimental-pr-58-run-300 -->

- Improved: Rust Bluetooth decoding writes compact parameter records directly, removing a second temporary indexing table.
- Added: Regression coverage for partially malformed parameter records and subsequent valid frames.
- Changed: Emulator startup checks are optional for experimental APK builds.

## Stable
<!-- Compared with: v7.8 -->

- Improved: Native Bluetooth packet decoding and outgoing command framing.
- Improved: Partial battery, ANC and gesture reports preserve existing device behavior.
- Improved: Smart Noise learns and applies choices on-device while respecting manual selections and opt-in.
- Changed: Home tiles and Settings use a consistent neutral charcoal design.
- Improved: Shared APK updater metadata handling.
- Improved: Adaptive system control colors and consistent window surfaces.
