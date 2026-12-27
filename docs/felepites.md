# Felépítés

| Rész | Feladata |
| --- | --- |
| `profile.py` | profil beolvasása, ellenőrzése, felülírása, mentése |
| `http_client.py` | csak olvasó HTTP, újrapróbálkozás, helyi címhez kötés |
| `network.py` | saját címek, a kamera keresése |
| `adapters/` | kameracsaládonként egy modul, közös felülettel |
| `diagnostics.py` | lépésenkénti teszt és jelentés |
| `i18n.py`, `locales/` | feliratok, nyelvenként egy fájl |
| `cli.py` | parancssori felület |

## Android-app

Az `android` mappában van, Kotlin és Jetpack Compose. A profilokat a `k28cam/profiles` mappából veszi, így közösek a parancssoros változattal.

| Rész | Feladata |
| --- | --- |
| `core/` | profil, HTTP, felismerés, letöltés; Android nélkül is tesztelhető |
| `core/CameraControl.kt` | a távkioldó logikája; csak a benne felsorolt parancsokat ismeri |
| `core/TutkControlLink.kt`, `core/TcpControlLink.kt` | a vezérlőüzenetek két lehetséges útja |
| `CameraNetworks.kt` | a kamera wifijének megtalálása és az app forgalmának odakötése |
| `MediaDatabase.kt` | a fájllista beolvasása |
| `CameraDataSource.kt` | a videó olvasása a kameráról a lejátszónak |
| `Gallery.kt` | mentés a telefon galériájába |
| `MainViewModel.kt` | a képernyők állapota |
| `probe/` | átmeneti Kameratesztek oldal; a csomag, a két `strings_probe.xml` és a rá mutató hivatkozások törlésével eltávolítható |
| `ui/` | a felület |

A GitHub Actions minden pull requestnél lefordítja, majd emulátoron, utánzott kamerával végigpróbálja.

## Új kameracsalád

Ha az eszköz ugyanígy HTTP-n adja a fájlokat, elég egy új profil. Más protokollhoz új modul kell:

1. Készíts osztályt az `adapters` mappában a `CameraAdapter` alapján.
2. Vedd fel az `ADAPTERS` listába.
3. Írj hozzá profilt és tesztet utánzott kiszolgálóval.

## Hibák

Minden hiba `CameraError`, kóddal és technikai adatokkal. A hozzá tartozó szöveg az `error.<kód>`, a javasolt teendő a `hint.<kód>` kulcs alatt van. Teszt ellenőrzi, hogy minden kódhoz legyen szöveg.

## Biztonság

A HTTP-kliens nem küld el olyan kérést, amely a kamera állapotát módosíthatja. A vezérlés később külön modulba kerül, megerősítéssel.
