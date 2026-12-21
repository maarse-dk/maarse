# Android Auto check in the Desktop Head Unit (2026-12-21, v0.9.49 debug build)

Phone: Galaxy A71, DHU 800x480-class window, Danish, Tag radio connected, Sensor 0139 known. Nothing was sent.

Seen and fine: map with coverage layers and repeater labels, sensor panel ("1 ulaeste"), Menu (Kontakter, Kort, Nodbesked, Er du OK?, Radio og indstillinger), Kort page (Delt kort, Wardriving-felter), Kontakter (49 persons, 25 repeaters, 1 sensor), Sensorer list with live values, sensor page (Alarm, Output, Temperatur, Spaending, Alarmhistorik), Radio og indstillinger, Chats with Laes hojt / Svar / quick reply. Messaging is intact in the car.

Faults (small):
1. Map legend line is cut off at the bottom ("Denne telefon - radiob...") on the car map.
2. Sensor page shows "Output 1" in English in the Danish car UI (should read "Udgang 1" or the output's own name).
3. Sensor readings show "for 2 t. siden": the sensor did not report over the air for two hours (not a car fault; check the sensor's reporting interval).
4. The car UI answers a tap several seconds late in the DHU; screenshots need a 10 s wait (test note, not a fault).

Not tried: real car, voice reply on an alarm, calls, dragging the map, tapping a repeater, recentre, reading aloud (no audio in the DHU).

## Status of the fixes (2026-12-21)

Built with `assembleDebug` (0.9.49). Not run in the DHU again: the owner installs.

| # | State | What was done |
|---|---|---|
| 1 Map legend cut off | fixed | `CarMapRenderer`: the status text has its own line above scale and legend, the bar is taller when there is text, and the text only ends in dots at the full width. |
| 2 "Output 1" in English | fixed | `outputName()` gives the output's own name, or "Udgang N" from `da.json`; used on the car sensor page and in the phone app. |
| 3 Readings "2 t. siden" | not a fault | The sensor's reporting interval, as noted. |
| 4 Slow answer in the DHU | not a fault | Test note. |
