# Design review findings B: PC web client

Judged from the screenshots `<view>-1400-before.png` and `<view>-1000-before.png` (real data, live app). The screenshots show only the visible window, so anything below the fold was not judged. UI words are quoted as they appear (Danish). Shared faults 1–6 are in [review-findings-a.md](review-findings-a.md) and are referred to by number, not repeated.

## More faults on several pages (continues the shared list in A)

7. **"Pages" used as a Danish word.** "Pages fra andre noder", "Søg i Pages", "ved en Page", "Kom i gang med Pages", "Indstillinger for Pages", "Skjulte Pages", "Dine Pages", "nye Pages fra favoritter". In da.json, use "sider" ("Sider fra andre", "Søg i sider"). Also replace "noder" with "radioer" or "folk" in visible text.
8. **Unstyled browser controls.** Native checkboxes appear on Kort ("Delt kort"), War driving (map legend), Forbindelser and Denne computer. Native disclosure triangles ("▶ Detaljer", "▶ Hent fra MeshCore") use a larger font than the body text. Use the app's switch (as on Indstillinger for Pages) and the one fold component (A, firmware 3).
9. **Settings forms with empty fields.** On Forbindelser and Denne computer, every input is empty and the default sits in grey text below it ("Standard 90.", "Standard 127.0.0.1:4242"). Show the current value in the field, or the default as a placeholder. Keep help text to one line. Move longer explanations behind a "?" or Detaljer.
10. **Back links and subtitles in English.** The back links "Nearby" (Annoncer) and "Explore" (Indstillinger for Pages, Dine Pages), and the subtitle "Let someone add you" (Min QR-kode), need da.json keys. This is part of fault 1, but it sits in the page frame, so check every header.
11. **The page header and body text differ.** Radiotoner has no subtitle, and its header is ~7 px shorter, so the title sits higher than on its sibling pages. The Antennepejling card uses ~17 px body text, while other cards use ~13 px. Use one header block and one body text size.
12. **Rail badges at 1000 px.** In the collapsed left rail, the badges "3" and "16" are drawn on top of the Chats icon and hide it. Show one badge at the icon's top-right corner.
13. **Some screenshots were not from the live account (fixed).** The first captures of shareapp, batch, traffic and sharepages showed the "Velkommen til Må:rse" wizard on a test account. They were retaken on the live app (FullTurtlePC, 127.0.0.1:8080) and are judged below. sharepages was retaken only at 1000 px. About the wizard itself: the label "Kom i gang" is left-aligned in a full-width button (centre it), and "Velkommen til Må:rse" appears twice (dialog title and heading).

---

## meshcore-setup (MeshCore-opsætning)

**What a person wants to know:** "Is my MeshCore set up and working?"

1. **No status.** The page has no line that says whether MeshCore works. Start the card with "MeshCore virker – forbundet til nj01" (green), or the problem, and put "Åbn MeshCore" next to it.
2. **Jargon.** The subtitle "Backbone-adresse, adgang og identitet", the title "Backbone og identitet" and the text "Backbonen er internetserveren, der forbinder din MeshCore-identitet …" are hard to read. Use "Server" in the title and "Den server, der forbinder dig med MeshCore" as the text.
3. **The full 64-character key in plain view.** "MeshCore-offentlig nøgle 3c5750d5…f4d5383" is shown in full, in bold monospace. Move it behind Detaljer, shortened to "3c57…5383", with a Kopiér button. At 1000 px the label breaks into 3 lines ("MeshCore- / offentlig / nøgle"), which is shared fault 5. Also fix the word: "Offentlig MeshCore-nøgle".
4. **Two button sizes.** "Tjek adgang" is tall and matches the input height, while "Åbn MeshCore" is small. Use one button size. Put the server URL and "Tjek adgang" behind Detaljer as well: ordinary users never change them.

## myqr (Min QR-kode)

**What a person wants to know:** "Show my code so a friend can add me."

1. **The raw link is shown in full.** "maarse:contact?addr=095cc5…&key=5K5JDKGK…QC2PA" fills two lines of monospace and wraps mid-token. Hide it. Keep "Kopiér link" as a button, and show the link only behind Detaljer.
2. **The subtitle is in English.** "Let someone add you" → "Lad en ven tilføje dig" (fault 10).
3. **The helper text is technical.** "Indeholder din adresse og offentlige nøgle. Indsæt linket i en andens Tilføj-felt." → "Din ven scanner koden med Må:rse på telefonen, eller du sender linket." Add a "Del" button next to "Kopiér".
4. **Your name is not on the code.** Show the name ("FullTurtlePC") under the QR, so the person scanning knows whose code it is.

## bluetooth (Bluetooth)

**What a person wants to know:** "What is my radio's Bluetooth name and code, so my phone can pair?"

1. **The message contradicts the state.** "Radioen har ikke fortalt sine Bluetooth-indstillinger. Forbind til en radio over USB eller Bluetooth …" is shown while the radio is connected (the side menu says "75 % · 4 naboer", and Status says COM7). Either the page does not ask the connected radio for its settings (a bug, to check), or the text is wrong. When the radio is connected, show its name and code. When it is not, say "Radioen er ikke forbundet" with a "Forbind" button.
2. **Nothing to see.** The page holds a single grey line. If this radio type has no Bluetooth, hide the menu row "Bluetooth" on Radio.
3. **Retaken at 1400 px (live account): unchanged.** The same message shows while the Dig column says "Radio 88 % · 4 naboer". Faults 1–2 stand. The message also sits in a card without a heading, unlike the sibling pages. Give the card the heading "Bluetooth på radioen", or show the message as a status line under the header.

## tones (Radiotoner)

**What a person wants to know:** "Which sounds does my radio make?"

1. **An empty page with a model name.** The only content is "Forbind en radio med bipper (RAK WisMesh Tag) for at vælge dens toner." When the connected radio has no buzzer, hide the Radiotoner row on Radio. When the page is shown, write "Din radio kan ikke bippe." without the model name.
2. **The header differs** from its sibling pages (fault 11): no subtitle, and the title sits higher. Add the subtitle "Lyde fra radioen".

## notifs (Notifikationer og lyd)

Already judged in review-findings-a.md (notifs, faults 1–4). The 1400 px screenshot shows nothing new. Not judged again.

## appearance (Udseende og sprog)

**What a person wants to know:** "Light or dark, and which language?"

1. **The card heading is in English.** "Look" → "Udseende" (fault 1).
2. **A different row style.** Here, each row is a bordered box inside the card, with a bare icon. On Notifikationer, Værktøjer and Hjælp, rows sit directly in the card with a round icon tile. Use the shared row style, with a chevron or the current value on the right.
3. **The row name repeats the page title.** "Udseende" inside "Udseende og sprog" is vague. Call it "Lys eller mørk" (value "Følger computeren").
4. **The install card has no heading.** "Installér app" sits in a second card without a section title. Give it the heading "App", or move it to Hjælp og om.
5. **The subtitle is technical.** "Gemmes i denne browser" → drop it, or write "Gælder kun på denne computer".

## shareapp (Del Må:rse med en telefon)

**What a person wants to know:** "How do I get Må:rse onto my phone?"

1. **A dead end.** The page says "Der er endnu ingen Android-appfil på denne computer.", then asks the person to put an .apk file into a system folder, and ends with "Senere versioner af Må:rse får appfilen med." An ordinary user cannot act on this. Until the file ships, show a QR code or link to the official download, or hide the row "Del Må:rse med en telefon" on Dig.
2. **A raw path in plain view.** "C:\ProgramData\Maarse\data\android" is shown in bold monospace (fault 4), with "Kopiér" on its own line under it. Move the path and the .apk instructions behind Detaljer, with the copy button next to the path.
3. **A sentence as a card heading.** "Der er endnu ingen Android-appfil på denne computer." is a bold full sentence with a full stop. Other cards use short headings. Use the heading "Appen til telefonen" and put the status in the body line.
4. **The menu label changes with the width.** The Dig row says "Del Må:rse med en telefon" at 1400 px and "Del Må:rse med telefon" at 1000 px. Use one label.
5. **A menu subtitle that swaps.** On the Dig column, Sensorer reads "Dine sensorer og deres alarmer" in this capture and "3 sensorer" in the others. The text under the row changes when the data arrives (the calm rule). Reserve the line and show the count only, or keep the fixed text.

## shortcuts (Tastaturgenveje)

**What a person wants to know:** "Which keys can I use?"

1. **No card.** The list sits directly on the page background, while every other page uses cards. Put it in one card with the heading "Genveje", or two cards ("Gå til" and "I en chat").
2. **The key chips are unbalanced.** The key labels ("Ctrl K", "Esc") are ~11 px text in wide, fixed ~95 px boxes, next to ~15 px descriptions. Size the chips to their content with ~13 px text, and use the same text size for the descriptions as in other rows.
3. **Unclear keys.** "Ctrl ," for "Dig" and "Del" for "Slet den valgte chat" read oddly. Write "Ctrl + ," and "Delete".

## wardriving (War driving)

**What a person wants to know:** "Where does my radio reach? Start a trip and see the coverage."

1. **English jargon in the name.** "War driving", "Start war driving", "War driving-indstillinger" and "Din første war driving-tur". Use "Dækningstur" ("Start en dækningstur", "Indstillinger").
2. **The map controls collide at 1000 px.** The filter chip "Sensorer" wraps onto a second line under "Alle/Personer/Repeatere" and overlaps the "Bedste signal" dropdown. The map attribution box (white, "OpenFreeMap © OpenMapTiles Data from OpenStreetMap") opens over the map below them. At 1400 px the attribution also sits mid-map under the dropdown. Collapse the attribution to the small "i" in the bottom-right corner. Put the chips and the dropdown in one row that scrolls, or put the dropdown under the chips.
3. **The legend uses dB.** "Stærk · 0 dB eller mere", "Middel · 0 til -10 dB" and "Svag · under -10 dB". Write "Stærk / Middel / Svag / Ingen dækning", and put the dB limits behind Detaljer. At 1000 px the legend wraps into 3 uneven lines. It also uses native checkboxes (fault 8).
4. **The stats row.** "0.0 km" uses a decimal point. Write "0,0 km". The labels "km, tid, felter, repeatere" are lowercase and tiny under big numbers. Before the first trip, hide the four zeros and show only the start button and the sentence.
5. **The trip name looks like a field.** "Din første war driving-tur" sits in an input-like box, and it is not clear whether it can be edited. If it is the trip name, label it "Navn på turen". The sentence "… når du starter en tur." leaves "en tur." alone on the second line.

## batch (Ændr flere repeatere)

**What a person wants to know:** "Which of my repeaters will change, and to what?" This is an expert page.

1. **It shows in Enkel visning.** The switch "Avanceret visning" is off in the Dig column, and the page is still reachable from Værktøjer. Show it only in Avanceret visning, or only to someone who is administrator on a repeater.
2. **The same thing is said three times.** The subtitle "Én indstilling på op til 10 repeatere, én ad gangen", the card "Regioner på flere repeatere" ("… Op til 10, én ad gangen …") and the list title "(0 af 10 valgt)" repeat the limit. Drop the first card. Keep one line above the list: "Du skal være administrator på dem alle."
3. **The list row tells nothing.** "Uden navn · 4391" is the only repeater, with no place, no last-heard time and no sign that you are its administrator. Show only repeaters you administer, with name or place and "hørt for 5 min siden". The search field over a single row is not needed until there are more than ~5.
4. **Jargon in the fields.** "Nye regioner", the placeholder "Regioner, fx dk, nordjylland" (it is not clear whether to use commas) and "Fremsend kun trafik for disse regioner". Write "Områder", "Skriv områder adskilt af komma" and "Send kun beskeder videre i disse områder".
5. **Native checkboxes** in a larger font than the card text (fault 8).
6. **The button looks disabled and reads oddly.** "Skift 0 repeatere" is dim green with no explanation. Until something is chosen, write "Vælg repeatere først". Then write "Skift 2 repeatere".

## mcgateway (MeshCore-gateway)

**What a person wants to know:** "Do I have a MeshCore gateway, and does it work?"

1. **The explanation comes before the status.** "Hvad det er" is the first card. Put "Status: Virker ikke endnu" first. Fold the explanation into a "Hvad er en gateway?" line.
2. **The fields have no labels.** The first field has only a placeholder ("Det navn, gatewayen bruger, fx minpc.example.org"). The second shows "0.0.0.0:4343" with no label at all. Put the labels "Navn" and "Port" above the fields. Better, prefill the port and ask only for the name.
3. **Jargon in the explanation.** "Heltec V4 med gateway-firmware", "den offentlige backbone" → "En lille Wi-Fi-radio, der giver computeren adgang til MeshCore-netværket." Put the model name behind Detaljer.
4. **An expert page in plain view.** It is reachable from Radio in Enkel visning. Show it only in Avanceret visning, or when a gateway is found.

## experimental (Antennepejling)

**What a person wants to know:** "Which way should I point my antenna?"

1. **The body text is larger than elsewhere** (~17 px vs ~13 px), and the button text is bold (fault 11). Use the normal card text and button.
2. **No result area.** After "Find repeatere" it is not shown where the result will appear. Add an empty state such as "Ingen repeatere fundet endnu" under the button. What happens after the button was not judged.
3. **The word "repeater".** Write "radiomast" or explain it once: "en fast radio, der sender beskeder videre".

## toolshome (Værktøjer)

**What a person wants to know:** "Which tool helps me right now: safety, or finding out why something does not work?"

1. **Icons repeat.** "Er du OK?" and "Nødbesked" use the same "!" icon. "Sight", "Rævejagt" and "Rækkeviddetur" use the same Wi-Fi arcs. "En beskeds rejse" and "War driving" use the same pin. Give each tool its own icon. Nødbesked should be red.
2. **English and jargon names.** "Sight" (English), "Ping-test / Tab og svartid", "War driving" (wardriving 1). Use "Peg på en radio", "Test forbindelsen / Hvor hurtigt og pålideligt" and "Dækningstur".
3. **A loose card at the bottom.** "Repeatere du passer / Genvej · Netværk › Repeatere" has no section heading, and its subtitle is a breadcrumb. Put it under "FIND RADIOER" with a normal subtitle ("Radiomaster på din vej"). The list continues below the fold, which was not judged.

## emergency (Nødbesked)

**What a person wants to know:** "Who gets my emergency message, what does it say, and how do I send it?"

1. **It does not show what is sent or to whom.** The subtitle promises "Din position til #nød og dine favoritter", but the card shows only "#nød". List the receivers ("#nød + 3 favoritter: …") and preview the message ("Nødbesked fra FullTurtlePC, position …, kl. 13.05").
2. **The send button is small.** "Send nødbesked" is a small salmon button, the same size as "Kopiér". Make it a large, full-width red button, with a confirm step ("Send nu?"). Put the 112 line above it in bold: "Ring 112, hvis du kan. Dette er ikke en nødtjeneste."
3. **The heading "Hvem får den"** has no question mark, and it sits over a single tag. Write "Hvem får beskeden?".

## traffic (Trafik og fejlsøgning)

**What a person wants to know:** "Why did my message not arrive?" This is an expert page.

1. **A developer paragraph is the only content.** "Værten optager altid trafikken: hver pakke, der sendes og modtages, hvilken forbindelse den brugte og begrundelsen for valget, rutesøgninger, DHT-opslag og hvad den venter på. …" fills 2–3 lines and uses "værten", "pakke", "rutesøgninger" and "DHT-opslag". Write one line, "Viser, hvad Må:rse sender og modtager. Beskedteksten gemmes ikke.", and put the rest behind Detaljer.
2. **Unclear word.** "Kontakten her viser det kun" can mean the switch or a contact. Write "Knappen her …", or drop the sentence with point 1.
3. **The only control is a native checkbox.** "Vis trafik" is a checkbox (fault 8). Use the app's switch. What the page shows after it is ticked was not judged.
4. **The subtitle is technical.** "Hver pakke ind og ud, og hvorfor" → "Se hvorfor en besked ikke kom frem". Also tell the person where to start: "Tip: tryk Rute på en af dine beskeder i en chat."
5. **It shows in Enkel visning** (the "Avanceret visning" switch is off). Show it only in Avanceret visning, or leave only the Rute button in chats for ordinary users.
6. **The card is wider than its siblings.** It reaches ~1380 px at 1400, while Ændr flere repeatere, reached from the same Værktøjer menu, stops at ~1295 px (fault 6).

## announces (Annoncer)

**What a person wants to know:** "Who has been heard recently?"

1. **Duplicate rows.** The same node appears several times: "Uden navn · 4391" three times and "~Designtest" twice at 1000 px. Show one row per node, with its latest time.
2. **Mixed languages in the rows** (fault 1): "has pages", "shares position", "0 s ago", "7 min ago" and "direct" sit next to "2 min siden". Use da.json keys: "har sider", "deler position", "direkte", "for 7 min siden".
3. **The subtitle is long and technical.** "Noder annoncerer sig selv med få timers mellemrum (på internettet hvert tiende minut); nyeste først" is cut with "…" at 1000 px. Write "Hvem der har meldt sig for nylig".
4. **The back link is "Nearby"** (fault 10) → "I nærheden".
5. **A lone filter chip.** "Noder og repeatere" is the only chip, so it filters nothing. Remove it, or add the other chips.
6. **The rows are larger than elsewhere.** They are ~65 px tall, with ~17 px bold names, and reach the page edge (fault 6), while the search field is half-width. Use the shared list row and width. The star has no label: add the tooltip "Gem som favorit".

## alerts (Alarmer)

**What a person wants to know:** "Are there any official warnings right now?"

1. **The issue form is shown to everyone.** "UDSTED EN ADVARSEL" (Status, Slags, Hændelse, Alvorlighed, Gyldig, Tekst) fills the page. Its hint says "Kræver maarse-host startet med --issuer-key", which is a CLI flag (the owner's rule is settings, not arguments). Hide the whole card unless an issuer key is set in settings. Give the key a field in settings.
2. **The intro is in English.** "Only alerts signed by a trusted issuer are shown here, each once. Messages typed on #bulletin are never alerts." (fault 1). Write it in plain Danish in one line: "Her vises kun officielle advarsler."
3. **Mixed words.** The title says "Alarmer", the content says "advarsler", and the subtitle says "Signerede offentlige advarsler, verificeret af maarse-host". Pick "Advarsler" everywhere. Drop the subtitle, or write "Officielle advarsler".
4. **The empty state reads badly.** "Ingen advarsler modtaget, siden siden blev åbnet." ("siden siden") → "Ingen advarsler lige nu."
5. **The button looks disabled.** "Udsted øvelsesadvarsel" is dim green without an explanation. This is fixed by fault 1 above.

## activity (Aktivitet)

**What a person wants to know:** "Has anything gone wrong lately?"

1. **Repeated errors fill the screen.** The same "Fejl: maarse-host has no Bluetooth code or name …" appears 2× at 1400 px and 4× at 1000 px, plus "has no radio of its own" 2×. They fill the whole view at 1000 px, in English (fault 1). Collapse identical lines into one ("… ×4, senest 13.18"). Write each error in plain Danish with the action as a button.
2. **One row per heard node.** "Heard: Unnamed · 8b06", "· bfd1", "· d823" … (12+ rows, English). Merge them into one row: "Hørte 12 radioer" that expands.
3. **Red rows are loud.** Each error row has a full dark-red background. Use the normal row with a red icon, and put a single summary at the top ("3 problemer – se dem").
4. **Developer lines.** "Node 095cc5f3 (protokol v2, højst 142 bytes pr. besked)" and "2 forbindelse(r) oppe" are technical. Move them under the "Forbindelser" filter, or write "Forbundet til Må:rse (2 forbindelser)".
5. **The times use another font.** The timestamps ("13.09.05") are monospace with seconds. Use the body font and "13.09" (shared fault 2). The list reaches the page edge (fault 6).

## map (Kort)

**What a person wants to know:** "Where are my friends and the radios near me?"

1. **Four control styles in the top bar.** A dropdown ("Dækning: fra"), a native checkbox in a larger font ("Delt kort"), and two outline buttons ("Vis alle noder", "Brug uden internet"). Use the chip or switch style for all, or move them under one "Lag" button (as on Android).
2. **The subtitle is technical.** "Kort fra internettet. Noder, der deler en position i deres annoncering." → drop it, or write "Folk og radioer, der deler deres position".
3. **Empty value after a dot.** "Repeater ·" ends in a separator with nothing after it (dk_oe_hjermitslev, dk_nj01_backbone). Leave out the dot when there is no value.
4. **A lone word.** "3 noder har ikke delt en position og tegnes / ikke." puts "ikke." alone on the second line at 1400 px. Write "3 radioer har ingen position."
5. **The avatars all say "D".** Every list avatar is the letter "D". Use the type icon (person, mast, sensor) in the colour from the legend.
6. **Jargon in the legend and chips.** The legend has "Node" next to Person and Repeater. The chip says "APRS-stationer". The filter chips wrap onto two rows in the side panel. Explain or drop "Node". Put APRS behind Avanceret.
7. **"Dig" is not on the map.** The legend shows "Dig", but no own marker is visible. Show it, or drop the legend entry when your position is unknown.

## pages (Udforsk)

**What a person wants to know:** "What can I read from people near me?"

1. **A floating button.** "Kom i gang med Pages" sits directly under the "Uden navn" card with no gap, and looks like a tooltip. Put it in its own row with normal spacing, or make it a card ("Lav din egen side").
2. **Cut-off placeholder.** "Søg i Pages, eller skriv en adress" is cut at both widths. Shorten it to "Søg eller skriv en adresse" (and see fault 7).
3. **Unlabelled icon buttons.** The document and gear icons next to the search field have no labels. Add tooltips ("Dine sider", "Indstillinger"), or use text buttons.
4. **A different layout.** The content is a centred column (344–1231 px at 1400), while all other pages are left-aligned from the menu. The empty favourites card text is indented further and in a larger font. Use the shared page width and card padding.
5. **An unexplained dot.** The green dot right of "ANNONCERET NU" has no label. Add one ("Live"), or remove it. The "1 hop" text is green like a link: use grey.

## pagesettings (Indstillinger for Pages)

**What a person wants to know:** "Which pages do I see, and is it saved for offline use?"

1. **A dim red button floats alone.** "Ryd Senest besøgt" sits between two cards in a faded red, and looks disabled. Put it as a row inside a card ("Senest besøgt – Ryd"), with a normal danger style and a confirm step. "Senest besøgt" should not be capitalised in the middle of the label.
2. **The option "Fra"** (radio list) reads as "From". Write "Vis ikke noget".
3. **"Skjulte Pages · Ingen"** is a full card with grey text, and it does not look clickable. Make it a normal row with a chevron. See fault 7 for "Pages".
4. **The back link is "Explore"** (fault 10) → "Udforsk". The subtitle "Det, Udforsk viser" is unclear: drop it.
5. **The cards stop at ~955 px**, while other pages stop at ~1295 px (fault 6).

## sharepages (Dine Pages)

Judged at 1000 px. The 1400 px retake is missing, but the coordinator's own look at 1400 px is included in point 1.

**What a person wants to know:** "Can others read my pages, and how do I make one?"

1. **Two cards say the same thing, both in jargon.** The amber card "Deling" ("Deler ikke: denne node er en klient. Giv den en anden rolle (Indstillinger > Radioer, rolle og regioner), så deles siderne." plus "Pages er Må:rse-markup-filer (.mu) … repeater, relay eller anchor. En klient, fx en telefon …") is followed by the card "Denne computer deler ikke Pages endnu" ("Pages deles af en node, der sender beskeder videre for andre. Giv den rollen Repeater under Rolle og regioner."). The two cards also name different menu paths. Keep one card: "Andre kan ikke se dine sider endnu." with one button. Drop "node", "klient", "relay", "anchor", ".mu" and "maarse://".
2. **What the button does is not clear.** "Del dine egne Pages" does not say that it changes the computer's role. Check the button against [who-is-the-node.md](../concepts/who-is-the-node.md) (no step may switch the mode as a side effect). If it changes the role, say so and ask first ("Computeren begynder at sende beskeder videre for andre. Fortsæt?").
3. **"Pages" and English in the header.** The back link is "Explore" (fault 10), and the title "Dine Pages" and the subtitle "Pages, denne computer deler med nettet" use "Pages" (fault 7). Write "Dine sider" and "Sider, andre kan læse".
4. **File names instead of titles.** The field "Ny side, fx index.mu eller nyt/i-dag.mu" asks for a file path. The line "Du kan også lægge filerne i sidemappen i værtens datamappe." is technical. Ask for "Sidens navn" and let the app make the file name. Put the folder hint behind Detaljer.
5. **Three button styles in one card.** "Importér filer" and "Importér en mappe" are outline buttons, while "Ny side" is filled and as tall as the input (same as meshcore-setup 4). Use one size. Make "Ny side" the main button.
6. **The empty state comes last.** "Filer / Ingen sidefiler endnu." sits at the bottom. With no pages, show "Du har ingen sider endnu" with "Ny side" first, and the sharing status after it.
7. **The cards stop at ~840 px at 1000 px**, while other pages reach ~980 px (fault 6, as on pagesettings 5). The raw data path seen behind the wizard in the old capture is not on this page.

## connections (Forbindelser)

**What a person wants to know:** "How is my computer connected to the network?" This is an expert page.

1. **It should not be in Enkel visning.** Routing role, "Backbone (TCP)", "Lyt på", "Forbind til", "Min offentlige adresse" and "DHT-seeds" are for experts only. Show the page only in Avanceret visning. Otherwise show one summary line ("Forbundet til internettet via nj01") with the fields behind Detaljer.
2. **The role help is a paragraph in English.** "Anchor is the default for a host on a computer. A client forwards nothing, a repeater …" (5 lines, fault 1, 8 lines at 1000 px). It also contradicts the field, which shows "Klient". Write one line per option in the dropdown itself. Also check the who-is-the-node rule: when the computer is the node, is a role choice correct here?
3. **A double negative.** The checkbox "Del ikke anonyme tal" is ticked to *not* share, and has a 5-line explanation. Turn it into a switch "Del anonyme tal om dækning" (on = share), with a one-line hint.
4. **Empty fields with defaults in the hints** ("Standard 127.0.0.1:4242", "vært:port, én pr. linje") and native checkboxes (faults 8, 9).
5. **The subtitle is technical.** "Alt, der ikke er radioen. Gemmes i settings.txt; værten genstarter ved gem" → "Internet og server". Show the restart notice only after saving.

## computer (Denne computer)

**What a person wants to know:** "How much does Må:rse keep on my computer, and can my phone reach it?"

1. **Six empty number fields.** Historik, Største fil, Filpostkasse, Heraf pr. modtager and Min postkasse each show an empty box with "Standard …" below (fault 9). Show the current values. Keep only "Gem beskeder i 90 dage" in plain view. Put sizes in MB/KB and "Min postkasse (32 hex-tegn)" behind Avanceret.
2. **Negative checkboxes.** "Gem ingen historik", "Lad ikke telefoner finde denne computer" and "Åbn ikke browseren ved start" are ticked to turn something off. Use positive switches: "Gem historik", "Telefoner kan finde computeren", "Åbn Må:rse ved start".
3. **Long help text.** The Webklient hint "Bruges kun, når webadressen ovenfor er åben mod netværket. Normalt fortæller …" runs over 3–4 lines. The label "Lad ikke telefoner finde denne computer" wraps onto 2 lines at both widths. Cut both to one line.
4. **A technical value.** "Standard 127.0.0.1:8080. 0.0.0.0:8080 giver fjernadgang" → a switch "Tillad adgang fra andre enheder på netværket", with the address behind Detaljer.
5. **The subtitle mentions settings.txt** (same as connections 5). The "Andre indstillinger (avanceret)" card is below the fold and was not judged.
