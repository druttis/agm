# AGM

AGM läser, analyserar, optimerar och genererar x86-assembler för 16, 32 och 64 bitar. Java-API:t arbetar med ett gemensamt assemblerträd. Kommandoradsverktyget läser NASM-filer och kan bevara kommentarer, makron och villkor. NASM assemblerar resultatet.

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
