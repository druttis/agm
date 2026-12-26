# Versionshistorik

## 1.0.1 – 2026-12-26

* Etikettskillnader i datadirektiv bevaras tills NASM beräknar de slutliga avstånden inom sektionen.
* `FNSAVE` och `FRSTOR` stöds i 32- och 64-bitarsläge med en 108 byte stor tillståndsbild för x87.
* `%rotate` roterar parametrarna i det aktuella makroanropet och stöder även negativa steg.

Ändringarna åtgärdar [ärende #1](https://github.com/druttis/agm/issues/1) i [PR #2](https://github.com/druttis/agm/pull/2).

## 1.0.0 – 2026-12-24

* AGM distribueras under [MIT-licensen](LICENSE). README förtydligar villkoren för optimerad kod.

* Projektfiler för Win32 och Win64 med symbolkontroll, förhandsgranskning och sparning till ny katalog.
* Utökad NASM-kompatibilitet för bland annat AVX2, 3DNow!, positionsberoende utfyllnad och explicita förskjutningar. Alla 94 referenser matchar NASM vid återgenerering.
* Utökade jämförelser av lokala omskrivningar, symbolisk verifiering och packad Win32-kod. Se [mätvillkor](README.md#benchmarks).
* Distributionstest av CLI, projektexempel och Java-API samt licenstexter för medföljande bibliotek.

## 1.0.0-rc.1

Första utgivningskandidaten med Java 25, NASM-inläsning och generering, optimeringspass, verifiering och en versionsmärkt CLI-distribution.
