# Design review verification: PC web client

Checked against [review-findings-a.md](review-findings-a.md) (A) and [review-findings-b.md](review-findings-b.md) (B). The judgement is based on the screenshots `<view>-1400-final.png` (real data, live app). The 1000 px captures were also checked for network, status, diag, service and batch. Fault numbers refer to the view's list in A or B. "S" plus a number is a shared fault (S1–S6 in A, S7–S13 in B). As in the first round, only what fits in the window was judged.

## Shared faults

- **S3 remains (1000 px):** the badge "13" under "Profil og konto" still drops onto its own line in the Dig card.
- **S12 remains:** two stacked badges ("3" and "11/12/13") sit on the Chats icon. At 1000 px they cover the icon in the collapsed rail.
- **S6 remains:** card widths still differ. Netværk, Status, Diagnostik, Værtstjeneste and Trafik reach ~1380 px. Advarsler, Nødbesked, Ændr flere repeatere, Forbindelser, Overblik and MeshCore stop at ~1295 px. Radioer and Profil stop at ~1318 px, Dine sider at ~955 px.
- **New: two fold styles.** "▶ Detaljer" is small and bold on Netværk, Status, Diagnostik and Værtstjeneste. It is larger and regular weight on Trafik, Dine sider, Del Må:rse, MeshCore-opsætning, MeshCore ("Indtast nøgle", "Afsendelsesindstillinger") and Advarsler ("Udsted en advarsel"). Use one fold component.
- **New: inner scroll area.** Radioer, Forbindelser, Profil og konto and I nærheden scroll inside the content pane, with a second scrollbar and extra padding. That is why these cards are narrower.
- **New: the battery value jumps (check).** The "Radio" row in the Dig menu shows 75 %, 82 %, 88 %, 92 % and 93 % in captures taken minutes apart. The naboer count jumps between 2 and 4. On Status at 1400 px, the page says 93 % while the menu says 82 %. Two radios may be mixed into one value, or the menu and the page may read different sources.
- **S2 remains in Chats:** MeshCore rows use "15:23", while Må:rse rows use "14. dec. 12.29".
- **The word "node" is still visible:** in "som denne node har hørt" (Netværk), "Alt, hvad din node …" (Aktivitet), "Administratorer af denne node" (Radioer), "228 noder hørt" (Overblik) and "Offentlige backbone-noder" (Forbindelser).

## Per view

### network: good enough: yes
FIXED: 1, 2, 3, 4, 5, 6, 7, 8 (one status card with 3 lines and "Opdatér nu", everything else under Detaljer). The 1000 px capture is clean.
REMAINS: the "Sidste besked modtaget …" line is missing. The subtitle "Personer og repeatere, som denne node har hørt" uses "node".
NEW: the "Detaljer" card touches the card above it with no gap (y≈608).

### status: good enough: yes
FIXED: 1 ("93 % – lader"), 2 (one "Kort fortalt"), 3 and 5 (folded under Detaljer).
REMAINS: 4: "Vis radio: Denne radio" shows with only one choice. The top plain line ("Radioen er forbundet og virker", "Sidst hørt …") is missing. The voltage "4.06 V" sits under the bar with a decimal point: move it to Detaljer or write "4,06 V".
NEW: the page says 93 % while the menu says 82 % (see the shared note).

### diag: good enough: yes
FIXED: 1, 2, 3, 5, 6, 7 (one card "Kan jeg nå en person?" with a picker and "Test forbindelsen", the rest under Detaljer). The 1000 px capture wraps cleanly.
REMAINS: 4, partly: "Findes der ingen rute endnu, søges der først efter en (bruger lidt sendetid)" is still technical. Drop it, or move it to Detaljer.
NEW: "Skriv en adresse" is a bold card-like row with no ▶ or chevron, unlike the "Detaljer" fold under it. The header subtitle repeats the card title.

### service: good enough: yes
FIXED: 2, 3, 4, 5 (Status shows "kører på denne computer, version 0.9.47", Internet/Radio in plain words, the log under "Vis log (til support)"). The 1000 px capture is clean.
REMAINS: 1, partly: the answer is a table row, not a headline sentence. The buttons sit in a separate "Styring" card, and they still say "Genstart værten" / "Stop værten" ("værten" is jargon). Write "Genstart" / "Stop Må:rse".
NEW: "Stop værten" is filled salmon with no visible confirm step.

### radio (Radioer): good enough: no
FIXED: 2, partly (the Baudrate field shows a grey "115200"), but the "Standard 115200." hint below it stays.
REMAINS: 1 (the raw lines "tcp out nj01.dk.eu.maarse.dk:4242 · oppe 4 min · ind 40 / ud 77 …" and "serial COM7 · … SNR 11 dB", the title "Forbundne radioer"), 3 (the 3-line help about RAK WisMesh Tag/Radiotoner/double-click), 4 ("Gem og genstart værten" + "Genstart uden ændringer"), 5 ("Administratorer af denne node" in plain view), 6 (the lone "Opdatér").
NEW: the inner scroll area and the narrower card. The headings "LoRa-radio (seriel)" and the hint "Node med modemfirmware." are jargon. The beep checkbox sits right of the label with its help text under it, unlike the switches elsewhere.

### alerts (Advarsler): good enough: yes
FIXED: 1, 2, 3, 4, 5 ("Her vises kun officielle advarsler.", "Ingen advarsler lige nu.", the issue form folded under "Udsted en advarsel (kun for udstedere)").
REMAINS: none of the listed faults.
NEW: the intro line sits outside any card. The fold label is larger and regular weight (the shared fold note). The cards stop at ~1295 px.

### activity (Aktivitet): good enough: no
FIXED: 1 (no repeated English errors visible), 2 ("Hørte 124 radioer" folds the heard rows), 3 (no red rows visible).
REMAINS: 4 ("Node 095cc5f3 (protokol v2, højst 142 bytes pr. besked)" is shown **twice**, "2 forbindelse(r) oppe", "Historik på værten"), 5 (monospace times with seconds, "15.54.08").
NEW: the "▶ Hørte 124 radioer" row is unstyled. It has no icon and no row background, it is flush left in a larger font, and it breaks the list card. The filter chip "Routing" is English. The subtitle "Alt, hvad din node …" uses "node".

### announces (Annoncer): good enough: yes
FIXED: 1 (one row per node), 2 ("har sider", "deler position", "direkte", "for 5 min. siden"), 3, 4 ("‹ I nærheden"), 5 (the lone chip is gone).
REMAINS: 6: the rows are still ~65 px with ~15 px bold names and reach the page edge, while the search field is half-width. Not checked: whether the star has a tooltip.
NEW: none. "1 hop" is still jargon for ordinary users.

### emergency (Nødbesked): good enough: yes
FIXED: 2 (a large full-width button with the 112 line above it), 3 ("Hvem får beskeden?"), 1, partly (the message preview "NØD! Min position kendes ikke." is shown).
REMAINS: 1: only "#nød" is listed. If favourites also get it, list them. 2: the button is salmon, not a clear red. Not checked: whether a "Send nu?" confirm step exists.
NEW: the heading "Det står der" reads oddly. Write "Beskeden".

### sharepages (Dine sider): good enough: yes
FIXED: 1 (one "Deling" card: "Andre kan ikke læse dine sider endnu."), 2 ("Åbn indstillingen for rolle" + "Denne side ændrer ikke noget"), 3 ("Dine sider", "Sider, andre kan læse", "‹ Udforsk"), 4 ("Sidens navn, fx nyheder"), 6 ("Du har ingen sider endnu" first).
REMAINS: 7: the cards stop at ~955 px at 1400. 5, partly: "Importér filer" / "Importér en mappe" are outline buttons, while "Sådan virker deling" is plain text in the same row.
NEW: two "Detaljer" folds in two cards, in the large fold style. "Skift dens rolle i rolleindstillingen" is still technical.

### batch (Ændr flere repeatere): good enough: yes (as an expert page)
FIXED: 4 ("Nye områder", "Områder, adskilt af komma …", "Send kun beskeder videre i disse områder"), 6 ("Vælg repeatere først"), 2, mostly (the extra card is gone).
REMAINS: 1 (shown while "Avanceret visning" is off), 2, partly ("op til 10" in the subtitle and "(0 af 10 valgt)"), 3 ("Repeater 4391" has no place, last-heard time or admin sign), 5 (the checkbox labels are ~15 px against ~13 px text).
NEW (1000 px): the intro line leaves "til den." alone on the second line. The intro sits outside a card. The list shows 1 repeater at 1400 px and 2 at 1000 px (data, or a list that grows on refresh).

### traffic (Trafik og fejlsøgning): good enough: yes (as an expert page)
FIXED: 1 (one line: "Viser, hvad Må:rse sender og modtager. Beskedteksten gemmes ikke."), 2, 4 ("Se hvorfor en besked ikke kom frem" + the Rute tip).
REMAINS: 3 ("Vis trafik" is still a checkbox, not a switch), 5 (shown in Enkel visning), 6 (the card is ~1380 px wide, while batch from the same menu is ~1295 px).
NEW: the "Detaljer" fold is in the large style.

### shareapp (Del Må:rse med en telefon): good enough: no
FIXED: 2 (the path is under Detaljer), 3 (the heading "Appen til telefonen").
REMAINS: 1: still a dead end ("Ikke på denne computer endnu. Senere versioner af Må:rse får den med.") with nothing to do. Show a link or QR code to the download, or hide the row. 4: the menu label is "Del Må:rse med en telefon" at 1400 px and "Del Må:rse med telefon" at 1000 px.
NEW: no back link in the header, unlike the sibling pages. The page looks almost empty.

### meshcore-setup (MeshCore-opsætning): good enough: yes
FIXED: 1 ("● MeshCore virker"), 2 ("Server", "Den server, der forbinder dig med MeshCore."), 3 (the key is folded), 4 (one button).
REMAINS: 1, partly: the status comes after the heading and its explanation. Put "MeshCore virker" first, maybe with "forbundet til nj01".
NEW: the order is fold, button, fold ("Detaljer", "Åbn MeshCore", "Hent fra MeshCore"). "Hent fra MeshCore" does not say what it fetches. The card has a highlighted (bluish) border unlike other cards. The subtitle "Virker MeshCore?" is a question.

### node: good enough: no (still not judged)
`node-1400-final.png` again shows the I nærheden list, not one node's page. It needs a capture with a node opened. Judged as the list (mcnodes):
FIXED: mcnodes 1 (sorted by last heard, unheard rows hidden), 2 (MeshCore rows shown), 6 ("174 radioer").
REMAINS: 3 (the HOP/SIGNAL columns, "–" for every Må:rse row), 4 ("Annoncer", "Annoncér nu", "Annonce", "Scan nu"), 5 (the "MeshCore" chip and the "Vis MeshCore" checkbox).
NEW: the column header "LAST HEARD" is English. The kinds show in caps ("PERSON", "CHAT", "RUM"). Flag emoji render as the letters "DK". Inner scroll area.

### bluetooth (Bluetooth): good enough: no
FIXED: 3 (the heading "Bluetooth på radioen").
REMAINS: 1 and 2: the page is still one sentence, "Bluetooth-koden og -navnet sættes på selve radioen. Forbind direkte til radioen over USB eller Bluetooth …", while the radio is connected to the host over USB (the menu says "88 % · 2 naboer"). It shows no name, no code and no "Forbind" button. Read them through the host, or hide the row.
NEW: none.

### connections (Forbindelser): good enough: no
FIXED: none.
REMAINS: 1 (all expert fields in Enkel visning), 2 (the 5-line English role paragraph "Anchor is the default for a host on a computer …"), 3 ("Del ikke anonyme tal" double negative with a 5-line text), 4 (empty "Send selv hver (timer)", "Forbind til", "Min offentlige adresse", "DHT-seeds"; "Standard …" hints), 5 (the subtitle "… Gemmes i settings.txt; værten genstarter ved gem").
NEW: "fjerne peers" (English). The heading "Routing-rolle" is mixed. Inner scroll area.

### overview (Overblik): good enough: no
FIXED: none.
REMAINS: 1 (the MeshCore card has a highlighted border, and its heading sits ~5 px lower, y≈284 against ≈279), 2 ("maarse-host · 2 internet links · postkontoret gemmer 100 beskeder"), 3 ("0b9dfff4… · 3 enheder" in monospace), 4 (the Tip card with shortcuts), 5 (nothing about unread chats or alarms).
NEW: "Forbundet · 228 noder hørt" ("noder"). The button "Sådan forbinder denne computer" is a sentence.

### profile (Profil og konto): good enough: no
FIXED: 1 ("2 andre enheder").
REMAINS: 2 ("Dig / FullTurtlePC" has 2 lines, the others 1), 3 ("Hvad er min adresse?" is a bold full-width card with no chevron), 4 ("Bær beskeder for andre" and "Radioen flytter sig" under POSITION; the hint is cut with "…"), 5 ("Del min position" shows "Fra" while the rows below use switches), 6 (the address appears 3 times: the Dig card, "Adresse 0b9d…54 · 3 enheder" and "Din adresse").
NEW: inner scroll area; the cards stop at ~1318 px.

### chat (public channel): good enough: no
FIXED: 1, partly (the separators say "12. december"), 2, partly ("ikke hørt", "Dig:", "+ Deltag i en MeshCore-kanal" in Danish).
REMAINS: 1 (the bubbles still say "14. dec. 12.29", not just the time), 3 (the status is still on the name line: "~TestPhoneA71 · ikke h…", "Uden navn · b98f · ikke …"), 4 ("Uden navn · 4262" plus the mail icon on 4 bubbles in a row), 5 (the hop chips and the area on every bubble), 6 ("0/190" always shown), 7 (the top separator is half hidden under the header), 8 (the full "63369c1e62dd4450a862c807bcb4b826" in the info panel). S2: "15:23" against "18. dec. 18.30" in the list.
NEW: the list preview "Are you OK? has ended. I am fine. No more…" looks like an untranslated system text (check whether it is user text). The preview "voice.c2 (1 KB, audio/x-codec2)" shows a raw file name and MIME type. Write "Talebesked (1 KB)".

### meshcore (MeshCore start page): good enough: yes
FIXED: 1 ("Afsendelsesindstillinger" folded), 2 ("Skriv til en person i nærheden" + the "Indtast nøgle" fold), 3, 4 ("Dine kanaler står til venstre."), 5 ("+ Deltag i en MeshCore-kanal").
REMAINS: none of the listed faults.
NEW: "Dine kanaler står til venstre." sits last, under the fold. Put it under the heading, or drop it. Buttons in two sizes: the filled, tall "Deltag i kanal" and the small outline "Skriv til en person i nærheden". The cards have a highlighted border unlike Må:rse cards. The folds are in the large style.

## Summary

| View | Good enough |
|---|---|
| network | yes |
| status | yes |
| diag | yes |
| service | yes |
| radio | no |
| alerts | yes |
| activity | no |
| announces | yes |
| emergency | yes |
| sharepages | yes |
| batch | yes (expert) |
| traffic | yes (expert) |
| shareapp | no |
| meshcore-setup | yes |
| node | no (not captured; list has faults) |
| bluetooth | no |
| connections | no |
| overview | no |
| profile | no |
| chat | no |
| meshcore | yes |

12 yes, 9 no. The views that were reworked (network, status, diag, service, alerts, announces, traffic, meshcore) went from no to yes. Overblik, Forbindelser, Radioer and Profil show no change, or almost none.

## Round 3

Judged from `<view>-1400-r3.png` and `<view>-1000-r3.png` (real data) against the round 2 remarks above. Only the 9 "no" views were checked again.

### Shared faults (round 3)

- **S3 remains (1000 px):** the badge "15" under "Profil og konto" still drops onto its own line in the Dig card.
- **S12 remains:** the Chats item still carries two stacked badges ("3" green, "15" purple). On the collapsed rail at 1000 px they sit on top of the chat icon and hide most of it. Use one badge (the total, or unread chats only).
- **Battery value still jumps:** the "Radio" row in the Dig menu shows 75 % (radio, activity, shareapp, node, profile, chat, bluetooth-1000) and 88 % (bluetooth-1400, connections-1400, overview-1400) in captures taken close together.
- **Menu label changes with state:** at 1000 px the row says "Del Må:rse med telefon" when not selected and "Del Må:rse med en telefon" when selected (shareapp-1000). Use one text.
- **Sensorer subtitle flickers:** "Dine sensorer og deres alarmer" in radio-1400, "3 sensorer" everywhere else (probably the text before data loads). Keep one or the other.
- **Inner scroll area** remains on Radioer, Forbindelser, Profil og konto and I nærheden (second scrollbar inside the content pane).

### radio (Radioer): good enough: no
FIXED: 3 (the RAK/Radiotoner/double-click help is gone), 4 partly ("Genstart uden ændringer" is gone), 5 ("Administratorer" is folded), 6 (the lone "Opdatér" is gone), "Node med modemfirmware" is now "En radio med modemfirmware".
REMAINS: 1: the title is still "Forbundne radioer", and the rows still show raw text after the name: "Backbone (TCP) tcp out nj01.dk.eu.maarse.dk:4242" and "LoRa-modem (USB) serial COM7". Write "Internet: forbundet til nj01" and "Radio på USB (COM7): forbundet", move the raw text to Detaljer. 2: "Standard 115200." under the Baudrate field; Baudrate should be under "Mere" in Enkel visning. 4: the button still says "Gem og genstart værten" (write "Gem"). The Regioner hint still says "Noden videresender kun kanalbeskeder …" ("node").
NEW: two folds called "▶ Detaljer" on one page (one inside "Forbundne radioer", one as its own card under the USB card). Rename the second one or merge them. The page title is "Radioer" but the back link says "‹ Radio". At 1000 px nothing wraps badly.

### activity (Aktivitet): good enough: no
FIXED: 4 partly (the node line is shown once with "×2" instead of twice), 5 partly (times are "16.19" without seconds), "Routing" chip is now "Ruter", the subtitle no longer says "node".
REMAINS: 4: "2 forbindelse(r) oppe." (write "2 forbindelser"), "Historik på værten: 55 beskeder (gemmes i 90 dage)" ("værten"). 5: times are still monospace. The "▶ Hørte 124 radioer" row is still unstyled: no icon, no row background, larger font, flush left, unlike the rows around it.
NEW (regression): the first row is now **English**: "Node 095cc5f3 (protocol v2, max. 142 bytes per message) ×2". Translate it, and drop it from the simple list (protocol version and byte size are expert info). "Forbundet til Må:rse." and "Forbundet via maarse-host" are two rows saying the same thing; "maarse-host" is a host name.

### shareapp (Del Må:rse med en telefon): good enough: yes
FIXED: 1 (a QR code, the line "scan koden med telefonens kamera og hent Android-appen", the link and "Kopiér"), 4 partly (see the shared menu label note).
REMAINS: none that block. The page has no back link, but it is a top-level menu entry, so that is acceptable.
NEW: the link is shown as raw monospace "https://github.com/maarse-dk/maarse/releases/latest". Fine as a fallback; could be smaller/grey. The card stops at ~1295 px.

### node (I nærheden list; one node's page still not captured): good enough: no
`node-*-r3.png` again show the I nærheden list, not one node's page. Judged as the list.
FIXED: "LAST HEARD" is now "SENEST HØRT".
REMAINS: 3: SIGNAL shows "–" for every Må:rse row; "0 dB", "-2 dB", "+12 dB" with bars is jargon (bars alone are enough). 4: the four buttons "Annoncer", "Annoncér nu", "Annonce", "Scan nu" are still in one row, three of them nearly the same word. Keep one ("Vis mig for andre") in Enkel visning. 5: the "MeshCore" chip and the "Vis MeshCore" checkbox do the same job. Kinds still in caps ("CHAT", "PERSON", "RUM"). Flag emoji still render as small letters "DK" before names ("DK Aarhus Chat", "DK 9270 Zepsus").
NEW: at 1000 px the NETVÆRK column (MESHCORE/MÅ:RSE) disappears, so the network of a row cannot be seen at all; keep a small colored dot or the avatar color. The "Personer" tab is selected but the list includes chat rooms ("RUM") and channels. The header says "175 radioer" over a list of people and rooms.

### bluetooth (Bluetooth): good enough: yes
FIXED: 1 and 2: the card now says why nothing is shown ("Denne radio bruges gennem Må:rse på denne computer, så dens Bluetooth-navn og -kode kan ikke læses herfra …") and offers "Åbn Radioer".
REMAINS: still nothing to do on the page; hiding the menu row when the radio is on USB would be cleaner.
NEW: word order: write "så dens Bluetooth-navn og -kode ikke kan læses herfra". The text is 2 lines at 1400 and 3 at 1000; shorter would help ("Navn og kode kan kun ses, når du forbinder direkte til radioen.").

### connections (Forbindelser): good enough: no
FIXED: 2 (the English role paragraph is gone, the role choice is "Klient (videresender ikke)" with "Standard passer til de fleste" and a "Mere" fold), 3 ("Del anonyme tal" with a 2-line plain text), 5 (subtitle "Alt, der ikke er radioen. Gem genstarter Må:rse."), "Routing-rolle" is now "Rolle i netværket".
REMAINS: 1: with "Avanceret visning" off, the page still shows every expert field: "Send selv hver (timer)" with "0,25 til 64. Tomt bruger standard for rollen", "Lyt på" with "Standard 127.0.0.1:4242. Vælg en grænseflade …", "Forbind til", "Min offentlige adresse" with "gør værten til en DHT-node", "DHT-seeds". In Enkel visning show only Rolle, "Offentlige backbone-servere" and "Del anonyme tal". 4: placeholders say "host:port" (English) while the hints say "vært:port".
NEW: "Offentlige backbone-servere" has no help line, unlike the rows around it. "hvilke pakker" in the anonymous-numbers text is jargon (write "hvilke radioer den hører"). The two checkboxes sit right next to each other with no gap between rows.

### overview (Overblik): good enough: yes
FIXED: 3 (the address is gone, only "3 enheder"), 4 (the Tip card is now one quiet line of shortcuts), 5 ("3 ulæste beskeder" card), "228 noder" is now "230 radioer hørt", the button is now "Forbind denne computer".
REMAINS: 1: the MeshCore card still has a brighter (bluish) border than the Må:rse card next to it; the headings are now level. 2: "maarse-host · 2 internetforbindelser · postkontoret gemmer 100 beskeder" (host name and post office detail; move under Detaljer or drop).
NEW: "Forbind denne computer" under "Online, radio i luften" reads as if the computer is not connected; write "Sådan er den forbundet" or drop it. The "3 ulæste beskeder" card has no chevron, so it is not clear it can be clicked. "3 enheder" is larger than the name line below it. Nothing about alarms (fine if there are none).

### profile (Profil og konto): good enough: yes
FIXED: 3 ("Hvad er min adresse?" now has a chevron), 6 mostly (the address shows in the content once, "Din adresse 0b9d…54 · tryk for at kopiere", plus the Dig card), "Bær beskeder for andre" is no longer under POSITION.
REMAINS: 2: the first device node says "Dig / FullTurtlePC" on 2 lines, the others 1 line. 5: "Del min position" shows the text "Fra" while every row below it has a switch. 4 partly: at 1000 px the "Brug denne enheds position" hint is cut with "…".
NEW: "3 enheder" under the "Sikkerhedskopieret" pill repeats what the diagram above already shows (Denne enhed + 2 andre enheder). "Del batteri og oppetid" sits under POSITION (cut at the bottom edge); it belongs elsewhere.

### chat (public channel): good enough: no
FIXED: 1 (bubbles show only the time, "18:00"), 3 (no status on the name line), 4 partly (several messages in a row from one sender are grouped, name shown once), 8 (the info panel shows "63369c1e…b4b826" with "Kopiér adresse"), S2 (list times are "16:15" today, "tirs."/"fre." this week, "24. nov." older, on both Må:rse and MeshCore rows), the preview "Are you OK? has ended…" is now Danish.
REMAINS: 4: the mail icon still follows every sender name with no explanation. 5: "1 hop"/"2 hop" chips and the area ("Nordjylland", "Danmark") still show on most bubbles; hide them behind a tap or show them only in Avanceret visning. 6: "0/190" is always visible next to Send; show it only near the limit. 7: not judgeable (the capture is scrolled; the top shows a cut bubble "22:11").
NEW: the list preview for "Uden navn · 5517" is the English word **"File"** (the voice message). Write "Talebesked" or "Fil (1 KB)". The preview "Er du okay? er slut." has a lowercase "er" after the question mark (write "«Er du okay?» er slut."). At 1000 px the list and bubbles wrap cleanly; the only rail problem is S12.

### Summary (round 3)

| View | Round 2 | Round 3 |
|---|---|---|
| radio | no | no |
| activity | no | no |
| shareapp | no | yes |
| node | no | no |
| bluetooth | no | yes |
| connections | no | no |
| overview | no | yes |
| profile | no | yes |
| chat | no | no |

Of the 9: 4 yes, 5 no. All 21 views: 16 yes, 5 no.

## Round 4

Judged from `<view>-1400-r4.png` and `<view>-1000-r4.png` (real data) against the round 3 remarks. Only the 5 "no" views were checked again.

### Shared faults (round 4)

- **S12 fixed at 1000 px:** the collapsed rail now shows one small "3" badge and a small dot; the chat icon is visible. **Remains at 1400 px:** two stacked badges ("3" green, "20" purple) on the Chats item.
- **S3 changed, not fixed (1000 px):** the Dig card no longer wraps, but now reads "Profil og konto …" and the "20" badge is cut off completely, so the count is lost. Shorten the label or keep the badge and cut the text.
- **Sensorer subtitle still flickers:** "Dine sensorer og deres alarmer" in radio-1400, "3 sensorer" everywhere else.
- **Inner scroll area** remains on Radioer, Forbindelser and I nærheden.
- Battery: 82 % · 3 naboer (1400) and 88 % · 4 naboer (1000); the neighbour count moves too, so this looks like live data, not a fault.

### radio (Radioer): good enough: no
FIXED: 1 partly (rows are now "Forbundet til internettet" and "Radio på COM7", raw text behind "Detaljer"), the second "Detaljer" fold is gone, the button is "Gem og genstart" (no "værten").
REMAINS: the card title is still "Forbundne radioer" over an internet row (write "Forbindelser" or "Sådan er du forbundet"). Baudrate with "Standard 115200." is still shown in Enkel visning (move under "Mere"). The Regioner hint still says "Noden videresender kun kanalbeskeder …"; the whole Regioner card is expert and should be folded or under Avanceret. Back link "‹ Radio" vs title "Radioer".
NEW: the two status rows are bold lines with no icon, dot or state word, so they read as headings, not as "this is working". Add a green dot / "forbundet".

### activity (Aktivitet): good enough: no
FIXED: the "Hørte 124 radioer" row now has an icon and a row background like the others.
REMAINS: the first row is still **English**: "Node 095cc5f3 (protocol v2, max. 142 bytes per message) ×2" (translate and drop from the simple list). "2 forbindelse(r) oppe.", "Historik på værten: …" ("værten"), "Forbundet via maarse-host" (host name, and says the same as "Forbundet til Må:rse."). Times still monospace.
NEW: "Hørte 124 radioer" has no time, unlike every other row, and no longer shows that it can be opened (the ▶ is gone).

### node (I nærheden list; one node's page still not captured): good enough: yes (list)
FIXED: 4 (the button row is now "Annoncér nu" + "Mere"), kinds are no longer in caps ("Person", "Chat", "Rum"), the flag letters "DK" before names are gone, at 1000 px the avatar colour (green Må:rse, purple MeshCore) shows the network when the NETVÆRK column is hidden.
REMAINS (polish): SIGNAL "–" for every Må:rse row and dB numbers next to the bars. The "MeshCore" chip and the "Vis MeshCore" checkbox still overlap. The "Personer" tab still lists chat rooms ("Rum"), and the header says "175 radioer".
NEW: "Mere" is a larger, different button from "Annoncér nu" next to it. The single node page is still not captured; capture it before calling the whole view done.

### connections (Forbindelser): good enough: no
FIXED: 1 (Send selv hver, Lyt på, Forbind til, Min offentlige adresse and DHT-seeds are gone from Enkel visning), 4 (placeholders are "vært:port").
REMAINS: "hvilke pakker" in the anonymous-numbers text; "Offentlige backbone-servere" still has no help line; the card heading "Backbone (TCP)" is jargon (write "Internet").
NEW: each card now has **two "Mere" folds** (one under the field, one at the card bottom); merge into one. The **MQTT / Home Assistant** card is fully open in Enkel visning (Broker, Emnepræfiks, Brugernavn, Adgangskode, "Gemt ukrypteret i datamappen"); fold it or move it under Avanceret, it is for Home Assistant users only.

### chat (public channel): good enough: no
FIXED: 6 ("0/190" is gone), S12 at 1000 px (see shared), the bubbles and list wrap cleanly at 1000 px.
REMAINS: the voice message preview is still **English**, now "Voice message" (was "File"); write "Talebesked". "Er du okay? er slut." still has the lowercase "er". The mail icon still follows every sender name with no explanation. Hop chips ("1 hop", "2 hop") and area ("Danmark", "Nordjylland") still on most bubbles. MeshCore previews still show small flag letters "DK" before names ("DK 9270 Zepsus").
NEW: none.

### Summary (round 4)

| View | Round 3 | Round 4 |
|---|---|---|
| radio | no | no |
| activity | no | no |
| node | no | yes (list) |
| connections | no | no |
| chat | no | no |

Of the 5: 1 yes, 4 no. All 21 views: 17 yes, 4 no.

## Round 5

Judged from `<view>-1400-r5.png` and `<view>-1000-r5.png` (real data) against the round 4 remarks. Only the 4 "no" views were checked again.

### Shared faults (round 5)

- **S12 fixed at 1400 px:** the Chats item now shows the two badges side by side ("21" purple, "3" green) instead of stacked. 1000 px still shows one "3" badge and a dot.
- **S3 fixed at 1000 px:** the Dig card reads "Profil og konto" with the full "21" badge visible (radio, activity and connections shots).
- **Sensorer subtitle still flickers:** "Dine sensorer og deres alarmer" in radio-1400, "3 sensorer" everywhere else.
- **Inner scroll area** remains on Forbindelser (second scroll bar inside the page).

### radio (Radioer): good enough: yes
FIXED: the status rows have a green dot and "Forbundet"; Baudrate is gone from Enkel visning (now under "Mere"); Regioner is a closed fold like Administratorer.
REMAINS (polish): card title "Forbundne radioer" over the internet row; back link "‹ Radio" vs title "Radioer"; "Forbundet til internettet · Forbundet" says the same thing twice.
NEW: none.

### activity (Aktivitet): good enough: no
FIXED: the English first row is now Danish ("Forbundet til radio 095cc5f3. ×2").
REMAINS: "2 forbindelse(r) oppe.", "Historik på værten: …" ("værten"), "Forbundet via maarse-host" (host name, and repeats "Forbundet til Må:rse"). "Hørte 124 radioer" still has no time and no sign that it can be opened. Times still monospace. The hex radio id "095cc5f3" in the first row means nothing to an ordinary user (use the radio's name or "din radio").
NEW: none. Close: four wording fixes and one missing time.

### connections (Forbindelser): good enough: no
FIXED: one "Mere" per card; MQTT / Home Assistant is now a closed fold.
REMAINS: heading "Backbone (TCP)" (write "Internet"); "Offentlige backbone-servere" has no help line; "hvilke pakker" in the anonymous-numbers text.
NEW (first visible now that MQTT is folded): the **APRS (radioamatører)** card is fully open in Enkel visning (Dit kaldesignal, APRS-server på internettet, Kanal til APRS-beskeder, "adresse:port … rotate.aprs2.net:14580"). It is for licensed radio amateurs only; fold it like MQTT or move it under Avanceret.

### chat (public channel): good enough: no
FIXED: hop chips and area chips are gone from the bubbles; the mail icon after sender names is gone; "Er du OK? Slut." is capitalised; S12 at 1400 px and S3 at 1000 px (see shared).
REMAINS: the voice message preview is still not "Talebesked": it is now **"voice.c2 (1 KB, audio/x-codec2) – t…"** (file name and MIME type, worse than round 4's "Voice message"). MeshCore previews still show the small flag letters "DK" ("DK 9270 Zepsus", "@[DK 9270 Ze…").
NEW (polish): own channel is "public" in lowercase while the MeshCore one is "Public"; the "~" before names (~Designtest, ~TestPhoneA71, ~Må:rse Turtle) is not explained.

### Summary (round 5)

| View | Round 4 | Round 5 |
|---|---|---|
| radio | no | yes |
| activity | no | no |
| connections | no | no |
| chat | no | no |

Of the 4: 1 yes, 3 no. All 21 views: 18 yes, 3 no.

## Round 6

Judged from `<view>-1400-r6.png` and `<view>-1000-r6.png` (real data) against the round 5 remarks; for activity the newest `activity-<width>-r7.png` counts (r6 still had "Forbundet til your radio." in English, fixed in r7). The 3 "no" views plus radio were checked again.

### Shared faults (round 6)

- **Sensorer subtitle fixed:** "3 sensorer" in every shot, radio-1400 included.
- **S12 / S3** stay fixed: two badges side by side at 1400 px ("26", "3"), one "3" badge and a dot at 1000 px; "Profil og konto 26" fully visible.
- **Inner scroll area** still on Forbindelser (second scroll bar at the right edge of the page).
- Battery and neighbours move between shots (82 % · 2, 75 % · 3, 68 % · 2): live data, not a fault.

### radio (Radioer): good enough: yes
FIXED: the card title is now "Forbindelser" over the two status rows.
REMAINS (polish): "Forbundet til internettet · Forbundet" and "Radio på COM7 · Forbundet" still say "forbundet" twice.
NEW (polish): the back link now reads "‹ Radioer", the same as the page title, so it looks like a link to the page you are on; it should name the parent ("‹ Dig"), as Forbindelser does. The Dig list item is "Radio" (singular) while the page is "Radioer".

### activity (Aktivitet, r7): good enough: yes
FIXED: "2 forbindelser er oppe." (no "(r)"); "Historik på denne computer" (no "værten"); "Forbundet via denne computer" (no host name); the hex id is now "din radio"; "Hørte 124 radioer" now has a time.
REMAINS (polish): the other times are still monospace and top-aligned; "Hørte 124 radioer" still shows no sign that it can be opened. "Forbundet via denne computer" next to "Forbundet til Må:rse." still reads as the same fact twice.
NEW (polish): the new time on "Hørte 124 radioer" ("17.17") is in a different font, larger, brighter and vertically centred, unlike every other row's time; use the same style.

### connections (Forbindelser): good enough: no
FIXED: APRS is a closed fold with "APRS er slået fra."; "hvilke pakker" is now "hvilke beskeder der kommer ind"; the heading is "Internet-backbone" instead of "Backbone (TCP)".
REMAINS: "Offentlige backbone-servere" still has no help line, and "backbone" is still the word in the heading and the label (write "Internet" / "Offentlige servere på internettet"). Inner scroll area (see shared).
NEW (first visible now that APRS is folded): the **Satellitforbindelse** card is open in Enkel visning with an empty "Satellitmodem" field and a four-line text about cost per message. Most people have no satellite modem; show "Ikke i brug." and put the field and text behind "Mere", like APRS. That is the last blocker on this page.

### chat (public channel, 1400 and 1000 px): good enough: yes
FIXED: the voice message preview is "Talebesked" (no file name or MIME type), at both widths.
REMAINS (polish): the small flag letters "DK" are still before the MeshCore name in the #nordjylland preview ("DK 9270 Zepsus"); own channel "public" in lowercase while MeshCore has "Public"; the "~" before names (~Må:rse Turtle, ~Designtest) is still not explained; the channel panel shows the raw address "63369c1e…b4b826".
NEW (check): the same chat (Talebesked, badge 3, "fre.") is "Uden navn · 5517" at 1400 px and "~Designtest" at 1000 px; probably the name arrived between the two shots, but if names come in late the list changes under the user's eyes. 1000 px layout is clean: list and bubbles fit, side panel hidden, nothing cut off except normal "…" truncation of previews.

### Summary (round 6)

| View | Round 5 | Round 6 |
|---|---|---|
| radio | yes | yes |
| activity | no | yes |
| connections | no | no |
| chat | no | yes |

Of the 3 "no" views: 2 yes, 1 no. All 21 views: 20 yes, 1 no (connections: fold the satellite card).
