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
- `AsmMemory` beskriver symbol, bas, index, skala och förskjutning. Operandstorleken avser värdet i minnet. Adressstorleken kan anges separat och härleds annars från registren eller processorläget.

Tabellen täcker ett urval av heltal, kontrollflöde, x87, MMX, SSE och SSE2. Den använder explicita operandformer och täcker inte alla NASM-förkortningar, instruktionsprefix eller CPU-generationer. Segmentöverskridningar, fjärranrop och kontrollregister ingår inte. Symbolbindning, sektioner och slutlig layout kontrolleras separat från enskilda instruktioner.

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

## Verifiering

Kör `./gradlew.bat test nativeTest` med NASM i PATH eller ange `NASM_EXE`. Testet `AsmFormTest` skickar ett exempel per form och tillåtet processorläge genom hela generatorn och assemblerar med `-f bin -Werror`. `AsmNasmWriterTest` granskar binärdata och COFF-objekt. Ingen genererad maskinkod körs. `AsmInstructionTest` kontrollerar bland annat ogiltiga kombinationer, registereffekter och flaggor.
