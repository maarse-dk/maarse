# Design review log: page inventory

Purpose: every page and dialog a user can reach in the PC web client (`maarse-client/index.html`) and the Android app (`android/app/src/main/java/dk/maarse/app/ui`), with how to open it, for the design review. Parity source: [parity-matrix.md](parity-matrix.md).
Status legend: `not seen` · `seen and OK` · `seen and fixed` · `cannot be seen (reason)`. "On both": **Yes** = parity-matrix.md shows both sides; **Check** = only one side found in the code, or no matrix row; **No (PC only)** / **No (Android only)** = by nature or decision.

**Summary (2026-12-20):** PC web client, 100 rows: 16 seen and fixed, 0 seen and OK, 6 seen, still open, 19 seen, fixed in rounds 1-2, not re-checked, 59 cannot be seen (not captured: needs interaction or hardware). Android app, 118 rows: 2 seen, 116 not seen.

**Update 2026-12-20 (late):** PC rounds 3-5 installed and pushed. After round 4 Opus judged 17 of 21 main views good enough; Radio, Activity, Connections and Chat were then fixed in round 5 and seen by the main session at 1400 px only (not yet re-judged by Opus, 1000 px not seen). Focus test on the installed app: 13 fields, none lost focus or text (fields inside closed folds are skipped). Android: parity for rounds 3-5 built and installed on the dev phone; seen on the phone: Chats list, Sensors, You, Network. Radio screen and Profile on Android are not yet matched (no equivalent rows found by the agent).

**Update 2026-12-20 (evening):** PC rounds 6-7 installed. Opus after round 6: 20 of 21 main views good enough (Connections was the last; its Satellite card is now folded like APRS and MQTT, seen by the main session). Android seen on the phone and fixed: Profile (address once, names truncated), Map (chips above map), open chat (game events folded, banner as count), Chats list, Radio, Tools, Explore, Sensors, You, Network. PC got the same game-event fold and banner. Not seen: most other Android screens (about 105 of 118), the Android Auto menu, the single-node page on PC.

**Update 2026-12-20 (night):** Opus judged 17 Android screens (docs/design/review-android-2026-12-20.md): 8 good, 9 not. Fixed since: doubled words, 0 dBm, contradicting heard badges, radio-only items without a radio, jargon in the simple view (signal as words, hops as direct/via N, 'Internet servers', 'Connection test'), sound choice hidden without a radio, disabled segments dimmed, map chips above the map, game events folded. Seen on screen after the fix: PC Network (simple view), PC Profile, Android Notifications, Map, open chat, Profile. Not seen in simple view on the phone (advanced view is on there): Neighbours, Nearby, Repeaters. Unnamed contacts: decided and built in the working copy (type word, code in the subtitle, listed last, "Find radios and names"), not yet seen on the phone. Still open: about 100 of 118 Android screens not seen; Android Auto menu not seen in a car.

**Update 2026-12-20 (fifth pass):** Every Android row seen in the five Opus passes now says `seen 2026-12-20` (43 of 118 rows). The verdicts and faults are in review-android-2026-12-20.md. 75 rows are still `not seen`. Row 99 (Antenna aiming) stays `not seen`: it is Advanced-only, and its screenshot showed the camera page.

**Update 2026-12-20 (sixth pass):** 17 more Android rows seen (7, 8, 9, 19, 21, 22, 40, 49, 53, 58, 85, 89, 93, 109, 110, 115, 118), so 60 of 118 are now `seen 2026-12-20`. Verdicts, faults and the routes to the rows still not seen are in [review-android-pass6.md](review-android-pass6.md).

**Update 2026-12-20 (seventh pass):** 15 more Android rows seen (14, 25, 29, 31, 33, 34, 35, 37, 38, 55, 72, 84, 86, 113, 116), so 75 of 118 are now `seen 2026-12-20` and 43 are `not seen` (after row 46, the same screen as row 3: 76 and 42). The screenshots were taken before the sixth-pass fixes were installed. Verdicts and faults are in [review-android-pass7.md](review-android-pass7.md).

**Update 2026-12-20 (eighth pass):** 15 more Android rows seen in the Advanced view (44, 45, 63, 64, 65, 66, 67, 68, 96, 97, 99, 102, 103, 107, 111), so 91 of 118 are now `seen 2026-12-20` and 27 are `not seen`. Rows 62, 69, 71 and 104 are hidden without a radio. Verdicts, faults and their sources are in [review-android-pass8.md](review-android-pass8.md).

**Update 2026-12-20 (PC pass 2):** 32 PC rows were judged from the pc7 screenshots (two test hosts with real radio traffic) and now say `seen 2026-12-20`: 5-9, 30-40, 57, 68, 71, 76-78, 82-89, 91 and 98. 13 are good enough, and 19 have faults (5 P1, 10 P2, 10 P3). Verdicts, faults and their sources are in [review-pc-pass2.md](review-pc-pass2.md). PC table now: 32 seen 2026-12-20, 16 seen and fixed, 19 seen and fixed in rounds 1-2 but not re-checked, 6 seen and still open, 27 cannot be seen. Rows 90 and 92 need a sensor this host owns.

**Update 2026-12-21 (ninth pass):** 27 Android rows judged from the b10 screenshots (real Tag radio over Bluetooth, phone as the node, Sensor 0139): 1, 2, 6, 11, 24, 29, 30, 31, 32, 36, 37, 38, 49, 51, 54, 55, 56, 57, 59, 61, 62, 71, 80, 104, 105, 114 and 118 now say `seen 2026-12-21`. 11 of them were seen for the first time (36, 51, 56, 57, 59, 61, 62, 71, 104, 105, 114), so 102 of 118 Android rows are now seen and 16 are `not seen`. 8 good enough, 19 not (row 2 shares the Map verdict of row 24); the top faults are a game that says "waiting" after "not sent", all 8 tone kinds in Simple view, the sensor name dialog (empty field, "OK"), the radio hub (dashed line when connected, two connection rows) and map labels that overlap again. Verdicts, faults and their sources are in [review-android-pass9.md](review-android-pass9.md). The PC half of this round is judged separately.


## PC web client (maarse-client/index.html)

| # | Page | Open via | What it shows | On both | Status | Notes |
|---|---|---|---|---|---|---|
| 1 | `chat` Chats | Chats tab, click a conversation | Messages and composer for a person or channel | Yes | seen, still open | Header holds members, safety number, invite. Still open: date format in bubbles, hop chips and area, 0/190 counter, mail icon after names |
| 2 | `meshcore` MeshCore chat | Chats list, MeshCore row; "Join a MeshCore channel" | MeshCore conversation | Yes | seen and fixed | Good enough (round 2) |
| 3 | `mcnodes` MeshCore nodes | Nearby > Log in on a node (setView) | MeshCore nodes heard by the MeshCore radio | Yes | seen, still open | Matrix: MeshCore chats and nodes. Still open: SIGNAL dashes, four similar buttons, chip and checkbox do the same job |
| 4 | `meshcore-setup` MeshCore setup | You > Profile and account > MeshCore | Backbone address, access, identity | Yes | seen and fixed | Shows "needs an account" card first. Good enough (round 2) |
| 5 | `verify` Safety number | Chat header menu > Safety number; Nearby > Compare numbers | Safety number to compare with a contact | Check | seen 2026-12-20 | No matrix row. Dialog from the chat header; needs a click |
| 6 | `invite` Invitation | Group page > Share invitation; chat menu > Invite | Invite link and QR for a private group or channel | Yes | seen 2026-12-20 | Matrix: invite link and QR. Page from the group menu; needs a click |
| 7 | `group` Group members | Chat header > Members | Members, ask to join, let in, remove, leave | Yes | seen 2026-12-20 | Matrix: private group page. Page from the chat header; needs a click |
| 8 | `newprivate` New private group | Not traced (setView at index.html ~13611) | Name field and Create button | Check | seen 2026-12-20 | Android NewGroupDialog. Page; trigger not traced |
| 9 | `joininvite` Join via invitation | Not traced (setView at index.html ~13622) | Paste box for a maarse:group or maarse:channel link | Check | seen 2026-12-20 | Android JoinInvitationDialog. Page; trigger not traced |
| 10 | `myqr` My QR code | You > profile card QR button; Profile > My contact card | Contact link and QR code | Yes | seen, fixed in rounds 1-2, not re-checked | From findings B |
| 11 | `profile` Profile and account | You > top card "Profile and account" | Name, position, account, devices, link a phone | Yes | seen and fixed | Many rows; longest text risk. Good enough (round 3) |
| 12 | `backup` Backup and recovery | You > Profile and account > Backup and recovery | Recovery phrase and encrypted backup | Yes | seen, fixed in rounds 1-2, not re-checked | From findings A |
| 13 | `overview` You | You tab (front page) | Groups: Your equipment, The network, Account and app, Share and help, View | Yes | seen and fixed | Simple view front page. Good enough (round 3) |
| 14 | `radiohome` Radio | You > Your equipment > Radio | Radio hub: connection, battery, GPS, Bluetooth, tones, firmware | Yes | seen, fixed in rounds 1-2, not re-checked | From findings A |
| 15 | `radio` Radios | Radio > "Advanced: set every option yourself"; More list | Role, regions, battery, GPS settings | Yes | seen, still open | Advanced only. Still open: raw connection lines and title "Forbundne radioer", "værten" button text, Baudrate hint, "Noden" hint |
| 16 | `connect` Connection | Connection pill > "How this computer connects"; Radio > Connection | USB, Bluetooth and Wi-Fi connection options | Check | seen, fixed in rounds 1-2, not re-checked | Android ConnectionSheet; no matrix row. From findings A |
| 17 | `bluetooth` Bluetooth | Radio > Bluetooth | Code and name of the radio | Yes | seen and fixed | Good enough (round 3) |
| 18 | `firmware` Firmware | Radio > Firmware (Advanced) | Firmware status, update, flash by cable | Yes | seen, fixed in rounds 1-2, not re-checked | Matrix: firmware update; new radio by cable. From findings A |
| 19 | `tones` Radio tones | Radio > Radio tones; Notifications > Radio tones | Tones the radio's own beeper plays | Yes | seen, fixed in rounds 1-2, not re-checked | Matrix: tones designer. From findings B |
| 20 | `soundkind` Sound per kind | Notifications and sounds > a sound row | Tone choice for one kind of alert | Check | cannot be seen (not captured: needs interaction or hardware) | Android SoundDialog. Sub-page opened from a sound row; needs a click |
| 21 | `notifs` Notifications and sounds | You > Account and app > Notifications and sounds | Alert and sound settings | Yes | seen, fixed in rounds 1-2, not re-checked | From findings A |
| 22 | `appearance` Appearance and language | You > Account and app > Appearance and language | Theme, language, Simple or Advanced | Yes | seen, fixed in rounds 1-2, not re-checked | From findings B |
| 23 | `help` Help and about | You > Share and help > Help and about | Version, welcome, licences | Yes | seen, fixed in rounds 1-2, not re-checked | From findings A |
| 24 | `shareapp` Share Må:rse with a phone | You > Share and help > Share Må:rse with a phone | Pass the Android app to a nearby phone | Yes | seen and fixed | Disabled until host connected. Good enough (round 3) |
| 25 | `shortcuts` Keyboard shortcuts | You > This computer > Keyboard shortcuts (Advanced) | Key list | No (PC only) | seen, fixed in rounds 1-2, not re-checked | From findings B |
| 26 | `wardriving` War driving | Tools > War driving; More list (Advanced) | Record where the radio hears the network; share | Yes | seen, fixed in rounds 1-2, not re-checked | Matrix: war driving on the map. From findings B |
| 27 | `batch` Change several repeaters | Tools; More list (Advanced) | One setting on up to 10 repeaters | Yes | seen and fixed | Good enough (round 2) |
| 28 | `mcgateway` MeshCore gateway | Radio > MeshCore gateway (Advanced) | Wi-Fi radio that reaches MeshCore for this computer | No (PC only) | seen, fixed in rounds 1-2, not re-checked | No row in Android MePage list. From findings B |
| 29 | `experimental` Tools | Tools hub > a tool; More list (Advanced) | Tabs for the tools in rows 30-40 | Yes | seen, fixed in rounds 1-2, not re-checked | Matrix: Tools. From findings B |
| 30 | Tools tab `ok` Are you OK? | Tools > Are you OK? | Check-in tool | Yes | seen 2026-12-20 | Tools tab; needs a click |
| 31 | Tools tab `journey` A message's journey | Tools > A message's journey | Route of one message | Yes | seen 2026-12-20 | Tools tab; needs a click |
| 32 | Tools tab `sight` Sight | Tools > Sight | Sight tool | Yes | seen 2026-12-20 | Tools tab; needs a click |
| 33 | Tools tab `aim` Antenna aiming | Tools > Antenna aiming | Live meter to aim an antenna | Yes | seen 2026-12-20 | Tools tab; needs a click |
| 34 | Tools tab `walk` Range walk | Tools > Range walk | Range walk with GPS | Yes | seen 2026-12-20 | Tools tab; needs a click |
| 35 | Tools tab `fox` Fox hunt | Tools > Fox hunt | Signal meter for finding a radio | Yes | seen 2026-12-20 | Tools tab; needs a click |
| 36 | Tools tab `spectrum` Spectrum | Tools > Spectrum | Spectrum view | Yes | seen 2026-12-21 | Tools tab; needs a click; with a radio, see review-pc-sensor.md |
| 37 | Tools tab `remote` Record on a radio | Tools > Record on a radio | Start a recording on a radio | Check | seen 2026-12-21 | No matrix row. Tools tab; needs a click; with a radio, see review-pc-sensor.md |
| 38 | Tools tab `recordings` Recordings | Tools > Recordings (n) | Saved recordings and player | Check | seen 2026-12-20 | Android RecordingsPage; no matrix row. Tools tab; needs a click |
| 39 | Tools tab `battery` Battery | Tools > Battery; Radio > Battery and temperature | Battery and temperature, 24 h and 7 day history | Yes | seen 2026-12-20 | Matrix: battery history. Tools tab; needs a click |
| 40 | Tools tab `neighbours` Signal per neighbour | Tools tab; Network details (Advanced) | One line per neighbour over time | Yes | seen 2026-12-20 | Matrix: needs real radio. Tools tab; needs a click |
| 41 | `diag` Ping, crawl, DHT | Tools > Ping test / Network crawl / DHT check | Loss and round trip; who hears whom; DHT check | Yes | seen and fixed | Three tools share one page. Good enough (round 2) |
| 42 | `toolshome` Tools | You > The network > Tools | Are you OK?, emergency message, troubleshooting, war driving | Yes | seen, fixed in rounds 1-2, not re-checked | From findings B |
| 43 | `emergency` Emergency message | Tools > Emergency message | Send position to #nød and favourites | Yes | seen and fixed | Good enough (round 2) |
| 44 | `traffic` Traffic and debugging | Tools > Traffic and debugging; Network (Advanced) | Every packet in and out, with the reason | Yes | seen and fixed | Matrix: level. Good enough (round 2) |
| 45 | `network` Network | You > The network > Network | Net around you: state, backbones, pages | Yes | seen and fixed | Good enough (round 2) |
| 46 | `node` Nearby | Network > Nearby; People and Repeaters rows | People and repeaters this node has heard | Yes | seen, still open | Still open: as row 3 (SIGNAL dashes, buttons, chip and checkbox); one node page not captured |
| 47 | `announces` Announces | Nearby > Announces | Who announces themselves, live | Yes | seen and fixed | Good enough (round 2) |
| 48 | `alerts` Alerts | Network > Alerts; Chats banner | Alert list | Yes | seen and fixed | Good enough (round 2) |
| 49 | `activity` Log | Network > Log / "Open the full log" | Live activity log | Yes | seen, still open | Still open: English first row, "Hørte 124 radioer" row unstyled, "værten" text, monospace times |
| 50 | `status` Status | No menu button in code; URL route only (`#tab=settings&view=status`) | Node status and numbers | Check | seen and fixed | Not reached from menus. Good enough (round 2) |
| 51 | `sensors` Sensors | You > Your equipment > Sensors | Sensors, their alarms, add a sensor | Yes | seen 2026-12-21 | Matrix: sensors (check). From findings A; real sensor, see review-pc-sensor.md |
| 52 | `map` Map | Map tab | Map of people, repeaters, sensors, coverage, war driving | Yes | seen, fixed in rounds 1-2, not re-checked | Matrix: map layers (check). From findings B |
| 53 | `pages` Explore | Explore tab | Pages search, favourites, announced now | Yes | seen, fixed in rounds 1-2, not re-checked | From findings B |
| 54 | `pagesettings` Pages settings | Explore > settings button | Pages settings | Yes | seen, fixed in rounds 1-2, not re-checked | From findings B |
| 55 | `sharepages` Your pages | You > This computer > Your pages (Advanced); Explore | Pages this computer shares | Yes | seen and fixed | Only as repeater or anchor. Good enough (round 2) |
| 56 | `connections` Internet and sharing | You > This computer > Internet and sharing (Advanced) | Internet link and MQTT on maarse-host | Yes | seen, still open | `settings` is an alias of this view. Still open: expert fields show in Enkel visning; English "host:port" placeholders |
| 57 | `remote` Another maarse-host | Connection > Another maarse-host | Address and access key of another host | Check | seen 2026-12-20 | Page via Connection; needs a click |
| 58 | `computer` Storage and web access | You > This computer > Storage and web access (Advanced) | Storage, file mailbox, web address of maarse-host | No (PC only) | seen, fixed in rounds 1-2, not re-checked | Needs host connected. From findings B |
| 59 | `service` Service and log | You > This computer > Service and log (Advanced) | Host status, live log, restart, stop | No (PC only) | seen and fixed | Needs host connected. Good enough (round 2) |
| 60 | dlg `dlg-new` New chat | Chats > New | Person, channel, group or MeshCore choice | Yes | cannot be seen (not captured: needs interaction or hardware) | Android NewChatSheet. Dialog from Chats > New |
| 61 | dlg `palette` Search and commands | Ctrl+K, search | Search chats, people and commands | Yes | cannot be seen (not captured: needs interaction or hardware) | Dialog; opened with Ctrl+K |
| 62 | popover `pop-conn` Connection | Click the connection pill | Connection state and short actions | Check | cannot be seen (not captured: needs interaction or hardware) | Android ConnectionSheet. Popover; click the connection pill |
| 63 | popover `pop-bell` Notifications | Bell icon | Recent notifications | Check | cannot be seen (not captured: needs interaction or hardware) | Popover; click the bell icon |
| 64 | dialog "Your name" | Profile > Name | Name field and Save | Check | cannot be seen (not captured: needs interaction or hardware) | editDialog. Dialog from Profile |
| 65 | dialog "Sharing in announces" | Profile > Sharing | Position precision shared in announces | Check | cannot be seen (not captured: needs interaction or hardware) | editDialog. Dialog from Profile |
| 66 | dialog "Site of a fixed node" | Profile > site of a fixed node | Site name field | Check | cannot be seen (not captured: needs interaction or hardware) | editDialog. Dialog from Profile |
| 67 | dialog "Link a device" | Profile > Devices > Link a device | Paste the address shown by the new device | Check | cannot be seen (not captured: needs interaction or hardware) | Android AddDeviceGuide. Dialog from Devices; needs a click |
| 68 | dialog device name | Profile > Devices > a device | Rename or remove a device | Check | seen 2026-12-20 | Android DeviceSheet. Dialog; needs a linked device |
| 69 | dialog "Who gets your messages?" | Chat send (MeshCore mode) | Choose the audience before sending | Check | cannot be seen (not captured: needs interaction or hardware) | Android AreaSheet is the nearest match. Dialog in MeshCore mode; needs a chat |
| 70 | dialog "Channel or group" | New chat > Channel or group | Channel guide: kind, name or invite, result | Yes | cannot be seen (not captured: needs interaction or hardware) | Matrix: channel guide. Dialog from New chat |
| 71 | dialog "Give this contact a name" | Contact > give a name | Nickname field | Check | seen 2026-12-20 | Android NicknameDialog. Dialog from a contact; needs a click |
| 72 | dialog "Show QR code" | Pages > share > QR | QR of a page link | Check | cannot be seen (not captured: needs interaction or hardware) | Android PageQrDialog. Dialog from Pages; needs a page |
| 73 | dialog "Send in a chat" | Pages > share > Send | Send a page link into a chat | Check | cannot be seen (not captured: needs interaction or hardware) | Android PageSendSheet. Dialog from Pages; needs a page |
| 74 | dialog "Get started with Pages" | Explore, first use | Introduction to Pages | Check | cannot be seen (not captured: needs interaction or hardware) | Android PagesGuide.kt. Shown on first use of Pages |
| 75 | dialog "Offline map of Denmark" | Map > offline map | Offline map download and preview | Check | cannot be seen (not captured: needs interaction or hardware) | Matrix: offline map. Dialog from Map |
| 76 | dialog "Picture over LoRa" | Chat > attach picture | Choose picture size for LoRa | Check | seen 2026-12-20 | Android PictureChoice. Dialog from chat attach; needs a picture |
| 77 | dialog image viewer | Tap a picture in chat | Full-size picture with zoom | Check | seen 2026-12-20 | Android FullImage. Dialog; needs a picture in a chat |
| 78 | dialog QR scanner | Join via invitation > scan | Live camera for an invitation QR | Check | seen 2026-12-20 | Matrix: live camera untried. Needs a camera |
| 79 | dialog "Pairing failed" | Radio > Bluetooth pairing fails | Pairing failed, Not now | Check | cannot be seen (not captured: needs interaction or hardware) | Android PairingFailedDialog. Dialog; needs a failed pairing |
| 80 | dialog own Bluetooth code | Radio > Bluetooth > own code | The radio's own code | Check | cannot be seen (not captured: needs interaction or hardware) | Android OwnCodeDialog. Dialog; needs a click |
| 81 | dialog "Update" (`update-box`) | Service update prompt | Start the host update | Check | cannot be seen (not captured: needs interaction or hardware) | Matrix: firmware update. Dialog; needs a host update |
| 82 | dialog file editor | Storage > edit a file (editDialog with path) | Text editor for one file | No (PC only) | seen 2026-12-20 | Location not traced. Dialog from Storage; needs a click |
| 83 | dialog "Games with {peer}" | Chat > games | Games with one contact | Yes | seen 2026-12-20 | Android GamePicker and GameStrip. Dialog from a chat; needs a click |
| 84 | dialog "Play with {peer}" | Chat > Play a game | Choose a game to start | Yes | seen 2026-12-20 | Android GamePicker. Dialog from a chat; needs a click |
| 85 | dialog game board | Game strip > open | Board of the game | Yes | seen 2026-12-20 | Matrix: board not opened on phone. Dialog; needs a game in a chat |
| 86 | dialog "How to play" | Game dialog > How to play | Rules text | Yes | seen 2026-12-20 | Dialog from the game dialog |
| 87 | dialog "Word lists" | From the games list (trigger not traced) | Credits for word lists | Check | seen 2026-12-20 | Dialog; trigger not traced |
| 88 | dialog "Add a sensor or pin" | Sensors > Add | Sensor catalogue and pin choice | Check | seen 2026-12-20 | Android SensorStartScreen. Dialog from Sensors > Add |
| 89 | dialog "Your own I2C sensor" | Add a sensor > custom I2C | Form for a custom I2C sensor | Check | seen 2026-12-20 | Dialog from Add a sensor |
| 90 | sensor value pop (`sn-pop`) | Sensor > a value | Number, slider, step buttons | Check | seen 2026-12-21 | Popup; needs a sensor value; threshold popover seen on real sensor, see review-pc-sensor.md |
| 91 | dialog "Send to the sensor" | Sensor > Send | Send a value to the sensor | Check | seen 2026-12-20 | Android SensorSendScreen. Dialog; needs a sensor |
| 92 | sensor sheet (`sn-dialog`) | Sensors > a sensor sub-dialog | Sensor sub-dialog (title per sensor) | Check | seen 2026-12-21 | Trigger not traced. Sub-dialog; trigger not traced; sub-dialogs seen on real sensor, see review-pc-sensor.md |
| 93 | wizard "Your name" (`name-ov`) | First start, no name yet | Required name field | Check | cannot be seen (not captured: needs interaction or hardware) | Android WelcomeAccount. First-start wizard |
| 94 | wizard "Set up a radio" (`wz-ov`) | Radio > Set up a radio | Guided setup: place, role, Wi-Fi, name | Check | cannot be seen (not captured: needs interaction or hardware) | Android SetupGuideDialog; matrix: open. Wizard; needs a radio |
| 95 | wizard "Welcome to Må:rse" (`fs-ov`) | First start | Welcome steps | Check | cannot be seen (not captured: needs interaction or hardware) | Android Welcome screens. First-start wizard |
| 96 | guide overlay (`gd-ov`) | Opened by a guide (channel, backup and others) | Step guide | Check | cannot be seen (not captured: needs interaction or hardware) | Android Guide.kt. Overlay; opened by a guide |
| 97 | overlay "Creating your account" (`acr-ov`) | Account creation | Progress overlay | Check | cannot be seen (not captured: needs interaction or hardware) | Overlay during account creation |
| 98 | alert "Are you OK?" (`ci-overlay`) | Are you OK? warning | Card with "I am OK" | Check | seen 2026-12-20 | Android AreYouOkPage. Alert card; needs a check-in |
| 99 | inline confirm (`svc-confirm`) | Service > Restart or stop | Confirm restart or stop | No (PC only) | cannot be seen (not captured: needs interaction or hardware) | Inline card, not an overlay. Inline confirm; needs a click |
| 100 | dialog war driving delete (`wdAskDelete`) | War driving > Delete | Confirm delete of trip data | Check | cannot be seen (not captured: needs interaction or hardware) | Android WarDrivingPage. Dialog; needs trip data |

## Android app (android/app/src/main/java/dk/maarse/app/ui)

| # | Page | Open via | What it shows | On both | Status | Notes |
|---|---|---|---|---|---|---|
| 1 | Chats tab (`Home`, Shell.kt) | Chats tab | Chat list with filters, banner, New | Yes | seen 2026-12-21 | pass 9 |
| 2 | Map tab (`MapScreen`, Map.kt:110) | Map tab | Map of people, repeaters, sensors, coverage | Yes | seen 2026-12-21 | pass 9 (24-map-overview) |
| 3 | Explore tab (`PagesPage`, PagesScreen.kt:130) | Explore tab | Pages search, favourites, announced now | Yes | seen 2026-12-20 | |
| 4 | You tab (`YouScreen`, YouPages.kt:231) | You tab | You front page with groups | Yes | seen 2026-12-20 |  |
| 5 | Chat search (`ChatSearchScreen`, Chats.kt:380) | Chats > search | Search chats and people; filters | Yes | seen 2026-12-20 | |
| 6 | Chat (`ChatScreen`, Chats.kt:604) | Tap a chat row | Messages and composer | Yes | seen 2026-12-21 | pass 9 |
| 7 | Contact (`ContactPage`, Chats.kt:1339) | Tap a name in a chat or Nearby | Contact card and actions | Check | seen 2026-12-20 | pass 6 |
| 8 | Safety number (`SafetyNumberPage`, Chats.kt:1434) | Contact > Safety number | Safety number to compare | Check | seen 2026-12-20 | pass 6 |
| 9 | Manage node (`ManageNodeScreen`, ManageNode.kt:68) | Contact > Manage | Status, neighbours, radio change on trial | Yes | seen 2026-12-20 | Matrix: repeater admin; pass 6 |
| 10 | MeshCore nodes (`McNodesContent`, Shell.kt:464) | Chats > MeshCore nodes | Nodes heard by the MeshCore radio | Yes | not seen | |
| 11 | New chat sheet (`NewChatSheet`, Chats.kt:498) | Chats "+" | Person, channel, group, MeshCore | Yes | seen 2026-12-21 | pass 9 |
| 12 | Add address (`AddAddressDialog`, Chats.kt:558) | New chat > add an address | Address field | Check | seen 2026-12-20 | |
| 13 | Chat options (`ChatOptionsSheet`, Chats.kt:339) | Long-press a chat row | Options for one chat | Check | seen 2026-12-20 | PC: right-click menu |
| 14 | Delete chat (`DeleteChatDialog`, Chats.kt:363) | Chat options > Delete | Confirm delete | Check | seen 2026-12-20 | pass 7 |
| 15 | Message menu (`MessageMenu`, Chats.kt:943) | Long-press a message | Reply, forward, route, journey and more | Check | seen 2026-12-20 | Matrix: reply, forward, poll |
| 16 | Message details (`MessageDetailsSheet`, Chats.kt:1204) | Message menu > Details | Delivery details of one message | Check | seen 2026-12-20 | |
| 17 | Picture choice (`PictureChoice`, Chats.kt:1261) | Attach a picture | Picture size choice | Check | not seen | |
| 18 | Full image (`FullImage`, Chats.kt:1024) | Tap a picture | Full-size picture with zoom | Check | not seen | |
| 19 | Nickname (`NicknameDialog`, Chats.kt:1224) | Contact > give a name | Nickname field | Check | seen 2026-12-20 | pass 6 |
| 20 | Channel guide (`ChannelGuide`, Guide.kt:338) | New chat > Channel or group | Three steps: kind, name or invite, result | Yes | seen 2026-12-20 | Matrix: channel guide |
| 21 | Area sheet (`AreaSheet`, AreasUi.kt:73) | Channel or MeshCore > area | Choose an area | Check | seen 2026-12-20 | pass 6 |
| 22 | Node picker (`NodePickerSheet`, TripToolsScreens.kt:104) | Tools that need a repeater | Pick a node | Check | seen 2026-12-20 | pass 6 |
| 23 | Call (`CallOverlay`, CallScreen.kt:47) | A call is started or received | Full-screen call | Yes | not seen | Matrix: calls |
| 24 | Map point card (`PointCard`, Map.kt:757) | Tap a pin on Map | Node or sensor summary | Check | seen 2026-12-21 | pass 9 |
| 25 | Welcome (`Welcome`, Me.kt:526) | First start | First-start screen | Check | seen 2026-12-20 | Matrix: first-start screens; pass 7 |
| 26 | Welcome account (`WelcomeAccount`, Me.kt:587) | First start | Name and protection of the account | Check | not seen | |
| 27 | Welcome share (`WelcomeShare`, Me.kt:621) | First start | Share the app to a phone | Check | not seen | |
| 28 | Welcome radio (`WelcomeRadio`, Me.kt:680) | First start | Radio choice | Check | not seen | |
| 29 | Connection sheet (`ConnectionSheet`, Me.kt:322) | Header status / Connect | Connection options | Check | seen 2026-12-21 | PC: rows 16 and 62; pass 7; pass 9 |
| 30 | Sensors list (`SensorsPanel`, SensorsUi.kt:259) | You > Sensors | Sensors and alarms | Yes | seen 2026-12-21 | pass 9 |
| 31 | Sensor detail (`SensorDetailScreen`, SensorsUi.kt:384) | Sensors > a sensor | One sensor: readings, chart, actions | Yes | seen 2026-12-21 | pass 7; pass 9 |
| 32 | Set up a sensor (`SensorStartScreen`, SensorsUi.kt:683) | Sensors > New | Pick a sensor kind | Yes | seen 2026-12-21 | pass 9 |
| 33 | Sensor design (`SensorDesignScreen`, SensorsUi.kt:944) | Set up a sensor > pick | Designer: rules and outputs | Yes | seen 2026-12-20 | pass 7 |
| 34 | Edit a rule (`SensorRuleScreen`, SensorsUi.kt:1554) | Sensor design > a rule | One rule | Yes | seen 2026-12-20 | pass 7 |
| 35 | Test and send (`SensorSendScreen`, SensorsUi.kt:1745) | Sensor design > Send | Test and send to the sensor | Yes | seen 2026-12-20 | pass 7 |
| 36 | Outputs and relays (`SensorOutputsScreen`, SensorsUi.kt:490) | Sensor > Outputs and relays | Outputs and relays of one sensor | Yes | seen 2026-12-21 | Matrix: outputs and relays; pass 9 |
| 37 | Owners (`SensorOwnersScreen`, SensorsUi.kt:499) | Sensor > Owners | Owners of one sensor | Yes | seen 2026-12-21 | Matrix: owners; pass 7; pass 9 |
| 38 | Alarm history (`SensorAlarmsScreen`, SensorsUi.kt:505) | Sensor > Alarm history | Alarm history of one sensor | Yes | seen 2026-12-21 | Matrix: alarm history; pass 7; pass 9 |
| 39 | Network hub (`NetworkScreen`, Network.kt:86) | You > The network > Network | Net around you: state, pages | Yes | seen 2026-12-20 |  |
| 40 | Backbone (`BackbonePage`, Network.kt) | Network > Backbone | Backbone state | Yes | seen 2026-12-20 | pass 6 |
| 41 | Backbones (`BackbonesPage`, Network.kt) | Network > Backbones | Backbone list | Yes | seen 2026-12-20 | |
| 42 | Alerts (`AlertsPage`, Network.kt) | Network > Alerts | Alert list | Yes | seen 2026-12-20 | |
| 43 | Neighbours and routes (`NeighboursPage`, Network.kt) | Network > Neighbours and routes | Neighbours and routes | Yes | seen 2026-12-20 | |
| 44 | All numbers (`AllStats`, Network.kt) | Network > All numbers | Counters | Yes | seen 2026-12-20 | Advanced; pass 8 |
| 45 | Log (`LogView`, Network.kt) | Network > Log | Live log | Yes | seen 2026-12-20 | pass 8 |
| 46 | Pages in network (`PagesPage`, PagesScreen.kt:130) | Network > Pages | Pages list (same screen as Explore) | Check | seen 2026-12-20 | Same screen as row 3 |
| 47 | Nearby (`AnnouncesPage`, AnnouncesScreen.kt:46) | Network > Nearby | Who announces, live | Yes | seen 2026-12-20 | |
| 48 | Repeaters (`RepeatersPage`, Nodes.kt:74) | You > Repeaters | Repeaters you can see and look after | Yes | seen 2026-12-20 | |
| 49 | MeshCore (`MePage.MESHCORE`, Me.kt:446) | You > MeshCore | MeshCore setup and access | Yes | seen 2026-12-21 | PC: row 4; pass 6; pass 9 |
| 50 | Profile and account (`MePage.NODE`, `ProfilePage`, YouPages.kt:438) | You > Profile and account | Name, account, devices | Yes | seen 2026-12-20 | |
| 51 | Role and regions (`MePage.RADIO`, `NodeSection`, Settings.kt:169) | You > Radio > Role and regions | Radio role and regions | Yes | seen 2026-12-21 | pass 9 |
| 52 | Notifications and sound (`MePage.APP`, `NotificationsPage`, YouPages.kt:746) | You > Notifications and sound | Alert and sound settings | Yes | seen 2026-12-20 | |
| 53 | Sound dialog (`SoundDialog`, SoundSettings.kt:72) | Notifications > a sound row | Tone choice for one kind | Check | seen 2026-12-20 | PC: row 20; pass 6 |
| 54 | Radio (`MePage.RADIOHOME`, `RadioPage`, YouPages.kt:603) | You > Radio | Radio hub: connection, battery, GPS, tones | Yes | seen 2026-12-21 | pass 9 |
| 55 | Firmware (`MePage.FIRMWARE`, `FirmwareSection`, FirmwareScreen.kt:89) | You > Radio > Firmware | Firmware status and update steps | Yes | seen 2026-12-21 | Matrix: firmware update; pass 7; pass 9 |
| 56 | New radio by cable (`MePage.FLASH`, `FlashSection`, FlashScreen.kt:44) | Radio > Firmware > by cable | Flash a new radio over USB | Yes | seen 2026-12-21 | pass 9 |
| 57 | Radio tones (`MePage.TONES`, `TonesSection`, TonesUi.kt:170) | Radio > Radio tones | The radio's own tones | Yes | seen 2026-12-21 | pass 9 |
| 58 | Phone tones (`MePage.PHONE_TONES`, `PhoneTonesPage`, TonesUi.kt:336) | Notifications > Tones | Phone ringtones | No (Android only) | seen 2026-12-20 | By design: "Choose a sound file" on PC; pass 6 |
| 59 | Bluetooth (`MePage.BLUETOOTH`, `BluetoothPage`, YouPages.kt:872) | Radio > Bluetooth | Radio code and name | Yes | seen 2026-12-21 | pass 9 |
| 60 | Own code and pairing failed (`OwnCodeDialog`, `PairingFailedDialog`, Settings.kt:339/357) | Bluetooth code card | Own code; pairing failed | Check | not seen | PC: rows 79 and 80 |
| 61 | Radio picker over Bluetooth (`BlePicker`, Settings.kt:81) | Bluetooth > pick a radio | List of radios | Check | seen 2026-12-21 | pass 9 |
| 62 | Internet and sharing (`MePage.HOST`, `HostSection`, Settings.kt:519) | You > Internet and sharing | Internet link and MQTT | Yes | seen 2026-12-21 | Shows by connection mode; pass 9 |
| 63 | Connected apps (`MePage.APPS`, `AppsPage`, AppsUi.kt:37) | You > Connected apps and services | List of connected apps | Yes | seen 2026-12-20 | pass 8 |
| 64 | Apps guide (`AppsGuide`, AppsUi.kt:78) | Connected apps, first use | Guide for apps | Check | seen 2026-12-20 | pass 8 |
| 65 | APRS (`MePage.APRS`, `GatewayPage("aprs")`, AppsUi.kt:61) | Connected apps > APRS | APRS gateway settings | Yes | seen 2026-12-20 | Matrix: connected apps; pass 8 |
| 66 | MQTT / Home Assistant (`MePage.MQTT`, `GatewayPage("mqtt")`) | Connected apps > MQTT | MQTT and Home Assistant settings | Yes | seen 2026-12-20 | pass 8 |
| 67 | Satellite link (`MePage.SATELLITE`, `GatewayPage("satellite")`) | Connected apps > Satellite | Satellite link settings | Yes | seen 2026-12-20 | pass 8 |
| 68 | ATAK (`MePage.ATAK`, `AtakSection`, Settings.kt:722) | You > ATAK | ATAK bridge | No (Android only) | seen 2026-12-20 | Android only by decision; pass 8 |
| 69 | Server on this phone (`MePage.SERVER`, `ServerPanel`, Settings.kt:796) | You > Server on this phone | Host running on the phone | No (Android only) | not seen | PC is the host itself |
| 70 | Following this phone (`MePage.FOLLOWERS`, `FollowersSection`, Account.kt:475) | You > Following this phone | Phone that follows this phone | No (Android only) | not seen | |
| 71 | Administrators (`MePage.ADMINS`, `AdminSection`, Settings.kt:370) | You > Administrators | Admin list of the node | Yes | seen 2026-12-21 | Matrix: Administrators; pass 9 |
| 72 | Android Auto (`MePage.CAR`, `CarPage`, YouPages.kt:840) | You > Android Auto | Car settings | No (Android only) | seen 2026-12-20 | pass 7: phone page only, not seen on a head unit |
| 73 | Backup and restore (`MePage.BACKUP`, `BackupHubPage`, Account.kt:421) | You > Backup and restore | Backup hub | Yes | not seen | |
| 74 | Backup dialogs (`Dialogs`, `FullGuide`, Account.kt:546/838) | Backup > Create | Backup code guide and confirms | Check | not seen | |
| 75 | Link this device (`AddDeviceGuide`, Account.kt:441) | Profile > Devices > Link | Step guide to link a device | Check | not seen | PC: row 67 |
| 76 | Device sheet (`DeviceSheet`, Account.kt:397) | Profile > Devices > a device | Rename or remove a device | Check | not seen | PC: row 68 |
| 77 | Contact card (`ContactCardSheet`, YouPages.kt:403; `ContactCardDialog`, Account.kt:110) | You > My QR code | Contact link and QR | Check | seen 2026-12-20 | PC: row 10 |
| 78 | Help and about (`MePage.HELP`, `HelpPage`, YouPages.kt:825) | You > Help and about | Help text and links | Yes | seen 2026-12-20 | |
| 79 | Licences (`MePage.LICENCES`, `LicencesPage`, YouPages.kt:852) | Help > Licences | Licence texts | Yes | seen 2026-12-20 | |
| 80 | Appearance and language (`MePage.APPEARANCE`, `AppearancePage`, YouPages.kt:804) | You > Appearance and language | Theme, language, text size | Yes | seen 2026-12-21 | pass 9 |
| 81 | Share Må:rse (`MePage.SHARE_APP`, `ShareAppPage`, ShareAppPage.kt:33) | You > Share and help > Share Må:rse | Share the app to a nearby phone | Yes | seen 2026-12-20 | |
| 82 | Your Pages (`MePage.SHARE_PAGES`, `SharePagesPage`, SharePages.kt:49) | You > Your Pages | Pages this phone shares | Yes | seen 2026-12-20 | |
| 83 | Pages settings (`MePage.PAGES_SETTINGS`, `PagesSettingsPage`, PagesScreen.kt:590) | Explore > settings | Pages settings | Yes | seen 2026-12-20 | |
| 84 | Offline map (`MePage.OFFLINE_MAP`, `OfflineMapPage`, OfflineMapUi.kt:35) | You > Offline map | Offline map download and file | Yes | seen 2026-12-20 | Matrix: offline map; pass 7 |
| 85 | Page QR (`PageQrDialog`, PagesScreen.kt:320) | Explore > page > QR | QR of a page link | Check | seen 2026-12-20 | PC: row 72; pass 6 |
| 86 | Page send (`PageSendSheet`, PagesScreen.kt:341) | Explore > page > Send | Send a page link into a chat | Check | seen 2026-12-20 | PC: row 73; pass 7 |
| 87 | Pages guide (`PagesGuide.kt`) | Explore, first use | Introduction to Pages | Check | seen 2026-12-20 | PC: row 74 |
| 88 | Tools hub (`MePage.EXPERIMENTAL`, `ToolsPage`, ToolsPage.kt:57) | You > Tools | Tools list | Yes | seen 2026-12-20 | |
| 89 | Troubleshooting (`MePage.TROUBLE`, `ToolsPage`) | Tools > Troubleshooting | Troubleshooting tools | Yes | seen 2026-12-20 | pass 6 |
| 90 | Emergency message (`MePage.X_EMERGENCY`, `EmergencyPage`, ToolsPage.kt:188) | Tools > Emergency message | Send position to #nød and favourites | Yes | seen 2026-12-20 | |
| 91 | Are you OK? (`MePage.X_OK`, `AreYouOkPage`, TripToolsScreens.kt:218) | Tools > Are you OK? | Check-in tool | Yes | seen 2026-12-20 | |
| 92 | Check-in dialog (`CheckInDialog`, TripToolsScreens.kt:315) | Are you OK? > check in | Check-in confirm | Check | not seen | PC: row 98 |
| 93 | Are you OK guide (`OkGuide`, TripGuides.kt:93) | Are you OK?, first use | Guide | Check | seen 2026-12-20 | pass 6 |
| 94 | A message's journey (`MePage.X_JOURNEY`, `JourneyPage`, TripToolsScreens.kt:398) | Tools > A message's journey | Route of one message | Yes | seen 2026-12-20 | |
| 95 | Ping test (`MePage.X_PING`, `PingPage`, PingScreen.kt:58) | Tools > Ping test | Loss and round trip | Yes | seen 2026-12-20 | |
| 96 | Network crawl (`MePage.X_CRAWL`, `CrawlPage`, CrawlScreen.kt:36) | Tools > Network crawl | Who hears whom | Yes | seen 2026-12-20 | pass 8 |
| 97 | DHT check (`MePage.X_DHT`, `DhtPage`, DhtScreen.kt:22) | Tools > DHT check | DHT check | Yes | seen 2026-12-20 | pass 8 |
| 98 | Sight (`MePage.X_SIGHT`, `SightPage`, SightScreens.kt:363) | Tools > Sight | Sight tool | Yes | seen 2026-12-20 | |
| 99 | Antenna aiming (`MePage.X_AIM`, `AimPage`, SignalToolsScreens.kt:235) | Tools > Antenna aiming | Live meter | Yes | seen 2026-12-20 | pass 8 |
| 100 | Range walk (`MePage.X_WALK`, `RangeWalkPage`, SignalToolsScreens.kt:311) | Tools > Range walk | Range walk | Yes | seen 2026-12-20 | |
| 101 | Fox hunt (`MePage.X_FOX`, `FoxHuntPage`, SignalToolsScreens.kt:262) | Tools > Fox hunt | Signal meter | Yes | seen 2026-12-20 | |
| 102 | Spectrum (`MePage.X_SPECTRUM`, `SpectrumPage`, ExperimentalRadio.kt:252) | Tools > Spectrum | Spectrum view | Yes | seen 2026-12-20 | pass 8 |
| 103 | Recordings (`MePage.X_RECORDINGS`, `RecordingsPage`, Recordings.kt:144) | Tools > Recordings | Saved recordings and player | Check | seen 2026-12-20 | PC: row 38; pass 8 |
| 104 | GPS (`MePage.X_GPS`, `GpsPage`, ExperimentalRadio.kt:72) | Tools > GPS | GPS of the radio | Check | seen 2026-12-21 | PC: GPS row goes to Radios; pass 9 |
| 105 | Battery and temperature (`MePage.X_POWER`, `PowerPage`, Experimental.kt:118) | Tools > Battery | Battery and temperature, history | Yes | seen 2026-12-21 | pass 9 |
| 106 | Signal per neighbour (`MePage.X_NEIGHBOURS`, `NeighbourSignalPage`, Experimental.kt:223) | Tools > Signal per neighbour | One line per neighbour | Yes | seen 2026-12-20 | |
| 107 | Traffic and debugging (`MePage.TRAFFIC`, `TrafficPage`, TrafficScreen.kt:113) | Tools > Traffic and debugging | Every packet and its reason | Yes | seen 2026-12-20 | pass 8 |
| 108 | War driving (`MePage.WARDRIVING`, `WarDrivingPage`, WarDrivingPage.kt:101) | Tools > War driving | Recording and map | Yes | seen 2026-12-20 | |
| 109 | Found on this trip (`MePage.WAR_FOUND`, `WarFoundPage`, WarFoundPage.kt:88) | War driving > Found on this trip | Found items on a trip | Yes | seen 2026-12-20 | Matrix: found-on-trip; pass 6 |
| 110 | War driving first trip (`WarFirstTripGuide`, TripGuides.kt:214) | War driving, first use | Guide | Check | seen 2026-12-20 | pass 6 |
| 111 | Change several repeaters (`MePage.BATCH`, `RepeaterBatchPage`, RepeaterBatch.kt:33) | Tools > Change several repeaters | One setting on up to 10 repeaters | Yes | seen 2026-12-20 | pass 8 |
| 112 | Set up a radio guide (`SetupGuideDialog`, SetupGuide.kt:247) | Radio > Set up a radio | Guided setup: place, role, Wi-Fi, name | Check | seen 2026-12-20 | PC: row 94 |
| 113 | Games: play a game (`GamePicker`, GamesUi.kt:353) | Chat > Play a game; game shortcut in message field | Choose a game to start | Yes | seen 2026-12-20 | Matrix: all five games; pass 7 |
| 114 | Game board (`GameDialog`, GamesUi.kt:1401) | Tap a game in the chat | Board of the game | Yes | seen 2026-12-21 | Matrix: board not opened on phone; pass 9 |
| 115 | New group (`NewGroupDialog`, PrivateGroupsUi.kt:39) | Chats > New > New group | Name and create a group | Yes | seen 2026-12-20 | pass 6: Seen as channel guide step 3; NewGroupDialog is never called |
| 116 | Join via invitation (`JoinInvitationDialog`, PrivateGroupsUi.kt:63) | New chat > Join | Paste an invitation link | Yes | seen 2026-12-20 | pass 7: seen through the channel guide (dialog deleted in pass 6) |
| 117 | Invite (`InviteDialog`, PrivateGroupsUi.kt:96) | Group > Invite | Invite link and QR | Yes | not seen | pass 6: invite part seen in Members (row 118); InviteDialog only for key-based private groups |
| 118 | Members (`MembersDialog`, PrivateGroupsUi.kt:159) | Chat header > Members | Members, ask, let in, remove, leave | Yes | seen 2026-12-21 | pass 6: Invite QR and link seen inside this dialog; pass 9 |

## Not listed (for the reviewer)

- Context menus (PC right-click) and generic sheets/dialogs in `Design.kt` (`Sheet`, `EditSheet`, `ConfirmDialog`) are components, not pages; they are checked where they appear.
- `maarse-client/server.html` and `maarse-client/flash.html` are separate pages (server page; flash page with its erase dialog) and are not in this inventory.
- Trigger paths marked "not traced" must be found on the running app before the row is marked seen.

## Round 11-13 (2026-12-20, evening)

Seen on the dev phone (simple view) and on the installed PC app after fixes. Opus passes 2 and 3 are in `review-android-2026-12-20.md`.

| Page | Status | What changed |
|---|---|---|
| Android Network | set og rettet | No "Your radio" section without a radio; "Må:rse-server" instead of host name |
| Android Profile | set og rettet | Name column wider, two lines, whole name visible |
| Android Explore | set og rettet | "Må:rse-server" instead of raw host name |
| Android Tools / Emergency | set og rettet | "Sends to the emergency channel" instead of a bare tag |
| Android Are you OK? | set og rettet | Start visible without scrolling; "?" avatar for unnamed contacts |
| Android and PC Connection test | set og rettet | Plain wording ("Who to test with", "How many test messages"); seen on the phone, PC panel sits under Details and was not opened |
| Android Map | set og rettet | Max 2-4 pin labels, no overlaps, chips fit ("Sider" no longer cut off) |
| PC Map | set og rettet | Chips no longer wrap, labels prioritised; seen after install |
| Android Notifications, Appearance, Help | set og i orden | Plain Danish, no jargon |
| Android A message's journey | set og i orden | One choice ("Hvem?") |
| Lists of radios (both) | set og rettet | Simple view shows 6 rows with "Show all N" |

Still open: unnamed contacts ("Uden navn · xxxx", needs a decision), ~80 Android screens not seen, Android Auto in a real car, PC single-node page.

## Round 14 (2026-12-21): Tilewords on the owner's S26 (0.9.50)

The owner tried 0.9.50 on a Samsung S26 (three-button navigation, forced edge-to-edge) and reported three faults in the Tilewords game. All three were reproduced or explained on the JVM before they were fixed (`BoardGestureTest`, `GameFrameTest`, `WindowOverlapTest`).

| Fault | Cause | Fix |
|---|---|---|
| Pinch does not zoom | `ZoomBox` gave up as soon as ANY change of the event was consumed. A second finger landing on a square (`clickable` consumes the DOWN) therefore ended the gesture before the pinch began. | Give up only when a child consumed a finger's MOVEMENT (a lifted tile). |
| The whole page scrolls | The same early exit: with the viewport out of the gesture, the first finger was left to the scrolling parent (reproduced: a vertical pinch scrolled the body by 64 px). The old layout also put the board, the "Give up" row and the notes inside the scrolling body. | The gesture fix, `Modifier.holdDrags()` for the other boards, and the Wordfeud layout (`GameScaffold`): the board no longer lives in a scrolling body at all unless the window is too small. |
| Buttons half under the navigation bar | A dialog window can report no or too small insets. `decorFitsSystemWindows = false` (0.9.50) was not enough on the S26. | `AppWindow` measures the window against the activity's insets (`WindowOverlap`) and `safeInsets` uses the larger value; the dialog window is also set to full size. Only measured on the JVM (arithmetic and injected insets), not yet on an S26. |

Lessons:

- A gesture handler must not read "something in this event was consumed" as "this gesture is taken". A tap target consumes a DOWN. Look at movement only.
- A test for a scrolling parent needs a real parent that scrolls, real pointer input (swipe, pinch) and a negative control that fails without the fix. A stand-in column of buttons proved nothing about gestures.
- Insets reported by a dialog window are not the truth. Measure the window's geometry against the activity.
- A game screen is not a form. Give the board the free height and pin the controls; scrolling is the last resort, not the layout.
- Look for the same class of fault in every viewport inside a scroller: the picture viewer (pan limits added), maps (the page must not scroll under a map view in a trip or walk-test page), the sensor chart (a horizontal scrub no longer scrolls the page), chess, four in a row and backgammon.
