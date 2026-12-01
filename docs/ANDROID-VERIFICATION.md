# Android verification before release

- On a Pixel with FreeBuds 5, start Find Device with the earbuds off your ears and media volume low. Switch Left to Right, then go Back. Check that the active Stop indicator follows the current side, Back stops it, and the volume slider stays unchanged. Switch the media output or disconnect during a tone; it must stop rather than fall back to the speaker.
- On Android 8.0 or 8.1, the app should still connect and support its other features. Find Device and the audio test should explain that verified test tones need Android 9 or newer, with no playable tone buttons.
- With two pairs, select pair B while pair A is connecting. Confirm only B becomes active. Check that B's Quick Settings battery tile never shows A's cached levels. Switch back to A and confirm the tile can show A's own cached value.
- On a FreeBuds Pro 4, read and change each ANC level and check double-tap, in-call and triple-tap readback. The automated tests use synthetic incoming data; they do not substitute for real device responses.
- After an authorized merge, verify the main-push workflow publishes exactly one stable APK and that its release lists a downloadable APK. The experimental build does not validate stable publication.
