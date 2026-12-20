# Android Auto: encrypted Groups, Pages and Map settings (proposal)

Status: Pages (b) was tried 2026-12-20 and removed again; map settings (c) built 2026-12-20 as Menu > Map, not seen on a head unit; groups (a) is still a proposal. Rule for the car: only what works in the car is shown; setup and management stay on the phone and are not mentioned. Messaging is never removed (see CLAUDE.md).

Template limits that shape all three: list screens hold only as many rows as `ConstraintManager.CONTENT_LIMIT_TYPE_LIST` allows (about six while driving, more when parked); no free typing while driving (voice reply and quick replies only); `ParkedOnlyOnClickListener` for actions that need attention; no images in rows beyond small icons; no web or markup rendering. Each screen below is a single list or message template.

## (a) Encrypted Groups

**Recommendation: include, read and reply only.**

What exists: `Node.isGroup` and `PrivateGroups` mark group chats; `CarMessagesScreen` builds `ConversationItem`s with `setGroupConversation(c.group)`, and `CarInbox.conversation` already runs group text through `PrivateGroups.display`. So a group chat that is in the phone's chat list should already appear in the car with reading aloud, voice reply and quick replies. To verify on a real head unit (not yet checked): that group chats are not filtered out by `CarInbox.order`, that the title is the group name, and that sender names inside a group are read aloud.

Proposed screens/rows:
- Chats list: no new screen. Groups sit among the other conversations, unread first, with the existing quick-reply button.
- Optional, small: a "Groups" marker in the row subtitle ("Group · 4 members") so the driver knows who hears a reply.
- Invitations ("Join this group?") and the membership/ask bubbles are shown as plain text lines, not as actions. Joining, creating, inviting, removing members and leaving stay on the phone (`PrivateGroupsUi.kt`) and are not offered or mentioned in the car.

Effort: S (verification plus a subtitle; M if group name or sender reading needs work).
Risks: a reply goes to every member, so the quick-reply toast should say "Sending to <group>" (it already uses the title). Group history is signed and may be long, so keep the existing five-message window. A pending invite line could be read aloud as a link: use `PrivateGroups.display` for it too.

## (b) Pages (maarse:// pages)

**Decision (2026-12-20): NOT in the car.** Pages were tried as text in a `MessageTemplate` (a few lines per screen, Previous / Next, offline links only) and found unusable, so the code was removed (`CarPagesBrowse.kt`, `CarPageText.kt`, the You > Pages row). Pages stay on the phone and the PC client.

Idea kept, parked only: draw a page as an image on the map surface, like the experimental tools. It needs a check of Google's template and driving rules before anything is built.

## (c) Map settings

**Built 2026-12-20 (not seen on a head unit).** The map's panel is one row (plus the sensors handle); the "Show on the map" row and the strip's record button are gone. The top-left strip has only Messages and Menu. Menu (Contacts, Map, Emergency message, Are you OK?, Radio and settings) > Map opens one list: switches Shared map (`SharedMap.on`), War driving (`History.showCoverage`, the phone's own switch) and Route (the car's own switch, on by default; shown only while war driving is on), then Start/Stop war driving (hidden when no war driving equipment is set up) and War driving options (report, scanning, next repeater). Radio and settings holds Network, Radio, Tools (Scan, Spectrum, Signal, DHT) and Settings. War driving and Route appear only where the car can drive (`CarMap.overlays`). APRS is not offered: the car map does not draw APRS stations. Every switch redraws the map at once. Like the phone, the cells and the route are drawn only while the War driving layer is on (off by default); starting a trip in the car switches it on. The text below is the original proposal.

**Original recommendation: include read-only status; no layer menu.**

What the car map already offers (`CarMap*.kt`, `CarMapController.kt`): pan, zoom in/out, recentre; nodes and friends; war driving cells and the live trip line (Start/Stop war driving in Menu > Map, hidden when the phone has no war driving setup); the shared map layer when it is on (`SharedMap.on`, `shared()` in the controller); offline map state; "next repeater" and "scan while war driving" toggles under Map > War driving options. The phone's layer sheet (`ui/Map.kt`: War driving, Shared map, APRS stations, Cells, Route, Offline map) is a settings screen that belongs to the parked phone.

Proposed rows (one list, now Menu > Map):
- Shared map: toggle (already supported by the controller, only the switch is missing).
- War driving cells: toggle (`History.showCoverage`); shown only when war driving works in this mode (`CarMap.warDriving`).
- Route: toggle, same condition.
- APRS stations: toggle only when a gateway exists; otherwise not shown.
Not in the car: offline map download or choice, war driving settings and equipment, legend sheets.

Effort: S (one list screen of up to four toggles, like `CarNotificationsScreen`).
Risks: more layers draw more on a small map, so default stays as the phone has it; the controller redraws on `SharedMap.on` already, but toggles for cells/route must trigger `map.draw()`; the template limit applies to the row count (four rows fit).

## Summary

| Area | Recommendation | Effort |
|---|---|---|
| Groups | Include (read, read aloud, reply); verify only | S |
| Pages | **Not in the car** (tried as text, unusable; image idea parked) | – |
| Map settings | **Built**: up to three toggles (shared map, war driving, route) | S |
