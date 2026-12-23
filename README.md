# AGM

AGM läser, analyserar, optimerar och genererar x86-assembler för 16, 32 och 64 bitar. Java-API:t arbetar med ett gemensamt assemblerträd. Kommandoradsverktyget läser NASM-filer och kan bevara kommentarer, makron och villkor. NASM assemblerar resultatet.

## Benchmarks

**Från 13 till 8 byte (−38,5 %) i [det medföljande exemplet](examples/optimize.asm).** AGM tar bort en redundant registerflytt och ersätter `mov eax, 0` med `xor eax, eax`. Nästa instruktion skriver över de ändrade flaggorna. Z3 bevisade ekvivalens i AGM:s heltalsmodell (`PROVED`). [Kör exemplet själv](#förhandsgranska-och-spara).

### Hur mycket mindre blir verkliga NASM-projekt?

I testet med 94 externa filer klarade 33 en strikt förhandsgranskning med `--goal size` och bevarad källstruktur. **0 blev mindre, 33 förblev oförändrade och 0 blev större.** Tabellen summerar kod och initialiserade data före länkning för de filer som kunde mätas.

| Projekt | Mätta filer | Före (byte) | Efter (byte) | Sparat |
|---|---:|---:|---:|---:|
| Fluxerator | 2 av 2 | 5 517 | 5 517 | 0 |
| x64-NASM-Practice | 20 av 20 | 5 186 | 5 186 | 0 |
| libjpeg-turbo | 11 av 70 | 23 904 | 23 904 | 0 |
| Tubiform | 0 av 2 | – | – | – |
| **Totalt** | **33 av 94** | **34 607** | **34 607** | **0** |

Helprogramsverifieringen gav `INCONCLUSIVE` för alla 33. Av de övriga 61 stoppades 59 i parsern. Båda Tubiform-filerna återgenererades byteidentiskt men NASM:s förskjutningsvarningar stoppade strikt förhandsgranskning.

I ett separat Win32-test med expanderad **4klang** minskade AGM kod och data från **3 921 till 3 919 byte** genom att ta bort ett hopp. Med läsbara minnesord och villkoret att anroparen får ignorera returflaggorna kunde AGM dessutom smalna av fyra `TEST` och nå **3 911 byte (−10 byte, −0,26 %)**. Bevisen gäller de lokala ändringarna. Verifieringen av hela modulen är oavgjord.

### Mindre maskinkod kan ge en större packad fil

Tre små Win32-program länkades med Crinkler 3.0b före och efter optimering. `SIZE` väljer efter kodstorlek. `COMPRESSED_SIZE` jämför de packade filerna och kan behålla originalet. Alla varianter gav förväntat returvärde.

| Test | Kod före → SIZE | Packad originalfil | Packad med SIZE | Packad med COMPRESSED_SIZE |
|---|---:|---:|---:|---:|
| Två avslutningar | 26 → 17 B | 468 B | 470 B (+2) | 468 B (±0) |
| Registerflytt | 7 → 5 B | 468 B | 465 B (−3) | 465 B (−3) |
| Hopp och konstanter | 23 → 21 B | 477 B | 475 B (−2) | 475 B (−2) |

Mätningarna gjordes på Windows x64 med JDK 25 och NASM 3.02. Se [filurval och låsta revisioner](scripts/corpus38.txt) samt [körinstruktioner och mätvillkor](INSTRUCTIONS.md) för att upprepa testerna.

## Installation på Windows x64

Installera JDK 25 och NASM 3.02. Ange `JAVA_HOME` eller ha `java` i PATH. Lägg `nasm.exe` i PATH eller ange hela sökvägen i `NASM_EXE`. ZIP-filen innehåller startskript, Java-beroenden inklusive Z3, exempel och dokumentation.

Bygg från projektroten och packa upp i en ny katalog med PowerShell.

```powershell
./gradlew.bat distZip
Expand-Archive ./build/distributions/agm-1.0.0-rc.1.zip -DestinationPath ./install
Set-Location ./install/agm-1.0.0-rc.1
```

Med en färdig ZIP-fil räcker det att packa upp den och gå till katalogen som innehåller `bin` och `lib`.

## Förhandsgranska och spara

Kör följande från den uppackade katalogen.

```powershell
./bin/agm.bat examples/optimize.asm -I examples/include -D FAST=1 --output-mode expanded --goal size --strict --preview
./bin/agm.bat examples/optimize.asm -I examples/include -D FAST=1 --output-mode expanded --goal size --strict -o result.asm
nasm -f win32 result.asm -o result.obj
```

`--preview` visar diff, storlek, uppskattade cykler och verifieringsresultat. `expanded` skriver fristående kod för valda definitioner. Standardläget `preserve` bevarar källstrukturen. Utan `-o` skapas normalt en separat fil med ändelsen `.optimized.asm`. Endast `--in-place` ersätter originalet.

## Verifiering

- `PROVED` betyder att ekvivalensen har bevisats inom angiven modell och dess antaganden.
- `COUNTEREXAMPLE` blockerar sparning.
- `INCONCLUSIVE` innebär att ett bevis saknas. Standardläget kan spara resultatet. `--strict` kräver bevis för ändrade byte.

AGM stöder ett urval av NASM-syntax och x86-instruktioner. Verifieringsmodellerna täcker en delmängd. Läs [INSTRUCTIONS.md](INSTRUCTIONS.md) om instruktioner, verifieringsgränser, Java-API, CLI och mätningar.

Med `AsmCompressedSize.search` och `AsmOptimizationGoal.COMPRESSED_SIZE` kan Java-API:t rangordna kodvarianter och provkomprimera de mest lovande med exempelvis Crinkler. Använd bara betrodda program. Sökningen kör både den vanliga och den komprimerade filen. Se fas 35–37 i [INSTRUCTIONS.md](INSTRUCTIONS.md) för verktyg, budgetar och jämförelser.

## Utveckling och versioner

Kör `./gradlew.bat test nativeTest` i projektroten. Referenstesterna på Windows x64 behöver Visual C++ Build Tools med x64-länkare och Windows SDK. Kör `./gradlew.bat optionalTest` separat för lokala 4klang-filer och Crinkler. Se [utvecklingsplanen på GitHub](https://github.com/druttis/agm/blob/HEAD/AGENTS.md).

Versionen i `build.gradle.kts` följer semantisk versionering. Höj huvudversionen för inkompatibla ändringar i publikt API eller CLI, mellanversionen för bakåtkompatibla funktioner och sista numret för rättningar. `-rc.N` anger en utgivningskandidat. Vid utgivning används Git-taggen `v<version>` och arkivet `agm-<version>.zip`.
