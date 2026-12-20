# Design review log: page inventory

Purpose: every page and dialog a user can reach in the PC web client (`maarse-client/index.html`) and the Android app (`android/app/src/main/java/dk/maarse/app/ui`), with how to open it, for the design review. Parity source: [parity-matrix.md](parity-matrix.md).
Status legend: `not seen` · `seen and OK` · `seen and fixed` · `cannot be seen (reason)`. "On both": **Yes** = parity-matrix.md shows both sides; **Check** = only one side found in the code, or no matrix row; **No (PC only)** / **No (Android only)** = by nature or decision.

## PC web client (maarse-client/index.html)

| # | Page | Open via | What it shows | On both | Status | Notes |
|---|---|---|---|---|---|---|
| 1 | `chat` Chats | Chats tab, click a conversation | Messages and composer for a person or channel | Yes | not seen | Header holds members, safety number, invite |
| 2 | `meshcore` MeshCore chat | Chats list, MeshCore row; "Join a MeshCore channel" | MeshCore conversation | Yes | not seen | |
| 3 | `mcnodes` MeshCore nodes | Nearby > Log in on a node (setView) | MeshCore nodes heard by the MeshCore radio | Yes | not seen | Matrix: MeshCore chats and nodes |
| 4 | `meshcore-setup` MeshCore setup | You > Profile and account > MeshCore | Backbone address, access, identity | Yes | not seen | Shows "needs an account" card first |
| 5 | `verify` Safety number | Chat header menu > Safety number; Nearby > Compare numbers | Safety number to compare with a contact | Check | not seen | No matrix row |
| 6 | `invite` Invitation | Group page > Share invitation; chat menu > Invite | Invite link and QR for a private group or channel | Yes | not seen | Matrix: invite link and QR |
| 7 | `group` Group members | Chat header > Members | Members, ask to join, let in, remove, leave | Yes | not seen | Matrix: private group page |
| 8 | `newprivate` New private group | Not traced (setView at index.html ~13611) | Name field and Create button | Check | not seen | Android NewGroupDialog |
| 9 | `joininvite` Join via invitation | Not traced (setView at index.html ~13622) | Paste box for a maarse:group or maarse:channel link | Check | not seen | Android JoinInvitationDialog |
| 10 | `myqr` My QR code | You > profile card QR button; Profile > My contact card | Contact link and QR code | Yes | not seen | |
| 11 | `profile` Profile and account | You > top card "Profile and account" | Name, position, account, devices, link a phone | Yes | not seen | Many rows; longest text risk |
| 12 | `backup` Backup and recovery | You > Profile and account > Backup and recovery | Recovery phrase and encrypted backup | Yes | not seen | |
| 13 | `overview` You | You tab (front page) | Groups: Your equipment, The network, Account and app, Share and help, View | Yes | not seen | Simple view front page |
| 14 | `radiohome` Radio | You > Your equipment > Radio | Radio hub: connection, battery, GPS, Bluetooth, tones, firmware | Yes | not seen | |
| 15 | `radio` Radios | Radio > "Advanced: set every option yourself"; More list | Role, regions, battery, GPS settings | Yes | not seen | Advanced only |
| 16 | `connect` Connection | Connection pill > "How this computer connects"; Radio > Connection | USB, Bluetooth and Wi-Fi connection options | Check | not seen | Android ConnectionSheet; no matrix row |
| 17 | `bluetooth` Bluetooth | Radio > Bluetooth | Code and name of the radio | Yes | not seen | |
| 18 | `firmware` Firmware | Radio > Firmware (Advanced) | Firmware status, update, flash by cable | Yes | not seen | Matrix: firmware update; new radio by cable |
| 19 | `tones` Radio tones | Radio > Radio tones; Notifications > Radio tones | Tones the radio's own beeper plays | Yes | not seen | Matrix: tones designer |
| 20 | `soundkind` Sound per kind | Notifications and sounds > a sound row | Tone choice for one kind of alert | Check | not seen | Android SoundDialog |
| 21 | `notifs` Notifications and sounds | You > Account and app > Notifications and sounds | Alert and sound settings | Yes | not seen | |
| 22 | `appearance` Appearance and language | You > Account and app > Appearance and language | Theme, language, Simple or Advanced | Yes | not seen | |
| 23 | `help` Help and about | You > Share and help > Help and about | Version, welcome, licences | Yes | not seen | |
| 24 | `shareapp` Share Må:rse with a phone | You > Share and help > Share Må:rse with a phone | Pass the Android app to a nearby phone | Yes | not seen | Disabled until host connected |
| 25 | `shortcuts` Keyboard shortcuts | You > This computer > Keyboard shortcuts (Advanced) | Key list | No (PC only) | not seen | |
| 26 | `wardriving` War driving | Tools > War driving; More list (Advanced) | Record where the radio hears the network; share | Yes | not seen | Matrix: war driving on the map |
| 27 | `batch` Change several repeaters | Tools; More list (Advanced) | One setting on up to 10 repeaters | Yes | not seen | |
| 28 | `mcgateway` MeshCore gateway | Radio > MeshCore gateway (Advanced) | Wi-Fi radio that reaches MeshCore for this computer | No (PC only) | not seen | No row in Android MePage list |
| 29 | `experimental` Tools | Tools hub > a tool; More list (Advanced) | Tabs for the tools in rows 30-40 | Yes | not seen | Matrix: Tools |
| 30 | Tools tab `ok` Are you OK? | Tools > Are you OK? | Check-in tool | Yes | not seen | |
| 31 | Tools tab `journey` A message's journey | Tools > A message's journey | Route of one message | Yes | not seen | |
| 32 | Tools tab `sight` Sight | Tools > Sight | Sight tool | Yes | not seen | |
| 33 | Tools tab `aim` Antenna aiming | Tools > Antenna aiming | Live meter to aim an antenna | Yes | not seen | |
| 34 | Tools tab `walk` Range walk | Tools > Range walk | Range walk with GPS | Yes | not seen | |
| 35 | Tools tab `fox` Fox hunt | Tools > Fox hunt | Signal meter for finding a radio | Yes | not seen | |
| 36 | Tools tab `spectrum` Spectrum | Tools > Spectrum | Spectrum view | Yes | not seen | |
| 37 | Tools tab `remote` Record on a radio | Tools > Record on a radio | Start a recording on a radio | Check | not seen | No matrix row |
| 38 | Tools tab `recordings` Recordings | Tools > Recordings (n) | Saved recordings and player | Check | not seen | Android RecordingsPage; no matrix row |
| 39 | Tools tab `battery` Battery | Tools > Battery; Radio > Battery and temperature | Battery and temperature, 24 h and 7 day history | Yes | not seen | Matrix: battery history |
| 40 | Tools tab `neighbours` Signal per neighbour | Tools tab; Network details (Advanced) | One line per neighbour over time | Yes | not seen | Matrix: needs real radio |
| 41 | `diag` Ping, crawl, DHT | Tools > Ping test / Network crawl / DHT check | Loss and round trip; who hears whom; DHT check | Yes | not seen | Three tools share one page |
| 42 | `toolshome` Tools | You > The network > Tools | Are you OK?, emergency message, troubleshooting, war driving | Yes | not seen | |
| 43 | `emergency` Emergency message | Tools > Emergency message | Send position to #nød and favourites | Yes | not seen | |
| 44 | `traffic` Traffic and debugging | Tools > Traffic and debugging; Network (Advanced) | Every packet in and out, with the reason | Yes | not seen | Matrix: level |
| 45 | `network` Network | You > The network > Network | Net around you: state, backbones, pages | Yes | not seen | |
| 46 | `node` Nearby | Network > Nearby; People and Repeaters rows | People and repeaters this node has heard | Yes | not seen | |
| 47 | `announces` Announces | Nearby > Announces | Who announces themselves, live | Yes | not seen | |
| 48 | `alerts` Alerts | Network > Alerts; Chats banner | Alert list | Yes | not seen | |
| 49 | `activity` Log | Network > Log / "Open the full log" | Live activity log | Yes | not seen | |
| 50 | `status` Status | No menu button in code; URL route only (`#tab=settings&view=status`) | Node status and numbers | Check | not seen | Not reached from menus |
| 51 | `sensors` Sensors | You > Your equipment > Sensors | Sensors, their alarms, add a sensor | Yes | not seen | Matrix: sensors (check) |
| 52 | `map` Map | Map tab | Map of people, repeaters, sensors, coverage, war driving | Yes | not seen | Matrix: map layers (check) |
| 53 | `pages` Explore | Explore tab | Pages search, favourites, announced now | Yes | not seen | |
| 54 | `pagesettings` Pages settings | Explore > settings button | Pages settings | Yes | not seen | |
| 55 | `sharepages` Your pages | You > This computer > Your pages (Advanced); Explore | Pages this computer shares | Yes | not seen | Only as repeater or anchor |
| 56 | `connections` Internet and sharing | You > This computer > Internet and sharing (Advanced) | Internet link and MQTT on maarse-host | Yes | not seen | `settings` is an alias of this view |
| 57 | `remote` Another maarse-host | Connection > Another maarse-host | Address and access key of another host | Check | not seen | |
| 58 | `computer` Storage and web access | You > This computer > Storage and web access (Advanced) | Storage, file mailbox, web address of maarse-host | No (PC only) | not seen | Needs host connected |
| 59 | `service` Service and log | You > This computer > Service and log (Advanced) | Host status, live log, restart, stop | No (PC only) | not seen | Needs host connected |
| 60 | dlg `dlg-new` New chat | Chats > New | Person, channel, group or MeshCore choice | Yes | not seen | Android NewChatSheet |
| 61 | dlg `palette` Search and commands | Ctrl+K, search | Search chats, people and commands | Yes | not seen | |
| 62 | popover `pop-conn` Connection | Click the connection pill | Connection state and short actions | Check | not seen | Android ConnectionSheet |
| 63 | popover `pop-bell` Notifications | Bell icon | Recent notifications | Check | not seen | |
| 64 | dialog "Your name" | Profile > Name | Name field and Save | Check | not seen | editDialog |
| 65 | dialog "Sharing in announces" | Profile > Sharing | Position precision shared in announces | Check | not seen | editDialog |
| 66 | dialog "Site of a fixed node" | Profile > site of a fixed node | Site name field | Check | not seen | editDialog |
| 67 | dialog "Link a device" | Profile > Devices > Link a device | Paste the address shown by the new device | Check | not seen | Android AddDeviceGuide |
| 68 | dialog device name | Profile > Devices > a device | Rename or remove a device | Check | not seen | Android DeviceSheet |
| 69 | dialog "Who gets your messages?" | Chat send (MeshCore mode) | Choose the audience before sending | Check | not seen | Android AreaSheet is the nearest match |
| 70 | dialog "Channel or group" | New chat > Channel or group | Channel guide: kind, name or invite, result | Yes | not seen | Matrix: channel guide |
| 71 | dialog "Give this contact a name" | Contact > give a name | Nickname field | Check | not seen | Android NicknameDialog |
| 72 | dialog "Show QR code" | Pages > share > QR | QR of a page link | Check | not seen | Android PageQrDialog |
| 73 | dialog "Send in a chat" | Pages > share > Send | Send a page link into a chat | Check | not seen | Android PageSendSheet |
| 74 | dialog "Get started with Pages" | Explore, first use | Introduction to Pages | Check | not seen | Android PagesGuide.kt |
| 75 | dialog "Offline map of Denmark" | Map > offline map | Offline map download and preview | Check | not seen | Matrix: offline map |
| 76 | dialog "Picture over LoRa" | Chat > attach picture | Choose picture size for LoRa | Check | not seen | Android PictureChoice |
| 77 | dialog image viewer | Tap a picture in chat | Full-size picture with zoom | Check | not seen | Android FullImage |
| 78 | dialog QR scanner | Join via invitation > scan | Live camera for an invitation QR | Check | not seen | Matrix: live camera untried |
| 79 | dialog "Pairing failed" | Radio > Bluetooth pairing fails | Pairing failed, Not now | Check | not seen | Android PairingFailedDialog |
| 80 | dialog own Bluetooth code | Radio > Bluetooth > own code | The radio's own code | Check | not seen | Android OwnCodeDialog |
| 81 | dialog "Update" (`update-box`) | Service update prompt | Start the host update | Check | not seen | Matrix: firmware update |
| 82 | dialog file editor | Storage > edit a file (editDialog with path) | Text editor for one file | No (PC only) | not seen | Location not traced |
| 83 | dialog "Games with {peer}" | Chat > games | Games with one contact | Yes | not seen | Android GamePicker and GameStrip |
| 84 | dialog "Play with {peer}" | Chat > Play a game | Choose a game to start | Yes | not seen | Android GamePicker |
| 85 | dialog game board | Game strip > open | Board of the game | Yes | not seen | Matrix: board not opened on phone |
| 86 | dialog "How to play" | Game dialog > How to play | Rules text | Yes | not seen | |
| 87 | dialog "Word lists" | From the games list (trigger not traced) | Credits for word lists | Check | not seen | |
| 88 | dialog "Add a sensor or pin" | Sensors > Add | Sensor catalogue and pin choice | Check | not seen | Android SensorStartScreen |
| 89 | dialog "Your own I2C sensor" | Add a sensor > custom I2C | Form for a custom I2C sensor | Check | not seen | |
| 90 | sensor value pop (`sn-pop`) | Sensor > a value | Number, slider, step buttons | Check | not seen | |
| 91 | dialog "Send to the sensor" | Sensor > Send | Send a value to the sensor | Check | not seen | Android SensorSendScreen |
| 92 | sensor sheet (`sn-dialog`) | Sensors > a sensor sub-dialog | Sensor sub-dialog (title per sensor) | Check | not seen | Trigger not traced |
| 93 | wizard "Your name" (`name-ov`) | First start, no name yet | Required name field | Check | not seen | Android WelcomeAccount |
| 94 | wizard "Set up a radio" (`wz-ov`) | Radio > Set up a radio | Guided setup: place, role, Wi-Fi, name | Check | not seen | Android SetupGuideDialog; matrix: open |
| 95 | wizard "Welcome to Må:rse" (`fs-ov`) | First start | Welcome steps | Check | not seen | Android Welcome screens |
| 96 | guide overlay (`gd-ov`) | Opened by a guide (channel, backup and others) | Step guide | Check | not seen | Android Guide.kt |
| 97 | overlay "Creating your account" (`acr-ov`) | Account creation | Progress overlay | Check | not seen | |
| 98 | alert "Are you OK?" (`ci-overlay`) | Are you OK? warning | Card with "I am OK" | Check | not seen | Android AreYouOkPage |
| 99 | inline confirm (`svc-confirm`) | Service > Restart or stop | Confirm restart or stop | No (PC only) | not seen | Inline card, not an overlay |
| 100 | dialog war driving delete (`wdAskDelete`) | War driving > Delete | Confirm delete of trip data | Check | not seen | Android WarDrivingPage |

## Android app (android/app/src/main/java/dk/maarse/app/ui)

| # | Page | Open via | What it shows | On both | Status | Notes |
|---|---|---|---|---|---|---|
| 1 | Chats tab (`Home`, Shell.kt) | Chats tab | Chat list with filters, banner, New | Yes | not seen | |
| 2 | Map tab (`MapScreen`, Map.kt:110) | Map tab | Map of people, repeaters, sensors, coverage | Yes | not seen | |
| 3 | Explore tab (`PagesPage`, PagesScreen.kt:130) | Explore tab | Pages search, favourites, announced now | Yes | not seen | |
| 4 | You tab (`YouScreen`, YouPages.kt:231) | You tab | You front page with groups | Yes | not seen | |
| 5 | Chat search (`ChatSearchScreen`, Chats.kt:380) | Chats > search | Search chats and people; filters | Yes | not seen | |
| 6 | Chat (`ChatScreen`, Chats.kt:604) | Tap a chat row | Messages and composer | Yes | not seen | |
| 7 | Contact (`ContactPage`, Chats.kt:1339) | Tap a name in a chat or Nearby | Contact card and actions | Check | not seen | |
| 8 | Safety number (`SafetyNumberPage`, Chats.kt:1434) | Contact > Safety number | Safety number to compare | Check | not seen | |
| 9 | Manage node (`ManageNodeScreen`, ManageNode.kt:68) | Contact > Manage | Status, neighbours, radio change on trial | Yes | not seen | Matrix: repeater admin |
| 10 | MeshCore nodes (`McNodesContent`, Shell.kt:464) | Chats > MeshCore nodes | Nodes heard by the MeshCore radio | Yes | not seen | |
| 11 | New chat sheet (`NewChatSheet`, Chats.kt:498) | Chats "+" | Person, channel, group, MeshCore | Yes | not seen | |
| 12 | Add address (`AddAddressDialog`, Chats.kt:558) | New chat > add an address | Address field | Check | not seen | |
| 13 | Chat options (`ChatOptionsSheet`, Chats.kt:339) | Long-press a chat row | Options for one chat | Check | not seen | PC: right-click menu |
| 14 | Delete chat (`DeleteChatDialog`, Chats.kt:363) | Chat options > Delete | Confirm delete | Check | not seen | |
| 15 | Message menu (`MessageMenu`, Chats.kt:943) | Long-press a message | Reply, forward, route, journey and more | Check | not seen | Matrix: reply, forward, poll |
| 16 | Message details (`MessageDetailsSheet`, Chats.kt:1204) | Message menu > Details | Delivery details of one message | Check | not seen | |
| 17 | Picture choice (`PictureChoice`, Chats.kt:1261) | Attach a picture | Picture size choice | Check | not seen | |
| 18 | Full image (`FullImage`, Chats.kt:1024) | Tap a picture | Full-size picture with zoom | Check | not seen | |
| 19 | Nickname (`NicknameDialog`, Chats.kt:1224) | Contact > give a name | Nickname field | Check | not seen | |
| 20 | Channel guide (`ChannelGuide`, Guide.kt:338) | New chat > Channel or group | Three steps: kind, name or invite, result | Yes | not seen | Matrix: channel guide |
| 21 | Area sheet (`AreaSheet`, AreasUi.kt:73) | Channel or MeshCore > area | Choose an area | Check | not seen | |
| 22 | Node picker (`NodePickerSheet`, TripToolsScreens.kt:104) | Tools that need a repeater | Pick a node | Check | not seen | |
| 23 | Call (`CallOverlay`, CallScreen.kt:47) | A call is started or received | Full-screen call | Yes | not seen | Matrix: calls |
| 24 | Map point card (`PointCard`, Map.kt:757) | Tap a pin on Map | Node or sensor summary | Check | not seen | |
| 25 | Welcome (`Welcome`, Me.kt:526) | First start | First-start screen | Check | not seen | Matrix: first-start screens |
| 26 | Welcome account (`WelcomeAccount`, Me.kt:587) | First start | Name and protection of the account | Check | not seen | |
| 27 | Welcome share (`WelcomeShare`, Me.kt:621) | First start | Share the app to a phone | Check | not seen | |
| 28 | Welcome radio (`WelcomeRadio`, Me.kt:680) | First start | Radio choice | Check | not seen | |
| 29 | Connection sheet (`ConnectionSheet`, Me.kt:322) | Header status / Connect | Connection options | Check | not seen | PC: rows 16 and 62 |
| 30 | Sensors list (`SensorsPanel`, SensorsUi.kt:259) | You > Sensors | Sensors and alarms | Yes | not seen | |
| 31 | Sensor detail (`SensorDetailScreen`, SensorsUi.kt:384) | Sensors > a sensor | One sensor: readings, chart, actions | Yes | not seen | |
| 32 | Set up a sensor (`SensorStartScreen`, SensorsUi.kt:683) | Sensors > New | Pick a sensor kind | Yes | not seen | |
| 33 | Sensor design (`SensorDesignScreen`, SensorsUi.kt:944) | Set up a sensor > pick | Designer: rules and outputs | Yes | not seen | |
| 34 | Edit a rule (`SensorRuleScreen`, SensorsUi.kt:1554) | Sensor design > a rule | One rule | Yes | not seen | |
| 35 | Test and send (`SensorSendScreen`, SensorsUi.kt:1745) | Sensor design > Send | Test and send to the sensor | Yes | not seen | |
| 36 | Outputs and relays (`SensorOutputsScreen`, SensorsUi.kt:490) | Sensor > Outputs and relays | Outputs and relays of one sensor | Yes | not seen | Matrix: outputs and relays |
| 37 | Owners (`SensorOwnersScreen`, SensorsUi.kt:499) | Sensor > Owners | Owners of one sensor | Yes | not seen | Matrix: owners |
| 38 | Alarm history (`SensorAlarmsScreen`, SensorsUi.kt:505) | Sensor > Alarm history | Alarm history of one sensor | Yes | not seen | Matrix: alarm history |
| 39 | Network hub (`NetworkScreen`, Network.kt:86) | You > The network > Network | Net around you: state, pages | Yes | not seen | |
| 40 | Backbone (`BackbonePage`, Network.kt) | Network > Backbone | Backbone state | Yes | not seen | |
| 41 | Backbones (`BackbonesPage`, Network.kt) | Network > Backbones | Backbone list | Yes | not seen | |
| 42 | Alerts (`AlertsPage`, Network.kt) | Network > Alerts | Alert list | Yes | not seen | |
| 43 | Neighbours and routes (`NeighboursPage`, Network.kt) | Network > Neighbours and routes | Neighbours and routes | Yes | not seen | |
| 44 | All numbers (`AllStats`, Network.kt) | Network > All numbers | Counters | Yes | not seen | Advanced |
| 45 | Log (`LogView`, Network.kt) | Network > Log | Live log | Yes | not seen | |
| 46 | Pages in network (`PagesPage`, PagesScreen.kt:130) | Network > Pages | Pages list (same screen as Explore) | Check | not seen | Same code as row 3 |
| 47 | Nearby (`AnnouncesPage`, AnnouncesScreen.kt:46) | Network > Nearby | Who announces, live | Yes | not seen | |
| 48 | Repeaters (`RepeatersPage`, Nodes.kt:74) | You > Repeaters | Repeaters you can see and look after | Yes | not seen | |
| 49 | MeshCore (`MePage.MESHCORE`, Me.kt:446) | You > MeshCore | MeshCore setup and access | Yes | not seen | PC: row 4 |
| 50 | Profile and account (`MePage.NODE`, `ProfilePage`, YouPages.kt:438) | You > Profile and account | Name, account, devices | Yes | not seen | |
| 51 | Role and regions (`MePage.RADIO`, `NodeSection`, Settings.kt:169) | You > Radio > Role and regions | Radio role and regions | Yes | not seen | |
| 52 | Notifications and sound (`MePage.APP`, `NotificationsPage`, YouPages.kt:746) | You > Notifications and sound | Alert and sound settings | Yes | not seen | |
| 53 | Sound dialog (`SoundDialog`, SoundSettings.kt:72) | Notifications > a sound row | Tone choice for one kind | Check | not seen | PC: row 20 |
| 54 | Radio (`MePage.RADIOHOME`, `RadioPage`, YouPages.kt:603) | You > Radio | Radio hub: connection, battery, GPS, tones | Yes | not seen | |
| 55 | Firmware (`MePage.FIRMWARE`, `FirmwareSection`, FirmwareScreen.kt:89) | You > Radio > Firmware | Firmware status and update steps | Yes | not seen | Matrix: firmware update |
| 56 | New radio by cable (`MePage.FLASH`, `FlashSection`, FlashScreen.kt:44) | Radio > Firmware > by cable | Flash a new radio over USB | Yes | not seen | |
| 57 | Radio tones (`MePage.TONES`, `TonesSection`, TonesUi.kt:170) | Radio > Radio tones | The radio's own tones | Yes | not seen | |
| 58 | Phone tones (`MePage.PHONE_TONES`, `PhoneTonesPage`, TonesUi.kt:336) | Notifications > Tones | Phone ringtones | No (Android only) | not seen | By design: "Choose a sound file" on PC |
| 59 | Bluetooth (`MePage.BLUETOOTH`, `BluetoothPage`, YouPages.kt:872) | Radio > Bluetooth | Radio code and name | Yes | not seen | |
| 60 | Own code and pairing failed (`OwnCodeDialog`, `PairingFailedDialog`, Settings.kt:339/357) | Bluetooth code card | Own code; pairing failed | Check | not seen | PC: rows 79 and 80 |
| 61 | Radio picker over Bluetooth (`BlePicker`, Settings.kt:81) | Bluetooth > pick a radio | List of radios | Check | not seen | |
| 62 | Internet and sharing (`MePage.HOST`, `HostSection`, Settings.kt:519) | You > Internet and sharing | Internet link and MQTT | Yes | not seen | Shows by connection mode |
| 63 | Connected apps (`MePage.APPS`, `AppsPage`, AppsUi.kt:37) | You > Connected apps and services | List of connected apps | Yes | not seen | |
| 64 | Apps guide (`AppsGuide`, AppsUi.kt:78) | Connected apps, first use | Guide for apps | Check | not seen | |
| 65 | APRS (`MePage.APRS`, `GatewayPage("aprs")`, AppsUi.kt:61) | Connected apps > APRS | APRS gateway settings | Yes | not seen | Matrix: connected apps |
| 66 | MQTT / Home Assistant (`MePage.MQTT`, `GatewayPage("mqtt")`) | Connected apps > MQTT | MQTT and Home Assistant settings | Yes | not seen | |
| 67 | Satellite link (`MePage.SATELLITE`, `GatewayPage("satellite")`) | Connected apps > Satellite | Satellite link settings | Yes | not seen | |
| 68 | ATAK (`MePage.ATAK`, `AtakSection`, Settings.kt:722) | You > ATAK | ATAK bridge | No (Android only) | not seen | Android only by decision |
| 69 | Server on this phone (`MePage.SERVER`, `ServerPanel`, Settings.kt:796) | You > Server on this phone | Host running on the phone | No (Android only) | not seen | PC is the host itself |
| 70 | Following this phone (`MePage.FOLLOWERS`, `FollowersSection`, Account.kt:475) | You > Following this phone | Phone that follows this phone | No (Android only) | not seen | |
| 71 | Administrators (`MePage.ADMINS`, `AdminSection`, Settings.kt:370) | You > Administrators | Admin list of the node | Yes | not seen | Matrix: Administrators |
| 72 | Android Auto (`MePage.CAR`, `CarPage`, YouPages.kt:840) | You > Android Auto | Car settings | No (Android only) | not seen | Not seen on a head unit |
| 73 | Backup and restore (`MePage.BACKUP`, `BackupHubPage`, Account.kt:421) | You > Backup and restore | Backup hub | Yes | not seen | |
| 74 | Backup dialogs (`Dialogs`, `FullGuide`, Account.kt:546/838) | Backup > Create | Backup code guide and confirms | Check | not seen | |
| 75 | Link this device (`AddDeviceGuide`, Account.kt:441) | Profile > Devices > Link | Step guide to link a device | Check | not seen | PC: row 67 |
| 76 | Device sheet (`DeviceSheet`, Account.kt:397) | Profile > Devices > a device | Rename or remove a device | Check | not seen | PC: row 68 |
| 77 | Contact card (`ContactCardSheet`, YouPages.kt:403; `ContactCardDialog`, Account.kt:110) | You > My QR code | Contact link and QR | Check | not seen | PC: row 10 |
| 78 | Help and about (`MePage.HELP`, `HelpPage`, YouPages.kt:825) | You > Help and about | Help text and links | Yes | not seen | |
| 79 | Licences (`MePage.LICENCES`, `LicencesPage`, YouPages.kt:852) | Help > Licences | Licence texts | Yes | not seen | |
| 80 | Appearance and language (`MePage.APPEARANCE`, `AppearancePage`, YouPages.kt:804) | You > Appearance and language | Theme, language, text size | Yes | not seen | |
| 81 | Share Må:rse (`MePage.SHARE_APP`, `ShareAppPage`, ShareAppPage.kt:33) | You > Share and help > Share Må:rse | Share the app to a nearby phone | Yes | not seen | |
| 82 | Your Pages (`MePage.SHARE_PAGES`, `SharePagesPage`, SharePages.kt:49) | You > Your Pages | Pages this phone shares | Yes | not seen | |
| 83 | Pages settings (`MePage.PAGES_SETTINGS`, `PagesSettingsPage`, PagesScreen.kt:590) | Explore > settings | Pages settings | Yes | not seen | |
| 84 | Offline map (`MePage.OFFLINE_MAP`, `OfflineMapPage`, OfflineMapUi.kt:35) | You > Offline map | Offline map download and file | Yes | not seen | Matrix: offline map |
| 85 | Page QR (`PageQrDialog`, PagesScreen.kt:320) | Explore > page > QR | QR of a page link | Check | not seen | PC: row 72 |
| 86 | Page send (`PageSendSheet`, PagesScreen.kt:341) | Explore > page > Send | Send a page link into a chat | Check | not seen | PC: row 73 |
| 87 | Pages guide (`PagesGuide.kt`) | Explore, first use | Introduction to Pages | Check | not seen | PC: row 74 |
| 88 | Tools hub (`MePage.EXPERIMENTAL`, `ToolsPage`, ToolsPage.kt:57) | You > Tools | Tools list | Yes | not seen | |
| 89 | Troubleshooting (`MePage.TROUBLE`, `ToolsPage`) | Tools > Troubleshooting | Troubleshooting tools | Yes | not seen | |
| 90 | Emergency message (`MePage.X_EMERGENCY`, `EmergencyPage`, ToolsPage.kt:188) | Tools > Emergency message | Send position to #nød and favourites | Yes | not seen | |
| 91 | Are you OK? (`MePage.X_OK`, `AreYouOkPage`, TripToolsScreens.kt:218) | Tools > Are you OK? | Check-in tool | Yes | not seen | |
| 92 | Check-in dialog (`CheckInDialog`, TripToolsScreens.kt:315) | Are you OK? > check in | Check-in confirm | Check | not seen | PC: row 98 |
| 93 | Are you OK guide (`OkGuide`, TripGuides.kt:93) | Are you OK?, first use | Guide | Check | not seen | |
| 94 | A message's journey (`MePage.X_JOURNEY`, `JourneyPage`, TripToolsScreens.kt:398) | Tools > A message's journey | Route of one message | Yes | not seen | |
| 95 | Ping test (`MePage.X_PING`, `PingPage`, PingScreen.kt:58) | Tools > Ping test | Loss and round trip | Yes | not seen | |
| 96 | Network crawl (`MePage.X_CRAWL`, `CrawlPage`, CrawlScreen.kt:36) | Tools > Network crawl | Who hears whom | Yes | not seen | |
| 97 | DHT check (`MePage.X_DHT`, `DhtPage`, DhtScreen.kt:22) | Tools > DHT check | DHT check | Yes | not seen | |
| 98 | Sight (`MePage.X_SIGHT`, `SightPage`, SightScreens.kt:363) | Tools > Sight | Sight tool | Yes | not seen | |
| 99 | Antenna aiming (`MePage.X_AIM`, `AimPage`, SignalToolsScreens.kt:235) | Tools > Antenna aiming | Live meter | Yes | not seen | |
| 100 | Range walk (`MePage.X_WALK`, `RangeWalkPage`, SignalToolsScreens.kt:311) | Tools > Range walk | Range walk | Yes | not seen | |
| 101 | Fox hunt (`MePage.X_FOX`, `FoxHuntPage`, SignalToolsScreens.kt:262) | Tools > Fox hunt | Signal meter | Yes | not seen | |
| 102 | Spectrum (`MePage.X_SPECTRUM`, `SpectrumPage`, ExperimentalRadio.kt:252) | Tools > Spectrum | Spectrum view | Yes | not seen | |
| 103 | Recordings (`MePage.X_RECORDINGS`, `RecordingsPage`, Recordings.kt:144) | Tools > Recordings | Saved recordings and player | Check | not seen | PC: row 38 |
| 104 | GPS (`MePage.X_GPS`, `GpsPage`, ExperimentalRadio.kt:72) | Tools > GPS | GPS of the radio | Check | not seen | PC: GPS row goes to Radios |
| 105 | Battery and temperature (`MePage.X_POWER`, `PowerPage`, Experimental.kt:118) | Tools > Battery | Battery and temperature, history | Yes | not seen | |
| 106 | Signal per neighbour (`MePage.X_NEIGHBOURS`, `NeighbourSignalPage`, Experimental.kt:223) | Tools > Signal per neighbour | One line per neighbour | Yes | not seen | |
| 107 | Traffic and debugging (`MePage.TRAFFIC`, `TrafficPage`, TrafficScreen.kt:113) | Tools > Traffic and debugging | Every packet and its reason | Yes | not seen | |
| 108 | War driving (`MePage.WARDRIVING`, `WarDrivingPage`, WarDrivingPage.kt:101) | Tools > War driving | Recording and map | Yes | not seen | |
| 109 | Found on this trip (`MePage.WAR_FOUND`, `WarFoundPage`, WarFoundPage.kt:88) | War driving > Found on this trip | Found items on a trip | Yes | not seen | Matrix: found-on-trip |
| 110 | War driving first trip (`WarFirstTripGuide`, TripGuides.kt:214) | War driving, first use | Guide | Check | not seen | |
| 111 | Change several repeaters (`MePage.BATCH`, `RepeaterBatchPage`, RepeaterBatch.kt:33) | Tools > Change several repeaters | One setting on up to 10 repeaters | Yes | not seen | |
| 112 | Set up a radio guide (`SetupGuideDialog`, SetupGuide.kt:247) | Radio > Set up a radio | Guided setup: place, role, Wi-Fi, name | Check | not seen | PC: row 94 |
| 113 | Games: play a game (`GamePicker`, GamesUi.kt:353) | Chat > Play a game; game shortcut in message field | Choose a game to start | Yes | not seen | Matrix: all five games |
| 114 | Game board (`GameDialog`, GamesUi.kt:1401) | Tap a game in the chat | Board of the game | Yes | not seen | Matrix: board not opened on phone |
| 115 | New group (`NewGroupDialog`, PrivateGroupsUi.kt:39) | Chats > New > New group | Name and create a group | Yes | not seen | |
| 116 | Join via invitation (`JoinInvitationDialog`, PrivateGroupsUi.kt:63) | New chat > Join | Paste an invitation link | Yes | not seen | |
| 117 | Invite (`InviteDialog`, PrivateGroupsUi.kt:96) | Group > Invite | Invite link and QR | Yes | not seen | |
| 118 | Members (`MembersDialog`, PrivateGroupsUi.kt:159) | Chat header > Members | Members, ask, let in, remove, leave | Yes | not seen | |

## Not listed (for the reviewer)

- Context menus (PC right-click) and generic sheets/dialogs in `Design.kt` (`Sheet`, `EditSheet`, `ConfirmDialog`) are components, not pages; they are checked where they appear.
- `maarse-client/server.html` and `maarse-client/flash.html` are separate pages (server page; flash page with its erase dialog) and are not in this inventory.
- Trigger paths marked "not traced" must be found on the running app before the row is marked seen.
