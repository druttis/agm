# AGM 1.0.1

[![CI](https://github.com/druttis/agm/actions/workflows/ci.yml/badge.svg?branch=master)](https://github.com/druttis/agm/actions/workflows/ci.yml)
[![Licens MIT](https://img.shields.io/github/license/druttis/agm)](LICENSE)
[![Senaste version](https://img.shields.io/github/v/release/druttis/agm)](https://github.com/druttis/agm/releases/latest)

AGM läser, analyserar, optimerar och genererar x86-assembler för 16, 32 och 64 bitar. Java-API:t arbetar med ett gemensamt assemblerträd. Kommandoradsverktyget läser NASM-filer och kan bevara kommentarer, makron och villkor. NASM assemblerar resultatet.

[Vad kan AGM göra?](#vad-kan-agm-göra) · [Optimeringsmetoder](#optimeringsmetoder) · [Benchmarks](#benchmarks) · [Installation](#installation-på-windows-x64) · [CLI-exempel](#förhandsgranska-och-spara)

## Vad kan AGM göra?

* **Optimera en ASM-fil eller ett projekt.** Förhandsgranska en diff, se storleken före och efter och spara till en separat fil eller katalog. I [projektläge](#optimera-flera-asm-filer) kontrollerar AGM symboler mellan moduler och optimerar varje modul för sig.
* **Läsa och skriva NASM.** Följ definitioner, inkluderingsfiler, villkor, makron och upprepningar. Bevara källstrukturen med `preserve` eller skriv fristående kod för den valda konfigurationen med `expanded`. Utdataformaten är flat binary (`bin`), Win32 och Win64.
* **Analysera och generera kod i Java.** Bygg assemblerträdet direkt eller läs in källtext. Undersök vilka register och flaggor som behövs efter varje instruktion, vilka värden som når ett kodblock och vilka minnesåtkomster som kan överlappa. Validera operandformer, processorläge och instruktionstillägg före NASM-generering.
* **Kontrollera resultatet.** Provassemblera med NASM, jämför körningar med emulatorn eller pröva ekvivalens med Z3. [Verifieringsstatus](#verifiering) visar vad AGM har kunnat bevisa.

AGM stöder ett urval av heltalsinstruktioner, x87, MMX, 3DNow!, SSE-familjen, AVX och AVX2. En instruktion kan gå att läsa och återgenerera även när AGM saknar en modell för att bevisa en omskrivning.

## Benchmarks

**Från 13 till 8 byte (−38,5 %) i [det medföljande exemplet](examples/optimize.asm).** AGM tar bort en redundant registerflytt och ersätter `mov eax, 0` med `xor eax, eax`. Nästa instruktion skriver över de ändrade flaggorna. Z3 bevisade ekvivalens i AGM:s heltalsmodell (`PROVED`). [Kör exemplet själv](#förhandsgranska-och-spara).

### Hur mycket mindre blir verkliga NASM-projekt?

**4 av 92 filer blev mindre, 88 var oförändrade och ingen växte** med `--goal size --relocatable-code`. AGM sparade **12 byte** före länkning. De lokala bevisen förutsätter att ingångarna är symboliska och att programmet varken läser kodbyte eller förlitar sig på kodens placering.

| Fas 48 | Filer | Före | Efter | Sparat |
|---|---:|---:|---:|---:|
| Lokal optimering av Win32 och Win64 | 92 | 362 511 | 362 499 | 12 |
| Strikt på originalen för Win32 och Win64 | 92 | 362 511 | 362 511 | 0 |
| Strikt på byteidentiska 16-bitarskopior | 2 | 549 | 549 | 0 |
| **Strikt totalt** | **94** | **363 060** | **363 060** | **0** |

AGM läste och validerade **94 av 94 filer**. Både expansionen och det återgenererade assemblerträdet gav samma sektionsinnehåll som NASM för samtliga filer. Helprogramsverifieringen gav `INCONCLUSIVE` i alla 94 fall, så strikt läge behöll varje indatafil.

De två Tubiform-originalen ger fortfarande NASM-varningen `number-overflow`. Testet gör deras 8-bitarsförskjutningar explicita i separata kopior och kontrollerar att binärerna är byteidentiska före mätning. Lokal optimering gäller endast objektfiler här. [Täckning och mätvillkor](INSTRUCTIONS.md#fas-48--nasm-kompatibilitet).

#### Ursprungliga 33 filer från fas 39

Tabellen visar kod och initialiserade data i byte före länkning. Båda körningarna bevarade källstrukturen.

| Projekt | Mätta filer | Original | Strikt | Lokalt | Sparat lokalt |
|---|---:|---:|---:|---:|---:|
| Fluxerator | 2 av 2 | 5 517 | 5 517 | 5 517 | 0 |
| x64-NASM-Practice | 20 av 20 | 5 186 | 5 186 | 5 174 | 12 |
| libjpeg-turbo | 11 av 70 | 23 904 | 23 904 | 23 904 | 0 |
| Tubiform | 0 av 2 | – | – | – | – |
| **Totalt** | **33 av 94** | **34 607** | **34 607** | **34 595** | **12** |

I `uppercase.asm` sparade AGM 7 byte genom att kopiera adressen från RSI till RDI i stället för att läsa in samma adress två gånger. Fem kortare nollställningar sparade ytterligare 5 byte i tre filer. De 59 nytillkomna libjpeg-turbo-filerna gav ingen ytterligare besparing.

### 4klang för Win32

I ett separat test med expanderad kod minskade AGM **3 921 till 3 905 byte (−16 byte, −0,41 %)**. Resultatet var detsamma med och utan `USE_SECTIONS`.

| Ändring | Sparat | Kvar |
|---|---:|---:|
| Lägg en konstant i symbolreferensen när nästa instruktion skriver över flaggorna | 6 B | 3 915 B |
| Ta bort ett hopp till nästa instruktion | 2 B | 3 913 B |
| Smalna av fyra `TEST` med extra minnes- och flaggvillkor | 8 B | 3 905 B |

De sista 8 byten kräver att orden kan läsas utan observerbara sidoeffekter och att anroparen får ignorera aritmetiska returflaggor. Båda objektfilerna matchade en oberoende källändring. Helprogramsverifieringen är oavgjord. [Mätvillkor och körinstruktioner](INSTRUCTIONS.md#fas-40--lokal-storleksoptimering) finns i utvecklingsguiden.

### Mindre maskinkod kan ge en större packad fil

Tre små Win32-program länkades med Crinkler 3.0b före och efter optimering. `SIZE` väljer efter kodstorlek. `COMPRESSED_SIZE` jämför de packade filerna och kan behålla originalet. Alla varianter gav förväntat returvärde.

| Test | Kod före → SIZE | Packad originalfil | Packad med SIZE | Packad med COMPRESSED_SIZE |
|---|---:|---:|---:|---:|
| Två avslutningar | 26 → 17 B | 468 B | 470 B (+2) | 468 B (±0) |
| Registerflytt | 7 → 5 B | 468 B | 465 B (−3) | 465 B (−3) |
| Hopp och konstanter | 23 → 21 B | 477 B | 475 B (−2) | 475 B (−2) |

I fas 41 behöll AGM originalet i båda de nya Win32-testerna. För instruktionsordning och registerval gav sex provlänkningar **472–474 B** inklusive originalet på **472 B**. Även varianten som minskade objektets kod från 24 till 21 byte blev en byte större efter packning. För tre flyttbara dataobjekt gav alla fyra placeringarna **478 B**. Nettovinsten blev **0 byte** i båda fallen.

Mätningarna gjordes på Windows x64 med JDK 25 och NASM 3.02. Se [filurval och låsta revisioner](scripts/corpus38.txt) samt [körinstruktioner och mätvillkor](INSTRUCTIONS.md) för att upprepa testerna.

### Projektmätningar i AGM 1.0.0

Strikt förhandsgranskning av två ASM-moduler per projekt på Windows x64, med JDK 25.0.2 och NASM 3.02. Tabellen visar medianen av fem körningar i separata JVM-processer efter en första uppvärmningskörning.

| Projekt | Tid inklusive JVM-start och NASM | JVM-processens minnestopp | Kod och initialiserade data | Packad EXE med Crinkler SLOW |
|---|---:|---:|---:|---:|
| SDNA | 1,432 s | 411,4 MiB | 12 702 → 12 702 B | 4 082 B |
| Fluxerator | 0,867 s | 322,3 MiB | 5 517 → 5 517 B | 4 068 B |

Tiden och minnet gäller förhandsgranskningen. Packningen mättes separat. Båda projekten behöll sin tidigare kodstorlek och packade storlek. Fluxerators objekt inklusive C++ och COFF-metadata blev 31 570 byte mot tidigare 31 542. De extra 28 byten påverkade inte EXE-storleken. [Metod och testresultat](INSTRUCTIONS.md#fas-50--verifiering-av-agm-100).

### Crinkler på hela Win32-projekt

Med Crinkler 3.0b i läget **SLOW** ryms båda byggena inom 4 096 byte.
SDNA har 14 byte till godo och Fluxerator 28 byte. Bytet från INSTANT
till SLOW sparade 109 respektive 119 byte. **AGM sparade 0 byte** i båda profilerna.

| Projekt | Crinkler | OBJ totalt | EXE original | EXE med SIZE | EXE med COMPRESSED_SIZE | Variation |
|---|---|---:|---:|---:|---:|---:|
| SDNA | INSTANT | 35 048 B | 4 191 B | 4 191 B | 4 191 B | 0 B |
| SDNA | SLOW | 35 048 B | 4 082 B | 4 082 B | 4 082 B | 0 B |
| Fluxerator | INSTANT | 31 542 B | 4 187 B | 4 187 B | 4 187 B | 0 B |
| Fluxerator | SLOW | 31 542 B | 4 068 B | 4 068 B | 4 068 B | 0 B |

Tabellen visar referenserna från fas 43. Alla EXE-storlekar upprepades i fas 50.
Varje EXE-storlek bygger på tre länkningar. OBJ totalt inkluderar COFF-metadata
och för Fluxerator även de två C++-objekten. MSVC bäddar in sökvägar som kan
påverka OBJ-storleken. [Byggprofil och körinstruktioner](INSTRUCTIONS.md#fas-43--crinkler-för-hela-win32-projekt)
gäller de låsta källversionerna.

AGM återgenererade matchande Win32-objekt för alla fyra ASM-moduler.
Verifieringen av omskrivningar blev **oavgjord** för båda projekten.
SDNA:s huvudprogram och båda Fluxerator-modulerna har layoutberoenden.
SDNA:s 4klang-modul har observerbara adresser eller externa mål.
Båda optimeringsmålen behöll därför originalet. Demoprogrammen kördes inte.

### Fas 46 – registerval, schemaläggning och placering

Med samma INSTANT-profil som i fas 43 blev SDNA **4 191 B** och Fluxerator
**4 187 B**. Samtliga 27 EXE-filer per projekt var byteidentiska. Verifieringen
stoppade alla omskrivningar i de fyra demomodulerna före provlänkning.
De här mätningarna visar alltså att AGM behöll originalen.

I ett separat Win32-test kunde AGM verifiera och provlänka varje ändring.
Alla varianter hade 47 B kod och initialiserade data. Varje mätning upprepades
tre gånger med samma resultat och returkod 34.

| Regel | Packad EXE | Ändring mot original |
|---|---:|---:|
| Original | 500 B | 0 B |
| Registerval efter livstid | 500 B | 0 B |
| Schemaläggning | 500 B | 0 B |
| Korta kodblock först | 501 B | +1 B |
| Små dataobjekt först | 500 B | 0 B |
| Bytt sektionsordning | 500 B | 0 B |
| Alla fem tillsammans | 501 B | +1 B |

AGM behöll originalet även här. Se [regler och körinstruktioner](INSTRUCTIONS.md#fas-46--fördjupad-crinkler-optimering).

### Fas 47 – simulerad glödgning

Samma betrodda Win32-test som i fas 46 kördes med Crinkler 3.0b INSTANT.
Varje sökning fick 48 förslag, två minuter och **21 provlänkningar**.
Originalet mättes tre gånger och sex andra varianter tre gånger vardera.
Fas 46:s jämförelse kördes med en gemensam referens för alla fem regler och kombinationen.

| Sökning | Förslag | Cacheträffar | Söktid | Minsta godkända EXE |
|---|---:|---:|---:|---:|
| Fas 46, fast ordning | 6 | 0 | 10,00 s | 500 B |
| Fas 47, frö 17 | 6 | 0 | 9,60 s | 500 B |
| Fas 47, frö 47 | 7 | 1 | 9,68 s | 500 B |
| Fas 47, frö 97 | 9 | 3 | 9,50 s | 500 B |

**0 byte sparade och 0 byte variation mellan fröna.** Alla fyra sökningarna
nådde länkbudgeten och behöll originalet. Tiderna avser en körning per rad
inklusive verifiering och byggen. Testet täcker en del av de 32 möjliga
regelkombinationerna. [Körinstruktioner och söklogg](INSTRUCTIONS.md#fas-47--automatisk-kombinationssökning).

### Integrationstester med demokod

| Win32-källa | Kod och initialiserade data | AGM efter preprocessing | AGM efter AST-generering |
|---|---:|---|---|
| [SDNA](https://github.com/mrBuckRamJam/SDNA) main.asm | 6 983 B | Matchar NASM | Matchar NASM |
| SDNA 4klang.asm | 5 719 B | Matchar NASM | Matchar NASM |
| [Sk8](https://github.com/adamkohazi/demo-sk8) 4klang.asm | 3 201 B | Matchar NASM | Matchar NASM |
| [Fluxerator](https://github.com/vsariola/fluxerator) 4klang.asm | 4 531 B | Matchar NASM | Matchar NASM |
| Fluxerator minirocket.asm | 986 B | Matchar NASM | Matchar NASM |

Storlekarna gäller enskilda objekt före länkning. Fluxerator ingår i de 94 referensfilerna. [SDNA och Sk8 körs separat](INSTRUCTIONS.md#valfria-demotester) och påverkar inte totalsumman.

För SDNA gav både strikt och lokal storleksoptimering **12 702 → 12 702 B (0 B sparade)**. AGM behöll originalkällorna byte för byte.

Den symboliska verifieringen i fas 45 identifierade **18 globala kodingångar** i SDNA och Fluxerator. Ingen fick ett fullständigt bevis. Första hindren var ett saknat anropskontrakt, saknade dataadresser och flera kodsektioner. [Verifieringsrapporten](INSTRUCTIONS.md#fas-45--globala-ingångar-och-externa-kontrakt) redovisar varje modul.

## Optimeringsmetoder

### Välj vad AGM ska optimera

| Mål | Hur AGM väljer mellan alternativ | Tillgängligt i |
|---|---|---|
| `size` | Minst antal assemblerade byte. För BIN räknas hela filen, för objekt kod och initialiserade data före länkning. | CLI och Java |
| `speed` | Lägst uppskattat antal cykler. Färre byte avgör vid lika värden. | CLI och Java |
| `balanced` | Lägst värde för byte + 2 × uppskattade cykler. | CLI och Java |
| `compressed-size` | Minsta uppmätta packade program efter provlänkning. | CLI för Win32 med Crinkler samt Java |

Ange exempelvis `--goal size` i CLI:t. Standardmålet är `balanced` för en fil och `size` för ett projekt. `--cpu skylake` och `--cpu zen5` väljer förenklade modeller för latens och genomströmning. Cykeltalen är uppskattningar. [Så fungerar kostnadsmodellen](INSTRUCTIONS.md#kostnadsstyrd-optimering).

### Vanliga optimeringar

Den målstyrda sökningen kan jämföra originalet med lokala förenklingar, loopomskrivningar och schemaläggning. I Java kör `AsmOptimizer.optimize(program)` de vanliga instruktions- och kontrollflödespassen tills resultatet är stabilt. Varianten `optimize(program, goal, cpu, format)` använder den målstyrda sökningen och NASM.

| Metod | Exempel på vad AGM kan göra |
|---|---|
| Konstantberäkning och algebraisk förenkling | Slå ihop `mov eax, 5` följt av `add eax, 3` till `mov eax, 8` när flaggorna från additionen inte behövs. |
| Billigare instruktioner | Ersätta multiplikation med en positiv tvåpotens med `SHL`, eller kombinera en registerkopia och en addition till `LEA` när effekterna tillåter det. |
| Redundans och död kod | Ta bort onödiga registerkopior, skrivningar som skrivs över före läsning och instruktioner som ingen ingång kan nå. |
| Hopp och kodblock | Följa hoppkedjor, avgöra kända villkor, invertera grenar, dela gemensamma avslutningar och flytta block för att undvika hopp. Vissa grenar kan ersättas med `CMOV` eller `SETcc`. |
| Loopar | Rulla ut korta räknade loopar, slå ihop oberoende loopar, flytta konstanta beräkningar och villkor utanför loopen samt förenkla beräkningar med loopräknaren. |
| SIMD-register | Följa vilka byte i ett register som ändras och ta bort överflödiga kopior och omordningar av element. |
| Schemaläggning | Ändra ordning på oberoende registerinstruktioner inom ett kodblock med hänsyn till register, flaggor och processorns resurser. |

### När kan AGM ändra koden?

**Flaggorna måste ge rätt resultat.** `mov eax, 0` kan ofta kortas till `xor eax, eax`. Om ett efterföljande `jz` använder nollflaggan från en tidigare jämförelse skulle `xor` kunna ändra vilken väg programmet tar. Då måste AGM behålla `mov`.

**Utdataformen påverkar vilka ändringar som går att spara.** I följande exempel skriver den sista instruktionen över de aritmetiska flaggorna. AGM kan därför räkna ut värdet i EAX i förväg.

```nasm
bits 32
section .text
mov eax, 5
add eax, 3
add ecx, 7
```

Med `--goal size --strict --preview` gav AGM 1.0.0 följande resultat för samma indata.

| Utdataform | Byte | Vad hände? |
|---|---:|---|
| `--output-mode preserve` | 11 → 11 | AGM kunde inte entydigt koppla den sammanslagna instruktionen till de två källraderna och rapporterade `Ambiguous source mapping`. |
| `--output-mode expanded` | 11 → 8 | AGM ersatte de två första instruktionerna med `mov eax, 8` och behöll `add ecx, 7`. Z3 bevisade ekvivalens (`PROVED`). |

### Lokal storleksoptimering för Win32 och Win64

`--goal size --relocatable-code` väljer en separat sökning efter lokala besparingar. Den förutsätter symboliska ingångar och att programmet varken läser sina kodbyte eller kräver fasta kodpositioner. AGM provassemblerar hela modulen så att ändrade hopplängder och utfyllnad räknas med.

* **Register och adresser.** Återanvänd en redan inläst konstant eller symboladress, slå ihop en symbol och ett tillägg eller använd `xor eax, eax` i stället för `xor rax, rax` i 64-bitarsläge.
* **Kontrollflöde.** Pröva kortare förgreningar, gemensamma avslutningar och annan blockordning.
* **Extra antaganden i Win32.** Smalare `TEST` mot minne kräver garantier om läsbart minne och berörda flaggor. Ett känt x87-stackdjup kan tillåta att två `FXCH` som tar ut varandra tas bort. Se [villkor och uppmätta besparingar](INSTRUCTIONS.md#fas-40--lokal-storleksoptimering).

Ett lokalt bevis gäller den enskilda ändringen under angivna antaganden. Lägg till `--strict` om även hela den ändrade modulen måste vara bevisad före sparning.

### Specialiserade pass i Java

| API | Användning |
|---|---|
| `AsmRegisterAllocator.allocate` | Tilldela virtuella register med graffärgning, låt kompatibla värden dela register och använd stackplatser eller återskapa enkla värden vid registerbrist. |
| `AsmOptimizer.optimize(program, true)` | Återanvända värden på privata stackplatser och ta bort upprepade läsningar eller skrivningar. Kräver stabilt minne utan observerbara sidoeffekter. |
| `AsmOptimizer.optimizeFunctions` | Infoga små funktioner, bryta ut gemensam kod, ersätta svansanrop med hopp, specialisera argument och ta bort oanropade funktioner. Kräver kända ingångar och privata anropsramar. |
| `AsmX87Planner.lower` och `AsmOptimizer.optimizeX87` | Planera x87-stacken, återanvända värden, förenkla laddningar och stackbyten samt välja operandordning. Den fysiska optimeringen kräver känt ingångsdjup, maskerade undantag och att berörda statusfält inte observeras. |
| `AsmOptimizer.vectorize` | Packa fyra oberoende beräkningar med enkel precision eller två med dubbel precision till SIMD under särskilda minnes- och flyttalsvillkor. |
| `AsmOptimizer.superoptimize` | Söka efter kortare, symboliskt verifierade alternativ till korta raka heltalssekvenser inom en given sökbudget. |
| `AsmOptimizer.optimizeSize` | Pröva kombinationer av omskrivningar och mäta hela modulens storlek före länkning. |
| `AsmCompressedSize.search` och `AsmAnnealing.search` | Uppskatta komprimerbarhet och provlänka kandidater med olika registerval, instruktionsföljder och placeringar av kod, data och sektioner. Sök bland regelkombinationer med systematisk genomgång eller simulerad glödgning. |

För ett 4K-intro är **storleken efter packning** avgörande. I [ett av Win32-testerna](#mindre-maskinkod-kan-ge-en-större-packad-fil) krympte koden från 24 till 21 byte medan den packade filen växte med en byte. Använd bara betrodda program vid provlänkning som kör de byggda filerna. [API, sökbudgetar och begränsningar](INSTRUCTIONS.md#komprimeringsmedveten-sökning-fas-37).

## Installation på Windows x64

Hämta **agm-1.0.1.zip** från [GitHub Releases](https://github.com/druttis/agm/releases/latest) för en färdig distribution.

Installera JDK 25 och NASM 3.02. Ange `JAVA_HOME` eller ha `java` i PATH. Lägg `nasm.exe` i PATH eller ange hela sökvägen i `NASM_EXE`. ZIP-filen innehåller startskript, Java-beroenden inklusive Z3, exempel och dokumentation.

Bygg från projektroten och packa upp i en ny katalog med PowerShell.

```powershell
./gradlew.bat distZip
Expand-Archive ./build/distributions/agm-1.0.1.zip -DestinationPath ./install
Set-Location ./install/agm-1.0.1
```

Med en färdig ZIP-fil räcker det att packa upp den och gå till katalogen som innehåller `bin` och `lib`.

## Optimera flera ASM-filer

I [tvåmodulsexemplet](examples/project/demo.agm) anropar `main.asm` den publika funktionen `helper` i `helper.asm`. AGM tar bort en redundant `mov eax, eax` och behåller båda ingångarna. Summan före länkning minskar från **14 till 12 byte**.

Kör från den uppackade katalogen. Välj en ny utdatakatalog.

```powershell
./bin/agm.bat --project examples/project/demo.agm --preview
./bin/agm.bat --project examples/project/demo.agm -o result-project
```

Rapporten visar diff, verifieringsstatus och byte per modul samt total storlek. AGM kopierar projektfilen och aktiva inkluderingsfiler till resultatet. [Projektformat och symbolkontroller](INSTRUCTIONS.md#fas-49--batchoptimering).

## Förhandsgranska och spara

Kör följande från den uppackade katalogen.

```powershell
./bin/agm.bat examples/optimize.asm -I examples/include -D FAST=1 --output-mode expanded --goal size --strict --preview
./bin/agm.bat examples/optimize.asm -I examples/include -D FAST=1 --output-mode expanded --goal size --strict -o result.asm
nasm -f win32 result.asm -o result.obj
```

`--preview` visar diff, storlek, uppskattade cykler och verifieringsresultat. `expanded` skriver fristående kod för valda definitioner. Standardläget `preserve` bevarar källstrukturen. Utan `-o` skapas normalt en separat fil med ändelsen `.optimized.asm`. Endast `--in-place` ersätter originalet.

### Provlänka med Crinkler

```powershell
./bin/agm.bat synth.asm --format win32 --features x87,cmov,sse3 --goal compressed-size --crinkler C:\tools\Crinkler.exe --startup play.obj --candidates 32 --budget 12 -o player.exe
```

Byt till `-o winner.asm` för att spara den valda fristående källfilen.
`--preview` provlänkar utan att spara. CLI:n kör NASM och Crinkler men startar
aldrig spelaren. Se [Crinkler i CLI](INSTRUCTIONS.md#crinkler-i-cli) för
bibliotek, ingångssymbol och verifieringsgränser.

## Verifiering

- `PROVED` betyder att ekvivalensen har bevisats inom angiven modell och dess antaganden.
- `COUNTEREXAMPLE` blockerar sparning.
- `INCONCLUSIVE` innebär att ett bevis saknas. Standardläget kan spara resultatet. `--strict` kräver bevis för ändrade byte.

AGM stöder ett urval av NASM-syntax och x86-instruktioner. Verifieringsmodellerna täcker en delmängd. Läs [INSTRUCTIONS.md](INSTRUCTIONS.md) om instruktioner, verifieringsgränser, Java-API, CLI och mätningar.

Med `AsmCompressedSize.search` och `AsmOptimizationGoal.COMPRESSED_SIZE` kan Java-API:t rangordna kodvarianter och provkomprimera de mest lovande med exempelvis Crinkler. Använd bara betrodda program. Sökningen kör både den vanliga och den komprimerade filen. Se fas 35–37 i [INSTRUCTIONS.md](INSTRUCTIONS.md) för verktyg, budgetar och jämförelser.

## Licens och optimerad kod

AGM distribueras under [MIT-licensen](LICENSE). Copyright (c) 2026 druttis.
Medföljande bibliotek har [egna licenser](THIRD-PARTY.md).

AGM gör inga anspråk på din assemblerkod eller resultatet av optimeringen.
Du får använda resultatet i exempelvis 4K-introer, demoproduktioner och kommersiella
program utan att ange AGM eller bifoga AGM:s licenstext enbart för att du har använt
verktyget. Licensvillkoren för den ursprungliga koden och andra komponenter gäller fortfarande.

## Utveckling och versioner

Se [versionshistoriken](CHANGELOG.md).

Kör `./gradlew.bat test nativeTest` i projektroten. Referenstesterna på Windows x64 behöver Visual C++ Build Tools med x64-länkare och Windows SDK. Kör `./gradlew.bat optionalTest` separat för lokala 4klang-filer och Crinkler. Se [utvecklingsplanen på GitHub](https://github.com/druttis/agm/blob/HEAD/AGENTS.md).

Versionen i `build.gradle.kts` följer semantisk versionering. Höj huvudversionen för inkompatibla ändringar i publikt API eller CLI, mellanversionen för bakåtkompatibla funktioner och sista numret för rättningar. `-rc.N` anger en utgivningskandidat. Vid utgivning används Git-taggen `v<version>` och arkivet `agm-<version>.zip`.
