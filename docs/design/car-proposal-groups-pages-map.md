# Android Auto: encrypted Groups, Pages and Map settings (proposal)

Status: Pages (b) built 2026-12-20; groups (a) and map settings (c) are still proposals. Rule for the car: only what works in the car is shown; setup and management stay on the phone and are not mentioned. Messaging is never removed (see CLAUDE.md).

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

**Decision (2026-12-20): INCLUDED. Built; not yet seen on a head unit.** The first recommendation here was to leave Pages out; the user overruled it.

Built (`CarPagesBrowse.kt`, `CarPageText.kt`): a **Pages** row under You (next to Tools). It opens one list of pages already on the phone: favourites' front pages first (subtitle "Favourite"), then the other pages kept offline ("Saved"); a page with a notice board says so. Opening a page shows its text in a `MessageTemplate`, a few lines per screen with Previous / Next and "(2/5)" in the title (a `MessageTemplate` is allowed while driving; `LongMessageTemplate` was not used because its driving restrictions were not checked). At most 12 screens; if the page is longer the last screen ends with "…". The text is made by the phone's own Mu parser (`muParse`) and title code (`Pages.title`): markup, colours and emphasis removed, pictures shown as "[picture: caption]", tables as "first cell: Head value, Head value" lines, notice board notes as "name: text". Links: a "Links (n)" button in the page header lists only links whose target page is already kept on the phone; a tap shows that page. Links to pages that are not kept, anchors and web addresses are left out, so nothing is requested over LoRa from the car.

Not in the car: typing or choosing an address, forms, writing on boards, editing or creating pages, saving or favouriting (all stay on the phone), fetching a page that is not kept, pictures. No read-aloud button: the Car App Library has no read-aloud action for a message or list template (only conversations get one), so none was added; messages keep theirs.

Risks left: tables with many columns are flattened and can lose meaning; a page with only pictures shows "[picture]" lines; long pages are cut at 12 screens. Unit tests cover the text conversion and the cutting (`CarPageTextTest`).

## (c) Map settings

**Recommendation: include read-only status; no layer menu.**

What the car map already offers (`CarMap*.kt`, `CarMapController.kt`): pan, zoom in/out, recentre; nodes and friends; war driving cells and the live trip line (record button on the map strip, hidden when the phone has no war driving setup); the shared map layer when it is on (`SharedMap.on`, `shared()` in the controller); offline map state; "next repeater" and "scan while war driving" toggles under Tools > War driving. The phone's layer sheet (`ui/Map.kt`: War driving, Shared map, APRS stations, Cells, Route, Offline map) is a settings screen that belongs to the parked phone.

Proposed rows (one list, "Show on the map", reachable from the map strip or Tools):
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
| Pages | **Included, built** (kept pages as text, offline links only) | M |
| Map settings | Include four toggles, nothing else | S |
