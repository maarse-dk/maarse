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
