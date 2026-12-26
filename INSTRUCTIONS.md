# Instruktioner i AGM

En `AsmInstructionNode` kan ligga direkt i en sektion eller i ett block. Samma nod kan prövas mot flera mål. Konstruktion och kontroll av operandformen sker separat.

```java
import org.dru.agm.asm.ast.AsmInstructionNode;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.operand.AsmMemory;
import org.dru.agm.asm.x86.*;
import java.util.Set;

import static org.dru.agm.asm.instruction.AsmOpcode.*;
import static org.dru.agm.asm.x86.AsmOperandSize.*;
import static org.dru.agm.asm.x86.AsmRegister.*;

final var target = new AsmTarget(AsmMode.BITS32, Set.of(AsmFeature.X87, AsmFeature.SSE2));
final var address = new AsmMemory(DWORD, EBX, ECX, 4, 16);
final var load = new AsmInstructionNode(MOV, EAX, address);
final var form = AsmInstructions.resolve(load, target);
final var effects = AsmEffects.analyze(load, target);
final var sum = new AsmInstructionNode(FADDP, ST1, ST0);
final var delta = AsmEffects.analyze(sum, target).x87Delta();
```

I exemplet läser MOV registren EBX och ECX samt ett 32-bitars minnesvärde och skriver EAX. För FADDP blir `delta` −1. Registerindex vid en pop avser positionen före pop. Vid en push avser ST0 den nya toppen.

## Instruktionsformer

`AsmInstructions.forms(opcode)` visar vilka former som stöds. Varje form anger tillåtna lägen, eventuellt tillägg och varje operands typ, storlek och åtkomst. Samma opcode kan exempelvis kräva MMX för MM-register och SSE2 för XMM-register. En ogiltig eller ännu ej stödd kombination ger `IllegalArgumentException` vid uppslag.

- `AsmImmediate` innehåller ett heltal. Formen avgör om det ryms och om det måste kunna teckenutökas.
- `AsmSymbolReference` är en symbol med ett valfritt heltalstillägg. Använd `AsmMemory` för åtkomst till minne vid en symbol.
- `AsmDifference` anger två etiketter inom samma sektion och ett heltalstillägg. NASM beräknar skillnaden vid slutlig layout. Båda etiketterna måste vara definierade i modulen.
- `AsmMemory` beskriver symbol, bas, index, skala och förskjutning. Operandstorleken avser värdet i minnet. Adressstorleken kan anges separat och härleds annars från registren eller processorläget.

Tabellen täcker ett urval av heltal, kontrollflöde, x87, MMX, SSE och SSE2. Den använder explicita operandformer och täcker inte alla NASM-förkortningar, instruktionsprefix eller CPU-generationer. Segmentöverskridningar, fjärranrop och kontrollregister ingår inte. Symbolbindning, sektioner och slutlig layout kontrolleras separat från enskilda instruktioner.

### Etikettskillnader i reservationer och MOV

```nasm
section .data
patches_data: db 4, 5, 6
patches_end:
section .bss
normalized: resd patches_end - patches_data
syn_bss_end:
section .text
    mov ecx, syn_bss_end - normalized
    ret
```

Här reserverar `resd` tre dubbelord. `ECX` får avståndet i byte, alltså 12.
När `AsmReserveNode.difference()` är skild från `null` kan `count()` inte läsas före assemblering.
AGM bevarar uttrycken och avstår från omskrivningar som kan ändra avstånden.
NASM:s krav på att reservationsstorleken måste kunna beräknas i tid gäller fortfarande.

### Symboloperander, villkor, skift och stränginstruktioner

`MOV`, `ADD`, `ADC`, `SUB`, `SBB`, `AND`, `OR`, `XOR`, `CMP` och `TEST` kan ta en
symbol med konstant tillägg eller en etikettskillnad som omedelbart värde.
`add esi, patches_data` adderar adressen. Hakparenteser runt symbolen ger en
minnesläsning. Utdataformatet begränsar möjliga relokeringar. För Win32 behövs
32-bitars relokeringar. Symbolisk verifiering av adresser kräver länkningsuppgifter.

Alla 16 villkor och deras alias stöds för `SETcc` på byte i register eller minne
och `CMOVcc` med register- eller minneskälla. Välj `--features cmov` för `CMOVcc`.
`SHLD` och `SHRD` tar en destination i register eller minne, ett lika brett
källregister och ett skiftantal som byte eller `CL`. Bredden är 16, 32 eller 64 bitar.

Utan operander kopierar `movsd` ett dubbelord med implicita indexregister.
Med XMM-operander väljs SSE2-formen. `MOVS`, `LODS`, `STOS`, `CMPS` och `SCAS`
stöder suffixen B, W, D och i 64-bitarsläge Q. `INS` och `OUTS` stöder B, W och D.
Adressbredden styr index och repetitionsräknare. `REP` stöds för alla dessa
familjer och `REPE`/`REPZ` samt `REPNE`/`REPNZ` för jämförelser. `AsmEmulator.runString`
behåller utförda iterationer vid minnesfel. Port-I/O ger oavgjort resultat.

### Klassisk x87 i NASM

Tabellen täcker de 98 instruktionsnamnen i [NASM:s FPU-lista](https://www.nasm.us/doc/nasmaf.html)
samt `FWAIT` med aliaset `WAIT`. Använd `--features x87`. För `FCMOVcc` behövs även
`cmov` och för `FISTTP` även `sse3`. SSE3 aktiverar SSE2. Parsern översätter
förkortningar som `fsub` till `fsubp st1, st0` och `fsub to st3` till `fsub st3, st0`.
Miljö och komplett tillstånd använder lägets standardbredd, 14 respektive 94 byte
i 16-bitarsläge och 28 respektive 108 byte i 32- och 64-bitarsläge.

`FTST` läser ST0 och påverkar x87-statusordet. Heltalsflaggorna förblir oförändrade.
Emulatorn hanterar även tom stack, signerad nolla, NaN och subnormala tal.
Z3-modellen jämför stack, villkorsbitar och undantagsflaggorna IE och DE vid
maskerade undantag. För en rak, anonym Win32-sekvens med giltig ST0 vid ingång
kan exempelvis `ftst` följt av `ret` kontrolleras med
`--features x87 --goal size --relocatable-code --x87-depth 1 --preview`.
Ange det verkliga ingångsdjupet. Blandad kod kan fortfarande ge `INCONCLUSIVE`.
Stackanalysen avstår från att anta ett bestämt djup efter `FPTAN` och `FSINCOS`
eftersom C2 avgör om en ny stackposition tillkommer. Även ändringar i TOP eller
taggar som kan ge luckor gör stackordningen okänd. Stödet för inläsning, effektanalys
och utskrift är bredare än emulatorns och den symboliska verifieringens stöd.

## Effektanalys

Läsningar och skrivningar omfattar explicita och implicita register. Använd även `overlaps` och `writeCovers` när delregister analyseras. `flagsUndefined` anger flaggor vars tidigare värde inte kan förutsättas finnas kvar. För variabla skift räknas även tidigare flaggor som lästa eftersom antalet skift kan bli noll.

Kontrollflödet beskrivs av `flow`. CALL beskriver själva anropet inklusive stackskrivningen. Behandla anrop som barriärer tills den anropade kodens effekter är kända. Stackpekaren antas följa processorläget. `fpuState` anger berörd FPU- eller SIMD-status på gruppnivå. Analysen simulerar varken alla statusbitar eller samtliga processorundantag.

## Hela program och NASM

Följande exempel kan köras i JShell med `jshell --class-path build/classes/java/main` efter `./gradlew.bat classes`.

```java
import java.util.*;
import java.nio.file.*;
import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.module.*;
import org.dru.agm.asm.x86.*;
import org.dru.agm.asm.codegen.nasm.*;
import static org.dru.agm.asm.instruction.AsmOpcode.*;
import static org.dru.agm.asm.x86.AsmRegister.*;

var target = new AsmTarget(AsmMode.BITS32, Set.of());
var entry = new AsmSymbol("zero", AsmBinding.GLOBAL, AsmSymbolKind.FUNCTION);
var symbols = new AsmSymbolTable(List.of(entry), List.of());
var body = new AsmBlockNode(List.of(
    new AsmInstructionNode(XOR, EAX, EAX),
    new AsmInstructionNode(RET)));
var text = new AsmSectionNode(AsmSection.TEXT, List.of(new AsmFunctionNode(entry, body)));
var program = new AsmProgramNode(target, symbols, List.of(text));
var source = AsmNasmWriterVisitor.generate(program, AsmNasmFormat.WIN32);
Files.writeString(Path.of("build/zero.asm"), source);
```

Kör sedan `nasm -Werror -f win32 build/zero.asm -o build/zero.obj` i terminalen.

| Format | Processorläge | NASM |
|---|---|---|
| BIN | 16, 32 eller 64 | `-f bin` |
| WIN32 | 32 | `-f win32` |
| WIN64 | 64 | `-f win64` |

`AsmValidationVisitor.validate(program)` kontrollerar att alla referenser stämmer med modulens symboltabell. Framåtreferenser är tillåtna. Varje lokal eller global symbol ska definieras exakt en gång. Funktioner definierar själva sin ingång. Samla varje namngiven sektion i en sektionsnod. Lägg kod i initierade körbara sektioner och reserverat utrymme i oinitierade sektioner.

Generatorn kör valideringen automatiskt och kontrollerar dessutom format och NASM-namn. I COFF används sektionstyperna code, data, rdata och bss. Egna sektionsnamn går bra med motsvarande flaggor. BIN saknar extern länkning och avvisar EXTERN. Symbolnamn får ett inledande `$` i källtexten för att även NASM-nyckelord ska kunna användas som namn. Lokala namn som börjar med punkt får egna interna etiketter. Exportalias skickas separat till länkaren av den som bygger biblioteket.

## Analys och optimering

Följande anrop fortsätter JShell-exemplet ovan.

```java
import org.dru.agm.asm.analysis.*;
import org.dru.agm.asm.optimization.*;
var symbolsUsed = AsmSymbolAnalysisVisitor.analyze(program);
var graph = AsmControlFlow.build(program);
var live = AsmLiveness.analyze(graph);
var stack = AsmX87Stack.analyze(graph, 0);
var optimized = AsmOptimizer.optimize(program);
```

Index räknar instruktioner från noll i trädets besöksordning. Varje förekomst har ett eget index även om flera delar av trädet delar samma nod. Ett basblock omfattar intervallet från `first` till precis före `endExclusive`. Efterföljare anges med instruktionsindex. Ett anrop har en separat måladress och en kant till fortsättningen efter anropet.

Livlighetsanalysen räknar med att samtliga register och flaggor kan observeras vid retur. En känd returkonvention kan anges som ett andra argument av typen `AsmLiveness.Live`. Okända utgångar och anrop behandlas konservativt. x87-analysen anger var värdena i stacken producerades, med ST0 först. Ange förväntat ingångsdjup som andra argument. Skilda värden eller olika ordning vid en sammanfogning ger konflikt. Analysen gör inga omskrivningar av x87-koden.

Optimeraren kan ta bort självkopior, ersätta nollställning med XOR när flaggorna säkert skrivs över, ta bort hopp till nästa instruktion och ta bort oåtkomlig kod utan etiketter. Alla etiketter bevaras som möjliga ingångar. Vid indirekt styrning, rådata i kodsektioner eller fasta kodförskjutningar avstår passen från omskrivning.

### Dataflöde och loopar

Fas 7 analyserar en validerad kontrollflödesgraf. Använd samma `graph` som ovan.

```java
var reaching = AsmReachingDefinitions.analyze(graph);
var dependencies = AsmDefUse.analyze(graph);
var values = AsmValues.analyze(graph);
var offsets = AsmStackAnalysis.analyze(graph);
var dominance = AsmDominators.analyze(graph);
values.after().get(0).constant(EAX);
dominance.loops();
```

Resultaten gäller den aktuella versionen av trädet. Kartorna `before` och `after` innehåller nåbara instruktionsindex. Ett saknat index betyder att ingen analyserad väg når instruktionen. Ett okänt värde vid en nåbar instruktion representeras av ofullständiga bitfakta eller en tom Optional.

- `reaching.before().get(i).register(EAX)` ger alla skrivningar som kan bidra till EAX. `ENTRY` är −1 och betecknar ingångsvärden. Delregister följs per byte. Flaggor följs separat. Minnet behandlas konservativt som en gemensam mängd möjliga skrivningar, liksom den överlappande x87- och MMX-banken.
- `dependencies.definitionsOf().get(i)` anger möjliga källor för läsningarna. `usesOf()` ger omvänt beroende. Okända anrop kan läsa och ändra alla värden. Beakta dessutom observerbara utgångar, fel och sidoeffekter innan en skrivning tas bort.
- `values` följer heltalsregister, direkta och transitiva kopior, konstanta bitmönster och kända nollor och ettor. `bits(EAX)` ger signerade och osignerade intervallgränser utifrån maskerna. Vid en förgrening behålls gemensamma fakta. Analysen gör inga omskrivningar och drar ännu inga slutsatser av villkorens sanningsvärden.
- `AsmMemoryAlias.compare(a, b, target)` förutsätter samma registertillstånd och en platt adressrymd. Olika basregister räcker inte för att bevisa att minnesområden är åtskilda.
- `offsets.slots()` följer explicita stackadresser. `implicitSlots()` följer stackåtkomst vid PUSH, POP, CALL och RET. En instruktion kan ingå i båda kartorna. `Slot.compare` jämför platser relativt samma ingång. Efter ett anrop utan känt kontrakt är stack- och rampekarna okända.
- `dominance.immediate()` anger närmaste dominator. `ROOT` betecknar den virtuella roten. Naturliga loopar grupperas efter huvud med bakåtkanter, kropp och utgångar. Cykler med flera oberoende ingångar behöver separat analys.

### Lokala instruktionsoptimeringar

`AsmOptimizer.optimize(program)` kör även reglerna från fas 8. De kombinerar angränsande MOV och ADD/SUB med omedelbara värden till en konstant eller en LEA. De kan också förenkla en LEA med enbart basregister, ta bort identitetsoperationer och ersätta IMUL med SHL vid multiplikation med en positiv tvåpotens. Regler som ändrar flaggor kräver att flaggorna är döda och skrivs över före ett möjligt fel eller kontrollflödesbyte.

Optimeraren tar bort upprepade registerkopior och MOV-skrivningar som omedelbart skrivs över utan läsning. Den bevarar effekten av att skriva till ett 32-bitars register i 64-bitarsläge.

Använd `AsmOptimizer.optimize(program, true)` bara när alla berörda ESP- eller RSP-relativa minnesplatser är privata, stabila och utan sidoeffekter vid upprepad åtkomst. Då kan två identiska angränsande MOV-läsningar eller MOV-skrivningar till samma stackplats ersättas med en. Standardläget behåller båda åtkomsterna.

### Kontrollflödesoptimering

`AsmOptimizer.optimize` börjar varje varv med `AsmBranchOptimizer`. Passet följer kedjor av direkta hopp med cykelkontroll. Det kan avgöra villkor efter bland annat `cmp eax, eax` och invertera ett villkor när ett ovillkorligt hopp följer. En lokal etikett kan tas bort när dess enda referens är hoppet till direkt efterföljande block.

Inom samma lista av noder kan passet dela identiska returblock eller låta en gren fortsätta direkt in i nästa grens gemensamma avslutning. Det kan också byta plats på två raka block som båda slutar med RET för att ta bort ett hopp. Dessa regler korsar inga mellanliggande etiketter, anrop eller justeringsdirektiv.

Likhetsvillkor kan ersättas med SETE eller SETNE för en byte som väljs mellan 0 och 1. Lägg till `AsmFeature.CMOV` i målet för att tillåta CMOVE och CMOVNE mellan register. Minnesoperander undviks eftersom en villkorlig flytt kan läsa minnet även när villkoret är falskt. I 64-bitarsläge behålls grenen för 32-bitarsdestinationer för att bevara de övre registerbitarna.

### Virtuella register

Använd `new AsmVirtualRegister(0, AsmOperandSize.DWORD)` från paketet `operand` som direkt operand. Ge varje temporärt värde en egen identitet inom modulen. Definiera värdet före användning. Tilldela fysiska register med `AsmRegisterAllocator.allocate(program, AsmCallingConvention.WIN64)` före validering, analys och NASM-utskrift.

WIN32_CDECL och WIN64 erbjuder flyktiga heltalsregister. För 16 bitar eller egna konventioner anger du själv registerlistorna. Den andra registerlistan får bara innehålla register som den omgivande rutinen redan sparar och återställer. Temporära värden som behövs efter anrop kräver sådana register. Allokeraren reserverar familjer som används explicit eller implicit i modulen.

Använd `AsmVirtualRegister.xmm(id)` respektive `AsmVirtualRegister.mmx(id)` för SIMD. Allokeraren använder XMM0–5 i 64-bitarsläge och XMM0–7 i övriga lägen samt MM0–7. SIMD-värden får inte leva över anrop. MMX-värden får inte leva över EMMS eller x87-operationer. Anroparen ansvarar för EMMS vid övergång från MMX till x87.

Interferensgrafen färgas i mättnadsordning. Allokeraren föredrar samma register för två temporärer vars livstider bara överlappar vid en MOV mellan dem. Om färgningen misslyckas kan ett enda rakt heltalsblock med avslutande RET delas upp vid instruktionsgränser. Det kräver 32- eller 64-bitarsläge utan tidigare minnesåtkomst eller användning av stackpekaren. Konstanter återskapas vid användning och lediga stackplatser återanvänds. En ram skapas bara när någon plats används. LEA justerar stackpekaren utan att ändra flaggorna. I Win64 antas normal stackjustering vid inträde. Generatorn skapar ingen unwind-information.

Allokeraren avbryter med fel vid bland annat otillräckliga register för en enskild instruktion, behov av SIMD-spill eller spill över flera basblock. Adressregister måste vara fysiska.

### Virtuell x87-stack

Aktivera `AsmFeature.X87`. Bygg virtuella instruktioner med destinationen först.

```java
import org.dru.agm.asm.operand.AsmVirtualRegister;
var a = AsmVirtualRegister.x87(0);
var b = AsmVirtualRegister.x87(1);
var c = AsmVirtualRegister.x87(2);
var calculation = new AsmBlockNode(List.of(
    new AsmInstructionNode(FLDPI, a),
    new AsmInstructionNode(FLD1, b),
    new AsmInstructionNode(FSUB, c, a, b),
    new AsmInstructionNode(FST, new AsmMemory(DWORD, EBX, 0), c)));
```

`AsmRegisterAllocator.allocate` kör `AsmX87Planner.lower(program)` före graffärgningen. Planeraren kan även köras separat före validering. Den utgår från en tom stack vid varje ingång och skriver resultat via minnesoperander. Alla virtuella värden måste definieras före användning. Vid blockgränser får levande värden en gemensam ordning efter ID. Villkorliga kanter får separata justeringar vid behov.

Använd FLD eller FILD för minne, FLD1, FLDZ, FLDPI, FLDL2E eller FLDLN2 för konstanter, FABS, FCHS, FSQRT, FSIN, FCOS, FRNDINT eller F2XM1 för unära operationer och FADD, FSUB, FMUL eller FDIV för binära operationer. Vid virtuell lagring styr senare användning om värdet poppas. FST och FSTP lagrar flyttal, FISTP lagrar heltal. En explicit återladdning efter lagring läser det avrundade värdet.

Planeraren avvisar anrop, blandning med fysisk x87 eller MMX och behov av fler än åtta samtidiga stackplatser. Den gör inga implicita spill till lägre precision. Använd `AsmOptimizer.optimizeX87(program, entryDepth)` på fysisk kod när undantagen är maskerade och programmet inte observerar x87-status eller senaste instruktionsadress. Passet kräver kända stacktillstånd och kan bland annat ta bort dubbla FXCH samt slå samman FST följt av FSTP ST0.

## SSE och SSE2

`AsmSimdAccess.analyze` ger bytevis läs- och skrivmask för SIMD-register. Bit 0 motsvarar lägsta byten. `AsmDefUse` följer XMM-definitioner genom delvisa skrivningar. `AsmOptimizer.optimize` förenklar registerkopior och kombinerar kompatibla SHUFPS, SHUFPD och PSHUFD.

`AsmOptimizer.vectorize(program)` söker automatiskt efter fyra intilliggande float- eller två double-beräkningar i samma grundblock. Varje beräkning laddar vänster operand, laddar eventuellt höger operand i ett separat register, utför ADD, SUB, MUL, DIV, MIN eller MAX och lagrar resultatet. Registren och operationen ska vara samma för varje element. Varje minnesserie ska vara sammanhängande och resultatet ska bevisligen ligga separat från båda indata. Passet återställer de sista skalära registervärdena.

Välj detta anrop endast med maskerade SIMD-flyttalsundantag och giltiga privata buffertar utan adressomslag eller observerbara sidoeffekter vid minnesåtkomst. Resultatbufferten måste även kunna läsas. Passet ändrar åtkomstordningen och kan läsa om värden. `AsmAlignment.bytes` beräknar garanterad justering upp till 16 byte. Vid okänd justering används MOVUPS eller MOVUPD. Packad aritmetik direkt mot minnet kräver bevisad 16-bytejustering.

## Funktionsövergripande optimering

`AsmCallGraph.analyze(AsmControlFlow.build(program))` ger direkta anrop per instruktionsindex, okända anrop samt övergångar mellan funktioner inklusive hopp. `callClobbers(index)` räknar transitivt med alla skrivna register, även temporära skrivningar och stackpekaren. `mayClobber(index, register)` tar även hänsyn till överlappande register. Okända mål kan skriva alla register.

Anropa `AsmOptimizer.optimizeFunctions(program, Set.of())` separat. Ange alla extra lokala startfunktioner i mängden. Globala funktioner, exporter och funktionsadresser som används som data bevaras. Förutsätt privat, tillräcklig stack och att returadresser, anropsramar och kodlayout inte observeras. Passet förutsätter att alla ingångar är kända och att lokala anrop kan bindas direkt.

Passet kräver platta funktioner med avslutande RET eller direkt JMP i körbara sektioner. Vid okända anrop, indirekta hopp, layoutberoenden eller avsaknad av kända ingångar lämnas programmet oförändrat.

- Oåtkomliga funktioner tas bort tillsammans med sina symboler, även i rekursiva grupper.
- Små lokala lövfunktioner med enkel heltalskod kan infogas. Ett avslutande CALL följt av enkel RET kan bli JMP till en sådan stackoberoende funktion.
- Sex identiska heltalsinstruktioner före RET i flera funktioner kan delas via ett svanshopp till en lokal hjälpfunktion.
- Om samtliga anrop förbereder samma argument med MOV kan den första instruktionen i en lokal lövfunktion använda källregistret eller konstanten direkt. Det tidigare argumentregistret måste vara oanvänt i resten av funktionen och skrivas över direkt efter anropet. Externa ingångar behåller sitt ABI.

## Loopoptimering

`AsmInduction.analyze(AsmControlFlow.build(program))` hittar register med en enda ovillkorlig uppdatering via INC, DEC, ADD eller SUB i en naturlig loop. Steget gäller modulo registerbredden.

`AsmOptimizer.optimizeLoops(program)` gör ett separat pass. Det söker efter MOV med positiv konstant, privat lokal etikett, högst 32 noder i loopkroppen, DEC eller SUB med ett och JNZ eller JNE tillbaka. Räknaren får bara ändras av nedräkningen. Passet hanterar ett urval heltalsoperationer på register och konstanter utan minnesåtkomst eller anrop.

- Två intilliggande loopar med samma räknare och antal varv kan slås samman när registerberoendena tillåter det.
- Högst fyra varv med högst åtta enkla instruktioner i kroppen kan rullas ut helt.
- En inledande invariant MOV kan flyttas före etiketten. En inledande IMUL av räknaren med en konstant kan ersättas med ett startvärde och en subtraktion per varv.
- Ett inledande invariant TEST med villkorligt hopp över en del av kroppen kan välja mellan två loopvarianter före första varvet.

Sammanslagning, multiplikationsomskrivning och villkorsflytt kräver SUB för att återställa samtliga aritmetiska flaggor. Utrullning och duplicering av loopkroppar kan öka kodstorleken. Passet gör ingen prestandamätning.

## Kostnadsstyrd optimering

```java
var result = AsmOptimizationSearch.search(program, AsmOptimizationGoal.SIZE,
        AsmProcessor.SKYLAKE, AsmNasmFormat.WIN64, 8);
var optimized = result.program();
```

`original()` och `selected()` visar byte och uppskattade cykler. `evaluated()` räknar unika NASM-källor. `AsmOptimizer.optimize(program, goal, cpu, format)` använder högst åtta omgångar och returnerar trädet. De tidigare överlagringarna kräver fortfarande bara Java.

- SIZE minimerar byte och behåller den befintliga kandidaten vid lika storlek.
- SPEED minimerar uppskattade cykler och väljer färre byte vid lika cykelantal.
- BALANCED minimerar byte plus två gånger uppskattade cykler. Vid lika poäng vinner färre byte.

Varje omgång jämför lokala optimeringar, loopomskrivningar, schemaläggning och lokal optimering efter loopomskrivning. Sökningen stannar när ingen kandidat förbättrar resultatet eller gränsen nås. Pass med särskilda minnes-, ABI- eller flyttalsvillkor aktiveras separat.

`AsmInstructionSize.measure` kräver NASM i PATH eller NASM_EXE. Instruktionslängder följer AST-ordningen i NASM:s listfil. Totalen mäter hela BIN-filen eller summan av lagrade COFF-sektioner inklusive data och justering. Länkning och komprimering ingår inte.

`AsmScheduler` schemalägger upp till 32 enkla registerinstruktioner åt gången inom ett grundblock. Den bevarar register- och flaggberoenden och passerar inga minnesoperationer. SKYLAKE och ZEN5 är förenklade modeller med olika bredd och antal multiplikationsenheter. Heltalsmultiplikation utgår från [uops.info för IMUL](https://uops.info/html-instr/IMUL_R64_R64.html). Övriga kostnader är heuristiska. Modellen viktar identifierade nedräkningsloopar med högst en miljon varv och summerar annars block utan grenprofil, cachemodell eller mätning på fysisk processor.

## Verifiering och superoptimering

Paketet `org.dru.agm.asm.verification` stöder NOP, MOV, NOT, NEG, INC, DEC, ADD, SUB, AND, OR, XOR, CMP och TEST på heltalsregister och konstanter. MOV, LEA, PUSH och POP stöder även minnesoperander. En sekvens kan byggas direkt eller läsas med `AsmSequence.from` från en anonym, platt textsektion. Superoptimerarens sökning är begränsad till register och konstanter. Hopp, anrop, SIMD och x87 avvisas.

### Minne och stack

`AsmMemoryImage.ZERO` ger läsbart och skrivbart nollställt minne. `UNMAPPED` nekar all åtkomst tills `map(adress, byteArray, läsbar, skrivbar)` returnerar en ny minnesbild. `State.random` ger reproducerbara startvärden även för minnesbyte. `AsmEmulator.run` stannar vid första nekade byte och anger adress och åtkomsttyp i `fault()`. Instruktionen som orsakade felet lämnar tillståndet oförändrat.

Modellen använder platt little-endian-minne. Startadressen beräknas modulo adressbredden och nollutökas till 64 bitar. Följande byte ligger på successiva adresser i den platta modellen. Stackpekaren är SP, ESP eller RSP enligt processorläget. Operandbredden styr antalet byte. LEA läser inga minnesbyte. Segmentgränser, kanoniska adresser, sidtabeller, minnesmappad I/O, RIP-relativa adresser och symbolrelokeringar ingår inte.

`AsmSymbolic.equivalent(a, b)` jämför även minnet och tillståndet vid eventuella fel för symboliska byte och rättigheter. `AsmSymbolic.equivalent(a, b, 8)` förutsätter att åtta byte direkt under den ursprungliga stackpekaren är läs- och skrivbara utan adressomslag. Endast slutvärdena i detta intervall får ignoreras. `AsmEmulator.equivalent(a, b, input, 8)` kontrollerar samma villkor på konkreta indata. Ange 0 för full observation.

```java
var input = AsmSequence.random(target, 42L, 6);
var output = AsmSequence.from(AsmOptimizer.optimize(input.program()));
var difference = AsmEmulator.compare(input, output, 17L, 100);
boolean proven = AsmSymbolic.equivalent(input, output);
var shorter = AsmOptimizer.superoptimize(input.program(), 4096);
```

Samma mål, frö och längd ger samma slumpsekvens. Differentialtestet returnerar första avvikelsen med ingångstillstånd och båda utfallen. Emulatorn och den symboliska modellen jämför alla heltalsregister samt CF, PF, AF, ZF, SF och OF. En odefinierad flagga måste vara odefinierad på båda sidor. Delregister och nollutökning vid 32-bitarsskrivningar i 64-bitarsläge ingår.

Gradle hämtar Z3 via z3-turnkey. Den symboliska modellen söker ett ingångstillstånd där resultaten skiljer sig. Endast UNSAT godkänns som bevis. Okänt resultat eller tre sekunders tidsgräns ger inget godkännande.

`AsmSuperoptimizer.discover` tar högst sex instruktioner. Sökbudgeten anger maximalt antal kandidater. Sökningen testar kortare sekvenser med noll, en eller två instruktioner från ursprungliga register och literaler samt 0, 1 och −1. Tolv konkreta tillstånd filtrerar kandidater innan Z3 kontrollerar dem. `Rule.apply` återanvänder ett verifierat mönster med exakt samma operander och mål. Sökningen minimerar instruktionsantal inom den undersökta mängden. Kodstorlek och cykler bedöms separat i fas 15.

## Kontrollflöde och loopar (fas 18)

`AsmFlow` läser en platt textsektion från första instruktionen. Etiketter kostar inga steg. Direkta hopp går till definierade etiketter utan tillägg. Övriga instruktioner följer `AsmSequence`, inklusive `IMUL reg, reg, imm`. Ett hopp som kräver en odefinierad flagga ger oavgjort.

```java
final var before = new AsmFlow(program);
final var after = new AsmFlow(AsmOptimizer.optimizeLoops(program));
final var limits = new AsmFlow.Limits(128, 2);
final var execution = AsmEmulator.run(before, AsmEmulator.State.random(42), limits);
final var result = AsmSymbolic.verify(before, after, limits);
```

Ange vid behov `new AsmFlow(program, Map.of(label, "klar"))` på båda sidor med respektive etikett. Exekveringen stannar före instruktionen på den platsen. Samma logiska namn identifierar samma utgång. Automatiska utgångar är sektionsslut (`#end`), vanlig RET (`#ret`, före stackåtkomst) och minnesfel (`#fault`). Jämförelsen omfattar utgång, register, flaggor, hela minnet och eventuellt fel. Stegantalet får skilja sig.

Steggränsen gäller per väg. Väggränsen gäller per program och räknar avslutade och återstående möjliga vägar, inklusive minnesfel. Emulatorn följer en väg och anger `execution.inconclusive()` vid avbrott. Z3 utesluter omöjliga grenar. Överskriden budget eller okänt lösarsvar ger `INCONCLUSIVE`. `DIFFERENT` innebär att det finns en avvikelse och `EQUIVALENT` kräver fullständig täckning inom gränserna.

`AsmLoopOptimizerTest` verifierar konkreta loopformer för alla modellerade ingångsvärden med högst 128 steg och två vägar. Utrullning testas för 1 och 4 varv med 8-, 16-, 32- och 64-bitarsräknare samt 3 varv med ECX. Fusion och villkorsflytt testas för 8 varv, invariantflytt och ersättning av multiplikation för 9. Bevisen gäller dessa fasta varvantal. Startvärdet noll i en eftertestad ECX-loop innebär omslag och ger oavgjort inom budgeten.

## Funktioner och anropskonventioner (fas 19)

`AsmFunctionVerifier` använder programmets validerade kontrollflödesgraf. Ange extra lokala ingångar på samma sätt som för fas 13. Verifieraren tar dessutom med alla globala funktioner och kontrollerar att deras exportalias finns kvar.

```java
final var abi = AsmAbi.WIN64;
final var verifier = new AsmFunctionVerifier(program, abi);
final var entries = Set.<AsmSymbol>of();
final var optimized = AsmOptimizer.optimizeFunctions(program, entries);
final var input = abi.enter(AsmEmulator.State.random(42), 0x10000, 7, 11);
final var tests = verifier.differential(optimized, entries, List.of(input),
        AsmFunctionVerifier.Contracts.NONE, 128, 256);
final var proofs = verifier.verifyRegisters(optimized, entries, 128);
```

Modellen gäller heltalsargument och ett returvärde av maskinordets bredd. `enter` tar anroparens stackpekare omedelbart före CALL och placerar en yttre returadress på stacken. Övriga register och minnesceller kommer från indata.

| ABI | Argument vid inträde | Resultat | Bevarade register | Stack före CALL |
| --- | --- | --- | --- | --- |
| Win32 cdecl | Från [ESP+4] i steg om 4 byte | EAX | EBX, EBP, ESI, EDI | 4-bytejusterad, anroparen tar bort argumenten |
| Win64 | RCX, RDX, R8, R9 och sedan från [RSP+40] i steg om 8 byte | RAX | RBX, RBP, RSI, RDI, R12–R15 | 16-bytejusterad med 32 byte reserverade för registerargument |

`run` följer en konkret väg. CALL sparar nästa instruktionsindex i minnet. RET kräver rätt stackdjup och returadress och återställer anroparens stackpekare. Yttersta adressen är −1. Adresserna är abstrakta och förutsätter att koden inte använder maskinkodens layout. Anrop inom modulen får använda privata konventioner enligt fas 13. Vid yttre retur och kontrakterade anrop kontrolleras bevarade register. RET med argumentrensning uppfyller inte dessa ABI-villkor.

`Contracts` kopplar externa symboler och indirekta måladresser till var sin deterministisk `AsmSequence` för samma mål. Sekvensen beskriver alla register-, flagg- och minneseffekter från anropets inträde fram till en implicit RET. Den körs som ett steg med CALL. Externa och indirekta anrop kräver rätt stackjustering och utrymme för Win64:s registerargument. Saknat kontrakt, okänd instruktion eller slut på steg ger `INCONCLUSIVE`.

`differential` jämför returvärde och minnesändringar för varje indata. Undantag är Win64:s reserverade 32 byte och det uttryckligen angivna privata området direkt under ingångens stackpekare (256 byte i exemplet). Välj bara ett område som anroparen tillåter funktionen att skriva över. Volatila register utöver resultatet och aritmetiska flaggor får ändras. `MATCH` gäller testade indata. Olika fel ger `DIFFERENT`, samma minnesfel ger oavgjort och felaktig retur eller brutet registerkontrakt ger `INVALID_ABI`.

`verifyRegisters` använder Z3 för registerkod med direkta anrop, hopp och returer. Beviset kräver lika returvärde och att båda funktionerna bevarar ABI-register för alla ingångsvärden. Returstacken antas privat, tillräckligt stor och felfri. Villkorliga grenar, synlig stackåtkomst, minnesoperander och kontrakterade anrop ger oavgjort i denna kontroll. De kan testas konkret. Flyttal, SIMD och undantagsavveckling ingår inte.

## Verifiering av x87 (fas 20)

`AsmFloat80` lagrar 16 tecken- och exponentbitar och en 64-bitars signifikand med explicit heltalsbit. `AsmX87Emulator.State` innehåller åtta fysiska platser. `st(i)` räknar från TOP medan `tag(i)` använder fysiskt index. En tom plats har inget observerbart värde. Kontrollordet 0x037f ger 64 signifikanta bitar, avrundning till närmaste jämna vid lika avstånd och maskerade undantag.

```java
final var initial = AsmX87Emulator.State.empty(0x037f);
final var input = new AsmEmulator.State(Collections.nCopies(16, 0L), Map.of());
final var execution = AsmX87Emulator.run(program, initial, input);
final var optimized = AsmOptimizer.optimizeX87(program, 0);
final var proof = AsmX87Symbolic.verify(program, optimized, 0,
        AsmX87Symbolic.Observation.IGNORE_STATUS);
```

Använd en platt sektion med x87-instruktioner utan RET. Emulatorn stöder FNINIT, FLD, FLD1, FLDZ, FST, FSTP, FILD, FISTP, FXCH, FABS, FCHS och de fyra räknesätten inklusive omvända former och pop. Adresser beräknas från indataregistren utan relokeringar. Minnet är little-endian. Beräkningar använder exakta heltalsbråk före avrundning till 24, 53 eller 64 signifikanta bitar med utökat exponentområde. Kontrollordets RC väljer närmaste jämna, nedåt, uppåt eller mot noll. Lagring till DWORD och QWORD avrundar separat till målformatet. Ett efterföljande FLD kan därför ändra resultatet jämfört med att behålla det utökade värdet. Behåll mellanavrundningen om dess effekt på värden och observerade undantag inte har uteslutits.

`EXCEPTION` stoppar vid instruktionen som utlöser ett omaskerat undantag. `completed` räknar föregående färdiga instruktioner. Vissa undantag lämnar redan ett resultat. Modellen simulerar inte senare leverans via FWAIT eller en undantagshanterare. `MEMORY_FAULT` anger nekad byteåtkomst. Omaskerade exponentfel med registerresultat, reserverad precisionskod vid aritmetik och instruktioner utanför urvalet ger `INCONCLUSIVE`. Statusmodellen omfattar TOP, undantagsflaggor, stackfel, ES/B och C1. Odefinierade villkorsbitar, instruktions- och datapekare används inte som bevis. Se [Intel SDM, volym 1, kapitel 8](https://www.intel.com/content/dam/support/us/en/documents/processors/pentium4/sb/25366521.pdf#page=255) och [FLD vid omaskerade subnormala operander](https://www.felixcloutier.com/x86/fld.html).

Z3 jämför 80-bitarsvärden på en sammanhängande ingångsstack med känt djup, maskerade undantag och oförändrat kontrollord. Stöd finns för registerkopior, stackändringar, FLD1, FLDZ, FXCH och teckenoperationer. `STATUS` jämför även C1. Välj `IGNORE_STATUS` bara om ingen senare kod observerar skillnaden i status. Då tillåts även skrivningar till giltigt, skrivbart minne när adressuttryck, format, ordning och källvärden före avrundning bevisligen är lika. Olika källvärden kan avrundas lika och ger därför oavgjort. Minnesläsningar, generell aritmetik och okänt eller ogiltigt stackläge ger också oavgjort.

På Windows x64 kör `AsmX87NativeTest` fasta testprogram från originalträdet, `optimizeX87` och `AsmX87Planner.lower`. NASM och Microsofts x64-länkare bygger en tillfällig DLL. Ange vid behov sökvägen till link.exe i `MSVC_LINK`. Testet använder Java FFM, sparar och återställer x87-tillståndet och kör med maskerade undantag. Det jämför 80-bitarsvärden, lagrade 32- och 64-bitarsresultat, TOP och undantagsflaggor med modellen. C1 får skilja när sista poppen försvinner. På andra plattformar hoppas detta test över.

## Verifiering av SSE och SSE2 (fas 21)

`AsmSimdEmulator.State` kombinerar heltalsmodellens register, flaggor och minne med 16 XMM-platser och MXCSR. Varje plats är ett positivt eller nollvärdigt `BigInteger` på högst 128 bitar. Element noll ligger i de lägsta bitarna. Instruktionstabellen begränsar vilka register som får användas för valt mål. Standardvärdet för MXCSR är 0x1f80.

```java
final var input = AsmSimdEmulator.State.random(137);
final var packed = AsmOptimizer.vectorize(program);
final var check = AsmSimdEmulator.compare(program, packed, input);
final var execution = AsmSimdEmulator.run(packed, input);
final var proof = AsmSimdSymbolic.verify(registerProgram, AsmSimdOptimizer.optimize(registerProgram));
```

Använd en platt sektion med raka instruktioner. `compare` jämför samtliga register, flaggor, minne, MXCSR och eventuella fel för angivna indata. `MATCH` kan även innebära att båda körningarna stannade med samma fel. Kontrollera `execution.outcome()` för att se om programmet slutfördes. Saknat stöd ger `INCONCLUSIVE`. Z3 kontrollerar alla ingångsvärden för registerkopior, MOVD/MOVQ, bitoperationer, packad heltalsaritmetik samt SHUFPS, SHUFPD och PSHUFD. Minnesoperander och flyttalsberäkningar ger oavgjort i den symboliska modellen.

MOVSS och MOVSD mellan register behåller destinationens övre bitar. Laddning från minne nollställer dem. MOVAPS, MOVAPD, MOVDQA och packade beräkningar direkt mot minnet kräver 16-bytejustering i modellen. MOVUPS, MOVUPD och MOVDQU tillåter ojusterade adresser. `ALIGNMENT_FAULT` skiljs från `MEMORY_FAULT`. Ett fel vid skrivning lämnar hela destinationen orörd. Platt minne, adresser utan relokering och samma buffertvillkor som i fas 12 förutsätts vid vektorisering.

Flyttalsmodellen stöder skalär och packad addition, subtraktion, multiplikation, division, kvadratrot, minimum och maximum samt skalära COMI- och UCOMI-jämförelser. Avrundning sker direkt till binary32 eller binary64. DAZ behandlar subnormala indata som signerad nolla. FTZ påverkar små resultat när underflöde är maskerat. Flaggorna ackumuleras i MXCSR. Vid omaskerat undantag stannar körningen med `SIMD_EXCEPTION` före skrivning till destinationen. Modellen kör ingen undantagshanterare. Se [Intel SDM, volym 1, avsnitt 11.5](https://cdrdv2-public.intel.com/789574/253665-sdm-vol-1.pdf#page=282).

`AsmSimdTest` jämför fas 12:s sekvenser med båda laddningsmönstren och visar varför ett överlappande utdataområde kan ändra nästa skalära läsning. På Windows x64 jämför `AsmSimdNativeTest` resultatbitar och MXCSR med assemblerad kod för 28 flyttalsinstruktioner under alla fyra avrundningslägen med FTZ och DAZ var för sig på och av. Testet använder samma verktyg som x87-testet och återställer värdtrådens MXCSR. Hårdvarutestet kör endast maskerade undantag. Omaskerade undantag och minnesfel testas i Java.

## Verifierad sökning och regressioner (fas 22)

`AsmVerification.check(original, candidate, limits)` kontrollerar två program för samma mål. `summary()` redovisar modell, antaganden, mål, gränser, orsak och verifieringstid. Modellen omfattar fas 18:s platta heltalskod med RET som utgång. Fas 45 lägger till globala ingångar och uttryckliga kontrakt. Alla heltalsregister, aritmetiska flaggor inklusive definierbarhet, minnesbyte, minnesfel och vald utgång observeras. Inga stackbyte antas privata.

| Utfall | Innebörd |
| --- | --- |
| `PROVED` | Alla möjliga vägar täcktes och Z3 fann ingen möjlig avvikelse (UNSAT). |
| `COUNTEREXAMPLE` | Z3 fann en avvikelse (SAT) och emulatorn reproducerade den med samma indata. `counterexample()` innehåller starttillståndet. |
| `INCONCLUSIVE` | Exempelvis saknat modellstöd, odefinierat villkor, avbruten utforskning, okänt lösarsvar eller misslyckad återspelning. |

```java
final var limits = new AsmFlow.Limits(128, 16);
final var verified = AsmOptimizationSearch.searchVerified(program, AsmOptimizationGoal.BALANCED,
        AsmProcessor.SKYLAKE, AsmNasmFormat.BIN, 8, limits);
final var optimized = verified.search().program();
System.out.println(verified.summary());
```

Varje förslag från fas 15 jämförs med trädet vid omgångens början. Ett lägre kostnadsvärde enligt valt mål och `PROVED` krävs för att ersätta det hittills bästa trädet. `trials()` innehåller även avvisade förslag. `accepted` anger att förslaget blev bäst när det prövades. Det kan ersättas senare. Ett program utanför modellens stöd, till exempel en hel modul med publika funktioner, behålls. De separata verifierarna för funktioner, x87 och SIMD aktiveras inte automatiskt. Den ursprungliga `search` kör fortfarande utan beviskrav.

Gränserna gäller per program med steg per väg och totalt antal vägar enligt fas 18. Varje Z3-fråga har tre sekunders tidsgräns. `verificationNanos()` mäter kontrollen inklusive eventuell återspelning. NASM, kostnadsberäkning och superoptimerarens konkreta förfilter ingår inte i tiden.

### Återspela och minimera

För ett motexempel i sökningen ger `trial.regression(seed)` båda träden, namnet på passet, fröet som anroparen anger och det faktiska starttillståndet. Z3-modellen ger ingångsregister och flaggor samt initialvärden och rättigheter på berörda adresser. Fröet beskriver testets ursprung. Återspelningen använder de lagrade värdena.

```java
final var test = trial.regression(seed);
final var reduced = test.minimize();
reduced.save(path);
final var replay = AsmRegression.load(path).replay();
if (replay.complete())
    System.out.println(replay.difference());
```

Minimeringen tar bort en nod i taget tills ingen sådan borttagning längre behåller samma första avvikelse, inklusive båda observerade värdena. Hoppmål måste fortfarande vara definierade. `minimize()` krymper de två sparade träden oberoende. `minimize(AsmOptimizer::optimize)` krymper indata och kör om angivet pass efter varje ändring. Resultatet är lokalt minimalt. En avbruten körning räknas aldrig som en reproducerad avvikelse.

Filerna använder versionerade UTF-8-properties med typade operander, mål och tillägg, gränser, pass, frö, båda träden, register, flaggor och gles minnesbild. `save` skapar en ny fil och skriver inte över befintliga fall. Se `src/test/resources/verification/eax-self-move.properties` för ett avsiktligt felaktigt förslag som jämförs med dagens optimerare.

### Jämförelse av superoptimerarens kandidater

```java
final var comparison = AsmSuperoptimizer.compare(AsmSequence.from(program), 256,
        AsmProcessor.SKYLAKE, AsmNasmFormat.BIN, limits);
System.out.println(comparison.summary());
final var smallest = comparison.selected().get(AsmOptimizationGoal.SIZE);
```

Använd en anonym registersekvens med högst sex instruktioner. `enumerated()` räknar även förslag som föll bort i de tolv konkreta proven. `candidates()` innehåller de återstående förslagen med NASM-byte, uppskattade cykler, verifieringstid och utfall. SIZE, SPEED och BALANCED delar mätningar och bevis och väljer var för sig mot originalets kostnad. Verifieringstiden påverkar inte rangordningen. Om inget bevisat förslag förbättrar målet behålls indata.

## NASM-källtext och direktiv (fas 23)

Paketet `org.dru.agm.asm.source` har ett eget immutabelt källträd. Det kan läsas innan processorläge, definitioner och sökvägar är kända.

```java
final var source = AsmSourceFile.read(Path.of("module.asm"));
final var original = source.text();
final var rendered = source.render();
for (final var token : source.tokens()) {
    final var span = token.span();
    assert token.text().equals(original.substring(span.start(), span.end()));
}
source.write(Path.of("copy.asm"));
```

`read` känner igen BOM för UTF-8, UTF-16 och UTF-32 i båda byteordningarna där det är relevant. Utan BOM används UTF-8. Ange exempelvis `AsmSourceFile.read(path, Charset.forName("windows-1252"))` för en äldre fil. Avkodningsfel ger ett undantag. `parse(path, text)` tar redan avkodad text utan BOM och använder UTF-8 vid utskrift. `render()` går igenom källträdet och fogar samman originaltoken. `bytes()` och `write(path)` behåller kodning och eventuell BOM. Om teckenkodaren skulle ändra byteföljden vid en oförändrad text bevaras originalbyten. `write` skriver till angiven sökväg och ersätter en eventuell befintlig fil.

`AsmSourceSpan` innehåller filsökväg, fysisk startrad och startkolumn från 1. En tabulator räknas som ett tecken. Textintervallet är nollbaserat med exklusivt slut och räknas i UTF-16-enheter utan BOM, precis som `String.substring`. Ett block omfattar öppningsraden till och med avslutningsradens radslut om det finns.

En `AsmSourceLine` motsvarar en logisk rad. `tokens()` behåller även indrag, kommentarer, tomrader och radslut. `content()` ger de betydelsebärande token. `text()` på ett token ger exakt stavning, medan `value()` tar bort fortsättningsmarkeringar. En fortsättning mellan token har egen typ och en fortsättning mitt i en sträng eller ett namn ingår i dess intervall. Ordningen följer [NASM:s beskrivning av radfortsättning och kommentarer](https://www.nasm.us/doc/nasm05.html). Talformat och operatorer följer [NASM:s uttryckssyntax](https://www.nasm.us/doc/nasm03.html). Lexersteget bevarar stavningen utan att beräkna uttryck eller kontrollera talens värde.

`AsmSourceVisitor` besöker alla rader i källordning, inklusive varje gren i `AsmConditionalNode`, makrokroppar och upprepningar. `AsmDefineNode` behåller allt efter namnet, inklusive eventuell parameterlista. `AsmMacroCallNode` markerar möjliga anrop utifrån namn i filens `%macro` och `%imacro`, även vid framåtreferenser och efter en etikett med kolon. Okända direktiv, vanlig assembler och oavslutade blockmarkörer behålls som `AsmRawLineNode`. Villkoren utvärderas inte, inkluderade filer öppnas inte och makron expanderas först i fas 24. Källnoderna är fristående från `AsmNode` och de exekverbara instruktionernas visitors.

## Preprocessor och makroexpansion (fas 24)

`AsmPreprocessorVisitor` i `org.dru.agm.asm.source` bearbetar ett källträd i källordning. Varje körning får egna definitioner, makron och räknare. Samma källträd kan därför köras med flera konfigurationer.

```java
final var source = AsmSourceFile.read(Path.of("asm/main.asm"));
final var options = new AsmPreprocessorVisitor.Options(
        Map.of("DEBUG", "1", "WIDTH", "32"), List.of(Path.of("asm/include")),
        StandardCharsets.UTF_8, 64, 4_000_000);
final var expanded = AsmPreprocessorVisitor.preprocess(source, options);
for (final var line : expanded.lines()) {
    System.out.println(line.origin() + "  " + line.text());
    for (final var frame : line.trace())
        System.out.println(frame.kind() + "  " + frame.definition() + "  " + frame.invocation());
}
```

`preprocess(source)` startar utan fördefinitioner eller extra kataloger. Konstruktorn `Options(definitions, includePaths)` använder UTF-8 som reservkodning för inkluderade filer, maximalt djup 64 och en budget på 4 000 000 enheter. Huvudfilens katalog fungerar som arbetskatalog. Därefter provas sökvägarna i listans ordning. Relativa sökvägar i listan räknas från Java-processens arbetskatalog. NASM-jämförelsen använder samma [sökordning för inkluderade filer](https://www.nasm.us/doc/nasm05.html). Endast aktiva `%include` läser filer. Källträdet för varje fil återanvänds inom körningen och utvärderas på nytt vid varje inkludering.

- `%define` och `%idefine` expanderas vid användning, även med namngivna parametrar i parentes. `%undef` tar bort definitionen. `%assign` utvärderas direkt. Uttryck använder 64-bitars heltal med omslag, NASM:s talbaser, korta ASCII-konstanter och [operatorer för heltalsuttryck](https://www.nasm.us/doc/nasm03.html). Division och rest med ett operatortecken är osignerade, med två tecken signerade.
- `%if`, `%ifdef`, `%ifndef`, `%elif`, `%elifdef`, `%elifndef` och `%else` väljer den första aktiva grenen. Resterande villkor utvärderas inte.
- `%macro` och `%imacro` stöder fast antal argument, intervall och standardargument. Anrop slås upp vid användning så att även makron från inkluderade filer kan användas. `%0`, `%1`, `%{1}`, grupperade argument, `%+`, makrolokala etiketter med `%%` och nästlade `%rep` stöds. Upprepningsantalet beräknas vid inträdet.

`AsmExpansion` innehåller logiska rader med token. `origin()` anger radens eller tokenets källintervall. `trace()` anger definitioner, anrop, inkluderingar och upprepningar. Fördefinitioner får det syntetiska filnamnet `__defines__.asm`. `text()` separerar token med mellanslag och rader med LF. Använd fas 23:s källträd när ursprunglig formatering behövs.

Budgeten begränsar både resultatets storlek och arbetet under expansionen. Den belastas bland annat för besökta noder, upprepningar även med tom kropp, bearbetade token, spårningsposter och utmatade UTF-16-enheter. `AsmPreprocessorException` anger fil, rad, kolumn, spår och feltyp (`LIMIT`, `INCLUDE`, `SYNTAX` eller `UNSUPPORTED`). Aktiv syntax utanför urvalet, exempelvis `%rotate`, `%ifidn`, överlagrade makron och giriga parametrar, avbryter expansionen med diagnostik. Vanliga assembleridentifierare lämnas till parsern i fas 25.

`AsmPreprocessorNativeTest` jämför token rad för rad med `nasm -E` med samma `-D` och `-I`. Testet bortser från NASM:s `%line`-markörer, tomrader och mellanrum mellan token. Det prövar bland annat ändrad sökordning, inaktiva grenar, makrolokala etiketter och aritmetik.

## Från expanderad NASM till assemblerträd (fas 25)

```java
final var source = AsmSourceFile.read(Path.of("module.asm"));
final var expansion = AsmPreprocessorVisitor.preprocess(source);
final var target = new AsmTarget(AsmMode.BITS64, Set.of(AsmFeature.X87, AsmFeature.SSE2));
final var parsed = AsmNasmParser.parse(expansion, target);
final var text = AsmNasmWriterVisitor.generate(parsed.program(), AsmNasmFormat.WIN64);
```

`AsmNasmParser` i `source` kontrollerar varje BITS mot modulens mål. SECTION och SEGMENT kan återöppna sektioner. Utan sektionsdirektiv börjar koden i .text. GLOBAL och EXTERN anger bindning. Skriv etiketter med kolon, valfritt före data och reservationer. En lokal etikett som `.done` under `entry` får namnet `entry.done`. Makrolokala namn med `..@` behåller sin egen räckvidd.

Ange funktionsgränser som tredje argument, exempelvis `List.of(new AsmNasmParser.FunctionRange("first", "second"), new AsmNasmParser.FunctionRange("second", null))`. Slutetiketten ingår i nästa intervall och null betyder sektionsslut. Använd `parsed.requireFunctions()` inför pass som kräver fullständig funktionsindelning av körbara sektioner. Varken GLOBAL eller RET skapar automatiskt en funktion.

Instruktionstabellen avgör tillåtna former och hjälper till att härleda minnesstorlek. Ange storleken vid tvetydighet. Parsern stöder heltalsuttryck, en symbol med konstant tillägg, bas och skalat index samt REL, ABS och DEFAULT REL i 64-bitarsläge. Sätt parenteser kring skift och bitoperationer i sammansatta adresser. Data stöder heltal, strängar inom enkla eller dubbla citattecken i ursprungsfilens teckenkodning och symbolvärden i DW, DD och DQ. `AsmDataNode.references()` anger vilka element som ersätter nollor i bytefältet. ALIGN kan ange ett fyllnadsbyte med DB. Använd ALIGNB i BSS.

Den här delmängden utelämnar bland annat layoututtryck med $ och $$, symbolskillnader, flyttalsliteraler, tvingad omedelbar operandbredd och byte av processorläge i samma modul. `AsmNasmParser.ParseException.line()` ger ursprungsrad, tokenintervall och expansionsspår. `parsed.origins()` kopplar de skapade instruktionerna till motsvarande rader. NASM-testerna jämför hela 16-bitars binärfilen och Win32- och Win64-objekten inklusive symboler och relokeringar. Endast COFF-tidsstämpeln normaliseras.

## Optimering med bevarad källstruktur (fas 26)

```java
final var options = new AsmPreprocessorVisitor.Options(Map.of("FAST", "1"), List.of(Path.of("inc")));
final var result = AsmSourceOptimizer.optimize(source, options, target,
        AsmNasmFormat.WIN64, AsmSourceOptimizer.Output.PRESERVE);
final var rewritten = result.file().orElseThrow();
```

`AsmSourceOptimizer` arbetar i minnet. `PRESERVE` returnerar huvudfilen med direktiv, kommentarer, indrag, radslut, teckenkodning och eventuell BOM. `edits()` anger halvöppna intervall i ursprungstexten och ersättningstext. När en instruktion tas bort lämnas etikett, omgivande blanktecken och radkommentar kvar. Vid lika många token återanvänds mellanrummen inom instruktionen. En annan operandstruktur kan ge ny formatering inom det ersatta intervallet.

För vanlig assembler avgränsar oförändrade noder borttagningar och enskilda ersättningar. Hela ändringen läses in med samma inställningar och jämförs med den planerade NASM-utskriften. Vid tveksam koppling mellan instruktioner eller delad källkod prövas bara oberoende borttagningar av redundanta MOV mellan samma register. Makron, upprepningar, definitionsexpansioner, inkluderade filer och fortsättningsrader skyddas. Vid villkor eller externa definitioner krävs att alternativen kan kontrolleras som enkla registerinstruktioner med eventuella konstanter. Inaktiva grenar ändras aldrig. En inkluderad fil kan själv införa villkor och blockerar därför redigering i huvudfilen.

`EXPANDED` ger fristående NASM i UTF-8 för vald konfiguration. Optimeringen arbetar på den expanderade koden. Här genereras hela filen på nytt och listan med källredigeringar är tom. Indirekta hopp och anrop, observerbara kodadresser och layoutberoenden stoppar optimeringen i båda lägena. Vid okänd syntax behåller `PRESERVE` originalet och `EXPANDED` ger ett tomt `Optional`. Läs `skipped()` för källintervall, orsak och expansionsspår.

## Läs, optimera och spara en ASM-fil (fas 27)

Bygg verktyget med Java 25 och använd NASM med stöd för `--bits` (testat med 3.02). Kör från projektroten i PowerShell.

```powershell
./gradlew.bat installDist
./build/install/agm/bin/agm.bat examples/optimize.asm -I examples/include -DFAST --output-mode expanded --goal size --preview
```

Ta bort `--preview` för att skriva `examples/optimize.optimized.asm`. Utelämna `-DFAST` för att välja grenen där aritmetikflaggorna bevaras. Kör med `--help` för en översikt.

| Argument | Betydelse |
|---|---|
| Första sökvägen | Indata. Relativa sökvägar i kommandot utgår från aktuell katalog. |
| `-o FIL` eller `--output FIL` | Välj utfil. Standard är en syskonfil med ändelsen `.optimized.asm`. Befintlig utfil ersätts vid lyckad sparning. |
| `--in-place` | Ersätt indata atomiskt. Kan kombineras med `--preview`. Får inte kombineras med `-o`. |
| `--bits 16\|32\|64` | Standard är 32, eller 64 vid uttryckligt win64. BITS i filen ska stämma med målet. |
| `--format bin\|win32\|win64` | Standard är bin för 16 bitar och motsvarande Win-format för 32 och 64 bitar. |
| `--features x87,mmx,sse,sse2,sse3,cmov` | Välj tillägg. Listan är tom från början. |
| `-D NAMN=VÄRDE`, `-I KATALOG` | Kan upprepas. Ett utelämnat värde blir 1. Filens katalog söks före angivna sökvägar. |
| `--output-mode preserve\|expanded` | Standard är preserve. Expanded skriver en fristående fil för vald konfiguration. |
| `--goal size\|speed\|balanced` | Kostnadsmål för sökningen i fas 15. Standard är balanced. |
| `--goal compressed-size` | Win32 med `--crinkler` och `--startup`. Se [Crinkler i CLI](#crinkler-i-cli). |
| `--strict` | Kräv `PROVED` för hela programmet när utfilens byte skiljer sig från originalet. |
| `--cpu skylake\|zen5` | Profil för uppskattade cykler. Standard är skylake. |

Java-API:t finns i `org.dru.agm.asm.source`.

```java
final var optimizer = new AsmFileOptimizer(
        new AsmTarget(AsmMode.BITS32, Set.of()), AsmNasmFormat.WIN32,
        new AsmPreprocessorVisitor.Options(Map.of("FAST", "1"), List.of(Path.of("examples/include"))),
        AsmSourceOptimizer.Output.EXPANDED, AsmOptimizationGoal.SIZE, AsmProcessor.SKYLAKE);
final var input = Path.of("examples/optimize.asm");
final var report = optimizer.preview(input, null);
System.out.println(report.summary());
```

Använd `save(input, destination)` för separat fil, med null för standardnamnet. `previewReplacement(input)` och `replaceOriginal(input)` gäller originalfilen. Varje anrop läser filerna på nytt. Förhandsgranskningen visar en textdiff, överhoppade rader, uppskattade cykler och NASM:s byteantal för binärfilen eller de initialiserade sektionerna i COFF.

Verktyget läser in de kodade resultatbyten med målfilens sökväg och kontrollerar att flytt eller definitioner inte ändrar expansionen. NASM assemblerar både in- och utdata med samma läge, format, definitioner och sökvägar. Använd NASM-läsbar källtext, helst UTF-8. `PROVED` gäller modellen och gränserna i rapporten. I standardläget tillåter `INCONCLUSIVE` sparning efter övriga kontroller, exempelvis för publika symboler utanför Z3-modellen. `COUNTEREXAMPLE` stoppar sparningen. En temporär fil i målkatalogen kontrolleras mot de verifierade byten före atomiskt namnbyte. Saknas stöd för atomiskt namnbyte avbryts sparningen.

## 4klang i Win32

Kör från projektroten med de två lokala referensfilerna i `.local/4klang/`. Katalogen ignoreras av Git. Spara alltid en kopia utanför `build/` innan du kör `clean` eller `installDist`, eftersom Gradle kan ersätta installationskatalogen.

```powershell
./gradlew.bat test nativeTest optionalTest
./gradlew.bat installDist
./build/install/agm/bin/agm.bat .local/4klang/4klang.asm --features x87,cmov --preview
./build/install/agm/bin/agm.bat .local/4klang/4klang.asm --features x87,cmov -D USE_SECTIONS=1 --output-mode expanded -o .local/4klang/standalone.asm
```

Standardläget är 32 bitar och Win32. `FCMOVB` och `FCMOVNB` kräver både x87 och CMOV. Med bevarad källstruktur lämnar AGM den här modulen byteidentisk eftersom den har indirekta anrop och layoutberoenden. `expanded` skriver ett fristående program med den valda konfigurationen. `INCONCLUSIVE` gäller den symboliska verifieringen. Objektjämförelsen i integrationstestet kontrollerar genereringen separat.

Parsern räknar byteoffset för lokala fält i `STRUC` med startvärde noll, reservationer och `ENDSTRUC`. Fälten, den automatiska storleken och absoluta heltalsuttryck med `EQU` lagras i `AsmSymbolTable.constants()`. Fältstorlekar måste vara kända vid definitionen. Relokerbara `EQU` stöds inte. Decimaler i `DD` läses som IEEE 754 binary32. `SHORT` och implicit ST0 för x87-aritmetik bevaras vid generering. Stränginstruktionerna använder 32-bitars adresser här. Riktningsflaggan ingår inte i AGM:s aritmetiska flaggmodell.

### Referensfiler och jämförelse

De lokala filerna saknar entydig versions- och licensuppgift. Följande SHA-256 identifierar det testade paret. Filerna distribueras inte med projektet.

| Fil | SHA-256 |
| --- | --- |
| `4klang.asm` | `63F64B28B9A5062B71433FA57A95D612F5CAEB0F4DE93D18C3FD1F34FB77856D` |
| `4klang.inc` | `A307E62453BFE06F00B6CC1B14D1C4144FD203C2614AD1B167EB9F7E03AC338C` |

`AsmKlangTest.roundTrip` använder NASM från `PATH` eller `NASM_EXE` (testat med 3.02). Testet hoppas över om huvudfilen saknas. Varje körning kopierar paret till en temporär katalog och kör `nasm -E -f win32` och `nasm -f win32` där, först utan definitioner och sedan med `-DUSE_SECTIONS=1`. NASM:s varningar för kolonlösa etiketter finns i testrapporten. Vid expansionsjämförelsen normaliseras blanktecken, radmarkörer, direktivklamrar och NASM:s expansion av strukturer.

Den genererade filen assembleras i en separat katalog utan inkluderingsfil eller definitioner. Testet jämför sektionsordning, attribut inklusive justering, storlekar, alla initialiserade byte och relokeringarnas position, typ och målsymbol. Symboler jämförs med namn, värde, sektionsnummer, typ och lagringsklass oberoende av tabellordning. Tidsstämpel, filpositioner, strängtabellens offset och hjälpposter med bland annat källfilnamn ingår inte i jämförelsen.

### Fas 29 – Lokal storlekssökning

Välj `--goal size --relocatable-code` för den lokala sökningen i Win32 och Win64. Flaggan anger att alla ingångar är symboliska, att indirekta anrop och hopp bara går till deklarerade ingångar eller externa mål och att programmet inte läser kodbyte eller observerar numeriska kodadresser, returadresser eller avstånd mellan etiketter. Använd inte läget för självmodifierande kod eller kod med dolda ingångar. AGM avvisar identifierade läsningar ur kod, referenser inuti instruktioner och tvetydiga kodsektioner.

Kör från projektroten efter bygget ovan. För den andra varianten lägger du till `-D USE_SECTIONS=1`.

```powershell
./build/install/agm/bin/agm.bat .local/4klang/4klang.asm --features x87,cmov --goal size --relocatable-code --output-mode expanded --preview
./build/install/agm/bin/agm.bat .local/4klang/4klang.asm --features x87,cmov --goal size --relocatable-code --readable-test-words --volatile-return-flags --output-mode expanded -o .local/4klang/optimized.asm
```

Använd det andra kommandot bara om följande villkor gäller för den aktuella körmiljön.

- `--readable-test-words` garanterar att varje berört ord ligger i vanligt stabilt RAM, med båda byte läsbara utan adressomslag, justeringsfel, sidoeffekter eller samtidiga ändringar. Läsbredden får inte vara observerbar. Minnesmappad I/O är utesluten. Ingen felhanterare får observera döda flaggor innan de skrivs över.
- `--volatile-return-flags` innebär att inga anropare använder aritmetiska flaggor efter retur, även vid externa ingångar. AGM antar fortfarande att okända anrop kan läsa samtliga inkommande flaggor.

I Java väljer du motsvarande sökning med en sista parameter `new AsmLocalSize.Contract(true, true, -1)` till `AsmFileOptimizer`. Att lämna bort parametern behåller ordinarie optimering. `--x87-depth N` är ett separat val för raka block med känd ingångsstack, fyllda positioner, maskerade undantag och oobserverade statusfält och instruktionspekare för x87. Utelämna flaggan eller använd djup −1 i Java för att stänga av regeln.

Sökningen analyserar om trädet efter varje accepterad ändring. Den provar högst 64 kandidater med NASM och behåller bara lokalt bevisade ändringar som minskar modulens sammanlagda kod och initialiserade data. En oförändrad storlek efter justering räcker inte. `preserve` kräver entydiga redigeringar i direkt källtext och skyddar delade konfigurationer. För 4klang krävs `expanded` för att få besparingen. Sökningen hanterar registerflyttar till samma register, hopp till nästa instruktion, smalare `TEST` från ord till byte, identiska svansar på upp till fyra registerinstruktioner följda av `RET` och par av identiska `FXCH`. Svansdelning använder en befintlig etikett och ett hopp utan ny stackram.

| 4klang med NASM 3.02, båda sektionsvarianterna | Kod | Data | Totalt |
| --- | ---: | ---: | ---: |
| Ursprunglig modul | 1 977 | 1 944 | 3 921 |
| Hopp till nästa instruktion borttaget | 1 975 | 1 944 | 3 919 |
| Fas 29 med fyra smalare TEST under båda villkoren | 1 967 | 1 944 | 3 911 |
| Fas 40 med flyttbar kod och oförändrad läsbredd | 1 969 | 1 944 | 3 913 |
| Fas 40 med fyra smalare TEST under båda villkoren | 1 961 | 1 944 | 3 905 |

Tabellen visar byte före länkning och komprimering. BSS och COFF-metadata ingår inte. Anropstabellen `go4k_synth_commands` har 13 identifierade mål. Indexintervallet 0–255 täcker fler platser, så okända mål finns kvar i analysen.

Rapportens lokala `PROVED` gäller respektive regel under angivna villkor. För `TEST` jämförs alla 65 536 ordvärden med avseende på levande flaggor. CF och OF nollställs i båda fallen och AF är odefinierad. För `FXCH` används x87-stackanalysen och Z3. Helmodulens separata kontroll ger `INCONCLUSIVE` för 4klang med publika symboler. Integrationstestet jämför den automatiskt genererade objektfilen mot en oberoende källändring med samma sex omskrivningar, inklusive sektionsbyte, symboler och relokeringar. Testet kör inte hela synten och jämför inte ljudbuffertar.

#### Separat ljudjämförelse på Windows

Testprogrammet `src/test/resources/klang/render.asm` gäller exakt referensparet ovan med 992 tick, 6 615 stereoramar per tick och två 32-bitars flyttal per ram. Andra låtlängder eller utdataformat kräver anpassad buffertstorlek och anropskonvention.

Kör i en x86 Developer Command Prompt (cmd) från projektroten efter att ha genererat `optimized.asm` med motsvarande inställningar. Omdirigeringen måste bevara binärdata.

```bat
nasm -f win32 src/test/resources/klang/render.asm -o build/render.obj
nasm -f win32 -I.local/4klang/ .local/4klang/4klang.asm -o build/original.obj
nasm -f win32 .local/4klang/optimized.asm -o build/optimized.obj
link /machine:x86 /subsystem:console /entry:start /safeseh:no /out:build/original.exe build/render.obj build/original.obj kernel32.lib
link /machine:x86 /subsystem:console /entry:start /safeseh:no /out:build/optimized.exe build/render.obj build/optimized.obj kernel32.lib
build\original.exe > build\original.raw
build\optimized.exe > build\optimized.raw
fc /b build\original.raw build\optimized.raw
```

För sektionsvarianten genererar du först rätt `optimized.asm` med AGM. Lägg sedan till `-DUSE_SECTIONS=1` vid assemblering av både testprogrammet och originalet. Ingången blir då `__4klang_render@4`. Båda originalen och båda optimerade varianterna gav identiska 52 496 640 byte ljuddata på testmaskinen med SHA-256 `a329e9faf7840f854d4467e9e85e1aebfd263b30cbbbf80e543019ce6e60c7ca`. Resultatet gäller denna låt och körmiljö.

## Korrekthet och robusthet (fas 30)

Med `--strict --preview` visar rapporten om sparning skulle blockeras. I Java anger du de två sista argumenten till `AsmFileOptimizer` som `null, true` för vanlig sökning eller `contract, true` för lokal storlekssökning. Lokala bevis räcker inte när helhetskontrollen är oavgjord. Även rena formateringsändringar kräver bevis i strikt läge. En byteidentisk kopia får sparas vid oavgjort resultat.

För äldre källfiler anger du exempelvis `Charset.forName("windows-1252")` som reservkodning i `AsmPreprocessorVisitor.Options`. Vid separat inläsning anger du även huvudfilens kodning i `AsmSourceFile.read`. Varje sträng i ett datadirektiv följer den fil där strängen skrevs, även vid makroexpansion. NASM-testet jämför Win32-objektens data och etikettvärden för UTF-8 och Windows-1252.

`AsmEffects.ARITHMETIC` omfattar CF, PF, AF, ZF, SF och OF. DF spåras separat. Emulatorn och Z3 stöder `CLD` och `STD`. För enskilda stränginstruktioner i alla tre processorlägen använder du `AsmEmulator.runString(target, instruction, input, maxIterations)`. Resultatet anger antalet slutförda iterationer. Okänd riktning när den behövs eller slut på iterationsbudgeten ger oavgjort resultat. Vid minnesfel finns redan slutförda iterationer kvar i tillståndet. Stränginstruktionerna ingår ännu inte i Z3-modellen.

Den lokala passkedjan i `AsmOptimizer.optimize` söker en stabil punkt i högst 128 varv. Vid en cykel rapporterar ett `IllegalStateException` de upprepade varvgränserna och vilka pass som ändrade trädet under cykeln. Vid gränsen rapporteras de ändrande passen i sista varvet. Den kostnadsstyrda sökningen har en separat sökbudget.

## Exekvering och differentialtestning (fas 31)

`AsmRegression` kör två platta heltalsprogram med samma starttillstånd i emulatorn. Utan särskilt urval jämförs hela det modellerade tillståndet som i fas 22. Ange `AsmObservations` för att välja observerbara delar per testfall. Följande exempel förutsätter ett 32- eller 64-bitarsprogram `original` som stöds av `AsmFlow`.

```java
final var observations = new AsmObservations(
        Set.of(AsmRegister.EAX, AsmRegister.AH), Set.of(AsmEffects.Flag.ZF, AsmEffects.Flag.DF),
        List.of(new AsmObservations.Range(0x1000, 64)), true, true);
final var test = new AsmRegression("optimize", 17L, new AsmFlow.Limits(1024, 128),
        AsmEmulator.State.random(17L), original, AsmOptimizer.optimize(original), Optional.of(observations));
final var replay = test.replay();
if (replay.complete()) System.out.println(replay.difference());
```

De två booleska valen styr jämförelse av utgång respektive minnesfel. Första skillnaden rapporteras i ordningen fel, utgång, register, flaggor och minnesbyte. Register och flaggor följer enumordning. Minnesintervallen anges med startadress och positiv längd utan omslag. Adresser jämförs i stigande osignerad ordning. Ett minnesfel ger även utgången `#fault`. En avbruten körning saknar jämförelseresultat. Urvalet följer med vid minimering och lagras i version 2 av regressionsformatet. Fall utan urval använder fortfarande version 1.

Kör enbart dessa tester med `./gradlew.bat test --tests "*AsmDifferentialTest" nativeTest --tests "*AsmDifferentialTest"`. Testhjälpen `ProgramRunner` finns i testkällorna och är avsedd för betrodda, genererade testfall. På Windows x64 assembleras raka 64-bitars registersekvenser med NASM och länkas med MSVC till separata konsolprogram. Ange vid behov `NASM_EXE`, `MSVC_LINK` och `AGM_KERNEL32_LIB` (sökvägen till Windows SDK:s x64-version av kernel32.lib). Varje process får högst 15 sekunder i integrationstesterna.

Testprogrammen laddar samma register och flaggor, sparar utfallet och återställer DF före Windows-anropen. RSP tillhör testprogrammet. Fall som använder stackpekaren, observerar den explicit, läser eller skriver minne, har kontrollflöde eller saknar fullständiga ingångsflaggor körs i emulatorn. Detsamma gäller 16- och 32-bitarsläge och andra värdmiljöer. Då provassembleras båda träden som flat binary och emulatorn kör träden. Den avkodar inte binärfilerna.

Vid direkt körning jämförs maskinkodens båda resultat med varandra och med respektive emulerat resultat. Arkitektoniskt odefinierade flaggor saknar observerbart bitvärde. En avvikelse sparas i `build/regressions/case-<id>.properties` och testet rapporterar jämförelsesteg, pass, frö, första skillnad och fil. Använd `AsmRegression.load(path).replay()` för emulatorn eller `runner.check(AsmRegression.load(path), failures)` i testmiljön för förnyad maskinkodsjämförelse. Processfel, verktygsfel, överskridna gränser och övriga oavgjorda körningar rapporteras separat. Testerna gäller de körda indata och ger inget allmänt ekvivalensbevis.

## NASM- och x86-kompatibilitet (fas 32)

Inventeringen utgår från projektets exempel och testfiler. Antalen nedan avser aktiva satser per konfiguration före optimering.

| Källa | Konfigurationer | Resultat och prioritering |
|---|---|---|
| `examples/optimize.asm` och `copies.inc` | Med och utan `FAST` | Inga saknade former i de två aktiva grenarna. |
| `src/test/resources/klang/render.asm` | Med och utan `USE_SECTIONS` | Tre `PUSH symbol` och en `FNINIT` saknades. Båda formerna stöds nu i Win32. |
| Lokal `4klang.asm` med `4klang.inc` | Med och utan `USE_SECTIONS` | Sex LODS, fyra SCASD, en REP STOSD och en LOOPNE. Dessa fungerade i 32-bitarsläge men saknade alternativa adressstorlekar. |

`LODSB`, `LODSW`, `LODSD`, `SCASD`, `REP STOSD`, `LOOP`, `LOOPE` och `LOOPNE` använder lägets normala adressstorlek om inget prefix anges. Parsern accepterar även `LOOPZ` och `LOOPNZ`. Både `rep a16 stosd` och `a16 rep stosd` skrivs som `a16 rep stosd`. Prefixet styr index och räknare. Exempelvis läser `a16 lodsd` fyra byte via SI och skriver EAX.

| Prefix | Giltiga processorlägen | Källindex | Målindex | Räknare |
|---|---|---|---|---|
| `a16` | 16, 32 | SI | DI | CX |
| `a32` | 16, 32, 64 | ESI | EDI | ECX |
| `a64` | 64 | RSI | RDI | RCX |

I Java används exempelvis `new AsmInstructionNode(AsmOpcode.LOOPNE, List.of(ref), AsmInstructionNode.Encoding.A16)`. Explicita minnesoperander behåller sin egen adressstorlek i `AsmMemory`. LOOP-familjen har kort hoppavstånd och blockerar layoutkänsliga omskrivningar. LOOPE och LOOPNE läser ZF. Ingen av de tre skriver flaggor. Analysen tar hänsyn till att REP kan utföra noll iterationer.

`FNINIT` kräver x87. `AsmEffects.FpuState.X87_RESET` anger att stacken töms oavsett ingångsdjup. Emulatorn återställer kontrollordet till 0x037f och nollställer TOP och statusordet. `PUSH symbol` stöds i 16- och 32-bitarsläge med lägets normala stackoperandstorlek. 64-bitars symbolpush, andra REP-kombinationer och explicita segmentprefix ligger utanför urvalet. Z3-modellen saknar fortfarande stränginstruktionerna, LOOP-familjen och FNINIT.

`AsmCompatibilityTest` jämför NASM:s resultat för original och återgenererad kod utan optimering. För 16-bitars flat binary jämförs alla byte. För Win32 och Win64 jämförs hela COFF-objektet inklusive sektioner, symbolvärden och relokeringar efter nollställning av tidsstämpeln. Båda filerna assembleras med samma filnamn. De större 4klang-fallen använder den separata jämförelsen i fas 28.

## Fördjupad semantisk analys och optimering (fas 33)

`AsmPathFacts.analyze(graph)` ger fakta före och efter varje nåbar instruktion. Arbetslistan i `AsmForward` förfinar utgående fakta separat per gren. Vid en gemensam efterföljare behålls överensstämmande flaggor, jämförelser och adresser. För register bildas det minsta sammanhängande osignerade intervall som täcker de inkommande intervallen. Gränserna är bitmönster i en Java-`long`. Använd `Long.compareUnsigned` för 64-bitarsvärden. En utesluten gren omprövas när ett nytt loopvarv vidgar ingångsvärdena.

Efter `CMP register, konstant` och `TEST register, samma register` förfinas intervall vid likhetsvillkor och osignerade jämförelser. Även JS/JNS, JO/JNO och JP/JNP ger fakta om respektive flagga. Signerade intervall och relationer mellan två olika register ingår inte. Anrop bryter registerfakta. En skrivning till en överlappande registerdel eller relevanta flaggor ogiltigförklarar jämförelsen.

`AsmOptimizer.optimize(program)` kör `AsmRedundancyOptimizer` före de lokala instruktionsreglerna. Passet kan ta bort en upprepad CMP eller TEST på register och konstanter, en upprepad LEA med oförändrade adressregister samt en MOV av en redan känd konstant. Exempelvis kan MOV tas bort i följande sekvens. För att nå MOV måste AX redan vara 7.

```nasm
    cmp ax, 7
    jne done
    mov ax, 7
done:
    ret
```

I 64-bitarsläge behålls motsvarande MOV till EAX eftersom den nollställer övre halvan av RAX. Indirekt kontrollflöde, referenser till kod som data och layoutkänsliga hopp blockerar passet.

### Återanvändning av stackvärden

`AsmOptimizer.optimize(program, true)` aktiverar även `AsmAvailableLoads`. En ESP- eller RSP-relativ MOV-läsning får tas bort när samma register på alla inkommande vägar redan innehåller värdet från en lyckad läsning av samma stackplats med samma bredd. Stackanalysen räknar från ingångens stackpekare. En skrivning som kan överlappa platsen, en okänd lagringsadress eller en ändring av målregistret stoppar återanvändningen. Den första läsningen måste finnas kvar även när den kan ge minnesfel.

Använd bara detta läge för privat, stabilt minne med oförändrade åtkomsträttigheter, utan minnesmappad I/O, samtidiga ändringar eller observerbara läsbiverkningar. För att föra ett värde över ett direkt externt anrop använder du `AsmOptimizer.optimize(program, true, contracts)` med samma `AsmFunctionVerifier.Contracts` som i fas 19. Kontraktet måste korrekt beskriva hela anropet, inklusive register som kan skrivas över. Bara sammanfattningar för samma mål utan minnesåtkomst eller ändring av stackpekaren används. Anropets registereffekter och CALL:s egen lagring av returadressen kontrolleras separat. Okända anrop bryter återanvändningen.

### Kontroll av reglerna

`AsmRedundancyTest` kontrollerar utvalda omskrivningar med Z3 med högst 64 steg och 32 vägar och återspelar fem avsiktligt felaktiga förslag i emulatorn. Looptestet kontrollerar analysens stabila intervall. Det ger inget obegränsat loopbevis. `AsmFunctionVerifierTest` jämför kontrakterade anrop för Win32 cdecl och Win64 med konkreta starttillstånd. `AsmDifferentialTest` jämför upprepade CMP, TEST och LEA med maskinkod på Windows x64 för fröna 17 och 234. Tester av reglerna ersätter inte verifiering av ett enskilt programs omskrivning.

## Global storleksoptimering före länkning (fas 34)

```java
final var report = AsmOptimizer.optimizeSize(program, AsmNasmFormat.WIN64, 8);
System.out.println(report.summary());
final var smallest = report.program();
```

Detta är en valbar SIZE-sökning i Java. Budgeten räknar kandidatförsök inklusive fel, efter bortsortering av oförändrad och redan genererad NASM-kod. Originalet mäts separat. Bredden först och fast passordning gör sökningen reproducerbar med samma verktyg och indata. Sökningen kombinerar instruktionsval, återanvändning, blockordning, hopp, delade avslutningar, hjälpfunktioner och byten av intilliggande funktioner. Även verifierade mellanresultat som är lika stora eller större kan leda vidare. Bara en strikt mindre, verifierad modul ersätter den hittills bästa. Budgeten garanterar inget globalt minimum.

`trials()` redovisar sökväg, eventuell mätning och verifiering per försök. `elapsedNanos()` omfattar även NASM och verifiering. COFF-måttet summerar kod och initialiserade data i objektet inklusive utfyllnad inom sektioner. BSS, objekthuvuden och relokeringstabeller ingår inte. BIN räknar hela filen och använder NASM:s sektionskarta för att särredovisa utfyllnad mellan sektioner.

Förutsätt flyttbar kod i en exekverbar sektion, utan observation av kodbyte, absoluta placeringar eller avstånd utanför modellen. Ange alla extra lokala ingångar. Indirekta överföringar, externa mål, symboladresser och kända layoutberoenden blockerar sökningen. Datasektionerna måste förbli oförändrade. Standardläget jämför fysisk start, globala ingångar och alla funktioner med originalet i fas 18:s modell med högst 1 024 steg och 128 vägar. Z3-kontrollen kompletteras med körningar med frö 17 och 234 som jämför register, flaggor, minne, fel och utgång. Oavgjorda försök kan aldrig väljas.

För slutna heltalsfunktioner med privata anropsramar kan man välja `AsmGlobalSize.search(program, format, budget, extraEntries, Optional.of(AsmAbi.WIN64))` eller motsvarande Win32 cdecl. Endast namngivna ABI-ingångar är då observerbara. Ange samtliga lokala sådana i `extraEntries`. Fas 19:s registermodell kräver raka spår med direkta överföringar, tillräcklig privat stack och inga explicita minnes- eller stackpekaråtkomster. Returvärde, bevarade register, stackpekare och synligt minne jämförs. Flyktiga register, aritmetiska flaggor och interna returadresser får vara oobserverade.

Exempel från en körning av `AsmGlobalSizeTest`. Storlekarna anges i byte och tiderna är avrundade mätvärden.

| Fall | Kod före → vald | Data | Tid (ms) | Kontroll |
|---|---:|---:|---:|---|
| Win64, två publika funktioner, budget 1 | 41 → 38 | 0 | 110 | Ekvivalent, 6 körningar |
| Samma, budget 8, gemensamt avslut | 41 → 19 | 0 | 502 | Ekvivalent, 6 körningar |
| Win64, ändrad funktionsordning | 137 → 134 | 0 | 126 | Ekvivalent, 8 körningar |
| Win64, privat direktanrop | 12 → 6 | 0 | 388 | ABI-ekvivalent, 2 körningar |
| Win32, block med minnesläsning | 8 → 6 | 3 | 97 | Ekvivalent, 2 körningar |
| Win32, bakåthopp över ALIGN 128 | 131 → 131 | 0 | 93 | Ekvivalent kandidat på 135 byte avvisad |
| BIN 16, justerad datasektion | 3 → 3 | 3 | 94 | Ekvivalent, totalen kvar på 7 inklusive utfyllnad |
| Win64, SSE2 PXOR | 8 → 8 | 0 | 105 | Oavgjort i heltalsmodellen, originalet behölls |

## Storlek efter länkning och komprimering (fas 35)

`AsmLinkedSize.search` är ett valbart Java-API för **betrodda program**. Det startar både externa verktyg och de två byggda programmen med samma rättigheter som Java-processen. Använd en separat arbetskatalog. Varje försök lämnar källtext, objekt, filer och loggar i en ny underkatalog. Vanlig NASM-generering och fas 34 kräver ingen länkare.

```java
final var tools = AsmLinkedSize.Tools.crinkler(link, crinkler, startup, sdkX86, 3);
final var report = AsmLinkedSize.search(program, AsmNasmFormat.WIN32, 8,
        Set.of(), Optional.empty(), tools, Path.of("build/linked"), 35);
report.measurements().forEach(System.out::println);
report.executable().ifPresent(System.out::println);
```

Här är de fyra första argumenten till `crinkler` sökvägar till MSVC LINK, Crinkler, ett eget startobjekt och SDK-katalogen med x86-bibliotek. Talet 35 är förväntad processretur för det första referensfallet nedan. Med `new AsmLinkedSize.Tools(plain, packed, repetitions, timeoutSeconds)` kan man välja två egna kommandon som argumentlistor utan skal. Båda körs i samma försökskatalog. Det första läser `code.obj` och skriver `plain.exe`. Det andra kan länka samma objekt eller komprimera `plain.exe` och ska skriva `packed.exe`. Använd absoluta sökvägar för externa filer. Varje verktyg och testprogram har en egen tidsgräns.

Originalet och alla bevisade kandidater från fas 34 mäts, även de som förlorade i objektstorlek. `objectSearch()` visar objektvalet och bevisen. `selected()` visar slutfilens vinnare. Alla upprepningar måste ge förväntad returkod i båda programmen. Felaktig referens ger tom `executable()`. En kandidat vinner bara om dess största slutfil är mindre än den hittills valda variantens minsta. Resultatet innehåller den minsta faktiskt körda filen för vinnaren. `Run` redovisar filstorlekar, separata verktygstider i ns och MATCH, MISMATCH, TIMEOUT eller TOOL_ERROR. Det observerade resultatet är processreturen. Utdata, filer och andra sidoeffekter ingår inte i denna körkontroll.

### Reproducera Win32-fallen

```powershell
$env:AGM_CRINKLER = 'C:\tools\crinkler30b\Win64\Crinkler.exe'
./gradlew.bat optionalTest --tests "*AsmLinkedSizeTest"
```

Utan `AGM_CRINKLER` hoppar JUnit över Crinkler-testerna i fas 35 och 37. Välj vid behov `MSVC_LINK`, `NASM_EXE` och `AGM_SDK_X86` (katalogen `um/x86`). Referenskörningen använde Windows x64, NASM 3.02, MSVC LINK 14.52.37032.0, Windows SDK 10.0.26100.0 och Crinkler 3.0b (Win64-värd, Win32-mål). Båda objekten assembleras med `-f win32 -Werror`. Objekt- och biblioteksordningen är `start.obj code.obj kernel32.lib user32.lib` för båda länkarna.

- MSVC använder `/nologo /safeseh:no /subsystem:console /entry:start /nodefaultlib /out:plain.exe`.
- Crinkler använder `/SUBSYSTEM:CONSOLE /ENTRY:start /COMPMODE:INSTANT /HASHTRIES:1 /HASHSIZE:4 /OUT:packed.exe`.

Startobjektet sätter EAX till 17 och ECX till 3, anropar `_sample` och lämnar EAX till ExitProcess. Fas 31:s emulator ger förväntad retur. Första fallet har två publika funktioner med vardera sex `add eax,ecx` och RET. Endast `_sample` körs direkt, båda ingångarna kontrolleras symboliskt. Andra fallet har två sådana additioner med `mov eax,eax` emellan. Budgeten är en kandidat per program. Tre byggen per rad gav noll bytes variation i båda filstorlekarna. Tiderna är medianer i ms för respektive verktyg inklusive processstart.

| Variant | Objektets kod (byte) | MSVC (byte) | Crinkler (byte) | MSVC / Crinkler (ms) | Retur i båda |
|---|---:|---:|---:|---:|---|
| Upprepade avslutningar, vald | 26 | 2560 | 468 | 67 / 103 | MATCH 35 |
| Delat avslut med hopp | 17 | 2560 | 470 | 62 / 98 | MATCH 35 |
| Registerflytt kvar | 7 | 2560 | 468 | 65 / 103 | MATCH 23 |
| Registerflytt borttagen, vald | 5 | 2560 | 465 | 81 / 136 | MATCH 23 |

MSVC-filen är jämförelsebygget. Crinkler länkar och komprimerar direkt från samma objekt. Verktygsversion, bibliotek och flaggor kan påverka rangordningen.

AGM distribuerar inga externa verktyg eller SDK-filer. Crinkler av Aske Simon Christensen och Rune L. H. Stubbe tillhandahålls separat. Vid vidare distribution gäller paketets `LICENSE.txt`, inklusive krav på korrekt ursprung, märkning av ändrad källkod, bevarad licenstext och diStorms villkor för källkod och binärer. Använd lokalt installerade Microsoft-verktyg och bibliotek enligt deras egna villkor.

## Prestanda, CI och distribution (fas 36)

Kör från projektroten i PowerShell med JDK 25 och NASM 3.02.

```powershell
./gradlew.bat benchmark
./scripts/measure-nasm.ps1
./gradlew.bat test nativeTest distZip --continue
./scripts/test-summary.ps1
./scripts/test-distribution.ps1
```

### Referensvärden

Windows x64, Intel Core i5-14400F, OpenJDK 25.0.2 med högst 1 GiB Java-heap, Z3 TurnKey 4.14.1 och NASM 3.02. `AsmBenchmark` genererar Win32-kod med omväxlande `mov eax,eax` och `add eax,ecx`. Varje storlek körs en gång för uppvärmning och därefter fem gånger. Tabellen visar separata medianer för tid och minne. Råvärden per steg finns i `build/benchmark/java.csv` och `build/benchmark/nasm.csv`.

| Steg | 16 instr., ms | 16 instr., byte | 1 024 instr., ms | 1 024 instr., byte |
|---|---:|---:|---:|---:|
| Inläsning, preprocessing och parsning | 3,064 | 226 520 | 14,271 | 13 030 536 |
| Kontrollflöde och livlighet | 0,421 | 236 784 | 12,538 | 14 874 920 |
| AsmOptimizer.optimize | 2,265 | 1 156 808 | 45,509 | 68 603 392 |
| Symbolisk ekvivalenskontroll | 5,613 | 127 312 | 42,052 | 6 862 696 |
| NASM med processstart och filskrivning | 44,103 | 4 792 320 | 68,733 | 4 825 088 |

Java-raderna mäter allokerade byte på den körande tråden via ThreadMXBean. De omfattar varken andra trådar eller Z3:s egna native-allokeringar. NASM-raden visar högsta observerade residenta minne per process via PeakWorkingSet64 under körning. Stickprov kan missa den sista toppen. Dessa minnesmått ska inte summeras. Optimeringen utför även egna analyser. Tiderna gäller just dessa raka sekvenser och används som referens utan fasta tidsgränser i CI.

### Testmiljöer

GitHub Actions kör `test`, `nativeTest` och `distZip` på Windows med Temurin 25. Arbetsflödet kontrollerar NASM-arkivets SHA-256, testar den uppackade distributionen och sammanställer antal körda, godkända, överhoppade och felande tester från JUnit XML även vid testfel. Se [README.md](README.md) för systemkrav och versionspolicy.

Kör lokala tester separat med `./gradlew.bat optionalTest` följt av `./scripts/test-summary.ps1 -Suites test,nativeTest,optionalTest`. De två 4klang-testerna använder `.local/4klang` och Crinkler-testerna använder `AGM_CRINKLER`. Saknade valfria beroenden leder till överhoppade tester när respektive huvudfil eller miljövariabel saknas. Inga sådana filer krävs i CI.

Installationskontrollen packar upp ZIP-filen i en ny temporär katalog med mellanslag i namnet, granskar filerna, begränsar PATH och tömmer CLASSPATH. Den kräver PROVED vid förhandsgranskning och kontrollerar sparning till en separat fil, originalets kontrollsumma och assemblering av resultatet. Standardvalet är versionen i `build.gradle.kts`. Ange `-Archive` för en annan sökväg. Skriptet tar bort sin egen temporära katalog även om ett test misslyckas.

## Crinkler i CLI

```powershell
./bin/agm.bat synth.asm --format win32 --features x87,cmov,sse3 --goal compressed-size --crinkler C:\tools\Crinkler.exe --startup play.obj --candidates 32 --budget 12 --preview
```

AGM använder `AsmCompressedSize.rank` för att rangordna verifierade varianter.
`--candidates` begränsar antalet prövade omskrivningar (standard 32).
`--budget` begränsar antalet Crinkler-anrop (standard 12), inklusive originalet.
Båda värdena ska vara positiva. Varje variant provlänkas en gång. Vid lika
storlek behålls den tidigare varianten. `packed` och `saved` avser EXE-byte.
En liten skillnad kan bero på variation mellan körningar.

Ta bort `--preview` för att spara. `-o player.exe` skriver exakt den uppmätta
filen. `-o winner.asm` eller standardnamnet `synth.optimized.asm` ger den
expanderade varianten för valda `-D` och `-I`. `--in-place` och `--output-mode preserve`
stöds inte för detta mål. Använd betrodda verktyg. CLI:n startar aldrig EXE-filerna.

Startobjektet länkas före AGM:s objekt. Standard är `/ENTRY:start` (NASM-symbol
`_start`), `/SUBSYSTEM:CONSOLE`, `/COMPMODE:INSTANT`, `/HASHTRIES:1` och `/HASHSIZE:4`.
Ändra ingång med `--entry NAMN`. AGM söker efter kernel32.lib, user32.lib och
winmm.lib i `AGM_SDK_X86` eller Windows Kits 10 under `um/x86`. Upprepa
`--library SÖKVÄG` för att ersätta hela bibliotekslistan.

Om modulbevis saknas, till exempel vid layoutberoenden eller indirekta anrop,
kan resultatet bli `selected=original links=1`. Med `--relocatable-code`
kan AGM även pröva lokalt bevisade kandidater under angivna kontrakt.
`--strict` utesluter sådana lokala kandidater. En lyckad länkning bevisar
inte att hela spelaren fungerar. Kontrollera ljudet i den anropande appen.

Kör integrationstestet med `AGM_CRINKLER` satt till sökvägen för Crinkler 3.0b
och `./gradlew.bat optionalTest --tests '*AsmFileOptimizerTest.crinklerCli'`.

## Komprimeringsmedveten sökning (fas 37)

Välj `AsmOptimizationGoal.COMPRESSED_SIZE` via Java-API:t för **betrodda testprogram**. Anropet till `search` kör externa verktyg och de byggda programmen med samma rättigheter som Java-processen. Använd verktyg, startobjekt och förväntad processretur från fas 35.

```java
final var tools = AsmLinkedSize.Tools.crinkler(link, crinkler, startup, sdkX86, 3);
final var options = new AsmCompressedSize.Options(32, 12);
final var report = AsmCompressedSize.search(program, AsmNasmFormat.WIN32,
        AsmOptimizationGoal.COMPRESSED_SIZE, options, tools, Path.of("build/packed"), 35);
System.out.println(report.summary());
report.linked().executable().ifPresent(System.out::println);
```

Här får fas 34 pröva 32 kandidater utöver originalet. Varje mätserie kräver tre byggen. Tolv byggen räcker till originalet och högst tre alternativ. Ofullständiga serier startas aldrig. Budgeten räknar byggförsök, inklusive misslyckanden. Varje försök omfattar normalt NASM, två länkningar och två programkörningar. NASM och Z3 under urvalet ingår i kandidatbudgeten. Samma startordning och fasta budgetar ger samma urval vid identiska mätningar och verifieringsutfall.

### Urval och kontroll

1. AGM assemblerar varje ny variant och läser initialiserade byte i COFF-sektionernas ordning. `AsmCompressionModel.bits` uppskattar bitkostnaden med ett adaptivt histogram och en tabell med 4 096 platser som förutsäger nästa byte från de två föregående. Upprepade sammanhang får lägre kostnad om förutsägelsen stämmer. Modellen ser objektets relokeringsplatser före länkning. Den känner varken de slutliga adresserna, startobjektet eller komprimerarens egna tabeller.
2. Bara kandidater som klarar fas 34:s kontroll mot originalet går vidare. `ranking()` visar originalet först, sedan kandidaterna i stigande uppskattad kostnad. Större objekt kan gå vidare. `linked().objectSearch().trials()` innehåller även underkända och oavgjorda försök.
3. Fas 35 mäter de valda alternativen. Båda körbara filerna måste ge förväntad processretur vid varje upprepning. En ny variant måste i sämsta uppmätta fall vara mindre än den hittills valda variantens bästa mätning. Lika storlek behåller föregående val. Underkänd referens lämnar `executable()` tom. `linked().program()` ger valt träd och `linked().selected()` visar även eventuell ändring av objektordningen.
4. Använd samma anrop med `SIZE` för jämförelsen. Då används fas 34:s vanliga kandidatregler och vinnaren väljs efter objektets kod och initialiserade data bland godkända mätningar. För samtliga mål redovisas filstorlekar i byte och tider i ns. `agreement()` ger andelen rätt rangordnade par bland uppmätta godkända varianter med normal objektordning. Par med lika uppskattning eller lika uppmätt maximal storlek utgår. Ett tomt resultat betyder att inga par gick att jämföra.

### Omfattning och antaganden

- Kandidaterna omfattar byten mellan registren AX, BX, CX, DX, SI och DI i lägets naturliga bredd, inklusive bas och index i minnesoperander. Delregister och implicita effekter ingår i verifieringen. Andra regler växlar mellan TEST och OR på samma register, kopierar lika breda konstanta värden mellan register vid intilliggande MOV och prövar OR med −1 när flaggeffekterna tillåter det.
- Förutom fas 34:s pass prövas kopiering av en hoppmålsfunktion med högst 16 instruktioner och avslutande RET. Hela funktioner eller etikettavgränsade block med RET eller JMP sorteras efter instruktions- och operandföljd. Första enheten ligger kvar vid denna sortering. Bedömningen av faktiska byte sker efter NASM.
- Den fullständiga konstruktorn är `Options(candidates, maxRuns, additional, privateFrames, movable, reorderObjects)`. Ange extra ingångar och privata ABI-ramar enligt fas 34. Standardvärdena för de två sista parametrarna är tom mängd och `false`.
- `movable` är ett löfte om att alla angivna dataobjekt används oberoende via sina symboler, även i annan kod. Inga numeriska adresser, inbördes avstånd, sektionsnamn eller dold extra justering får vara observerbara. Endast den första kvalificerade datasektionen bearbetas. Den måste ha explicit justering och en följd av minst två par med etikett och rådata utan relokeringar. Varje etikett måste vara godkänd och varje objekt uppta en multipel av justeringen. AGM prövar bytevis sortering i båda riktningar, sortering från sista byte för minst tre objekt och en delning i två sektioner med samma rättigheter och justering. Verifieraren återför enbart de exakt konstruerade permutationerna av oförändrade etikett- och datanoder till ursprungsordningen för kodbeviset. Det externa löftet bevisas inte av Z3.
- `reorderObjects` kräver att indataobjektens ordning får bytas utan ändrad symbolupplösning eller andra observerbara effekter. AGM kan byta plats på ett föregående startobjekt och `code.obj` i båda kommandona. Kända layoutberoenden och indirekta överföringar blockerar omordningen. Använd samma objektordning vid reproduktion av en vald fil med suffixet `/reordered`.

### Resultat med Crinkler 3.0b

Kör `./gradlew.bat test --tests "*AsmCompressionTest" optionalTest --tests "*AsmLinkedSizeTest"` med miljön från fas 35. I jämförelsen nedan används en upprepning per variant. Tabellen visar en lokal körning. Byggantalet inkluderar originalet. Objektstorleken räknar kod och initialiserade data i AGM-modulen. Modellkostnaden gäller samma byte. Slutfilen inkluderar startobjekt och importkod.

| Program | Mål | Modell (bit) | Objekt (byte) | Slutfil (byte) | Sökning (s) | Byggen | Retur |
|---|---|---:|---:|---:|---:|---:|---|
| Två avslutningar | Original | 60,51 | 26 | 468 | – | – | MATCH 35 |
| Två avslutningar | SIZE | 69,26 | 17 | 470 | 0,91 | 2 | MATCH 35 |
| Två avslutningar | COMPRESSED_SIZE | 60,51 | 26 | 468 | 0,99 | 2 | MATCH 35 |
| Registerflytt | Original | 52,55 | 7 | 468 | – | – | MATCH 23 |
| Registerflytt | SIZE | 36,09 | 5 | 465 | 0,96 | 2 | MATCH 23 |
| Registerflytt | COMPRESSED_SIZE | 36,09 | 5 | 465 | 0,93 | 2 | MATCH 23 |
| Hopp och konstanter | Original | 151,71 | 23 | 477 | – | – | MATCH 10 |
| Hopp och konstanter | SIZE | 133,72 | 21 | 475 | 1,32 | 2 | MATCH 10 |
| Hopp och konstanter | COMPRESSED_SIZE | 133,72 | 21 | 475 | 2,70 | 4 | MATCH 10 |

Samtliga valda omskrivningar var EQUIVALENT i modulmodellen. Båda körbara filerna gav förväntad retur för varje prov. Kostnadsmodellen rangordnade det enda jämförbara paret rätt i vart och ett av de två första programmen. I hoppfallet blev tre av fyra jämförbara par rätt. Den lägsta uppskattningen (127,26 bit) gav 476 byte. Blockomordningen vann med 475 byte. Detta lilla urval räcker inte för att förutsäga träffsäkerheten i andra projekt. Ett separat test beräknar och sorterar kostnader för 4 096 reproducerbara byteföljder utan att starta externa verktyg.

Layoutfallet använder två externa symbolreferenser från startobjektet till 4-bytejusterade heltal i AGM-modulen. Startobjektet beräknar 17 + 9 − 2. Alla sex kombinationer av tre datalayouter och två objektordningar gav MATCH 24, både med standardinställningarna och med Crinklers egen omordning via `/ORDERTRIES:4`. Objektets 9 byte fick samma uppskattning på 55,19 bit i alla fall. Slutfilen blev 474 byte med originalordning eller delad datasektion och 475 byte med sorterade data i samma sektion. Ingen ändring vann. Ett negativt test blockerar omordning när själva programmet läser en kodadress.

## Fas 38 – externa NASM-projekt

Kör från projektroten med Git, Python 3, NASM och Java 25. Första körningen hämtar
fyra låsta revisioner från GitHub. Förberedelsen kontrollerar HEAD och arbetskatalog
och skapar `minirocket.inc` i testroten från Fluxerators `data/syncs.rocket`.
Python läser spårens nycklar, räknar radavstånd, avrundar värden till signerade
16-bitstal med åtta decimalbitar och skriver tabeller för spår, rader, värden och
interpolering. Inga externa byggskript eller assemblerade program körs.

```powershell
$env:AGM_CORPUS = Join-Path $PWD '.local/corpus38'
python -I ./scripts/prepare-corpus.py
./gradlew.bat optionalTest --tests '*AsmCorpusTest'
python -I ./scripts/benchmark-summary.py
```

### Storleksbenchmark

`build/benchmark38.md` summerar resultaten från `build/corpus38.tsv`.
För BIN mäts hela filen. För COFF läggs kod och initialiserade data efter
varandra i sektionsordning, utan rubriker, BSS, symboler och relokeringstabeller.
Varje modul packas separat med rå DEFLATE på nivå 9. Testet packar upp varje
ström och jämför alla byte. Minskningen beräknas på summan av byte, inklusive
filer som växer. Kolumnen `modelBits` är AGM:s uppskattning av kompressionskostnad.

DEFLATE mäter komprimerbarhet före länkning. En körbar fil behöver även
länkning och uppackningskod. Se fas 37 för mätning av färdiga Crinkler-filer.
AGM-kolumnerna jämför okomprimerade byte före och efter strikt SIZE på den
delmängd som klarade förhandsgranskningen.

[Manifestet](scripts/corpus38.txt) anger varje sökväg, bitbredd och revision.
16 bitar ger BIN, 32 ger Win32 och 64 ger Win64. AGM aktiverar x87, MMX,
SSE, SSE2 och CMOV. Sökvägen innehåller källfilens katalog. Fluxerator söker
även i testroten. libjpeg-turbo söker först i `simd/nasm` och använder
`WIN32=1` eller både `WIN64=1` och `__x86_64__=1`.

Resultat med NASM 3.02. Kolumnen Werror använder ursprungliga
`-Werror -Wno-error=label-orphan`. Provassembleringen i AGM tillåter nu
även varningen `implicit-abs-deprecated`. Generatorn skriver explicit
`abs` för absoluta Win64-adresser utan bas eller index.

| Projekt | NASM | Werror | Match efter expansion | Match från AST | Strikt preview före → efter |
|---|---:|---:|---:|---:|---:|
| Tubiform | 2 | 0 | 2 | 0 | 0 → 0 |
| Fluxerator | 2 | 2 | 2 | 2 | 0 → 2 |
| x64-NASM-Practice | 20 | 2 | 20 | 13 | 1 → 13 |
| libjpeg-turbo | 70 | 70 | 70 | 0 | 0 → 0 |
| Totalt | 94 | 74 | 94 | 15 | 1 → 15 |

`build/corpus38.tsv` redovisar varje steg. Ett streck betyder att resultat saknas.
Testet kontrollerar källans byte, assemblerar AGM:s expanderade text och jämför
sedan separat med utskriften från ett validerat träd där parsningen lyckas.
BIN jämförs bytevis. COFF jämförs enligt 4klang-testet med ytterligare
normalisering av löpnumret i makrolokala namn som `..@13.loop`. Sektion,
symbolvärde, suffix och relokering ingår fortfarande. Förhandsgranskningen
anropar samma API som `--preview --strict --goal size` med bevarad källstruktur.

Tubiform ger 256 byte och spkrtubi 293 byte efter expansion. Båda har
förskjutningsvarningar och stannar vid `INT` i parsern. Fluxerators 4klang
och Minirocket har 4 531 respektive 986 byte kod och initialiserade data.
Alla 15 förhandsgranskningar är oförändrade med oavgjord helprogramsverifiering.
Verifierad besparing är 0 byte. Av libjpeg-turbos 44 i386- och 26 x86_64-filer
är 18 AVX2-varianter och tre 3DNow!-varianter. De tilläggen saknar stöd
även när ett tidigare syntaxfel rapporteras först.

## Fas 39 – instruktionsformer och layout

Kör samma test och benchmark som i fas 38. Testet aktiverar nu även
`SSE41`, `AVX` och `AVX2`. Välj dem vid behov med `--features sse41,avx2`.
AVX2 aktiverar AVX. Både AVX och SSE41 aktiverar SSE2. Stödet omfattar
enskilda former. YMM och motsvarande XMM överlappar. `PINSRQ` kräver
SSE41 och 64-bitarsläge, `VMOVDQU` kräver AVX och `VINSERTI128` kräver AVX2.

| Projekt | Filer | Match från AST före → efter | Strikt preview före → efter | Byte före → efter SIZE |
|---|---:|---:|---:|---:|
| Tubiform | 2 | 0 → 2 | 0 → 0 | – |
| Fluxerator | 2 | 2 → 2 | 2 → 2 | 5 517 → 5 517 |
| x64-NASM-Practice | 20 | 13 → 20 | 13 → 20 | 5 186 → 5 186 |
| libjpeg-turbo | 70 | 0 → 11 | 0 → 11 | 23 904 → 23 904 |
| Totalt | 94 | 15 → 35 | 15 → 33 | 34 607 → 34 607 |

Alla 94 expansioner matchar fortsatt. Båda Tubiform-filerna ger exakt samma
byte även från AST. Strikt provassemblering stoppar originalen vid NASM:s
`number-overflow` för tvingad 8-bitarsförskjutning. Inget av dessa program körs.
Binär jämförelse verifierar återgenereringen. Exekvering av avbrott, port-I/O och
självmodifierande kod ligger utanför verifieringsmodellen.

Parsern bevarar `near` och teckenutökade byteoperander i intervallet −128 till 127
för heltalsaritmetik på bredare register. `REP` på egen rad binds till följande
`MOVSB`, `STOSB` eller `STOSD`. `JMP $$` har en layoutberoende destination.
Operandlös `FDIV` skrivs som `FDIVP ST1, ST0`. Optimeraren avstår från
omskrivning när modulen innehåller de nya formerna med ofullständig
exekveringsmodell. Alla 33 förhandsgranskningar behöll originalet.

### Första hinder i libjpeg-turbo före fas 48

| Grupp | Antal | Första hinder |
|---|---:|---|
| i386 | 36 | Positionsberoende `TIMES` i utfyllnad från `jsimdext.inc`, rad 361 |
| AVX2, båda lägena | 12 | `VMOVD` (3), `VPXOR` (3), `VPOR` (2), `VPERM2I128` (2), `VPCMPEQW` (1), `VPMOVZXBW` (1) |
| SSE2, båda lägena | 10 | `PREFETCHNTA` (4), `PMOVMSKB` (4), `MOVNTDQ` (2) |
| Processoridentifiering | 1 | `CPUID`, följt av `XGETBV` |

De 36 i386-filerna omfattar sex AVX2-filer och alla tre 3DNow!-filer.
Efter utfyllnaden behöver 3DNow! bland annat `FEMMS`, `PI2FD`, `PFADD`,
`PFMUL`, `PFSUB`, `PFSUBR` och `PREFETCH`. I de 18 AVX2-filerna finns
även bland annat `VEXTRACTI128`, `VPMADDWD`, `VPERMQ` och `VZEROUPPER`.
Den ursprungliga filfördelningen med första källrad finns i [baseline48.tsv](scripts/baseline48.tsv).

## Fas 40 – lokal storleksoptimering

Kör förberedelsen i fas 38 och ange `AGM_CORPUS` i samma PowerShell-session.
Med lokala 4klang-filer och `AGM_CRINKLER` från fas 35 körs även de separata
Win32-testerna. Endast projektets egna betrodda program körs med Crinkler.

```powershell
./gradlew.bat test nativeTest optionalTest
python -I ./scripts/benchmark-summary.py
```

`scripts/baseline39.tsv` låser de 33 filnamnen och ursprungsstorlekarna.
`build/benchmark40.md` summerar resultaten per fil, regel och projekt.
`build/corpus38.tsv` visar även orsaker till överhoppade ändringar och
verifieringsstatus för båda körningarna. Den strikta körningen förblev på
34 607 byte. Med `--relocatable-code` och bevarad källstruktur blev det
34 595 byte. Besparingen är villkorad av kontraktet för flyttbar kod.
Helprogrammens status är fortfarande `INCONCLUSIVE`. Med både `--strict`
och `--relocatable-code` blockerar en sådan status sparning av ändringar.

| Win64-fil | Före | Efter | Regel |
|---|---:|---:|---|
| funcAdd.asm | 224 | 223 | zero32 |
| funcFactorial.asm | 157 | 156 | zero32 |
| uppercase.asm | 133 | 126 | reuse-value |
| 08-monte-carlo-pi.asm | 337 | 334 | zero32 |

- `zero32` använder att en skrivning till ett 32-bitarsregister nollställer
  den övre halvan i 64-bitarsläge. Z3 jämför registren och flaggorna för
  båda XOR-formerna. R8–R15 kräver fortfarande REX.
- `reuse-value` kopierar en identisk konstant eller symboladress mellan
  lika breda register vid två intilliggande MOV utan mellanliggande etikett.
  Dataobjekten behåller sina adresser och sin identitet.
- `symbol-add` kombinerar MOV och ADD genom att räkna in konstanten i en
  Win32-relokering modulo 2³². Nästa instruktion måste skriva över alla
  aritmetiska flaggor utan att läsa dem eller kunna ge fel.
- `known-branch`, `block-order` och `branch-tail` utnyttjar kända flaggor,
  flyttar slutna block och delar identiska avslutningar. De tillför inga
  anrop eller stackramar. Strukturella ändringar kan kräva `expanded`.

Sökningen prioriterar uppskattade besparingar. NASM mäter hela modulen efter
varje prov, inklusive justering och hoppavstånd. Diagnostiken skiljer mellan
motexempel, oavgjorda bevis, skyddad källa och utebliven nettovinst.
För 4klang gäller kommandona ovan för Win32. Win64 stöder kontraktet för
flyttbar kod utan de extra Win32-villkoren för minne, returflaggor och x87.

## Valfria demotester

Kör från projektroten med Git, Python 3, JDK 25 och NASM 3.02 i PATH.

```powershell
$env:AGM_DEMOS = Join-Path $PWD 'build/demos'
python -I scripts/prepare-corpus.py
./gradlew.bat optionalTest --tests "*AsmCorpusTest.demos"
```

[Manifestet](scripts/demos.txt) låser SDNA och Sk8 till specifika Git-revisioner.
Förberedelsen kontrollerar revisionerna och att arbetskopiorna är rena.
Om även `AGM_CORPUS` är satt förbereds referensgruppen med Fluxerator enligt fas 38.
Inga externa byggskript körs. Testet varken länkar eller kör demoprogrammen.

`build/demos.tsv` redovisar varje steg. Testet kontrollerar storleken på kod och
initialiserade data, byteidentisk källtext och att NASM ger matchande objekt
före och efter AGM:s preprocessing. Sk8 använder `assets/music/output/4klang.inc`.
Alla tre filer måste också klara parsning, validering, objektjämförelse efter
AST-generering och både strikt och lokal storleksmätning.

## Fas 41 – Crinkler-styrd optimering

`order-value` och `order-register` sorterar sammanhängande MOV-instruktioner med omedelbara värden efter konstant respektive målregister. Registren måste vara oberoende. En etikett eller minnesåtkomst bryter följden. Sökningen kan kombinera ordningen med registerbyten och befintliga blockplaceringar. För minst tre flyttbara dataobjekt kan `suffix-data` gruppera liknande slutbyte genom att jämföra objekten bakifrån. Innehållet i varje objekt bevaras.

AGM rangordnar verifierade kandidater efter modellens uppskattade bitantal och provlänkar inom byggbudgeten. Originalet mäts först. Både vanlig och packad körning måste ge väntad returkod. En kandidat måste slå den hittills minsta filen även vid upprepade mätningar. Vid lika storlek behålls det tidigare valet.

Ange `AGM_CRINKLER` enligt fas 35 och kör från projektroten på Windows.

```powershell
./gradlew.bat test --tests "*AsmCompressionTest" optionalTest --tests "*AsmLinkedSizeTest"
```

Med Crinkler 3.0b och `/COMPMODE:INSTANT` gjordes en mätning per variant. I ordningstestet gav originalet och `order-value` 472 byte, medan byte av ECX och EDX gav 473 byte. Alla sex byggen gav returkod 23. I datatestet gav originalet, `suffix-data`, `split-data` och `reverse-data` 478 byte och returkod 788. Båda testerna behöll originalet. Endast projektets egna testprogram kördes. Den externa NASM-samlingen mäts separat före länkning.

## Fas 42 – SDNA

Kör [demotesterna](#valfria-demotester) för den låsta Win32-versionen.
SSE-instruktionen `CVTSI2SS` läser ett 32-bitars heltal från register eller
minne. I 64-bitarsläge tillåts även 64-bitars heltal. Instruktionen skriver
de lägsta 32 bitarna i XMM-registret, bevarar de övre 96 och kan påverka MXCSR.
AGM skriver `align` utan explicit fyllnad i BSS som `alignb` för att reservera
utrymme utan att initiera minne.

| Modul | Original | Strikt SIZE | Lokalt med flyttbar kod |
|---|---:|---:|---:|
| main.asm | 6 983 B | 6 983 B | 6 983 B |
| 4klang.asm | 5 719 B | 5 719 B | 5 719 B |

Testet sparar båda varianterna i en temporär katalog och assemblerar dem igen
med NASM. Båda behöll källtexten byte för byte. Jämförelsen av Win32-objekt
omfattar sektioner, BSS-storlek, symboler och relokeringar. Den symboliska
helmodulskontrollen ger `INCONCLUSIVE`. Se fas 45 för orsaker per modul.
Inga EXE-storlekar eller körresultat ingår i dessa mätningar.

## Fas 43 – Crinkler för hela Win32-projekt

Kör från projektroten på Windows x64 med JDK 25, NASM 3.02, Python 3.15 och Git.
Använd Crinkler 3.0b för Win64 från [Crinklers utgåvor](https://github.com/runestubbe/Crinkler/releases)
och [Shader Minifier 1.6.1](https://github.com/laurentlb/Shader_Minifier/releases/tag/1.6.1).
[Mätskriptet](scripts/benchmark43.py) kontrollerar båda verktygens SHA-256.
MSVC 14.52.37025 (Hostx64/x86) och Windows SDK 10.0.26100.0 krävs.
Ange vid behov `AGM_MSVC` till katalogen som innehåller `bin/Hostx64/x86`
och `AGM_SDK` till roten för Windows Kits 10.

```powershell
$env:AGM_CORPUS = Join-Path $PWD '.local/corpus38'
$env:AGM_DEMOS = Join-Path $PWD '.local/demos'
$env:AGM_CRINKLER = 'C:\tools\crinkler30b\Win64\Crinkler.exe'
$env:AGM_PROJECT_OBJECTS = '1'
python -I scripts/prepare-corpus.py
if ($LASTEXITCODE) { throw 'Kontrollera källrevisionerna' }
./gradlew.bat optionalTest --tests '*AsmCorpusTest.projectObjects'
if ($LASTEXITCODE) { throw 'Objektjämförelsen misslyckades' }
Copy-Item 'C:\tools\shader_minifier.exe' build/shader_minifier.exe
python -I scripts/benchmark43.py --profile instant
python -I scripts/benchmark43.py --profile slow
```

Byt verktygssökvägarna till de lokala installationerna. Kör om förberedelsen
och objekttestet om någon källa eller ett verktyg ändras. Revisionslåsen finns
i [demos.txt](scripts/demos.txt) och [corpus38.txt](scripts/corpus38.txt).

* SDNA använder `main.asm` och `4klang.asm` med projektets `4klang.inc`.
  Länkningen använder ingången `main` och exporterar båda GPU-symbolerna.
* Fluxerator använder `main.cpp`, `4klang.asm`, `minirocket.asm` och `bitmap.cpp`
  i den ordningen. Förberedelsen genererar `minirocket.inc` från `syncs.rocket`.
  Skriptet använder samma spårnummer för `minirocket.h` och `shader_sync.frag`
  med 14 instrument och 1920 × 1080. Shader Minifier skapar `shader.inl`.
  MSVC kompilerar båda C++-objekten en gång per profil utan SYNC, CAPTURE
  eller WINDOW. Alla varianter återanvänder dem. Ingången är `entrypoint`.
* Båda använder NASM `-f win32` och Crinkler `/SUBSYSTEM:WINDOWS`.
  INSTANT använder 100 hashförsök och 2 000 ordningsförsök. SLOW använder
  300 respektive 9 000. Skriptet anger bibliotek, objektordning och övriga
  flaggor per projekt. Jämför bara varianter inom samma projekt och profil.

Originalet assembleras direkt från källan. `AsmCompressedSize.rank` söker
med båda målen och högst 24 kandidater per modul. Referensen återgenereras
via AST och jämförs med originalets COFF-sektioner, symboler och relokeringar.
Upp till åtta alternativ inklusive referensen per modul går till länkning.
Varje prov ändrar högst en modul. SIZE jämför initialiserade byte och
COMPRESSED_SIZE kräver att den största mätningen slår den minsta för det
tidigare valet. Ingen av de fyra modulerna fick en verifierad omskrivning.

`build/project-objects.txt` anger katalogen under `build` med `objects.tsv`.
Varje körning skriver en ny `links-*`-katalog med `commands.log`, EXE-filer
och `results.tsv`. Där finns summan av de faktiska OBJ-filernas storlekar
inklusive COFF-metadata, tre EXE-storlekar, skillnaden mot originalet,
verifieringsstatus och SHA-256. Testet kontrollerar Win32-formatet utan att
köra demoprogrammen. Resultaten gäller dessa reproducerade byggen och
redovisas i [README.md](README.md#crinkler-på-hela-win32-projekt).

## Fas 45 – Globala ingångar och externa kontrakt

`AsmVerification.globalEntries(program)` listar globala etiketter och funktioner
i exekverbara sektioner. `check` jämför den fysiska starten och varje sådan
ingång med samma symbol på båda sidor. Gränserna gäller per ingång och ett
syntetiskt hopp till en namngiven ingång kostar ett steg. Z3 måste utesluta
avvikelser vid samtliga ingångar för `PROVED`. Vid `COUNTEREXAMPLE` har
emulatorn återspelat avvikelsen från ingången i rapporten.

Använd `AsmVerification.check(original, candidate, limits, contracts)` för att
ange ett `AsmLinkContracts` i Java. Här betecknar `one` och `two` två
datasymboler och `helper` en extern funktion med den fullständiga synliga
effekten `effect` av typen `AsmSequence`.

```java
final var fixed = new AsmLinkContracts(Map.of(one, 100L, two, 103L), Map.of(helper, effect));
final var symbolic = new AsmLinkContracts(Map.of(), Map.of(helper, effect),
        Map.of(one, AsmRegister.ESI, two, AsmRegister.EDI));
```

I det första fallet överlappar ett dubbelord vid `one` en byte vid `two`.
Beviset gäller just de angivna adresserna. I det andra fallet representerar
två oanvända ingångsregister oberoende 32-bitarsadresser. Z3 prövar även
identiska och delvis överlappande placeringar i samma byteadresserade minne.
Om koden eller anropskontraktet använder dessa register eller delregister
avstår verifieraren. Vid motexempel finns adresserna i startregistren.

Win32-modellen löser absoluta DIR32-referenser med addend modulo 2³² för
minnesoperander och adressladdningar med MOV. En symbolisk bas måste få plats
i adressuttrycket. Modellen kräver en exekverbar sektion. Övriga sektioner
måste delas oförändrade mellan träden och sakna inbäddade relokeringar.
Direkta externa CALL utan addend får en atomär sammanfattning av alla
observerbara effekter inklusive eventuella stack- och minnesändringar.
Anroparen ansvarar för att kontraktet motsvarar den externa funktionen.
Saknade kontrakt, indirekta anrop och kod utanför heltalsmodellen ger
`INCONCLUSIVE`. CLI använder inga antagna adresser eller anropskontrakt.

### Verifieringsresultat för demokoden

Med `AGM_DEMOS` och `AGM_CORPUS` enligt fas 43 körs kontrollerna med
`./gradlew.bat optionalTest --tests "*AsmCorpusTest.demos" --tests "*AsmCorpusTest.corpus"`.
Se `strictReason` i `build/demos.tsv` och `build/corpus38.tsv`. Gränsen var
1 024 steg och 128 vägar per ingång. Inga externa kontrakt angavs.

| Modul | Globala kodingångar | Första hinder före Z3 |
|---|---|---|
| SDNA main.asm | `_main` | Saknar kontrakt för `_SetProcessDPIAware@0` |
| SDNA 4klang.asm | `_4klang_render@4` | Saknar adress för `channel_gain` |
| Fluxerator 4klang.asm | 15 enligt listan nedan | Flera exekverbara sektioner |
| Fluxerator minirocket.asm | `_minirocket_sync@8` | Saknar adress för `row_data` |

Fluxerators 4klang exponerar `_FloatRandomNumber@0`, `_Power@0` och
`__4klang_render@4` samt tolv ingångar med mönstret `_go4k<NAMN>_func@0`
för ENV, VCO, VCF, DST, DLL, FOP, FST, FLD, FSTG, PAN, OUT och ACC.
Samtliga fyra moduler stannade före symbolisk exekvering. Av 18 identifierade
ingångar fick alltså 0 bevis och 0 motexempel. Fler hinder kan återstå.
Crinklers kandidatsökning använder fortfarande sina separata layoutkrav från fas 43.

## Fas 46 – Fördjupad Crinkler-optimering

`AsmCompressedSize.Options` har ett valfritt sjunde argument av typen
`AsmCompressedSize.Rules`. Standardvärdet `ALL` tar med både tidigare och nya
pass i sökningen för `COMPRESSED_SIZE`. Övriga val isolerar en regel eller
en kombination. Hela kandidaten måste klara modulverifieringen.

| Val | Omfattning |
|---|---|
| `LIFETIME` | Byter ett temporärt register från MOV till sista läsningen i ett basblock. Båda registrens värden måste vara döda efteråt. Delregister och implicita effekter räknas med. |
| `SCHEDULE` | Grupperar liknande instruktioner genom att byta plats på oberoende grannar. Minnesåtkomst, möjliga fel, kontrollflöde, justering och register- eller flaggkonflikter stoppar byten. |
| `CODE` | Sorterar avslutade lokala block eller funktioner efter instruktionsantal. Första enheten ligger kvar. Publika ingångar i resten av gruppen och genomfall blockerar sorteringen. |
| `DATA` | Sorterar hela objekt i den första lämpliga datasektionen efter stigande byteantal. |
| `SECTIONS` | Byter plats på den sektionen och dess granne om båda är flyttbara med samma attribut och justering. |
| `COMBINED` | Prövar de fem stegen tillsammans i en kandidat. |

Datapassen kräver uttryckligt tillstånd via `movable` för varje symbol.
Anroparen garanterar oberoende symbolisk åtkomst även från andra moduler.
Varje sektion ska innehålla minst två par av etikett och data utan inbäddade
relokeringar. Objektstorlekarna måste vara multiplar av sektionens explicita
justering. Verifieraren återställer endast de exakta kända permutationerna
före kodjämförelsen. Externa referenser länkas om med respektive symbol.

Förbered miljön och källorna enligt fas 43. Kör sedan från projektroten.

```powershell
./gradlew.bat optionalTest --tests "*AsmCorpusTest.projectObjects" --tests "*AsmLinkedSizeTest.compareCompressionRules"
if ($LASTEXITCODE) { throw 'Kontrollera objekttest och Win32-test' }
python -I scripts/benchmark43.py --profile instant --rules
```

`trials.tsv` redovisar varje provlänkad variant och dess kontrollsummor.
`results.tsv` redovisar det valda resultatet. För kompressionsmålet måste
kandidatens största uppmätta fil vara mindre än den minsta referensen.
Vid oavgjord verifiering länkas endast den återgenererade referensen.
Projektmätningen omfattar original, SIZE, COMPRESSED_SIZE, fem separata
regler och kombinationen, alla tre gånger. Inga demoprogram startas.
Det separata Win32-testet kör både vanlig och packad kod med en startmodul
som läser fyra exporterade datasymboler. Gradles testlogg visar varje utfall.

## Fas 47 – Automatisk kombinationssökning

`AsmAnnealing.search` är ett valbart Java-API för betrodda COFF-program.
Det bygger och **kör** både vanlig och packad kod. Använd fas 43:s separata
byggskript för externa demoprojekt. Följande exempel förutsätter ett validerat
Win32-program, länkverktyg, en utdatakatalog och en känd returkod.

```java
final var budget = new AsmAnnealing.Budget(47L, 48, 21, Duration.ofMinutes(2));
final var result = AsmAnnealing.search(program, AsmNasmFormat.WIN32, movable,
        AsmAnnealing.Strategy.ANNEAL, budget, tools, output, expectedExit, () -> false);
System.out.println(result.summary());
```

`movable` har samma kontrakt som i fas 46. Använd `Set.of()` när inga objekt
får flyttas. Ange mål, format, symboler, verktyg och indata på nytt vid en
omkörning. Håll startobjekt, bibliotek och verktyg oförändrade under sökningen.

* `SWEEP` prövar de fem reglerna från fas 46 var för sig och sedan tillsammans.
  `ANNEAL` växlar en slumpmässigt vald regel i taget. Varje kombination byggs
  från originalet i samma ordning. Fem regler ger högst 32 kombinationer.
* Kostnaden är största uppmätta EXE-storlek. Lika eller lägre kostnad accepteras
  som nästa sökposition. En ökning med d byte accepteras med sannolikheten
  `exp(-d/T)`. Temperaturen sjunker geometriskt från 2 till 0,05 över
  kandidatbudgeten. En större fil kan aldrig bli slutvalet. Den nya kandidatens
  största mätning måste understiga den tidigare vinnarens minsta mätning.
* Varje förslag förbrukar kandidatbudget även vid avslag eller cacheträff.
  Identisk genererad NASM-källa återanvänder mätningen inom en sökning.
  Länkbudgeten räknar startade byggomgångar inklusive originalet. Varje omgång
  omfattar NASM, vanlig länkning, Crinkler och kontroll av båda returkoderna.
  Sökningen påbörjar bara serier som ryms i den återstående länkbudgeten.
* Tidsgräns och avbrottssignal kontrolleras mellan förslag och före varje
  byggomgång. Pågående verifiering eller bygge kan därför överskrida tiden.
  Verktygens separata tidsgränser gäller under bygget. Vid avbrott behålls
  bästa fullständigt mätta kandidat. Om referensen saknas eller underkänns
  returneras originalträdet med tomt `best()`.

Varje anrop skapar en egen katalog i `result.directory()`. `search.log`
innehåller frö, budget, verktyg, regelval, verifieringsbesked, cacheträffar,
mätkataloger och slutval. `best.asm` innehåller den valda källan när referensen
godkänts. Varje bygge sparar `code.asm`, objektfilen och verktygsloggarna.
Samma frö återskapar sökvägen vid samma mätvärden och budget, förutsatt
att tidsgränsen eller en avbrottssignal inte avslutar sökningen tidigare.

För jämförelsen i README.md används samma Win32-test och startobjekt som
i fas 46. Ange `AGM_CRINKLER` enligt fas 35 och kör följande kommando.

```powershell
./gradlew.bat optionalTest --tests "*AsmLinkedSizeTest.annealingBenchmark" --info
```

Raderna med `Phase47` visar söktid i nanosekunder inklusive verifiering,
byggen och körningar. JUnit använder temporära kataloger som tas bort efter testet.

## Fas 48 – NASM-kompatibilitet

[De 61 tidigare blockerade filerna](scripts/baseline48.tsv) hade 36 första fel i positionsberoende
`TIMES`, 23 i instruktionsformer och två i NASM:s kontroll av förskjutningar.
Ingen stoppades först av expansion, objektjämförelse eller symbolisk verifiering.
Verifieringen sker efter provassembleringen och kan vara oavgjord även när alla byte stämmer.

| Steg | Ursprungliga 33 | Övriga 61 | Alla 94 |
|---|---:|---:|---:|
| NASM med ordinarie varningar | 33 | 61 | 94 |
| NASM med `-Werror -Wno-error=label-orphan` på original | 15 | 59 | 74 |
| Byteidentisk källtext | 33 | 61 | 94 |
| Expansion och matchande objekt | 33 | 61 | 94 |
| Parsning och validering | 33 | 61 | 94 |
| Matchande objekt från assemblerträdet | 33 | 61 | 94 |
| Strikt AGM på original | 33 | 59 | 92 |
| Strikt AGM inklusive två kontrollerade BIN-kopior | 33 | 61 | 94 |
| Lokalt mätta objekt | 33 | 59 | 92 |
| Bevisade helprogram | 0 | 0 | 0 |

AGM tillåter sedan tidigare NASM:s varning för implicit `DEFAULT ABS` i 18 original.
För Tubiform ger de två originalen fortfarande `number-overflow`. Testet låter NASM
beräkna symbolvärden i en temporär BIN-fil med en tabell sist. Det kontrollerar
hela prefixet, ersätter tvingade symboliska förskjutningar med deras signerade
lågbyte i en separat kopia och kräver byteidentisk BIN även med varningar som fel.
Kopiorna används bara för strikt mätning. Originalens diagnostik står i `warningsAsErrors`.
Ingen referensfil exekveras. För COFF jämförs sektioner, symboler och relokeringar
med samma normalisering som tidigare.

`AsmTimesNode` bevarar positionsberoende byteutfyllnad tills NASM känner layouten.
Parsern hanterar även förkortade AVX-operander, tvingad förskjutningsbredd och
summor där NASM:s val av bas och index påverkar kodningen. De nya formerna skyddas
mot omskrivning när exekveringsmodellen saknar stöd. Alla 94 helprogram gav
`INCONCLUSIVE`. Storleken i strikt läge var 363 060 byte både före och efter.

Kör från projektroten med NASM i PATH.

```powershell
$env:AGM_CORPUS = Join-Path $PWD '.local/corpus38'
python -I scripts/prepare-corpus.py
./gradlew.bat optionalTest --tests "*AsmCorpusTest.corpus"
python -I scripts/benchmark-summary.py
```

`build/corpus38.tsv` innehåller resultat per fil. `build/benchmark48.md` visar
täckning per steg och `build/benchmark40.md` följer samma 33 filer som i fas 39.

## Fas 49 – batchoptimering

`AsmProjectOptimizer.preview(manifest)` och `AsmProjectOptimizer.save(manifest, destination)`
läser en UTF-8-fil med ett direktiv per rad. Blanka rader och rader som börjar med
`#` ignoreras. [Det körbara exemplet](examples/project/demo.agm) använder två moduler.
Ett projekt med en extern biblioteksfunktion och gemensamma definitioner kan se ut så här.

```text
format win64
features sse2,avx2
goal size
cpu skylake
include inc
define ENABLE=1
import ExitProcess
module src/main.asm
module src/helper.asm
```

* `module` anger länkordningen. Alla moduler använder samma format, instruktionsuppsättning,
  definitioner och sökvägar. `win32` väljer 32 bitar och `win64` väljer 64 bitar.
  Standard är Win32, inga valfria tillägg, `size` och `skylake`. Även `speed`,
  `balanced` och processorn `zen5` stöds.
* `include` lägger till en sökkatalog efter modulens egen katalog. `define NAME`
  motsvarar `define NAME=1`. Sökvägar är relativa till projektfilens katalog.
  Använd relativa inkluderingsnamn och håll beroenden inom projektet. En modul får
  inte samtidigt vara inkluderingsfil. Bara aktiva beroenden följer med vid sparning.
* Varje `extern` ska matcha exakt en `global` i projektet eller en uttrycklig
  `import`. Symbolnamnen är skiftlägeskänsliga. En import anger att anroparen
  tillhandahåller symbolen vid länkning. AGM kontrollerar inga externa bibliotek.
  Lokala namn får återkomma. AGM kontrollerar att varje moduls globala och externa
  symboler har samma namn och bindningar efter omskrivning.
* Den valfria raden `strict` kräver bevis för ändrade filer. `relocatable-code`
  aktiverar det lokala SIZE-kontraktet med symboliska ingångar och utan inspektion
  av kodbyte. Utan dessa direktiv används filoptimerarens vanliga verifieringsregler.
  Källstruktur bevaras. En delad konfiguration kan göra att AGM avstår från ändringar.

CLI:t använder `--project FIL --preview` eller `--project FIL -o NY_KATALOG`.
Båda lägena arbetar i en temporär katalog och provassemblerar varje modul med NASM.
Rapportens `modules` står i länkordning. `providers` visar vilken modul som definierar
varje global symbol. Totalen summerar kod och initialiserade data före länkning.
Optimeringen sker modulvis. Projektläget länkar eller kör inga program.

Vid sparning måste föräldrakatalogen finnas och målkatalogen vara ny. AGM kontrollerar
att originalen är oförändrade innan den temporära katalogen flyttas till målet.
Vid fel städas arbetskopian bort. Testerna täcker bland annat en sen nekad omskrivning,
ett befintligt resultat och omkörning från den sparade projektfilen.

## Fas 50 – verifiering av AGM 1.0.0

Kör i en ny arbetskopia på Windows x64 med JDK 25 och NASM 3.02.
För hela integrationstestet krävs även testfilerna för 4klang, verktygen och miljövariablerna
i fas 43 samt `AGM_PROJECT_OBJECTS=1`. Placera testkällorna utanför `build` eftersom
`clean` tar bort den katalogen. Kopiera in Shader Minifier först efter `clean`.

```powershell
./gradlew.bat clean test nativeTest optionalTest benchmark distZip installDist --no-build-cache --continue
if ($LASTEXITCODE) { throw 'Bygget eller testerna misslyckades' }
./scripts/test-summary.ps1 -Suites test,nativeTest,optionalTest
./scripts/test-distribution.ps1
./scripts/measure-nasm.ps1
python -I scripts/benchmark-summary.py
./scripts/measure-projects.ps1 -Installation build/install/agm
Copy-Item 'C:\tools\shader_minifier.exe' build/shader_minifier.exe
python -I scripts/benchmark43.py --profile instant
python -I scripts/benchmark43.py --profile slow
```

### Installation och API

Distributionstestet jämför innehållslistan och licenstexterna, kör båda CLI-exemplen och
kompilerar `scripts/ProjectSmoke.java` från källarkivet mot enbart ZIP-filens bibliotek.
Det öppnar det sparade projektet igen, kontrollerar att `helper` tillhör rätt modul
och kräver att ytterligare en körning ger 12 → 12 byte.
Ett motsvarande anrop i en Java 25-applikation med `lib/*` på klassökvägen är

```java
import java.nio.file.Path;
import org.dru.agm.asm.source.AsmProjectOptimizer;

class Preview {
    public static void main(final String[] args) throws Exception {
        final var report = AsmProjectOptimizer.preview(Path.of("examples/project/demo.agm"));
        System.out.println(report.summary());
    }
}
```

### Resultat och begränsningar

I den isolerade byggkatalogen kördes 261 enhetstester, 48 NASM- och native-tester
och 16 valfria integrationstester. Alla 325 godkändes. Inga hoppades över.
Bygget använde lokalt installerade verktyg och den befintliga Gradle-cachen för
beroenden. Testet avser Windows x64. Ingen annan värdplattform har verifierats här.

För 1 024 instruktioner tog inläsning 15,109 ms, analys 11,025 ms, optimering
61,524 ms och symbolisk kontroll 50,934 ms. Optimeringen allokerade
72 912 128 byte på Java-tråden mot 68 603 392 i fas 36. Tiden för det steget
var tidigare 45,509 ms. Detta är två enskilda mätserier med fem prov per steg.
Det går inte att tillskriva tidsskillnaden en viss kodändring utifrån dem.

Projektmätningen använder båda ASM-modulerna i varje projekt, samma definitioner
och mål som i referenstesterna samt strikt förhandsgranskning. För SDNA hämtar
skriptet externa biblioteksnamn ur den låsta källan. AGM löser `_4klang_render@4`
mellan modulerna. Varje prov startar en ny JVM med `-Xmx1g`. Första körningen
utesluts. Rapporten visar separata medianer av fem tider och fem högsta observerade
värden för resident minne i JVM-processen (`PeakWorkingSet64`, avläsning var 10 ms).
Tiden inkluderar JVM-start och NASM. Minnet omfattar även nativt minne i JVM-processen
men inga underprocesser. Sista minnestoppen kan missas. Rådata sparas i
`build/measure-<id>/*.csv`. Se [README](README.md#projektmätningar-i-agm-100).

## Verifiering

Kör `./gradlew.bat test nativeTest` med NASM i PATH eller ange `NASM_EXE`. Testet `AsmFormTest` skickar ett exempel per form och tillåtet processorläge genom hela generatorn och assemblerar med `-f bin -Werror`. `AsmNasmWriterTest` granskar binärdata och COFF-objekt. Referenstesterna för x87 och SIMD kör genererad maskinkod på Windows x64. `AsmInstructionTest` kontrollerar bland annat ogiltiga kombinationer, registereffekter och flaggor.
