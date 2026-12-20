# Design review findings A: PC web client

Judged from the screenshots `<view>-1400-before.png` and `<view>-1000-before.png`, taken with real data from the live app. The screenshots show only what fits in the window (no full-page captures), so anything below the fold was not judged. The words in the UI are quoted as they appear (Danish).

## Faults on several pages (fix them everywhere)

1. **Mixed languages.** English strings appear in the Danish UI: "not heard", "You:", "Join a MeshCore channel", "every", "about", "charging or on USB power", "How", "2 other enheder", "(in use)", "quiet", "fine", "Unnamed", "Heard:", and the error lines in Aktivitet ("maarse-host has no Bluetooth code…"). Every visible string needs a key in i18n/da.json.
2. **Date and time formats differ.** The chat list mixes "18. dec. 18.30", "13:02", "11/24" and "I går". The day separators in chats use "12/12/2026", while the bubbles use "7. dec. 18.00". Pick one Danish format: today as "13.02", earlier this week as "i går" or the weekday, older as "24. nov.". Use it in lists, separators and bubbles.
3. **The "Dig" settings column at 1000 px.** In the profile card, the badge "16" drops onto its own line under "Profil og konto". The column is also ~290 px wide, which squeezes the content. Keep the badge inline, or drop it at this width.
4. **Raw technical values in plain view.** Hex addresses, COM ports, PIDs, data paths, "SF9 125 kHz", "dBm" and "SNR" show at top level on several pages. Move them behind Detaljer (see each page below).
5. **Row lists with long values.** In label/value tables, a long value wraps into 2–3 lines and pushes the label into stacked fragments ("LoRa- / modem / (USB)" at 1000 px). Let the value wrap under the label, or shorten it with an ellipsis and show the full text on hover or tap.
6. **Card widths differ.** On Overblik, Netværk and Sensorer, the cards reach the right edge of the page (~1380 px). On Radio, Forbind, Firmware, Profil, Backup, Notifikationer and Hjælp they stop at ~1295 px. Use one max-width for all pages.

---

## network (Netværk)

**What a person wants to know:** "Is everything working, and can I reach the others?"

**Proposed top section** (one card, plain sentences, at most 4 lines):
- "Alt virker. Du er online." (green dot), or "Ingen forbindelse til internettet – beskeder går kun over radioen." (amber)
- "Din radio hører 4 andre radioer i nærheden."
- "MeshCore: du hører 222 radioer."
- "Sidste besked modtaget for 3 min siden."
- One button: "Opdatér nu". It replaces "Annoncér nu", "Synkronisér nu", "Annonce" and "Scan nu".

**Behind Detaljer** (one fold, collapsed by default): the Aktivitet log, the eight number tiles (Posthus, Backbone/DHT, MeshCore, Kendte noder, Batteri, Radio SF9/kHz/MHz/dBm, Støjgulv, Oppetid), "Sendetid, seneste time", and the separate Annoncér/Synkronisér/Annonce/Scan buttons.

1. **Too much at once.** There are about 15 pieces of information above the fold: two status cards, a live log, eight tiles and an airtime chart. Replace them with the top section above and fold the rest.
2. **The Aktivitet log is on the main page.** It shows raw developer lines in a monospace font ("Node 095cc5f3 (protokol v2, højst 142 bytes pr. besked)", "Heard: Unnamed · 8b06", and the same English error three times in a row). Move it behind Detaljer. If an error needs action, show it once, in plain Danish, as a separate warning card with the action as a button ("Giv radioen et Bluetooth-navn" → link).
3. **Duplicated or meaningless tiles.** "Batteri" repeats the Radio page. "Radio SF9 125 kHz 869.525 MHz · 22 dBm", "Støjgulv -54 dBm Støjende", "Backbone 2 links DHT: 1 contact" and "Oppetid … Klient" mean nothing to ordinary users. Move them behind Detaljer.
4. **Four buttons that look alike.** "Annoncér nu", "Synkronisér nu", "Annonce" and "Scan nu" have no explanation, and "Annonce" next to "Annoncér nu" is confusing. Keep one plain button at the top and move the rest behind Detaljer, each with one line of explanation.
5. **The MeshCore card text is jargon.** "Hører 222 nodes, heraf 171 repeaters. Egen identitet og egne kanaler, aldrig blandet med Må:rse-chats." uses English plurals and technical words. Write "Du hører 222 MeshCore-radioer." and drop the rest.
6. **Unbalanced layout.** The MeshCore card has a highlighted border while the Må:rse card does not. The Aktivitet card leaves a big empty area to its right. Give both status cards the same style.
7. **The subtitle is technical.** "Opdateres hvert 5. sekund, mens siden er åben" does not help anyone. Remove it, or show a quiet "Opdateret lige nu".
8. **At 1000 px the log is cramped.** Each log entry wraps over 4 lines. Folding the log (fault 2) fixes this.

## status (Status)

**What a person wants to know:** "Is my radio OK: battery, signal, connected?"

**Proposed top section:**
- "Radioen er forbundet og virker." (green), or the problem in plain words
- "Batteri 92 % – lader" (with the bar)
- "Signal: godt · hører 4 radioer direkte"
- "Sidst hørt for 44 s siden"

**Behind Detaljer:** "Fungerer som Klient: sender intet videre", "Har kørt i", "Brugt sendetid, seneste time", "Chiptemperatur", and the whole "LoRa-radio: forbundet" card (How, Port eller adresse "serial COM7", Forbundet i, Sidst hørt, SNR).

1. **Mixed languages in the battery line.** "92 % · 4.06 V · charging or on USB power" has English text and a voltage. Show "92 % – lader". Move the voltage behind Detaljer.
2. **Two tables repeat each other.** "Kort fortalt" and "LoRa-radio: forbundet" both show the signal ("Godt (9 dB)" and "9 dB") and the uptime ("44 min 56 s" and "44 min"). Merge them into the top section and fold the LoRa card.
3. **The label "How".** In the LoRa card, the row label "How" is English. Call it "Forbindelse". Also show "COM7" without "serial".
4. **"Denne node" dropdown.** The dropdown at the very top uses the word "node" and pushes the answer down. Show it only when there is more than one radio to choose. Label it "Vis radio:".
5. **Technical rows in plain view.** "Fungerer som: Klient: sender intet videre" and "Chiptemperatur" are technical. Move them to Detaljer.

## diag (Diagnostik)

**What a person wants to know:** "Can I reach person X, and how good is the connection?" This is a tool page, so it may be more technical, but it must start simple.

**Proposed top section:**
- One card "Kan jeg nå …?" with a contact picker and one button "Test forbindelsen". The result in one plain line: "Svar på 1,2 s via 2 radioer – god forbindelse."

**Behind Detaljer / Avanceret:** "Strøm og radio" (it repeats Status), the full "Spor rute" with hex address input, the Ping-test controls (count, interval, mode, CSV, position logging), the explanation of LoRa/TCP, and "DHT-tjek".

1. **The first card repeats Status.** "Strøm og radio" (Batteri, USB-strøm, Energistatus, Støjgulv) duplicates the Status page. Remove it here, or fold it.
2. **The Ping-test card is a wall of controls and text.** It has two pickers, three numeric inputs, a mode select, two buttons, a checkbox and two paragraphs of jargon ("tur-retur-tid", "dårligste SNR", "Kun LoRa og kun TCP kræver …"). Show only a contact picker and Start. Fold the rest under "Indstillinger for test".
3. **Mixed languages.** "Ping 10 every 10 s" mixes English ("every") into a Danish sentence. The Batteri row "3.86 V (about 68 %)" also has English, and the percentage should come first: "68 % (3,86 V)".
4. **Hard-to-read helper text.** "Spor rute" and "Ping-test" use "SNR", "hop", "32 hex-tegn" and "sendetid". Rewrite in plain words: "Viser hvilke radioer beskeden går igennem, og hvor godt hver af dem hører."
5. **The full address is a raw string.** The second field holds a 32-char hex address ("d75a6aa86e1668f060a974b0d65389e4"). Hide it when a contact is chosen in the picker. Show the field only behind "Skriv adresse".
6. **Wrapping at 1000 px.** "Eksportér CSV" wraps alone onto its own line. In the checkbox label, "om lov)" falls alone onto the second line. Shorten the label to "Gem min position ved hvert ping" and put the explanation in a hint line.
7. **"DHT-tjek" is backbone-internal.** Move the whole card behind Avanceret.

## service (Værtstjeneste)

**What a person wants to know:** "Is the Må:rse program on my computer running, and can I restart it?"

1. **No plain answer at the top.** Add the line "Må:rse kører på denne computer (version 0.9.47)." with the buttons "Genstart" and "Stop" directly under it. Move the "Styring" card content up into it.
2. **Too much technical detail in Status.** Move PID, Datamappe, Oppetid and "Tilstand: Tjeneste: genstart afslutter med kode 75 …" behind Detaljer. The Tilstand sentence is developer text. Remove it, or rewrite it as "Kører som Windows-tjeneste".
3. **Connection rows are raw text.** "tcp out nj01.dk.eu.maarse.dk:4242 · oppe 47 min · ind 206 / ud 376 · senest hørt 4 s" is one unreadable line. Show "Internet: forbundet (sidst hørt 4 s siden)" and "Radio: forbundet". Move the address, counters and SNR behind Detaljer. At 1000 px this row wraps into 2–3 lines with the label broken into three pieces.
4. **The Log card shows the same line again and again.** "mailbox full for 256665f1" fills the view. Fold the log by default under "Vis log" (for support). Collapse repeated lines ("… ×120").
5. **Tilstand value wraps badly at 1000 px.** The word "igen" ends up alone on the last line. This is fixed by fault 2.

## overview (Overblik)

**What a person wants to know:** "Am I online and is there anything new?"

1. **Status cards are misaligned.** The MeshCore card's heading sits lower than the Må:rse card's (badge on its own line, heading ~5 px lower). Its highlighted border also differs. The two cards together are wider than the profile card above (they overhang ~15 px on the right). Use the same card style, the same heading position and the same width.
2. **The Må:rse card text is technical.** "maarse-host · 2 internet links · postkontoret gemmer 100 beskeder" mixes in English ("internet links") and system terms. Write "Online via internettet og radio. 100 beskeder venter på andre."
3. **The address in the profile card.** "0b9dfff4… · 3 enheder" puts a monospace hex fragment before the useful part. Show "3 enheder" only. The address belongs on Profil.
4. **The "Tip" card uses prime space.** The keyboard shortcuts card is the third card on the home page. Replace it with "Nyt siden sidst" (unread chats, alarms), or move it to Hjælp.
5. **Nothing about messages.** The page gives no answer to "is there anything new?". Add one line or card with the number of unread chats and alarms that links to them.

## radiohome (Radio)

**What a person wants to know:** "Is my radio connected, and is the battery OK?"

1. **The status line is cryptic.** "75 % · 4 naboer" under "Forbundet" does not say what the numbers are. Write "Batteri 75 % · hører 4 radioer i nærheden".
2. **Inconsistent rows.** "Batteri og temperatur" shows a value (75 %), but "Bluetooth" and "Forbindelse" show none. Give every row a short value or status: Bluetooth "Til/Fra" or its name, Forbindelse "USB (COM7)".
3. **The sentence about hidden items.** "3 tekniske punkter er skjult i Enkel visning." with a "Vis alle" button floats below the cards and is not styled like a card. Make it a normal row "Flere indstillinger" at the bottom of the OPSÆT card, or drop the sentence and keep only the button.
4. **The explanation is in the status card.** "Radioen sender over LoRa, som rækker flere kilometer …" sits in the status card. Move it to Hjælp, or show it only on the first visit.

## radio (Radioer, under Radio › Forbindelse)

**What a person wants to know:** "Which radio is this computer using, and is it connected?"

1. **"Forbundne radioer" lines are raw text.** "tcp out nj01.dk.eu.maarse.dk:4242 · oppe 38 min · ind 180 / ud 325 · senest hørt 22 s" is the same raw string as on Værtstjeneste, in small font after a bold label. Show "Internet: forbundet" and "Radio på COM7: forbundet". Move the counters behind Detaljer. Also, "Backbone (TCP)" is not a radio, so the title "Forbundne radioer" is wrong. Use "Forbindelser".
2. **The Baudrate field is empty.** It shows "Standard 115200." as a hint. Ordinary users never need it. Move Baudrate behind Detaljer.
3. **Long help text under the checkbox.** "Slå radioens bip fra" has three lines of help text that mention "RAK WisMesh Tag", "Radiotoner" and a double-click. Cut it to one line: "Radioen bipper ikke ved nye beskeder."
4. **Two restart buttons.** "Gem og genstart værten" and "Genstart uden ændringer" both restart, and "værten" is jargon. Keep one primary "Gem". If a restart is needed, show it as a message after saving.
5. **The administrator card is in plain view.** "Administratorer af denne node" (raw address list, the word "node") is an expert feature. Move it behind Detaljer/Avanceret.
6. **Inconsistent buttons.** "Opdatér" stands alone and has a different style than the other buttons in the card. Remove it. The page refreshes by itself.

## connect (Sådan forbinder denne computer)

**What a person wants to know:** "How is this computer connected to Må:rse, and is it working?"

1. **Four buttons with three styles.** The mode selector ("Forbind til maarse-host", "Radio over USB", "Radio over Bluetooth", "Afbryd") mixes a selected chip, two flat chips and a red button. "Afbryd" sits next to the choices and looks like one of them. Make it a segmented control of three choices, with "Afbryd" as a separate, quieter button lower down.
2. **Lower-case "maarse-host".** The heading and button use the technical name. Write "Må:rse på denne computer" (product name rule).
3. **The intro sentence is long.** "Dine chats og din konto bliver, når du ændrer dette. maarse-host på denne computer er den anbefalede måde: …" Shorten to "Anbefalet: brug Må:rse på denne computer. Dine chats og din konto bliver, hvis du skifter."
4. **English in the dropdown.** "COM7 (in use)" is English. Write "COM7 (i brug)". Better, show the radio's name with the port in grey.
5. **The page title is a sentence.** "Sådan forbinder denne computer" is unlike other titles. Use "Forbindelse".

## firmware (Firmware)

**What a person wants to know:** "Is there an update for my radio, and how do I install it?"

1. **The update is not in the headline.** "En ny version er klar" is small grey text under "Opdatér min radio". Make it the top line of the card with the version numbers: "Ny version 0.9.48 er klar (du har 0.9.47)", and a primary "Opdatér" button.
2. **"Firmware" is a technical word.** Use "Opdatering af radio" in the title and the menu. Keep "firmware" in the subtitle only.
3. **The "Avanceret" fold has a different style.** It has a bold label and a tall card, while Detaljer elsewhere uses normal weight inside a card. Use one fold component on all pages.

## sensors (Sensorer)

**What a person wants to know:** "What do my sensors measure right now, and is anything wrong?"

1. **Mixed languages.** The summary chips say "2 quiet" and "1 fine" in English, while the card badges say "Stille 3 t". Use "2 stille" and "1 i orden".
2. **Chips have different shapes.** "1 fine" is taller and rounder than "2 quiet" (a different padding or line height). Both should have the same height and shape.
3. **Unclear labels.** "Spænding 0,3 V" twice on Sensor 7a58, and "1 Pin" on Test sweep S3, mean nothing to ordinary users. Name the values, for example "Batteri 4,1 V" and "Indgang 1: til". Hide raw pin values behind the sensor's Detaljer.
4. **Names that are not names.** "Sensor 7a58" and "Test sweep S3" are technical. Offer a "Giv den et navn" link on cards without a real name.
5. **The card grid differs between widths.** It is 3 columns at 1400 px, so the cards reach the window edge, and 2 at 1000 px. Use the same max-width as other pages (see shared fault 6).

## chat (public channel)

**What a person wants to know:** "What did people write, and how do I answer?"

1. **Mixed date formats.** Day separators say "12/12/2026" and "12/14/2026" (US order), while the bubbles say "14. dec. 12.29". Use "12. december" in the separators and the time only ("12.29") in the bubbles.
2. **English in the chat list.** "~Designtest · not heard", "~TestPhoneA71 · not he…", "You: hmm", "Unnamed · b98f · not h…" and "+ Join a MeshCore channel" are English. Also, "not heard" is a status, not part of the name. Show it as a small grey line or a grey dot, so the name is not cut off.
3. **Cut-off names in the list.** "~TestPhoneA71 · not he…" and "Unnamed · b98f · not h…" are cut because the status sits on the name line. Fault 2 fixes this.
4. **Sender lines repeat.** "Unnamed · 4262" plus a mail icon repeats on four bubbles in a row. Group consecutive messages from the same sender under one name. Explain or remove the unlabelled mail icon after each name.
5. **Hop chips on every bubble.** "2 hop" and the area ("Nordjylland", "Danmark") on every bubble are technical noise. Move them to the message details on tap/hover.
6. **"0/190" counter.** The counter is always visible next to the input. Show it only near the limit (for example from 150).
7. **The top day separator is cut off.** "12/7/2026" is half hidden under the header. Make the first separator sticky, or pad the list.
8. **Raw hex in the info panel.** The ADRESSE "63369c1e62dd4450a862c807bcb4b826" is shown in full. Shorten it to "6336…b826" and keep "Kopiér adresse".

Not judged: **MeshCore message details** (the owner's complaint about wrapping). No screenshot of an opened message-details panel was taken. It must be captured and reviewed.

## meshcore (MeshCore start page)

**What a person wants to know:** "How do I join a MeshCore channel or write to someone?"

1. **"Afsendelsesindstillinger" is expert-only.** "2 byte" path hash size, the region scope "dk,dk-nj" and a three-line paragraph about "Path hash-størrelse" and "regions-scope" sit on the start page. Move the whole card behind Avanceret, or to Radio › MeshCore settings.
2. **"Skriv til en node" needs a 64-hex key.** The field "En nodes offentlige nøgle (64 hex-cifre)" is too technical for the start page. Replace it with "Skriv til en person i nærheden" that opens the Nodes list. Keep key entry behind "Indtast nøgle".
3. **Unlabelled dropdown.** "2 byte" has no label above it, while the label "Standardområde …" belongs to the field below. Every control needs a label directly above it.
4. **The helper text is a long run-on sentence.** "Public og de kanaler, du deltager i, står til venstre. Skriv til en node fra Noder, hvor du også ser, hvem der er i nærheden." Shorten it to "Dine kanaler står til venstre."
5. **English link in the list.** "+ Join a MeshCore channel" at the bottom of the chat list is English. Write "+ Deltag i en MeshCore-kanal".

## mcnodes (I nærheden, MeshCore nodes)

**What a person wants to know:** "Who is near me right now?"

1. **People never heard are shown first.** The list starts with 17+ rows of "Unnamed · 06b2 … ikke hørt endnu", sorted by address. Sort by last heard. Hide nodes never heard behind "Vis også ikke hørte (N)".
2. **The "MeshCore" view shows Må:rse nodes.** The screenshot labelled as the MeshCore nodes view shows only "MÅ:RSE NODE" rows with "Vis MeshCore" ticked. Either the filter or the screenshot is wrong. Check that the MeshCore filter shows MeshCore nodes.
3. **Columns are empty.** HOP, SIGNAL and SENEST HØRT are "–" or "ikke hørt endnu" on every visible row. NETVÆRK and SLAGS repeat the same value on every row. Show only Navn, a small network badge and "Sidst hørt". Move Hop and Signal into the row's details.
4. **Four similar buttons.** "Annoncer", "Annoncér nu", "Annonce" and "Scan nu" (plus a "Vis MeshCore" checkbox and five filter chips) need a dictionary. Keep one button "Søg efter radioer i nærheden". Move the rest behind Mere.
5. **Two kinds of filter control.** The filter chips (Alle, Gemt, MeshCore, Med position) and the "Vis MeshCore" checkbox overlap in meaning. Keep the chips only.
6. **The header count is jargon.** "171 noder" uses the word "noder". Write "171 radioer kendt · 4 hørt nu".

## node (one node's page)

Not judged. The screenshot `node-1400-before.png` is identical to the nodes list (mcnodes), so no node details page was opened. It needs a new capture with a node selected.

## profile (Profil og konto)

**What a person wants to know:** "What is my name and address, and is my account backed up?"

1. **English in the device diagram.** "2 other enheder" should be "2 andre enheder".
2. **The diagram labels are unbalanced.** "Dig / FullTurtlePC" has two lines, while "Denne enhed" and "2 other enheder" have one. The connecting lines are not centred on the icons' midline. Give all three labels two lines (title + small name or count).
3. **An empty question row.** "Hvad er min adresse?" is a full-width, bold card with no visible content or chevron. Make it an expandable row with a chevron, or a small "?" link next to "Din adresse".
4. **Unrelated settings under POSITION.** "Bær beskeder for andre" (carrying messages) and "Radioen flytter sig" are not position settings. "Bær beskeder for andre" also has a cut-off hint ending in "…". Move them to a "Hjælp netværket" group, and shorten the hint to one line that fits.
5. **"Del min position" looks different.** It shows the text value "Fra" while the rows below use switches. Use a switch, or a chevron to a subpage, consistently.
6. **The address appears three times.** It shows in the "Dig" panel, as "Adresse 0b9d…54" under the diagram, and under "Din adresse". Show it once, under "Din adresse".

## backup (Sikkerhedskopi)

**What a person wants to know:** "Is my account safe, and how do I make or restore a backup?"

1. **No status at the top.** Start with one plain line: "Din konto er sikkerhedskopieret (sidst 12. dec.)." The Profil page already shows "Sikkerhedskopieret".
2. **The export explanation is a jargon list.** "Kontakter, kælenavne, nøgler og verificeringer, private kanaler (med nøgler), regioner, rolle og deling … Identiteten er IKKE med: den gendannes med frasen." The capitals in "IKKE" shout. Write "Gemmer dine kontakter, kanaler og indstillinger i en fil med adgangskode." Move the full list behind Detaljer.
3. **The import card is in plain view.** "… eller indsæt indholdet her" (a paste area for raw backup text) is technical and shows all the time. Show only "Vælg fil" + adgangskode + "Gendan". Move the paste field behind Detaljer.
4. **Button sizes differ.** "Eksportér" is a small button under the fields, while "Importér" is a tall button inline with the field. Use the same size and placement. The label "Importér backup" uses English "backup". Write "Gendan fra sikkerhedskopi".

## notifs (Notifikationer og lyd)

**What a person wants to know:** "Will I hear when a message comes, and can I change the sound?"

1. **The main switch is last.** "Slå notifikationer til" is the most important setting but sits at the bottom. Move it to the top. Show its state with a switch: the row currently has no switch or value.
2. **The question "Hvem siger lyden?" is odd.** Write "Hvor skal lyden spilles?". The segmented control (Computer/Radio/Begge) is wider than its content: it stretches across the card while the options sit to the left. Size it to its content.
3. **The explanation floats between cards.** "Vælg en af tonerne … du ikke kigger på." sits between two cards in a different text style. Put it as a hint inside the "LYD FOR HVER SLAGS" card, or drop it.
4. **Hard-to-read values.** "Standard (Lydløs)" for Kanaler reads as a contradiction. Write "Ingen lyd".

## help (Hjælp og om)

**What a person wants to know:** "Where do I get help?"

1. **Version comes first.** The first row is "Version 0.9.47". Put "Hjælp – maarse.dk" first. Version belongs last, near Licenser.
2. **Rows look inconsistent.** "Tastaturgenveje" has no subtitle while all other rows have one. Add one, for example "Hurtigere med tastaturet".
3. **Icons are reused.** "Version" uses the same sun/gear icon as "Udseende og sprog" in the side menu. Use an "i" (info) icon.
