# Android migration plan

> **Type:** how-to · **Status:** stages 1 to 6 `working copy` (Android: built, seen on a phone); some deeper pages keep their old order of rows. Where this plan and the v8.1 menu mockup differ, the mockup wins. This plan moves the Android app to the [Android design direction](android-design-direction.md). The PC web client also has the four places (built, working copy; not every row verified on both sides); see [Web client parity](#web-client-parity).

This plan describes how today's Android code (`android/app/src/main/java/dk/maarse/app`) moves to the design direction:

- what moves where
- the new navigation types
- the shared components
- the language changes
- the order of the work

Each stage builds, passes its tests and can be shipped on its own.

**Scope.** The design is built first. Anything that needs new app logic, firmware, backbone or host changes is marked **later**. The owner takes those up after the design has been tested. Until then, a screen that depends on a later item shows its UI with the parts that work today. The missing part is hidden; it is never faked.

## Contents

1. [Today's structure](#todays-structure)
2. [Old screen to new place](#old-screen-to-new-place)
3. [New navigation types](#new-navigation-types)
4. [Shared components](#shared-components)
5. [Language files](#language-files)
6. [UI now, logic later](#ui-now-logic-later)
7. [Stages](#stages)
8. [Testing](#testing)
9. [Web client parity](#web-client-parity)
10. [Documentation to update](#documentation-to-update)

## Today's structure

| Part | Where | What it is today |
| --- | --- | --- |
| Tabs | `ui/Shell.kt` `enum class Tab` | Chats, Map, Contacts, You |
| Pages behind You | `ui/Shell.kt` `enum class MePage` | 40 values. Settings, radio, tools (`X_*`), Pages sharing and sharing the app all sit at one level |
| Network pages | `ui/Network.kt` `enum class NetPage` | Backbone, Alerts, Neighbours and routes, All numbers, Log, Pages, Announces |
| Screens | `ui/Shell.kt` `sealed interface Screen` | Home, Chat, Contact, Manage, NewChat, Me, Page(MePage), Net(NetPage), Welcome screens, Sensor screens |
| You front page | `ui/Me.kt` `MeScreen` | Profile card, then rows (Network, Radio, Account, Notifications, Appearance, Tools, MeshCore, Internet and sharing, Your pages, Connected apps, Share) |
| Contacts tab | `ui/Nodes.kt` | `SegmentedTabs` People, Repeaters, Sensors, Pages |
| Theme | `ui/Common.kt` `MaarseTheme` | Green Material 3 scheme (different values from the direction) |
| Shared pieces | `ui/Design.kt`, `ui/Kit.kt` | `GroupTitle`, `Group`, `GroupRow`, `Card2`, `EditSheet`, `ConnectionBanner`, `SegmentedTabs`, `StatusPill`, `ChipRow`, `NetworkTag`, `Mc` colours, `SignalBars`, `Avatar` |

## Old screen to new place

"Same" means the screen keeps its content and only takes the new skeleton and components.

### Shell and Chats

| Today (code) | New place |
| --- | --- |
| `Tab.CONTACTS` | Removed. People go to Chats › Search and + New chat. Repeaters go to You › Network › Repeaters. Sensors go to You › Sensors. Pages go to the new **Explore** tab |
| `StatusStrip`, alert bar (`ui/Common.kt`) | Removed. Replaced by the one-banner rule in Chats |
| `ConnectionBanner` (`ui/Design.kt`) | Shared `Banner` (amber). A tap opens You › Radio › Connection |
| `AlertCards` (`ui/Chats.kt`) | One red banner at the top of Chats. A tap opens the alert or the sensor |
| `ChatsScreen`, `ChatsMenu` | Chats: list only, one slim top bar with Search and +, no ⋮. "Mark all as read" moves to Search › Unread |
| `Screen.NewChat` (`NewChatScreen`) | **New chat** bottom sheet: Scan QR, Channel or group (guide), Link or address, My contact card, then people |
| `ChatScreen` | Same skeleton. Top bar: name (opens Contact), Call, ⋮ (Play a game, Members, Invite, Area, Delete chat) |
| `AreaFilterRow` (`ui/AreasUi.kt`) | Conversation › ⋮ › Who gets your messages. No chips above the messages |
| `McSendingSettings` | You › Network › MeshCore › Sending (one home). The row in chats is removed |
| Name prompt in chat | You front page: "Add your name" on the profile card |

### Contacts and Explore

| Today (code) | New place |
| --- | --- |
| Contacts › People (`Nodes.kt`) | Chats › Search (people first) and New chat › people |
| Contacts › Repeaters (`Nodes.kt`) | You › Network › Repeaters ("You control" / "Nearby") |
| Contacts › Sensors (`SensorsUi.kt` `SensorsPanel`) | You › Sensors |
| Contacts › Pages, `NetPage.PAGES` (`PagesScreen.kt` `PagesPage`, `StartPage`) | **Explore** tab (search, Favourites, Announced now) |
| `NetPage.ANNOUNCES` (`AnnouncesScreen.kt`) | You › Network › Nearby (nodes only). The Pages part lives in Explore |
| `MePage.SHARE_PAGES` (`SharePages.kt`) | Explore › Your Pages (top bar icon) |
| `FullPage` (`Shell.kt`) | Explore › a Page › full screen |

### You: front page, radio and sensors

| Today (code) | New place |
| --- | --- |
| `MeScreen` (`Me.kt`) | You front page: profile; Your equipment (Radio, Sensors); The network (Network, Tools); Account and app; Share and help; View (Advanced switch) |
| `MePage.NODE` | You › profile › Name and position. "Carry messages for others" moves to Role and regions |
| `MePage.RADIOHOME` (`RadioHome`) | You › Radio with a status hero (Phone ⇄ Radio) |
| `ConnectionSheet`, `ModeChooser`, `BlePicker`, `PairComputer` | You › Radio › Connection (sheet), and its sub-pages |
| `MePage.X_POWER`, `MePage.X_GPS` | You › Radio › Battery and temperature, and GPS (Advanced) |
| `BleSection`, `BleCodeCard`, `BleNameCard` | You › Radio › Bluetooth (one page). Manage › Bluetooth uses the same component |
| `MePage.FIRMWARE` | You › Radio › Firmware, with the guide Update firmware (my radio or a repeater) |
| `MePage.FLASH` | No own row. It is part of the guide Set up a radio ("Does the radio have Må:rse?" › No) |
| `MePage.TONES` (`TonesSection`) | You › Radio › Radio tones: the beeper only (volume, turn off, try). Tones per kind are a shortcut to Notifications and sounds |
| `Screen.SensorStart`, `SensorDesign`, `SensorRule`, `SensorSend` | Guide Set up a sensor (Setup, Rules, Test and send), from You › Sensors |

### You: network

| Today (code) | New place |
| --- | --- |
| `MePage.NETHOME` (`NetworkScreen`) | You › Network with a status hero |
| `MePage.RADIO` (`NodeSection(radioPart)`) | You › Network › Role and regions |
| `MePage.HOST` (`HostSection`) | You › Network › Internet and sharing (Advanced), in 5 groups. APRS, MQTT and satellite move to Connected apps |
| `AdminSection` | You › Network › Administrators (Advanced) |
| `ServerPanel` | You › Network, as a status card in server mode |
| `NetPage.NEIGHBOURS`, `MePage.X_NEIGHBOURS` | You › Network › Neighbours and routes, and Signal per neighbour (Advanced) |
| `NetPage.BACKBONE` | You › Network › Backbones › a backbone |
| `NetPage.ALERTS` | You › Network › Alerts |
| `NetPage.NUMBERS`, `NetPage.LOG` | You › Network › For technicians (Advanced) |
| `MePage.MESHCORE` (`McSetup`, `MeshCoreMore`) | You › Network › MeshCore (setup, sending, advert) |
| `MePage.BATCH` | You › Network › Repeaters › Change several repeaters (Advanced). Tools has a shortcut |
| `Screen.Manage`, `RepeaterAdmin.kt` | You › Network › Repeaters › a repeater › Manage |

### You: tools

| Today (code) | New place |
| --- | --- |
| `MePage.EXPERIMENTAL`, `MePage.TROUBLE` | You › Tools, in groups: Safety, Troubleshooting, Find radios, Coverage and air. There is no separate Troubleshooting level |
| `MePage.X_OK`, emergency message (`Emergency.kt`, today in the car) | Tools › Safety › Are you OK? (guide) and Emergency message |
| `MePage.X_JOURNEY`, `X_PING`, `TRAFFIC`, `X_CRAWL`, `X_DHT` | Tools › Troubleshooting. Traffic, Crawl and DHT are Advanced |
| `MePage.X_SIGHT`, `X_FOX`, `X_AIM` | Tools › Find radios. Aim is Advanced |
| `MePage.X_WALK`, `WARDRIVING`, `WAR_FOUND`, `X_SPECTRUM`, `X_RECORDINGS` | Tools › Coverage and air. Spectrum and Recordings are Advanced |

### You: account, app and help

| Today (code) | New place |
| --- | --- |
| `MePage.ACCOUNT` (`AccountSection`, `FollowersSection`) | You › Account and devices, with Backup and restore as one overview. Followers is Advanced |
| `MePage.APP` (`AppSection`) and `SoundSettings.kt` | You › Notifications and sounds (see stage 6) |
| `MePage.APPEARANCE` | You › Appearance and language |
| `MePage.ATAK` | You › Connected apps and services (Advanced): ATAK, APRS, MQTT, Satellite link |
| `MePage.SHARE_APP` | You › Share Må:rse |
| Version line at the bottom of You | You › Help and about |
| `Screen.Welcome`, `WelcomeAccount`, `WelcomeShare`, `WelcomeRadio` | The Welcome guide (one guide, the same steps). It ends in Chats |

## New navigation types

**Not built.** The flat `MePage` enum is kept (about 200 uses in the code, counted 2026-12-19) and the `Dest` tree below was not built. Only `Tab` (Chats, Map, Explore, You) follows this section. The text below stays as the design that was planned.

The plan was to replace the flat `MePage` and `NetPage` with typed destinations. Each one knows:

- its title
- its parent (which builds the back path and the search path)
- whether it is Advanced
- its icon and category

Guides get their own type.

```kotlin
enum class Tab(val title: String) { CHATS("Chats"), MAP("Map"), EXPLORE("Explore"), YOU("You") }

/** One page behind a tab. The parent makes the path shown in search ("You › Radio › Firmware"). */
enum class Dest(val title: String, val parent: Dest?, val advanced: Boolean = false, val category: Category) {
    // You › equipment
    RADIO("Radio", null, category = Category.RADIO),
    RADIO_POWER("Battery and temperature", RADIO, category = Category.RADIO),
    RADIO_GPS("GPS", RADIO, advanced = true, category = Category.RADIO),
    RADIO_BLUETOOTH("Bluetooth", RADIO, category = Category.RADIO),
    RADIO_TONES("Radio tones", RADIO, category = Category.RADIO),
    FIRMWARE("Firmware", RADIO, category = Category.RADIO),
    SENSORS("Sensors", null, category = Category.SENSORS),
    // You › network
    NETWORK("Network", null, category = Category.NETWORK),
    ROLE("Role and regions", NETWORK, category = Category.NETWORK),
    HOST("Internet and sharing", NETWORK, advanced = true, category = Category.NETWORK),
    REPEATERS("Repeaters", NETWORK, category = Category.NETWORK),
    NEARBY("Nearby", NETWORK, category = Category.NETWORK),
    // … every row of the sitemap in the design direction
    NOTIFICATIONS("Notifications and sounds", null, category = Category.APP),
    SOUND_KIND("Sound for a kind of message", NOTIFICATIONS, category = Category.APP),
    TONE_PICKER("Tones", NOTIFICATIONS, category = Category.APP),
    TONE_DESIGNER("New tone", TONE_PICKER, category = Category.APP),
}

enum class Guide { WELCOME, SET_UP_RADIO, NEW_RADIO_BY_CABLE, UPDATE_FIRMWARE, SET_UP_SENSOR, CHANNEL, ACCOUNT,
    ADD_DEVICE, BACKUP, RESTORE, MESHCORE_IMPORT, ADMIN_ACCESS, CHANGE_REPEATERS, ARE_YOU_OK, WAR_DRIVING,
    OFFLINE_MAP, PAGES_GET_STARTED, PAGES_SHARE, CONNECT_APP }

sealed interface Screen {
    data object Home : Screen
    data object ChatSearch : Screen
    data class Chat(val conv: String) : Screen
    data class Contact(val addr: String) : Screen
    data class Manage(val addr: String) : Screen
    data class Page(val dest: Dest, val arg: String? = null) : Screen   // arg: a sensor, a backbone, a kind of message …
    data class Flow(val guide: Guide, val context: String? = null) : Screen
    data object PagesSearch : Screen
    data class PageView(val address: String) : Screen
    data object YourPages : Screen
    data class EditPage(val file: String) : Screen
    data object PagesSettings : Screen
}
```

- New chat is a sheet state in `Nav`, not a screen.
- `encodeScreen` and `decodeScreen` keep working on names. Old saved states that no longer decode are dropped, as they are today. CLAUDE.md asks for no compatibility work for older builds, so saved navigation is not migrated.
- Search in You is built from `Dest`: title, words and the parent path.

## Shared components

Extend the existing files instead of renaming everything at once. New files are added only where a component has no home yet.

| Component | File | From today's code |
| --- | --- | --- |
| Theme tokens (colours, motion `t1`/`t2`/`t3`, easing, shapes, type roles) | `ui/Theme.kt` (new; `MaarseTheme` moves here from `ui/Common.kt`) | `MaarseTheme`, `Green`, `Amber`, `Red`, `Mc` |
| Screen skeleton: large title, glass top bar, back and title, bottom bar only on root | `ui/Shell.kt` | `BottomBar`, top bars in `Me.kt` |
| `Row` (tile/avatar, title, subtitle, tag, status dot, one trailing slot) | `ui/Design.kt` | `GroupRow`, `YouRow`, `RowIcon` |
| `GroupTitle`, `Group` (inset card) | `ui/Design.kt` | same |
| `Tile` (category or neutral) | `ui/Design.kt` | colour arguments of `YouRow` |
| `Banner` (alarm / warn / info) and `PrerequisiteLine` | `ui/Design.kt` | `ConnectionBanner`, `AlertCards`, `Hint("Connect first.")` |
| `StatusHero` | `ui/Design.kt` | parts of `RadioHome`, `NetworkScreen`, sensor detail |
| `SegmentedControl` (dimmed and struck through when unavailable) | `ui/Kit.kt` | `SegmentedTabs` |
| `SearchField` with grouped results and highlighting | `ui/Kit.kt` | search rows in `Me.kt`, `AnnouncesScreen.kt` |
| `EmptyScene` and line illustrations | `ui/Scenes.kt` (new) | `Hint` empty states |
| `WhyCard` (folded explanation with a diagram) | `ui/Design.kt` | inline hints |
| `DestructiveButton`, `ConfirmDialog`, undo snackbar | `ui/Design.kt` | delete dialogs in `Chats.kt`, `Account.kt`, `SensorsUi.kt` |
| `BottomSheet` (handle, title, close) | `ui/Design.kt` | `EditSheet` |
| `Guide` stepper (progress ring, dots, choice cards, conditional steps, result) | `ui/Guide.kt` (new) | `SetupGuide.kt`, sensor steps, Welcome screens |
| `PlayButton`, `WhoSegment`, `TonePicker`, `ToneDesigner` | `ui/SoundSettings.kt`, `ui/TonesUi.kt` | `SoundDialog`, `ToneEditor`, `PlayOn` |
| `PageThumb`, `FavouriteCard`, `PageRow` | `ui/PagesScreen.kt` | `PagesPage` rows |
| `MeshCore` tag, count badge, signal bars, avatar | `ui/Kit.kt`, `ui/Design.kt` | unchanged |

## Language files

- English text in the code is the key (see [i18n](../i18n.md)). New UI text is written in English in the code. The Danish text goes into `i18n/da.json` in the same change.
- A pending file inside `i18n/` is rejected by `tools/i18n_check.py`, because its `meta.code` must match the file name. When a stage is split between several people, keep pending Danish texts outside `i18n/` and merge them into `da.json` before the stage closes.
- The feature is called **Pages** in Danish too. Change the translations of these keys from "Sider" to "Pages":
  - `Pages`
  - `Pages per reader over LoRa`
  - `Pages per reader over the internet`
  - `Pages this computer shares with the network`
  - `Pages this computer shares with the network (only as repeater or anchor)`
  - `Pages are Må:rse markup files (.mu) …`
  - `Pages others can open from this phone (repeater or anchor only)`
  - `Pages (.mu) and pictures from this phone`

  These are all eight today. Run `grep -n 'Sider' i18n/da.json` to check before the stage closes.
- New tab and page names with their Danish text:

  | English | Danish |
  | --- | --- |
  | Explore | Udforsk |
  | You | Dig |
  | Your equipment | Dit udstyr |
  | The network | Nettet |
  | Nearby | I nærheden |
  | Announced now | Annonceret nu |
  | Favourites | Favoritter |
  | Your Pages | Dine Pages |
  | Who makes the sound? | Hvem siger lyden? |
  | Phone | Mobil |
  | Radio | Radio |
  | Both | Begge |
  | Own choice | Eget valg |
  | Reset all to {0} | Nulstil alle til {0} |
  | My tones | Mine toner |
  | New tone | Ny tone |
  | Hello | Hej |
  | Dot | Prik |
  | Echo | Ekko |
  | Ask | Spørg |
  | Alarm | Alarm |

  Texts that change meaning get a new English key rather than a new translation of the old one.
- The web client reads the same `da.json`, so shared keys must mean the same on both sides.

## UI now, logic later

**Can be built now (design and UI only, using what the app already does):**

- Theme, shared components, the four tabs, the Chats list and banner rule, the New chat sheet, the conversation's top bar and ⋮ menu.
- The You restructure, Radio and Network status heroes, Tools groups, Connected apps, Help and about.
- Guides built from today's steps: Set up a radio, Update firmware, Set up a sensor, Welcome, account and backup flows. Conditional steps follow [who is the node](../concepts/who-is-the-node.md).
- Explore:
  - search over names, addresses and titles, Favourites and Announced now from `Pages.favPages` and `sharing`
  - the Page view with loading, unreachable and saved-copy states (`Pages.loading`, `status`, `partial`; session cache)
  - share link and QR code
  - Your Pages from `/api/pages/status|files|file`
  - the publish guide (this phone or a computer)
- Sounds:
  - the Notifications and sounds page, the kind pages and the tone picker with phone sounds and sound files (`Sounds.kt`)
  - the tone designer with 6 steps per page and the limit meter (`Tones.kt`)
  - Radio tones as the beeper page
  - Who makes the sound, mapped onto what exists today: the radio's tone per kind via `setToneKinds` (0 = silent), and the phone channel per kind (`Sounds.channelFor`, `"none"` = silent)

**Later** (needs new app logic, firmware, backbone or host work; the owner takes these up after testing):

| Item | Needs |
| --- | --- |
| Page description in announces | protocol and host |
| "New" since the last visit; hide / Not interested; announce filter; reorder favourites | app logic (stored state) |
| Persistent "Save offline", full-text search in saved Pages, auto-save favourites | app logic (storage) |
| Ask before a big download (size known before fetching) | protocol and host |
| Notify about new Pages from favourites | app logic |
| Drafts of own Pages; publish to another device on the account | app and host |
| Send a Page in a chat | app logic |
| 5 new built-in tones replacing the 6 old ones (`BUILT_IN`, `DEFAULT_KINDS`, phone sound files from `tools/make_tones.py`) | firmware, web client, app |
| Sounds for all 8 kinds plus calls on the phone (today 4 kinds; alarms use fixed channels) | app logic (`Sounds.kt`, `Notify.kt`) |
| Rendering Må:rse tones to WAV so they can be the phone's notification sound | app logic (`Tones.kt`) |
| Own tones kept in the app and synced with the radio, limit 5 (radio keeps 8 slots) | app logic |
| Vibrate and Do not disturb per kind; alarms break through Do not disturb (`ACCESS_NOTIFICATION_POLICY`) | app logic |
| Volume of the radio's beeper | firmware |
| A sound file that has gone missing; the 10 s / 1 MB limit | app logic |

Until a later item exists, its control is not shown. For example, "Not interested" is left out of the long-press sheet, and the radio volume slider is hidden.

## Stages

Each stage ends with:

- a green build
- the unit tests
- `python tools/i18n_check.py`
- screenshots of the stage's screens on a phone, in light and dark, with large text

Write down what was checked on the phone.

### Stage 1: Theme and shared components

- **Files:** `ui/Theme.kt` (new), `ui/Common.kt`, `ui/Design.kt`, `ui/Kit.kt`, `ui/Scenes.kt` (new).
- **Work:**
  - colour tokens for dark and light, from the direction
  - motion tokens with reduced motion
  - shapes and type roles
  - `Row`, `Tile`, `Banner`, `PrerequisiteLine`, `StatusHero`, `SegmentedControl`, `SearchField`, `EmptyScene`, `WhyCard`, `DestructiveButton`, `ConfirmDialog` with undo, `BottomSheet`
  - existing screens switch to the new components where it is only a swap
- **Accepted when:**
  - every colour pair passes AA in both themes; a unit test computes the contrast of the token pairs
  - every interactive component is at least 48 dp
  - no screen loses a function
- **Status (Android):** `working copy`: built, not seen on a phone. Seen on an Android emulator (1080 × 2400, 420 dpi) in dark and light; the test phone was locked. Tokens, motion, shapes and type are in `ui/Theme.kt`; `ThemeContrastTest` checks the text pairs of both themes. The components are in `ui/Design.kt`, `ui/Kit.kt`, `ui/Scenes.kt` and `ui/Guide.kt` (the stepper template, used by the Channel or group guide). Not checked yet: the largest system font, TalkBack, and the layout inspector. Screens of stages 3 to 6 keep their old layout and only get the new colours.

### Stage 2: Shell, tabs, Chats and the conversation

- **Files:** `ui/Shell.kt`, `ui/Chats.kt`, `ui/Nodes.kt`, `ui/AreasUi.kt`, `ui/PrivateGroupsUi.kt`, `ui/MeshCore.kt` (chat parts).
- **Work:**
  - `Tab` becomes Chats, Map, Explore, You
  - the Contacts tab goes away; Explore temporarily shows today's `PagesPage` until stage 5
  - Chats: one top bar with Search and +, the one-banner rule, Search with people and filters, the New chat sheet
  - conversation top bar and ⋮ menu; Area moves into ⋮
- **Accepted when:**
  - the list starts right under the top bar, or under one banner
  - there is no ⋮ in Chats
  - every function from the old Contacts tab is reachable from its new home
  - messaging in Android Auto is unchanged
- **Tests:** `encodeScreen` and `decodeScreen` round trips for the new screens (new `NavTest.kt`), and the existing `CarInboxTest`.
- **Status (Android):** `working copy`: built, not seen on a phone. Seen on an emulator: the four tabs, the Chats list, Search with filters and people, the New chat sheet, the Channel or group guide (all three steps), a channel and a direct conversation (top bar, ⋮ sheet, empty state, message field), Delete chat with its dialog, You with Sensors and Repeaters. Where the old Contacts tab went:
  - people: Chats › Search and the New chat sheet
  - repeaters, MeshCore repeaters and Announces: You › Repeaters (until stage 3 places them in You › Network)
  - sensors: You › Sensors
  - MeshCore nodes: a page of their own, from New chat and Search
  - Pages: the Explore tab
- **Not seen yet:** message bubbles with real messages (the test app was on the live network, and no test message was sent), the restyled MeshCore conversation, banners (no alarm or lost connection happened), and Android Auto. The car code is unchanged; `CarInboxTest` passes.
- **Later:** pinning chats, swipe actions on a chat row, and the in-chat name nudge, which moves to the You profile card ("Add your name" is there now).

### Stage 3: You, Radio and Network

- **Files:** `ui/Shell.kt` (`Dest`), `ui/Me.kt`, `ui/MeParts.kt`, `ui/Network.kt`, `ui/Settings.kt`, `ui/Account.kt`, `ui/Experimental.kt`, `ui/ExperimentalRadio.kt`, `ui/SensorsUi.kt` (entry), `ui/ManageNode.kt`, `ui/ManageSettings.kt`.
- **Work:**
  - the You front page in the new order
  - Radio and Network with status heroes and their sub-pages
  - Sensors under You
  - Tools in four groups
  - Connected apps
  - Help and about
  - Simple and Advanced from `Dest.advanced`
  - search over `Dest` with paths
- **Accepted when:**
  - every `MePage` and `NetPage` value has a home in the table above, and both old enums are gone
  - search finds every page and shows its path
  - no page is reachable twice except through a ↗ shortcut
- **Tests:** a unit test that every `Dest` has a parent chain ending at a tab and a unique title path, and that Advanced pages are hidden in Simple.
- **Status (Android):** `working copy`, seen on a phone (Samsung, test build `.design`). Built to the owner's v8.1 menu mockup (kept outside this repository) where it differed from this plan: You (`ui/YouPages.kt`: search over all pages, profile card, groups, recently visited, Advanced view), Radio, Network (`ui/Network.kt`: drawn topology hero, Backbones page), Tools (`ui/ToolsPage.kt`: drawn tiles, Emergency message page), Account, Notifications and sound, Appearance (theme Light/Dark/System), Help, Share Må:rse. Pages deeper down (sensor detail, tool pages, Role sheets, repeater and MeshCore admin) keep their content but use the new rows. `NavTest` checks that every You page survives being saved and restored. Not done: a `Dest` tree with parent chains; pages are still `MePage` values.

### Stage 4: Guides

- **Files:** `ui/Guide.kt` (new), `ui/SetupGuide.kt`, `ui/FirmwareScreen.kt`, `ui/FlashScreen.kt`, `ui/SensorsUi.kt`, `ui/Account.kt`, `ui/Me.kt` (Welcome), `ui/TripToolsScreens.kt` (Are you OK?).
- **Work:**
  - one stepper for every setup with conditional steps
  - Set up a radio includes New radio by cable
  - Update firmware asks "My radio or a repeater?"
  - Welcome is one guide
- **Accepted when:**
  - a skipped step is never shown and Back never lands on one
  - no step switches the connection mode as a side effect (see [who is the node](../concepts/who-is-the-node.md))
  - the existing `GuideLinksTest` and `RadioConnectingTest` pass
- **Tests:** add unit tests for the step order of each guide for each answer path.
- **Status (Android):** `working copy`, seen on a phone. The welcome, Set up a radio (with a "stands still or moves" step that leaves out the antenna step for a radio that moves), firmware update, New radio by cable, backup, the 24 words and Restore use the guide template: an illustration per step, a "Why?" card where it helps, a review step as rows, and a success or failure screen. The sensor guide keeps its three parts (Setup, Rules, Test and send) under step dots. All dialogs share one look (`ui/AppDialog.kt`), and so do the buttons (`ui/AppButtons.kt`).

### Stage 5: Explore and Pages

- **Files:** `ui/PagesScreen.kt`, `ui/AnnouncesScreen.kt`, `ui/SharePages.kt`, `ui/Shell.kt` (`FullPage`), `ui/Kit.kt` (`MessageText` link opens the Page view).
- **Work:**
  - Explore (search bar, Favourites cards, Announced now)
  - the Pages search page
  - the Page view with its top bar and states
  - Your Pages with sharing status, Edit Page and Remove from the network
  - the publish guide
  - Pages settings, with only the items that work today
- **Accepted when:**
  - Nearby (nodes) is in You › Network, and Explore holds only Pages
  - a `maarse://` link in a chat opens the Page view, and Back returns to the chat
  - the word "Sider" no longer appears in `da.json`
- **Tests:** `PagesImportTest` passes; add tests for search grouping and the thumbnail colour from the address.
- **Status (Android):** `working copy`, seen on a phone: Explore start with search, favourites and "Announced now", Pages settings (feed All/Favourites/Off, clear Recently visited). Not done: the reading and publishing guides, and the offline and notify switches (they need host logic).

### Stage 6: Sounds and tones

- **Files:** `ui/SoundSettings.kt`, `ui/TonesUi.kt`, `Sounds.kt`, `Tones.kt`, `Notify.kt`, `ui/Me.kt` (Notifications row).
- **Work:**
  - Notifications and sounds: Who makes the sound, kind rows (Simple 4, Advanced 8 as far as the phone supports them today), Calls, My tones
  - the kind page
  - the one tone picker
  - the tone designer (6 steps per page, limit meter, name counter, Save as copy, Start from built-in)
  - Radio tones as the beeper page
- **Data model:**

  ```kotlin
  enum class Who { PHONE, RADIO, BOTH }          // prefs "snd.who": the choice on the front page
  data class KindSound(val tone: String,          // "mt:<id>" | "uri:<…>" | "none"
                       val who: Who?,             // null = inherits the front page
                       val radioTone: Int?,       // only when tone is a phone sound
                       val vibrate: Boolean, val dnd: Boolean)
  fun effective(kind): Who                        // alarms: RADIO -> BOTH; no radio or beeper off -> PHONE
  ```

  An own choice equal to the inherited value is stored as null. There is no "Standard" value.
- **Accepted when:**
  - only Phone, Radio and Both are offered (alarms: Phone and Both)
  - "Own choice" and "Reset all to …" work
  - the radio's per-kind tone and the phone channel follow the effective choice
  - play buttons show Sending to the radio, Played and the error state
- **Tests:** `TonesTest` gets cases for the grid with 6 steps per page and the limit; add a test for `effective()` over every kind, front-page choice and radio state.
- **Status (Android):** `working copy`, seen on a phone. Notifications and sound has "Who makes the sound?" (Phone, Radio, Both; shown only when the radio has a beeper), a sheet per kind (the phone's sound, silent, own tones, built-in tones, the phone's sounds, an audio file) and "Reset all to the phone's sound". Tones (`PhoneTonesPage`) keeps up to 5 own tones drawn in the same grid as the radio tones; each is written as a WAV file in the phone's Notifications folder so Android can use it (`PhoneTones.kt`, tested in `PhoneTonesTest`). Not built: vibration and volume per kind, and the radio beeper's volume and off switch (they need firmware).

## Testing

| Check | How |
| --- | --- |
| Unit tests | `android/app/src/test/java/dk/maarse/app`, run with `./gradlew testDebugUnitTest` in `android/` |
| Build | `./gradlew assembleDebug` |
| Language files | `python tools/i18n_check.py` and `python tools/i18n_check.py --missing` for new texts without Danish |
| Documentation | `python tools/docs_check.py --no-settings` |
| On the phone | Install the debug build. For every screen of the stage, check: light and dark; the largest system font; Simple and Advanced; no radio, radio connected, and no internet; touch targets with the layout inspector; TalkBack labels on icon buttons. Keep the screenshots with the stage's notes |

Status labels in the documentation follow [the index](../index.md#status-labels): a stage is `working copy` until a release and `bench-tested` only after the phone checks.

## Web client parity

**Status:** `working copy`. Both sides have the four places and the same You tree; this was found by reading both codebases on 2026-12-19 and seeing both in Chrome and on a phone. It is **not** verified row by row on both sides: see the [parity matrix](parity-matrix.md) for each feature and its verdict (level or check). CLAUDE.md requires the Android app and the PC web client (`maarse-client`, served by `maarse-host`) to stay level; the owner chose to build Android first.

What the web client must follow, stage by stage:

| Android stage | Web client change |
| --- | --- |
| 1 Theme and components | The same colour tokens, both themes, motion and reduced motion. Row, banner, sheet, dialog, segmented control and empty-scene styles in `maarse-client/index.html` |
| 2 Shell and Chats | The places become Chats, Map, Explore and You (today `data-tab` chats, map, nodes, settings). One banner in Chats. New chat as a dialog with the same choices |
| 3 You, Radio and Network | The settings views (`data-view` profile, radio, network, account, notifs, appearance and others) reorganised into the same tree and names. Search with paths |
| 4 Guides | The same guides and step logic, from the shared rules in [who is the node](../concepts/who-is-the-node.md) |
| 5 Explore and Pages | Explore with Favourites and Announced now, the Page view states, Your Pages and the publish guide. The web client is often the host, so "this computer" is the first host choice there |
| 6 Sounds and tones | Notifications and sounds with Who makes the sound, the tone picker and the designer. The PC plays tones in the browser and on the radio; it has no phone ringtones, so "From the phone" becomes "Choose a sound file" |

How:

- Use the same English texts, so `i18n/da.json` serves both.
- Follow the same sitemap and the same 20 rules. Use the PC's space for side-by-side panes, not for different content.
- `tools/client_browser_test.mjs` and `tools/client_syntax_test.mjs` must pass.
- The simulated phone in `docs/denmark/phone-app` is checked with `tools/phone_parity_test.mjs`. That test covers commands, not layout. Update the simulated phone's screens when the web client's change.
- Track parity in the [parity matrix](parity-matrix.md); the table below gives the state per stage.

| Stage | Android | Web client |
| --- | --- | --- |
| 1 Theme and components | built (working copy) | built (working copy), look to check |
| 2 Shell and Chats | built (working copy) | built (working copy), seen in Chrome |
| 3 You, Radio and Network | built (working copy) | built (working copy), most rows still to check |
| 4 Guides | built (working copy) | built (working copy); channel guide tried in Chrome |
| 5 Explore and Pages | built (working copy) | built (working copy), seen in Chrome |
| 6 Sounds and tones | built (working copy) | built (working copy), to check |

## Documentation to update

Per the [documentation rule in AGENTS.md](../../AGENTS.md), each stage updates the pages that describe what changed:

- the user guide pages in [docs/user](../user/README.md) (tab names, where things are)
- [GUIDE.md](../GUIDE.md) (Android sections)
- the HTML manual `docs/manual/index.html`
- the README where it names tabs or screens

The older [Redesign C specification](../redesign-c-spec.md) describes the previous tab layout (Chats, Map, Nodes, Mesh). For Android, it is replaced by this plan and the design direction.
