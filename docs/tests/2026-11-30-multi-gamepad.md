# Multi-gamepad input acceptance — 2026-11-30

Device SM-F7310, physical FHD HDMI display 6, Jarn Deck foreground, GameCenter 0.2.2-candidate, Root PID 18036. Extend and the older Python watchers were not running. No game was opened.

- PASS: temporary USB uinput gamepad ID 13 bound; injection of Linux BTN_DPAD_RIGHT (547) down/up did not visibly move the selected Jarn item. Independent digital D-pad delivery NOT CONFIRMED. After device disappearance and settling, Java descriptor associations returned to zero.
- PASS: two temporary gamepads with distinct VID/PID identities (device IDs 14 and 15) registered concurrently. Both Input Reader descriptors matched the HDMI unique ID and both corresponding Java entries matched it. Test output had an additional unrelated Reader line due to broad awk matching, not a third test controller; conclusions are based on the two named device lines and Java entries.
- PASS (combined input only): sent HAT0X right/neutral on pad 1, then ABS_X right/neutral on pad 2. Actual HDMI screenshots before/after show Jarn Apps selection moved from first column Argosy Launcher to last column QQ; no app launched. Individual axes and each player's input were not independently isolated. The test does not prove physical controller, vibration, gyro or game input.
- PASS: after both streams closed, temporary devices disappeared. Global descriptor map briefly retained one entry, then reached zero on settled readback. Core PID unchanged until deliberate stop.
- PASS: reopened management on HDMI, attached to same root PID 18036, stopped through UI, verified daemon exit and zero global entries; returned HDMI to Jarn Deck.
- Source review: explicit REPAIR while management itself is foreground is classified OTHER, so launcher/focus action cannot proceed. Need explicit UI handoff before reconciliation without weakening protected foreground policy.
- Remaining: independent button/axis results, focus repair, automatic cold launch, physical HDMI changes/4K, Home/game retention, installed boot module/cold boot. No new module installed, no phone reboot or change of boot policy, no persistent test input process.

Screenshots retained on device: /tmp/gc-deck-preinput.png, /tmp/gc-deck-postinput.png, /tmp/gc-dual-post.png. Raw screenshots not committed.
