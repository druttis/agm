# AGM — riktlinjer för utveckling

## Aktuellt mål

AGM är ett generellt verktyg för att läsa, analysera, optimera och generera x86-assembler. 4klang är ett integrationstest. Programspecifika kontroller som ljudrendering hör hemma i respektive testmiljö.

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

- [x] Läs in en `.asm`-fil och bevara teckenkodning, radslut, indrag, kommentarer och tomrader.
- [x] Dela upp källtexten i token med filnamn, rad, kolumn och exakt textintervall. Hantera strängar, talformat, operatorer och fortsättningsrader.
- [x] Inför en separat källrepresentation med `AsmDefineNode`, `AsmUndefNode`, `AsmAssignNode` och `AsmIncludeNode` för `%define`, `%idefine`, `%undef`, `%assign` och `%include`.
- [x] Modellera nästlade `%if`, `%ifdef`, `%ifndef`, `%elif`, `%else` och `%endif` med `AsmConditionalNode`. Bevara alla grenar.
- [x] Inför `AsmMacroNode`, `AsmMacroCallNode` och `AsmRepeatNode` för `%macro`, `%endmacro`, makroanrop, `%rep` och `%endrep`.
- [x] Testa att inläsning och utskrift utan ändringar ger byteidentisk källtext, även för okända direktiv.

### Fas 24 – Preprocessor och makroexpansion

- [x] Inför `AsmPreprocessorVisitor` med konfigurerbara definitioner och sökvägar för inkluderade filer.
- [x] Utvärdera definitioner, uttryck och villkor i källordning. Läs bara in inkluderade filer från aktiva grenar.
- [x] Expandera makroparametrar, makrolokala etiketter och upprepningar. Begränsa rekursion och total expansionsstorlek med tydliga felmeddelanden.
- [x] Spåra varje expanderad instruktion till ursprungsfil, källintervall, makrodefinition och anropsplats.
- [x] Jämför expansionen med NASM:s preprocessor för samma definitioner och sökvägar. Rapportera konstruktioner som saknar stöd.

### Fas 25 – Parser från NASM till assemblerträdet

- [x] Omvandla den expanderade koden till befintliga `AsmProgramNode`, sektioner, etiketter, instruktioner, data, reservationer och justeringar.
- [x] Tolka BITS, SECTION, GLOBAL och EXTERN samt lokala etiketter, framåtreferenser och symboluttryck. Kräv uttrycklig information om funktionsgränser när de behövs för optimering.
- [x] Tolka register, heltalsuttryck, storleksprefix och minnesoperander med bas, index, skala, förskjutning och relativa adresser.
- [x] Återanvänd instruktionstabellen och valideringen för 16-, 32- och 64-bitarsläge, x87, SSE och SSE2. Koppla diagnostik till ursprunglig källtext.
- [x] Testa inläsning och återgenerering utan optimering mot NASM. Jämför sektionsinnehåll, symboler och relokeringar där formatet stöder dem.

### Fas 26 – Optimering med bevarad källstruktur

- [x] Koppla optimerarnas ändringar till källintervall och bevara kommentarer, formatering och oförändrade rader.
- [x] Erbjud två utdataformer, en källfil med bevarade direktiv och en fristående fil med expanderad kod för vald konfiguration.
- [x] Skydda inaktiva grenar, makrodefinitioner och inkluderade filer. Hoppa över ändringar som inte entydigt kan återföras till källan eller enbart är giltiga för en viss konfiguration i delad kod.
- [x] Avstå från optimering när okänd syntax, indirekta referenser eller layoutberoenden gör analysen osäker. Redovisa berörda rader och orsaker.
- [x] Testa att samma makro på flera anropsplatser och samma fil med olika definitioner behåller avsett beteende efter omskrivning.

### Fas 27 – Läs, optimera och spara en ASM-fil

- [x] Koppla ihop inläsning, preprocessing, parsning, validering, optimering och utskrift i ett Java-API och ett kommandoradsverktyg.
- [x] Låt användaren ange in- och utfil, processorläge, tillägg, NASM-format, definitioner, sökvägar, utdataform och optimeringsmål.
- [x] Erbjud förhandsgranskning med textdiff, storlek före och efter, uppskattade cykler, verifieringsstatus och överhoppade ändringar.
- [x] Läs in resultatet på nytt och assemblera med samma inställningar före sparning. Skriv till separat fil som standard och ersätt originalet atomiskt endast på uttrycklig begäran.
- [x] Testa hela flödet på exempel med flera filer, villkor, makron och kommentarer. Kontrollera att fel lämnar originalet och befintlig utfil orörda.

### Fas 28 – NASM-kompatibilitet med 4klang

Målet är att läsa, validera och återgenerera hela `4klang.asm` med `4klang.inc` i 32-bitarsläge för Win32. Kör varje integrationstest både med filernas standarddefinitioner och med `-DUSE_SECTIONS=1`. Jämför varje variant med sitt eget NASM-resultat. Verifiera först flödet utan optimering.

#### 28.1 – Reproducerbara referensfall

- [x] Ordna en stabil testkälla utanför `build/`. Dokumentera filversioner, kontrollsummor, NASM-version, sökvägar, definitioner och nödvändiga instruktionstillägg. Kontrollera villkoren för att distribuera testfilerna.
- [x] Skapa referenser med `nasm -E -f win32` och `nasm -f win32` för båda varianterna. Spara diagnostik och skilj varningar för kolonlösa etiketter från assembleringsfel.
- [x] Lägg till ett minimalt regressionstest för `struc go4kENV_val` och felet `Unscoped label .attac` på rad 118 i den aktuella inkluderingsfilen.

#### 28.2 – Preprocessing och makron

- [x] Testa parameteriserade `%define` som `ATTAC(val)`, tomma ersättningar och nästlade anrop i argument till flerradsmakron. Kontrollera argumentgränser, substitutionsordning och rekursionsskydd.
- [x] Jämför aktiva grenar, exporterade namn och genererade data med NASM för bland annat `%ifdef USE_SECTIONS`, `%if MAX_VOICES > 1`, `export_func` och `GO4K_ENV`. Ta hänsyn till NASM:s egna makron och radmarkörer vid jämförelsen.
- [x] Testa att fel i expanderade uttryck pekar ut både definitionen i inkluderingsfilen och anropsplatsen.

#### 28.3 – Strukturer, symboler och uttryck

- [x] Hantera `STRUC` och `ENDSTRUC` med egen positionsräknare. Beräkna fältens byteoffset från elementbredd och antal. Återställ omgivande sektion och etikettscope utan att reservera utrymme för själva typdefinitionen.
- [x] Skilj den explicita etiketten `.size` från NASM:s automatiska `<namn>_size`. Testa att `go4kENV_val.attac` är 0, `go4kENV_val.gain` är 16 och `go4kENV_val.size` är 20.
- [x] Lös `EQU`, kolonlösa etiketter och beroenden mellan strukturer, exempelvis `go4k_instrument.size * MAX_INSTRUMENTS * MAX_VOICES`. Skilj absoluta värden från relokerbara symboler.
- [x] Testa operatorprioritet, parenteser och fältdifferenser i adresser som `[VAL-(go4kDLL_val.size-go4kDLL_val.delay)/4]`. Rapportera odefinierade namn, cykler, dubbla fält och oavslutade strukturer vid rätt källrad.

#### 28.4 – Sektioner och data

- [x] Bevara namn, ordning, attributen `code`, `data`, `bss` och `align=1` samt positionen vid återgång till en sektion. Testa både standardsektioner och egna sektioner som `.g4kbss1` och `.g4kdat1`.
- [x] Jämför reserverade storlekar, makrogenererade datalistor, symbolreferenser och bitmönster för flyttalskonstanter som `dd 0.0078125` med NASM. Kontrollera att BSS inte får initialiserade byte.

#### 28.5 – Instruktionsformer och effekter

- [x] Inventera aktiva instruktionsformer efter expansion i båda varianterna. Komplettera saknade heltalsformer, storleksprefix, implicita operander och adresseringssätt med positiva och negativa tester.
- [x] Kontrollera x87-former för bland annat `FILD`, `FISTP`, `FUCOMIP`, `FCMOVB`, `FPREM`, `FSCALE`, `F2XM1`, `FSIN` och `FYL2X`. Testa operandordning, läges- och tilläggskrav, stackförändringar, flaggor och minnesåtkomst.
- [x] Låt analys och optimering avstå från omskrivningar över okända effekter. Testa att begränsat emulatorstöd redovisas som oavgjord verifiering.

#### 28.6 – Integration och godkännandekrav

- [x] Läs och validera båda varianterna via Java-API och CLI utan att hoppa över aktiva satser. Kontrollera byteidentisk källtext vid oförändrad utskrift och assemblera även den fristående återgenererade filen utan originalets inkluderingsfil.
- [x] Jämför Win32-objektens sektionsordning, attribut, justering, innehåll, BSS-storlek, symbolvärden, bindningar och relokeringar. Dokumentera normalisering av tidsstämplar och andra irrelevanta metadata. Rapportera första avvikelsen per sektion.
- [x] Testa `--preview` och sparning till separat fil med optimering. Kontrollera att delad kod, makron, inaktiva grenar och inkluderade filer skyddas. Redovisa överhoppade ändringar och verifieringsstatus separat från assembleringsresultatet.
- [x] Kör `./gradlew.bat test nativeTest` och dokumentera båda integrationstesterna i [INSTRUCTIONS.md](INSTRUCTIONS.md). Markera fasen klar först när hela referensmaterialet har körts i båda konfigurationerna.

### Fas 29 – Säker storleksoptimering av 4klang

Låt `AsmOptimizationGoal.SIZE` hitta och verifiera lokala besparingar även i moduler med indirekta anrop och layoutberoenden. Använd båda Win32-konfigurationerna från fas 28. Mät kod och initialiserade data före länkning, utan Crinkler. Referensen är 1 977 byte kod och 1 944 byte data. Fas 29 når 3 919 byte med flyttbar kod och 3 911 byte med de extra minnes- och flaggvillkoren i [INSTRUCTIONS.md](INSTRUCTIONS.md). De lokala bevisen kompletteras av en byteidentisk ljudrendering i båda konfigurationerna. Helmodulens symboliska kontroll är oavgjord.

#### 29.1 – Lokal optimering och indirekt kontrollflöde

- [x] Identifiera vilka basblock och källintervall som kan skrivas om oberoende av okända anropsmål. Bevara publika ingångar, adressreferenser och observerbara avstånd mellan etiketter.
- [x] Analysera hopp- och funktionstabeller med symbolreferenser, indexintervall och skala. Testa `go4k_synth_commands`, ofullständiga tabeller och index utan kända gränser. Behåll okända mål när analysen saknar tillräckligt underlag.
- [x] Testa att ett indirekt anrop tillåter en oberoende lokal förenkling men blockerar ändringar som kräver okända register-, flagg- eller minneseffekter. Rapportera orsaken per berört källintervall.

#### 29.2 – Smalare operander och bitmasker

- [x] Härled minsta användbara operandbredd för `TEST` från masken och levande flaggor. Beräkna rätt byteoffset i little-endian-ordning och kontrollera att den nya adresseringen är giltig.
- [x] Pröva de fyra fallen med `FST_ADD` och `FST_POP` där `test word [VAL-2], mask` kan bli `test byte [VAL-1], (mask >> 8)`. Kontrollera alla 65 536 ordvärden och följ flaggorna även genom hopp och returer. Testa särskilt levande PF och SF.
- [x] Kräv bevis eller ett uttryckligt kontrakt för att ändrad läsbredd bevarar observerbara minnesåtkomster och fel. Testa sidgränser, adressomslag, otillgängliga byte och minnesmappad I/O. Avstå när underlaget saknas.

#### 29.3 – Gemensamma kodsekvenser och x87

- [x] Sök efter upprepade sekvenser och gemensamma avslutningar i syntens funktioner. Räkna in extra hopp, anrop, returer och stackåtkomster. Bevara externa ingångar och anropskontrakt.
- [x] Pröva kortare x87-sekvenser med hjälp av stackanalysen från fas 11. Kontrollera stackordning, djup, precision, avrundning, statusord och undantag med modellen från fas 20.
- [x] Testa varje regel med både ett säkert fall och ett motfall. Kontrollera att upprepade optimeringspass når ett stabilt resultat.

#### 29.4 – Provassemblering och verifiering

- [x] Provassemblera alternativa sekvenser med NASM och mät även hela modulen efter varje vald kombination. Räkna in ändrade hopplängder, förskjutningar och justeringar. Förkasta ogiltiga kandidater och uteblivna nettobesparingar vid `SIZE`.
- [x] Koppla kandidaterna till verifieringen från fas 22. Redovisa antaganden, bevis, motexempel och oavgjorda resultat. Tillåt endast bevisade omskrivningar i verifierat läge.
- [x] Kör `./gradlew.bat test nativeTest` och jämför original och optimerad 4klang med och utan `USE_SECTIONS`. Kontrollera symboler, relokeringar, observerbara resultat och bevarad källstruktur. Redovisa kod, data och sparade byte per regel i `--preview` och dokumentera utfallet i [INSTRUCTIONS.md](INSTRUCTIONS.md).

### Fas 30 – Korrekthet och robusthet

- [x] Bevara strängkonstanters bytevärden från respektive källfil genom preprocessing, parsning och återgenerering. Jämför `db 'å'` och efterföljande etikettvärden med NASM för UTF-8 och Windows-1252, även i inkluderade filer.
- [x] Inför ett valbart strikt verifieringsläge i fil-API och CLI. Kräv bevisad ekvivalens för att spara ändrad kod. Testa alla tre verifieringsutfall och kontrollera att avvisade ändringar lämnar original och befintlig utfil orörda.
- [x] Modellera riktningsflaggan DF för `CLD`, `STD`, `LODSD`, `SCASD` och `REP STOSD`. Testa båda riktningarna, noll iterationer och att aritmetiska instruktioner bevarar DF.
- [x] Kontrollera att upprepade optimeringspass på större program når ett stabilt resultat. Rapportera vilket pass som orsakar en cykel eller överskrider iterationsgränsen.

### Fas 31 – Exekvering och differentialtestning av x86-program

- [x] Automatisera assemblering, eventuell länkning och körning av fristående testprogram. Välj mellan emulator och direkt körning utifrån processorläge och värdmiljö.
- [x] Kör original och optimerad kod med samma indata och starttillstånd. Definiera per testfall vilka register, flaggor, minnesområden, utgångar och fel som ska jämföras.
- [x] Testa avsiktliga avvikelser och rapportera första skillnaden. Skilj programfel från fel i testmiljön och överskridna tidsgränser.
- [x] Differentialtesta fler optimeringsregler mot assemblerad maskinkod med reproducerbara starttillstånd. Spara avvikande fall som regressionstester enligt fas 22.

### Fas 32 – Utökad NASM- och x86-kompatibilitet

- [x] Inventera syntax och instruktionsformer som saknas i representativa ASM-filer. Prioritera efter förekomst och dokumentera återstående begränsningar.
- [x] Modellera adressstorlek för implicita operander, bland annat stränginstruktioner och `LOOPNE`. Kontrollera val av index- och räknarregister samt giltiga adressprefix i alla tre processorlägen.
- [x] Utöka parser, instruktionstabeller, effekter och NASM-utskrift tillsammans för prioriterade former. Testa giltiga och ogiltiga kombinationer av läge, tillägg och operandstorlek.
- [x] Jämför återgenererade program med NASM utan optimering. Kontrollera sektionsinnehåll, symbolvärden och relokeringar där formatet medger det.

Fas 32 utökar adressprefix för implicita operander och stödet för LOOP-familjen, `PUSH symbol` och `FNINIT`. Se [INSTRUCTIONS.md](INSTRUCTIONS.md) för inventering, testfall och kvarvarande begränsningar.

### Fas 33 – Fördjupad semantisk analys och optimering

- [x] Förfina fakta om register, flaggor och värdeintervall längs villkorliga grenar. Testa hur fakta förenas vid loopar och gemensamma efterföljare.
- [x] Kombinera aliasanalys, stackplatser och anropskontrakt för att avgöra vilka minnesvärden som kan återanvändas över basblocksgränser.
- [x] Använd analysen för att eliminera redundanta beräkningar och minnesläsningar. Testa motfall med delregister, överlappande minne, möjliga fel och okända anropsmål.
- [x] Verifiera omskrivningarna med modellerna från fas 16–22 och jämför med maskinkod där stöd finns. Redovisa kvarstående antaganden.

Fas 33 använder `AsmPathFacts`, `AsmAvailableLoads` och `AsmRedundancyOptimizer`. Återanvändning av stackvärden kräver privat stack. Se [INSTRUCTIONS.md](INSTRUCTIONS.md) för anropskontrakt, verifiering och begränsningar.

### Fas 34 – Global storleksoptimering av hela program

- [x] Sök efter kombinationer av blockordning, gemensamma avslutningar, hjälpfunktioner och instruktionsval över funktionsgränser. Bevara publika ingångar, ABI och observerbara layoutberoenden.
- [x] Mät hela modulen med NASM och räkna in hoppavstånd, justeringar, data och extra anropskod. Testa kombinationer där den lokalt minsta kandidaten ger ett större slutresultat.
- [x] Inför en reproducerbar sökbudget och behåll det bästa godkända resultatet när budgeten tar slut. Kontrollera att `SIZE` aldrig ökar den uppmätta totalstorleken.
- [x] Jämför program med olika kontrollflöden, minnesmönster och instruktionsuppsättningar mot sina respektive original. Redovisa kodstorlek, initialiserade data, söktid, verifieringsstatus och observerbara resultat.

Fas 34 använder `AsmOptimizer.optimizeSize` och `AsmGlobalSize.search` för en flyttbar kodsektion med oförändrade datasektioner. Se [INSTRUCTIONS.md](INSTRUCTIONS.md) för verifieringsvillkor, budget och mätresultat.

### Fas 35 – Storleksoptimering efter länkning och komprimering

- [x] Inför ett valbart mätsteg för externa länkare och komprimeringsverktyg, exempelvis Crinkler. Håll det separat från NASM-genereringen. Dokumentera verktygsversion, flaggor, indata, objektordning och villkor för distribution.
- [x] Skapa reproducerbara referensbyggen för flera testprogram. Mät variationen mellan upprepade länkningar med samma inställningar.
- [x] Jämför godkända kandidater efter den länkade och komprimerade filens storlek. Testa fall där större okomprimerad kod ger en mindre slutfil.
- [x] Kontrollera körbarhet och observerbara resultat enligt testfallen från fas 31. Rapportera storlek före och efter komprimering, länktid och verifieringsstatus per konfiguration.

Fas 35 använder `AsmLinkedSize.search` för betrodda program. Sätt `AGM_CRINKLER` för att köra Win32-referenserna med MSVC och Crinkler. Se [INSTRUCTIONS.md](INSTRUCTIONS.md) för verktyg, mätvärden och kontroll av processreturer.

### Fas 36 – Prestanda, kontinuerlig integration och distribution

- [x] Mät körtid och minnesanvändning för inläsning, analys, optimering, verifiering och externa verktyg på små och stora program. Dokumentera testmiljö och referensvärden.
- [x] Konfigurera GitHub Actions med Java 25 och NASM 3.02. Verifiera `test`, `nativeTest` och separat redovisning av körda, överhoppade och felande tester lokalt.
- [ ] Bekräfta att den första körningen på GitHub Actions klarar tester och installationskontroll samt visar testsammanställningen.
- [x] Kör valfria integrationstester separat där externa verktyg och referensfiler finns. Håll material med distributionsbegränsningar utanför publika artefakter.
- [x] Lägg till `README.md` med installation, ett körbart CLI-exempel, verifieringslägen och länkar till [INSTRUCTIONS.md](INSTRUCTIONS.md).
- [x] Definiera versionshantering och bygg en versionsmärkt distribution. Testa installation, förhandsgranskning och sparning i en ren miljö.

### Fas 37 – Kod och data för bättre komprimering med Crinkler

Inför `AsmOptimizationGoal.COMPRESSED_SIZE` för att minimera den färdiga filens storlek. Återanvänd kandidatsökningen från fas 34 och mätningen från fas 35. Håll komprimeringsmålet generellt och använd Crinkler som första referensverktyg.

#### 37.1 – Instruktionsval och återkommande byte

- [x] Pröva alternativa registertilldelningar som ger återkommande byte i ModR/M och SIB. Respektera delregister, implicita registerkrav och anropskonventioner.
- [x] Jämför ekvivalenta instruktionsformer utifrån hur ofta deras kodningar och omgivande bytemönster förekommer i programmet.
- [x] Pröva olika sätt att bilda och återanvända konstanter med återkommande bitmönster. Kontrollera operandbredd, teckenutökning och flaggor.
- [x] Jämför upprepad kod och inlining med delade avslutningar och hjälpfunktioner. Behåll även större okomprimerade kandidater för provkomprimering.

#### 37.2 – Ordning och sektionsindelning

- [x] Pröva att placera funktioner och basblock med liknande maskinkod nära varandra. Bevara publika ingångar och sekventiellt kontrollflöde.
- [x] Gruppera flyttbara data med liknande bytemönster. Bevara justering, åtkomsträttigheter och observerbara avstånd mellan symboler.
- [x] Variera kod- och dataplacering för att påverka hoppavstånd, adressförskjutningar och relokerade värden. Mät effekten efter länkning.
- [x] Jämför olika sektionsindelningar och objektordningar med länkarens egen omordning. Avstå när layoutberoenden eller indirekta referenser gör en flytt osäker.

#### 37.3 – Sökning i två steg och verifiering

- [x] Bygg en snabb statistisk kostnadsmodell som kan rangordna tusentals kandidater utifrån bytefrekvenser och återkommande sekvenser. Mät hur väl rangordningen förutsäger Crinklers resultat på separata testprogram.
- [x] Provkomprimera originalet och de mest lovande verifierade kandidaterna med Crinkler. Ange reproducerbara budgetar för kandidatsökning och externa körningar. Låt uppmätt slutstorlek avgöra valet.
- [x] Testa varje regel med både en tillåten och en blockerad omskrivning. Kontrollera körbarhet och observerbara resultat enligt fas 31 och 35. Behåll originalet om ingen godkänd kandidat ger en mätbar besparing.
- [x] Jämför `COMPRESSED_SIZE` med `SIZE` och originalet på flera program. Redovisa uppskattad kostnad, objektstorlek, komprimerad filstorlek, söktid, antal provkomprimeringar och verifieringsstatus.

Fas 37 använder `AsmCompressedSize.search` via Java-API:t. Flytt av data och byte av objektordning kräver uttryckliga villkor. Se [INSTRUCTIONS.md](INSTRUCTIONS.md) för sökbudgetar, verifieringsgränser och mätningar med Crinkler 3.0b.

### Fas 38 – NASM-kompatibilitet mot verkliga projekt

Utgå från 94 filer i Tubiform (2), Fluxerator (2), x64-NASM-Practice (20) och libjpeg-turbo (70). Vid första mätningen assemblerade NASM 3.02 alla 94 filer med vanliga varningsinställningar och 74 med AGM:s varningsflaggor. AGM slutförde en förhandsgranskning. Målet är att kunna redovisa varje fil från inläsning till återgenerering och förhandsgranskning. Mät optimeringsvinster separat.

#### 38.1 – Reproducerbara referenser

- [x] Versionshantera ett manifest och en testkörare utanför `build/`. Lås revisionerna för Tubiform (`37a224f`), Fluxerator (`a71bc1f`), x64-NASM-Practice (`cd83c14`) och libjpeg-turbo (`a09e168`). Dokumentera filurval, mål, definitioner, inkluderingssökvägar och hur `minirocket.inc` skapas.
- [x] Kör hela materialet som valfritt integrationstest. Håll externa källor utanför distributionen och lägg små fristående regressionstester i den ordinarie sviten.
- [x] Jämför NASM med projektets egna flaggor och med AGM:s varningsflaggor. Skilj assembleringsfel, varningar som behandlas som fel och AGM:s egna diagnostik från varandra.

#### 38.2 – Preprocessor och makron i libjpeg-turbo

- [x] Hantera `.nolist` i makrodeklarationer som `%imacro GET_GOT 1.nolist`. Testa parameterantal, intervall och ogiltiga suffix.
- [x] Implementera `%ifnidn` och närliggande tokenjämförelser. Kontrollera makroexpansion, skiftläge, tomma argument och nästlade villkor mot `nasm -E`.
- [x] Kör om samtliga 44 i386- och 26 x86_64-filer efter varje förbättring. Följ nya hinder genom inkluderade filer och makroanrop. Särredovisa instruktionskrav utanför nuvarande mål, bland annat AVX2 och 3DNow!.

#### 38.3 – Positionsuttryck och layout

- [x] Skilj `$` och `$$` från hexadecimala tal. Hantera `ORG`, sektionsrelativa `EQU` och uttryck som `$-1` och `$-4`. Bevara beroenden av instruktionslängd, justering och sektionsstart.
- [x] Kontrollera båda Tubiform-varianterna mot NASM byte för byte. Referensstorlekarna är 256 och 293 byte. Testa förskjutningsvarningar separat och blockera osäkra omskrivningar när kodbyte läses som data eller ändras under körning.
- [x] Kontrollera Fluxerators egen `4klang.asm` och `minirocket.asm` med tillhörande data. Jämför Win32-sektioner, symbolvärden och relokeringar mot respektive original.

#### 38.4 – Win64, data och instruktionsformer

- [x] Bevara implicit och explicit absolut respektive RIP-relativ adressering genom parser, NASM-generator och provassemblering. Testa `DEFAULT ABS` och `DEFAULT REL` även i optimerarens temporära kod. Kontrollera relokeringar utan att stänga av varningar generellt.
- [x] Stöd `TIMES` för upprepade data och decimala flyttalsvärden i `DQ`. Jämför bitmönster och efterföljande etikettvärden med NASM. Testa ogiltiga antal och gränsvärden.
- [x] Komplettera instruktionstabellerna för `CMPSB`, `STOSB`, `XLATB`, `FINIT` och `FISUB`. Testa operandformer, implicita register, DF, minne och x87-effekter. Rapportera oavgjort när verifieringsmodellen saknar stöd.

#### 38.5 – Godkännandekrav

- [x] Redovisa varje fils resultat för preprocessing, parsning, validering, oförändrad källtext, återgenererad maskinkod och `--preview --strict --goal size`. Ange första kvarvarande hinder med fil och rad. Räkna aldrig överhoppade aktiva satser som godkända.
- [x] Kontrollera att strikt läge bevarar original och befintlig utfil vid motexempel eller oavgjord ändring. Mät endast verifierade besparingar och särredovisa oförändrade program.
- [x] Kör `test`, `nativeTest` och den valfria sviten med alla 94 filer. Dokumentera före- och efterresultat per projekt i [INSTRUCTIONS.md](INSTRUCTIONS.md). Dela upp kvarvarande kompatibilitetsluckor i egna delmål innan fasen avslutas.

Fas 38 jämför alla 94 filer efter expansion. 15 når även ett validerat träd,
matchande objektfil och strikt förhandsgranskning. Se [INSTRUCTIONS.md](INSTRUCTIONS.md)
för körning och resultat. De återstående 79 filerna är inte godkända för optimering.

### Fas 39 – Återstående hinder från fas 38 (klar, 7 av 7)

- [x] Tubiform (2 filer). Modellera `INT`, segmentregister och övriga 16-bitarsformer. Jämför båda varianterna från AST och skydda självmodifierande kod och läsningar ur kodsektionen.
- [x] x64-NASM-Practice (7 filer). Hantera `PUSHF`, fristående `REP`, `FSTENV`, `FSTCW`, `FCOM`, operandlös `FDIV` och hopp till `$$`. Kontrollera flaggor, stack och x87-status.
- [x] libjpeg-turbo (45 filer). Bevara tvingad operandbredd och testa teckenutökning och gränsvärden mot NASM.
- [x] libjpeg-turbo (12 filer). Hantera explicita `near`-hopp och kontrollera hoppavstånd efter omskrivning.
- [x] libjpeg-turbo (2 filer). Lös konflikter mellan implicit och explicit `.text` med bevarade sektionsattribut.
- [x] libjpeg-turbo (11 filer). Modellera `PCMPEQW`, `PUSHFD`, `PINSRQ`, `VMOVDQU` och `VINSERTI128` med tilläggskrav. Inventera fortsatta hinder för AVX2 och 3DNow! separat.
- [x] Kör om alla 94 filer efter varje utökning. Grupperna ovan anger första hinder per fil och kan ändras efter varje körning.

Fas 39 täcker de ursprungliga hindren ovan. 35 av 94 filer matchar NASM från
ett validerat träd. 33 klarar strikt förhandsgranskning. Se [INSTRUCTIONS.md](INSTRUCTIONS.md)
för benchmark och inventeringen av AVX2 och 3DNow!.

### Separat uppföljning – fortsatt NASM-kompatibilitet efter fas 39

- [ ] Modellera positionsberoende `TIMES` i libjpeg-turbos utfyllnadsmakron. Kontrollera byte och symbolvärden för de 36 i386-filer som stannar där.
- [ ] Utöka AVX2-stödet för de 12 filer som nu stannar på vektorinstruktioner. Kontrollera också de sex som först behöver positionsuttrycken.
- [ ] Modellera 3DNow! som separat tillägg med MMX- och x87-effekter för de tre berörda i386-filerna.
- [ ] Komplettera `PREFETCHNTA`, `PMOVMSKB` och `MOVNTDQ` för tio SSE2-filer samt `CPUID` och `XGETBV` för processoridentifiering.

### Fas 40 – Jakten på varje byte

Målet är att komma under 34 607 byte för samma 33 filer som i fas 39 och under
3 911 byte för det separata 4klang-testet med samma minnes- och flaggvillkor.
Mät kod och initialiserade data före länkning. Behåll kraven på korrekthet och
redovisa nytillkomna filer separat så att jämförelsen förblir rättvis.

#### 40.1 – Analysera missade optimeringar

- [x] Rapportera regel, källplats och orsak för varje förkastad kandidat. Skilj saknade bevis från motexempel och utebliven storleksvinst.
- [x] Identifiera onödigt konservativa begränsningar och testa när de kan lättas utan att ändra observerbart beteende.
- [x] Rangordna möjligheterna efter uppskattad besparing och jämför uppskattningen med provassemblerade byte.

#### 40.2 – Kortare instruktionssekvenser

- [x] Pröva kortare instruktionsekvivalenter, implicita operander och kända flaggvärden.
- [x] Välj register som ger kortare kodning och återanvänd kända registervärden och konstanter. Kontrollera delregister, livlighet och anropskonventioner.
- [x] Testa varje regel med säkra fall och motfall. Kräv bevis för ändringar i strikt läge och kontrollera att upprepade pass når ett stabilt resultat.

#### 40.3 – Strukturell optimering

- [x] Dela gemensamma kodsekvenser och räkna in kostnaden för nya hopp, anrop, returer och stackåtkomster.
- [x] Pröva alternativa blockordningar och mät hela modulen med ändrade hoppavstånd, förskjutningar och justeringar.
- [x] Återanvänd data och konstanter när adresser, skrivningar, relokeringar och externa referenser tillåter det.

#### 40.4 – Kontinuerliga benchmarks

- [x] Kör `test`, `nativeTest` och `optionalTest` med alla 94 filer och båda 4klang-konfigurationerna efter varje ny regel.
- [x] Redovisa byte före och efter per regel, fil och projekt. Skilj mindre, större, oförändrade och omätbara fall. Kontrollera nettovinsten för den valda kombinationen.
- [x] Mät även färdiga Crinkler-filer för betrodda, körbara testfall med identiska länkarinställningar. Redovisa dessa resultat separat från objektstorleken.
- [x] Uppdatera [README.md](README.md) med uppmätta resultat, verifieringsstatus och instruktioner för att upprepa mätningen.

Fas 40 gav 34 595 byte med lokala bevis och uttryckligt kontrakt för flyttbar kod.
Strikt läge behöll samtliga 34 607 byte. Fyra filer blev mindre i den lokala
körningen, 29 var oförändrade och ingen växte. De två 4klang-varianterna gav
3 905 byte vardera med samma villkor som i fas 29. Helprogramsverifieringen
är oavgjord. Testerna kördes i omgångar efter regelgrupperna. Se
[README.md](README.md) och [INSTRUCTIONS.md](INSTRUCTIONS.md) för mätvillkor.

### Fas 41 – Crinkler-styrd optimering

- [x] Pröva alternativa instruktionsordningar, registerval och placeringar av kod och data som ger fler återkommande bytesekvenser.
- [x] Rangordna kandidater med kompressionsmodellen och provlänka de mest lovande med Crinkler. Behåll originalet om ingen verifierad kandidat ger en mindre slutfil.

### Fas 42 – Fullständig SDNA-kompatibilitet

- [x] Implementera saknade instruktionsformer, inklusive CVTSI2SS, med effekter och positiva och negativa tester.
- [x] Läs, preprocessa, validera och återgenerera både main.asm och 4klang.asm i den låsta SDNA-versionen. Kräv matchande Win32-objekt mot NASM.
- [x] Kör strikt och lokal storleksoptimering för båda filerna, verifiera utdata och dokumentera mätvärden och verifieringsgränser.

Prioritera fas 43, 45, 46 och 47 i den ordningen för att mäta och förbättra slutlig EXE-storlek.

### Fas 43 – Crinkler-benchmarks med SDNA och Fluxerator

- [x] Dokumentera reproducerbara Win32-byggen för båda projekten med låsta revisioner, verktygsversioner, beroenden, genererade filer och länkflaggor.
- [x] Provlänka hela projekten med Crinkler före optimering samt med `SIZE` och `COMPRESSED_SIZE`. Använd samma inställningar och oförändrade övriga objekt i varje jämförelse.
- [x] Upprepa mätningarna och redovisa objektstorlek, EXE-storlek, variation, sparade byte och verifieringsstatus per projekt i README.md. Dokumentera hur resultaten återskapas i INSTRUCTIONS.md.

### Fas 44 – Utökad instruktionstäckning för SSE till SSSE3

- [ ] Inventera saknade former för SSE, SSE2, SSE3 och SSSE3. Modellera tilläggens beroenden och lägeskrav.
- [ ] Implementera återstående former med operandvillkor, registereffekter per element, flaggor, minnesåtkomst, MXCSR och möjliga undantag där de är relevanta.
- [ ] Testa giltiga och ogiltiga former mot NASM i tillämpliga lägen. Rapportera oavgjort när verifieringsmodellen saknar stöd.

### Fas 45 – Symbolisk verifiering av globala och externa symboler

- [x] Modellera globala ingångar, symboladresser, relokeringar och möjliga överlapp mellan minnesområden.
- [x] Koppla externa anrop och data till uttryckliga kontrakt. Testa bevisad ekvivalens, motexempel och oavgjorda fall när underlag saknas.
- [x] Kör verifieringen på nytt för SDNA och Fluxerator och redovisa vilka ingångar som täcks och vilka antaganden som återstår.

### Fas 46 – Fördjupad Crinkler-optimering

- [x] Utöka fas 41 med registerval utifrån livstider och schemaläggning av oberoende instruktioner utifrån deras effekter.
- [x] Pröva alternativa placeringar av kod, sektioner och data. Skydda publika ingångar, justering, relokeringar och observerbara adressavstånd.
- [x] Mät varje regel separat och i kombination mot fas 43. Behåll originalet om ingen verifierad kandidat ger en mindre slutfil.

### Fas 47 – Automatisk kombinationssökning

- [x] Inför reproducerbar sökning med valbart frö och budget för kandidater, tid och provlänkningar. Pröva simulerad glödgning (simulated annealing).
- [x] Återanvänd mätningar för identiska byggindata och logga hur den bästa verifierade kandidaten kan återskapas.
- [x] Jämför med fas 46 vid samma provlänkningsbudget. Redovisa slutstorlek, söktid och variation mellan frön. Testa avbrott och återgång till originalet.

### Fas 48 – NASM-kompatibilitet för återstående 61 referensfiler

- [x] Klassificera första hindret för strikt mätning per fil i fas 42:s referensgrupp. Skilj syntax, expansion, objektavvikelser och verifieringsbegränsningar åt.
- [x] Åtgärda varje felgrupp med minimala regressionstester och jämför återgenererade objekt med NASM.
- [x] Kör hela gruppen om 94 filer och redovisa täckning per steg. Behåll den ursprungliga gruppen om 33 filer som separat jämförelse i README.md.

### Fas 49 – Batchoptimering av projekt med flera ASM-filer

- [x] Beskriv moduler, definitioner, inkluderingssökvägar, mål och länkordning i en projektkonfiguration.
- [x] Lös gemensamma symboler över modulgränser och skydda externa ingångar. Testa dubbla definitioner, olösta referenser och delade inkluderingsfiler.
- [x] Erbjud förhandsgranskning och sparning till separat katalog. Mät per modul och för hela projektet. Kontrollera att fel lämnar original och tidigare resultat orörda.

### Fas 50 – Stabilisering och AGM 1.0

- [x] Mät körtid och minnesanvändning för representativa projekt och jämför kodstorlek och packad storlek med tidigare referenser.
- [x] Kör enhets-, NASM-, integrations- och distributionstester från en ren byggmiljö. Redovisa överhoppade tester och kvarvarande begränsningar.
- [x] Verifiera installationsanvisningar, CLI-exempel, Java-API och licenser. Uppdatera README.md och versionshistoriken och bygg och provkör distributionspaketet för AGM 1.0.

### Fas 51 – Uppstädning och offentlig lansering

- [x] Flytta externa testprojekt till `.local/`, rensa gamla byggresultat och håll lokala IDE-inställningar utanför Git.
- [x] Städa temporära installationer automatiskt efter lyckade och misslyckade distributionstester.
- [x] Granska Git-historiken inför publicering och kontrollera den publicerade ZIP-filens kontrollsumma.
- [x] Lägg till märken för CI, licens och version samt projektbeskrivning och ämnesord på GitHub.
- [x] Gör repot publikt och verifiera att releasen går att hämta utan inloggning.

### NASM-kompatibilitet efter 1.0

- [x] Stöd `FTST` utan operander i alla tre processorlägena. Testa stackeffekter och jämför återgenererad Win32-kod med NASM.
- [x] Täck NASM:s klassiska x87-instruktioner, implicita operander och effekter. Läs tillbaka och assemblera formerna i alla tre lägen.
- [x] Bevara etikettskillnader i reservationer och MOV. Testa Win32-objekt, sektionsgränser och CLI-förhandsgranskning.
- [x] Utöka symboliska heltalsoperander, SETcc, CMOVcc, SHLD, SHRD, RCL och RCR. Kontrollera operandbredder, flaggor och Win32-relokeringar.
- [x] Täck stränginstruktionernas bredder och repetitionsprefix. Skilj operandlös MOVSD från SSE2 och testa adressbredd och partiella kopior vid fel.
- [x] Verifiera FTST i x87-emulatorn och Z3 för raka registersekvenser med angivet ingångsdjup och maskerade undantag.
- [x] Exponera `--goal compressed-size` för Win32 i CLI. Testa kandidaturval, provlänkning med Crinkler, sparning av ASM eller EXE och skydd av befintlig utfil vid fel.

- [x] [Ärende #1](https://github.com/druttis/agm/issues/1) – Bevara etikettskillnader inom samma sektion i data, hantera `FNSAVE` och `FRSTOR` med 108 bytes tillstånd samt expandera `%rotate`. Jämför Win32-objekt med NASM och testa CLI-förhandsgranskning.
