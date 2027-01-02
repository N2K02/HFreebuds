# Release notes

## Experimental
<!-- Compared with: experimental-pr-58-run-303 -->

- Improved: Rust Bluetooth resynchronization consumes already CRC-verified recovery frames without a second CRC pass.
- Added: Regression tests for fragmented, noisy and malformed receive streams.

## Stable
<!-- Compared with: v7.8 -->

- Improved: Native Bluetooth packet decoding and outgoing command framing.
- Improved: Partial battery, ANC and gesture reports preserve existing device behavior.
- Improved: Smart Noise learns and applies choices on-device while respecting manual selections and opt-in.
- Changed: Home tiles and Settings use a consistent neutral charcoal design.
- Improved: Shared APK updater metadata handling.
- Improved: Adaptive system control colors and consistent window surfaces.
