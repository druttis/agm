# AGM — riktlinjer för utveckling

## Aktuellt mål

Bygg ett gemensamt assemblerträd i Java 25 under `org.dru.agm.asm` för x86 i 16-, 32- och 64-bitarsläge. Modellera alla tre lägen från början. Håll processorläge, instruktionstillägg och utdataformat åtskilda.

Trädet ska gå att bygga, validera, optimera och skriva ut som NASM direkt. NASM sköter instruktionskodning och objektfiler.

## Arbeta i projektet

- Använd svenska i dialogen och engelska för Java-namn. Följ projektets stil med `final` på parametrar och immutabla fält.
- Behåll en liten AST-kärna. Lägg analys, omskrivning, exekvering och kodgenerering i separata visitors.
- Vid en ny nodtyp, uppdatera `AsmVisitor`, dess implementationer och relevanta tester i samma ändring. Kontrollera också hur noden påverkar ordning och sidoeffekter.
- Kör projektets befintliga tester. Redovisa vad som verifierats och vilka antaganden som återstår. Håll framtida experiment utanför ändringar som bara gäller en enskild visitor.

## Assemblerträd och visitors

Följande är planerad design. Kontrollera befintlig kod och tester innan du börjar.

- Använd immutabla `AsmNode` med `accept(AsmVisitor<R, D>, D)`. Dela traversal och omskrivning mellan visitors. Återanvänd oförändrade noder.
- Representera program, sektioner, etiketter, instruktioner, data, reserverat utrymme, justering, globala och externa symboler. Bevara ordningen inom varje sektion.
- Använd en gemensam `AsmInstructionNode` med opcode och typade operander. Modellera register, omedelbara värden, symbolreferenser och minne med storlek, bas, index, skala och förskjutning.
- Beskriv varje instruktionsform centralt med giltiga operandkombinationer, processorläge och tillägg. Ange explicita och implicita läsningar och skrivningar, inklusive delregister, flaggor, minne och x87-stackens förändringar. Validering och optimering ska dela dessa uppgifter.

## Utvecklingsplan

Markera ett delmål med `[x]` när det är implementerat och verifierat. Uppdatera checklistan i samma ändring. Dela upp delmål som bara är delvis klara.

### Fas 1 – Processorlägen, instruktionstillägg och register

- [x] Inför `AsmMode` med `BITS16`, `BITS32` och `BITS64` samt ett immutabelt `AsmTarget`.
- [x] Modellera x87, MMX, SSE och SSE2 som valbara `AsmFeature` och definiera beroenden mellan tilläggen.
- [x] Modellera operandstorlek och adressstorlek oberoende av processorläget.
- [x] Definiera registerfamiljer, delregister, överlapp och tillgänglighet per läge och tillägg. Testa kombinationer i alla tre lägen.

Fas 1 ligger i `org.dru.agm.asm.x86`. Processorlägena förutsätter minst 386. Flaggorna anger tillåtna instruktionstillägg. SSE2 aktiverar SSE, medan x87 och MMX väljs oberoende. Registeranalysen räknar försiktigt med att varje MMX-register kan överlappa varje x87-stackposition när TOP är okänd.

### Fas 2 – Symboler, bindningar, export och sektioner

- [x] Inför `AsmSymbol` och `AsmBinding` med `LOCAL`, `GLOBAL` och `EXTERN`.
- [x] Modellera export av funktioner och data separat från symbolbindning. Tillåt ett eget exportnamn.
- [x] Beskriv sektioner med namn och egenskaper för läsning, skrivning, exekvering och initialisering. Stöd kod, data, skrivskyddad data, BSS och egna sektioner.
- [x] Testa en modul med en intern funktion, en global funktion utan export, en exporterad funktion och en extern referens.

Fas 2 ligger i `org.dru.agm.asm.module`. `AsmSymbolTable` håller isär modulens symboler och publika exportnamn. En global symbol kan ha noll eller flera exportnamn. `AsmSection` beskriver sektionens egenskaper. Sektionsinnehåll och symbolernas definitionsplatser hör till AST-noderna i fas 3.

### Fas 3 – AST-noder och generella visitors

- [x] Lägg grunden med `AsmNode.accept` och det generiska gränssnittet `AsmVisitor<R, D>`.
- [x] Inför program-, sektions-, funktions-, block- och etikettnoder. Tillåt även kod direkt i en sektion.
- [x] Inför noder för data, reserverat utrymme och justering.
- [x] Lägg till besöksmetoder och gemensam traversering i `AsmAbstractVisitor`. Testa besöksordningen.
- [x] Implementera `AsmRewriterVisitor` och testa att oförändrade delträd behåller sin identitet.

Fas 3 ligger i `org.dru.agm.asm.ast`. `AsmProgramNode` samlar mål, symboltabell och ordnade sektioner. En funktion definierar sin egen ingångssymbol och har ett block som kropp. Sektioner kan även innehålla fristående noder. `AsmDataNode` lagrar byte i little-endian-ordning, `AsmReserveNode` räknar element och `AsmAlignNode` anger justering i byte. `AsmAbstractVisitor` besöker föräldern före barnen i källordning. `AsmRewriterVisitor` bygger bara om ändrade grenar.

### Fas 4 – Instruktioner, operandformer och metadata

- [x] Inför `AsmInstructionNode`, `AsmOpcode` och operander för register, omedelbara värden, minne och symbolreferenser.
- [x] Modellera giltiga operandkombinationer, adresseringssätt och krav på läge och tillägg per instruktionsform.
- [x] Beskriv explicita och implicita effekter på register, flaggor, minne, kontrollflöde och x87-stacken.
- [x] Täck heltalsinstruktioner, hopp, anrop och returer med tester för respektive instruktionsform.
- [x] Utöka och testa instruktionstabellerna för x87, MMX, SSE och SSE2.

Fas 4 använder `AsmInstructionNode` i `ast`, operander i `operand` och tabeller i `instruction`. `AsmRegister` implementerar `AsmOperand` direkt. `AsmInstructions.resolve(node, target)` kontrollerar en instruktion och ger en `AsmForm`. `AsmEffects.analyze(node, target)` beräknar effekterna. Se [INSTRUCTIONS.md](INSTRUCTIONS.md) för exempel, avgränsningar och testning.

Utöka instruktionstäckningen stegvis. Lägg till former, effekter och tester tillsammans. Kör `./gradlew.bat test nativeTest` för att även assemblera exemplen med NASM.

### Fas 5 – Validering och NASM-generering

- [x] Implementera `AsmValidationVisitor` för symboler, sektioner, operandformer, processorläge och tillägg. Testa både giltiga och ogiltiga program.
- [x] Implementera `AsmNasmWriterVisitor` för direktiv, symboler, sektioner, data och instruktioner. Håll länkarens exportinställningar separata.
- [x] Assemblera representativa program med NASM i alla tre lägen. Börja med Win32 och komplettera med 16-bitars flat binary och Win64.

Fas 5 använder `AsmValidationVisitor.validate(program)` i `validation` och `AsmNasmWriterVisitor.generate(program, format)` i `codegen.nasm`. Generatorn validerar alltid trädet före utskrift. Välj `AsmNasmFormat.BIN`, `WIN32` eller `WIN64` separat från processorläget. Se [INSTRUCTIONS.md](INSTRUCTIONS.md) för ett körbart exempel. Exportalias finns kvar i symboltabellen för länkaren.

### Fas 6 – Analys och optimeringsvisitors

- [x] Analysera symbolreferenser och vilka instruktionstillägg programmet faktiskt använder.
- [x] Bygg basblock och en kontrollflödesgraf för hopp, sekventiell exekvering och loopar.
- [x] Beräkna vilka register och flaggor som behövs längs varje exekveringsväg.
- [x] Inför separata visitors för lokala förenklingar, hoppoptimering och eliminering av död kod. Bevara externa ingångar och ta hänsyn till indirekta referenser.
- [x] Analysera x87-stackens djup och ordning där kontrollflöden möts innan stackoperationer optimeras.
- [x] Implementera registerallokering med hänsyn till delregister, implicita registerkrav och anropskonventioner.

Fas 6 ligger i `analysis` och `optimization`. Allokera eventuella virtuella heltalsregister med `AsmRegisterAllocator.allocate` före validering. `AsmOptimizer.optimize` kör lokala förenklingar, hoppoptimering och borttagning av oåtkomliga instruktioner tills trädet är stabilt. x87-analysen är separat. Se [INSTRUCTIONS.md](INSTRUCTIONS.md) för begränsningar och anropskontrakt.

Avstå från en omskrivning när effekterna är okända. Exempelvis får `mov eax, 0` bara ersättas med `xor eax, eax` om ändrade flaggor saknar betydelse.

Testa varje optimeringsregel med både ett tillåtet fall och ett fall där regeln måste avstå. Jämför observerbara resultat före och efter optimering, inklusive relevanta register, flaggor, minnesskrivningar och fel. Kontrollera att upprepade pass når ett stabilt resultat.

### Fas 7 – Semantisk analys och dataflöde

- [x] Beräkna vilka definitioner som kan nå varje programpunkt (reaching definitions).
- [x] Bygg use-def- och def-use-kedjor mellan läsningar och skrivningar.
- [x] Propagera kända konstanter genom kontrollflödesgrafen.
- [x] Propagera kopierade värden tills en relevant skrivning gör kopian ogiltig.
- [x] Analysera kända bitar och möjliga värdeintervall.
- [x] Analysera vilka minnesoperander som kan referera till samma lagringsplats.
- [x] Spåra stackpekarens förändringar och identifiera stackplatser.
- [x] Beräkna dominatorer och identifiera loopar.

Fas 7 använder kontrollflödesgrafen direkt med en gemensam arbetslista i `AsmForward`. En separat SSA-representation kan övervägas senare. Se [INSTRUCTIONS.md](INSTRUCTIONS.md) för analysresultat och begränsningar. Beräkna om fakta när trädet ändras. Mätning av kodstorlek från fas 15 och jämförande tester från fas 16 kan införas tidigt för att utvärdera nya regler.

### Fas 8 – Instruktionsoptimering

- [x] Beräkna konstanta uttryck i förväg (constant folding).
- [x] Förenkla uttryck med algebraiska identiteter.
- [x] Ersätt dyra operationer med billigare ekvivalenter (strength reduction).
- [x] Kombinera flera instruktioner till en när effekterna tillåter det.
- [x] Ta bort redundanta registerflyttar.
- [x] Ta bort redundanta minnesläsningar och minnesskrivningar.
- [x] Förenkla adresseringsuttryck och använd `LEA` där det är fördelaktigt.
- [x] Eliminera registerskrivningar vars resultat aldrig används.

Fas 8 ligger i `AsmInstructionOptimizer` och körs av `AsmOptimizer`. Reglerna arbetar lokalt i basblock och använder fas 7:s heltalsvärden och livlighetsanalysen från fas 6. Minnesregeln kräver uttryckligt val av privat stack enligt [INSTRUCTIONS.md](INSTRUCTIONS.md).

### Fas 9 – Kontrollflödesoptimering

- [x] Led om hopp förbi block där nästa väg redan är känd (jump threading).
- [x] Förenkla förgreningar med känt utfall (branch folding).
- [x] Invertera villkor för att undvika extra hopp.
- [x] Slå samman basblock när kontrollflödet tillåter det.
- [x] Identifiera och slå samman identiska kodsekvenser.
- [x] Dela gemensamma avslutningar mellan basblock (tail merging).
- [x] Ersätt lämpliga förgreningar med `CMOV` och `SETcc`.
- [x] Ordna om basblock för att förbättra den sekventiella exekveringen.

Fas 9 kör `AsmBranchOptimizer` före lokala instruktionsregler. Passet följer direkta hopp i grafen och använder lokala mönster inom sektioner och block. Villkorliga registerflyttar kräver `AsmFeature.CMOV`. Se [INSTRUCTIONS.md](INSTRUCTIONS.md) för omfattning och begränsningar.

### Fas 10 – Avancerad registerallokering

- [x] Bygg en interferensgraf för värden som behöver olika register.
- [x] Tilldela register med graffärgning.
- [x] Låt kompatibla värden dela register för att undvika kopiering (coalescing).
- [x] Dela upp värdens livstider (live range splitting).
- [x] Spill värden till stacken vid registerbrist och ladda tillbaka dem vid behov.
- [x] Återskapa billiga värden på plats (rematerialisering).
- [x] Återanvänd stackplatser för värden med skilda livstider.
- [x] Utöka registerallokeringen till MMX och XMM.
- [x] Optimera funktionsprologer och epiloger med hänsyn till anropskonventionen.

Fas 10 använder `AsmInterferenceGraph` för graffärgning och `AsmSpillPlan` vid registerbrist. Automatisk uppdelning, spill och ramhantering gäller raka 32- och 64-bitars bladblock med heltalstemporärer och utan befintlig stack- eller minnesåtkomst. Se [INSTRUCTIONS.md](INSTRUCTIONS.md) för begränsningar.

### Fas 11 – x87-optimeringar

- [x] Inför virtuella flyttalsregister.
- [x] Planera placeringen av värden på x87-stacken automatiskt.
- [x] Eliminera redundanta `FXCH`.
- [x] Optimera sekvenser med `FLD`, `FST` och `FSTP`.
- [x] Välj mellan vanliga och omvända aritmetiska instruktioner utifrån operandordningen.
- [x] Återanvänd värden som redan finns på FPU-stacken.
- [x] Balansera stackdjup och ordning mellan basblock.
- [x] Kontrollera att omskrivningarna bevarar avsedd precision och avrundning.

Fas 11 använder `AsmX87Planner.lower` för virtuella x87-värden och `AsmOptimizer.optimizeX87` för valfria omskrivningar av fysisk kod. Se [INSTRUCTIONS.md](INSTRUCTIONS.md) för operandordning, ingångsdjup och precisionskrav.

### Fas 12 – SSE/SSE2 och SIMD

- [x] Spåra läsningar och skrivningar per SIMD-element.
- [x] Eliminera redundanta omordningar av SIMD-element (shuffle).
- [x] Optimera överföringar mellan register.
- [x] Kombinera oberoende skalära operationer till packade operationer.
- [x] Vektorisera lämpliga beräkningar automatiskt.
- [x] Analysera minnesadressers justering inför val av SIMD-instruktioner.

Fas 12 kör registeroptimeringar i `AsmOptimizer.optimize`. Välj `AsmOptimizer.vectorize` för automatisk packning av raka skalära sekvenser under minnes- och flyttalsvillkoren i [INSTRUCTIONS.md](INSTRUCTIONS.md).

### Fas 13 – Funktionsövergripande optimering

- [x] Bygg en anropsgraf och markera okända anropsmål.
- [x] Infoga funktionskroppar vid lämpliga anropsplatser (inlining).
- [x] Bryt ut gemensamma kodsekvenser till hjälpfunktioner (outlining).
- [x] Optimera svansanrop (tail calls).
- [x] Eliminera oanvända funktioner med hänsyn till externa ingångar och indirekta referenser.
- [x] Analysera vilka register varje anrop kan skriva över.
- [x] Specialisera interna anropskonventioner med bibehållet externt ABI.
- [x] Propagera konstanter mellan funktioner.

Fas 13 har en separat anropsgraf och ett valbart pass för platta funktioner. Se [INSTRUCTIONS.md](INSTRUCTIONS.md) för ingångar, stackvillkor och vilka mönster som stöds.

### Fas 14 – Loopoptimeringar

- [x] Flytta loopinvarianta beräkningar ut ur loopar när det är säkert.
- [x] Rulla ut loopar (loop unrolling).
- [x] Identifiera induktionsvariabler och deras förändring per iteration.
- [x] Förenkla återkommande beräkningar i loopar (loop strength reduction).
- [x] Slå samman kompatibla loopar (loop fusion).
- [x] Flytta loopinvarianta villkor utanför loopen genom att skapa specialiserade loopvarianter (loop unswitching).

Fas 14 använder `AsmInduction.analyze` och det valbara passet `AsmOptimizer.optimizeLoops` för räknade heltalsloopar. Se [INSTRUCTIONS.md](INSTRUCTIONS.md) för begränsningar och avvägningar.

### Fas 15 – Kostnadsmodell och optimeringsstrategier

Inför konfigurerbara optimeringsmål i `AsmOptimizationGoal` med `SIZE`, `SPEED` och `BALANCED`.

- [x] Beräkna instruktionsstorlek och jämför med assemblerade byte.
- [x] Inför processorberoende kostnadsmodeller.
- [x] Modellera latens och genomströmning för instruktioner.
- [x] Schemalägg instruktioner utifrån beroenden och processorns resurser.
- [x] Jämför alternativa instruktionssekvenser utifrån valt optimeringsmål.
- [x] Sök iterativt efter bättre instruktionssekvenser.

Fas 15 använder NASM för storleksmätning och förenklade processorprofiler för cykeluppskattning. Se [INSTRUCTIONS.md](INSTRUCTIONS.md) för mål, vikter och sökbegränsningar.

### Fas 16 – Verifiering och superoptimering

- [x] Jämför originalkod och optimerad kod med samma indata (differential testing).
- [x] Generera giltiga slumpmässiga instruktionsträd med reproducerbara testfall.
- [x] Bygg eller integrera en referensemulator.
- [x] Inför symbolisk exekvering av instruktionssekvenser.
- [x] Kontrollera ekvivalens med en SMT-lösare.
- [x] Upptäck och verifiera nya optimeringsregler automatiskt.
- [x] Bygg en superoptimerare för korta instruktionssekvenser.

Fas 16 gäller raka heltalssekvenser på register. `AsmSequence` avgränsar instruktionerna som emulatorn och Z3-modellen stöder. Se [INSTRUCTIONS.md](INSTRUCTIONS.md) för verifieringsvillkor och sökbudget.

### Fas 17 – Verifiering av minne och stack

- [x] Utöka emulatorn med byteadresserat minne, läs- och skrivrättigheter samt little-endian-lagring.
- [x] Beräkna effektiva adresser med bas, index, skala och förskjutning. Testa adressomslag i 16-, 32- och 64-bitarsläge.
- [x] Modellera MOV, LEA, PUSH och POP med separata operand- och adressstorlekar.
- [x] Modellera minne i Z3 och kontrollera överlappande läsningar och skrivningar, även när två symboliska adresser kan vara lika.
- [x] Jämför register, flaggor, observerbart minne och minnesfel före och efter optimering. Testa antagandet om privat stack separat.

Fas 17 använder `AsmMemoryImage` samt bytearrayer i Z3 för platt minne. Se [INSTRUCTIONS.md](INSTRUCTIONS.md) för felhantering, adressbredder och privat stack.

### Fas 18 – Verifiering av kontrollflöde och loopar

- [x] Utöka emulatorn med instruktionspekare, etiketter, JMP och villkorliga hopp.
- [x] Följ båda grenarna vid symbolisk exekvering och låt Z3 utesluta omöjliga vägar.
- [x] Jämför slutläge och vald utgång för kod med flera kontrollflödesvägar, även när optimeringen ändrar etiketterna.
- [x] Inför gränser för exekveringssteg och antal vägar. Rapportera avbrutna kontroller som oavgjorda.
- [x] Verifiera loopomskrivningarna från fas 14 med gränsfall för varvantal, räknarbredd och registerberoenden. Redovisa vilka bevis som bara gäller ett begränsat antal varv.

### Fas 19 – Verifiering av funktioner och anropskonventioner

- [x] Modellera CALL och RET med returadresser, stackdjup och nästlade anrop.
- [x] Beskriv argument, returvärden, bevarade register, stackjustering och synliga minnesändringar för Win32 cdecl och Win64.
- [x] Modellera externa och indirekta anrop med uttryckliga kontrakt. Rapportera oavgjort när ett nödvändigt kontrakt saknas.
- [x] Kontrollera inlining, outlining, svansanrop och specialiserade interna anrop mot samma externa ABI.
- [x] Differentialtesta alla deklarerade ingångar före och efter eliminering av oanvända funktioner.

### Fas 20 – Verifiering av x87

- [x] Modellera x87-stackens åtta positioner, TOP, taggar, kontrollord och statusord.
- [x] Implementera laddning, lagring och grundläggande aritmetik med 80-bitars utökat format och explicit avrundning.
- [x] Testa precisionslägen, signerad nolla, subnormala tal, NaN, oändligheter och maskerade respektive omaskerade undantag.
- [x] Kontrollera symboliskt de operationer vars precision, avrundning och undantag kan återges exakt. Markera övriga som oavgjorda.
- [x] Jämför x87-optimeringarna från fas 11 med assemblerad referenskod och dokumentera när statusfält eller mellanavrundning får ignoreras.

### Fas 21 – Verifiering av SSE, SSE2 och SIMD

- [x] Modellera XMM-register bitvis och testa bevarade respektive nollställda övre element vid skalära operationer.
- [x] Verifiera registerkopior, packad heltalsaritmetik och omordningar av SIMD-element med bitvektorer i Z3.
- [x] Modellera skalära och packade flyttalsoperationer med MXCSR, avrundningslägen, undantagsflaggor, FTZ och DAZ.
- [x] Kontrollera justerade och ojusterade minnesoperationer, inklusive fel vid otillåten justering.
- [x] Jämför skalära och vektoriserade sekvenser från fas 12 med samma indata. Testa överlappande buffertar och att osäkra omskrivningar avvisas.

### Fas 22 – Verifierad optimeringssökning och regressionstester

- [x] Skilj i API och rapporter mellan bevisad ekvivalens, motexempel och oavgjort resultat. Ange modell, antaganden och sökgränser.
- [x] Återspela motexempel från Z3 i emulatorn och minimera felande instruktionsträd med bibehållen avvikelse.
- [x] Spara reproducerbara regressionstestfall med målarkitektur, frö, starttillstånd och berört optimeringspass.
- [x] Koppla verifieringen till kandidatsökningen från fas 15. Låt endast bevisade kandidater ersätta originalet i verifierat läge.
- [x] Jämför kandidater från superoptimeraren med SIZE, SPEED och BALANCED och redovisa kodstorlek, uppskattade cykler och verifieringstid separat.

### Fas 23 – NASM-källtext och preprocessordirektiv

- [ ] Läs in en `.asm`-fil och bevara teckenkodning, radslut, indrag, kommentarer och tomrader.
- [ ] Dela upp källtexten i token med filnamn, rad, kolumn och exakt textintervall. Hantera strängar, talformat, operatorer och fortsättningsrader.
- [ ] Inför en separat källrepresentation med `AsmDefineNode`, `AsmUndefNode`, `AsmAssignNode` och `AsmIncludeNode` för `%define`, `%idefine`, `%undef`, `%assign` och `%include`.
- [ ] Modellera nästlade `%if`, `%ifdef`, `%ifndef`, `%elif`, `%else` och `%endif` med `AsmConditionalNode`. Bevara alla grenar.
- [ ] Inför `AsmMacroNode`, `AsmMacroCallNode` och `AsmRepeatNode` för `%macro`, `%endmacro`, makroanrop, `%rep` och `%endrep`.
- [ ] Testa att inläsning och utskrift utan ändringar ger byteidentisk källtext, även för okända direktiv.

### Fas 24 – Preprocessor och makroexpansion

- [ ] Inför `AsmPreprocessorVisitor` med konfigurerbara definitioner och sökvägar för inkluderade filer.
- [ ] Utvärdera definitioner, uttryck och villkor i källordning. Läs bara in inkluderade filer från aktiva grenar.
- [ ] Expandera makroparametrar, makrolokala etiketter och upprepningar. Begränsa rekursion och total expansionsstorlek med tydliga felmeddelanden.
- [ ] Spåra varje expanderad instruktion till ursprungsfil, källintervall, makrodefinition och anropsplats.
- [ ] Jämför expansionen med NASM:s preprocessor för samma definitioner och sökvägar. Rapportera konstruktioner som saknar stöd.

### Fas 25 – Parser från NASM till assemblerträdet

- [ ] Omvandla den expanderade koden till befintliga `AsmProgramNode`, sektioner, etiketter, instruktioner, data, reservationer och justeringar.
- [ ] Tolka BITS, SECTION, GLOBAL och EXTERN samt lokala etiketter, framåtreferenser och symboluttryck. Kräv uttrycklig information om funktionsgränser när de behövs för optimering.
- [ ] Tolka register, heltalsuttryck, storleksprefix och minnesoperander med bas, index, skala, förskjutning och relativa adresser.
- [ ] Återanvänd instruktionstabellen och valideringen för 16-, 32- och 64-bitarsläge, x87, SSE och SSE2. Koppla diagnostik till ursprunglig källtext.
- [ ] Testa inläsning och återgenerering utan optimering mot NASM. Jämför sektionsinnehåll, symboler och relokeringar där formatet stöder dem.

### Fas 26 – Optimering med bevarad källstruktur

- [ ] Koppla optimerarnas ändringar till källintervall och bevara kommentarer, formatering och oförändrade rader.
- [ ] Erbjud två utdataformer, en källfil med bevarade direktiv och en fristående fil med expanderad kod för vald konfiguration.
- [ ] Skydda inaktiva grenar, makrodefinitioner och inkluderade filer. Hoppa över ändringar som inte entydigt kan återföras till källan eller enbart är giltiga för en viss konfiguration i delad kod.
- [ ] Avstå från optimering när okänd syntax, indirekta referenser eller layoutberoenden gör analysen osäker. Redovisa berörda rader och orsaker.
- [ ] Testa att samma makro på flera anropsplatser och samma fil med olika definitioner behåller avsett beteende efter omskrivning.

### Fas 27 – Läs, optimera och spara en ASM-fil

- [ ] Koppla ihop inläsning, preprocessing, parsning, validering, optimering och utskrift i ett Java-API och ett kommandoradsverktyg.
- [ ] Låt användaren ange in- och utfil, processorläge, tillägg, NASM-format, definitioner, sökvägar, utdataform och optimeringsmål.
- [ ] Erbjud förhandsgranskning med textdiff, storlek före och efter, uppskattade cykler, verifieringsstatus och överhoppade ändringar.
- [ ] Läs in resultatet på nytt och assemblera med samma inställningar före sparning. Skriv till separat fil som standard och ersätt originalet atomiskt endast på uttrycklig begäran.
- [ ] Testa hela flödet på exempel med flera filer, villkor, makron och kommentarer. Kontrollera att fel lämnar originalet och befintlig utfil orörda.
