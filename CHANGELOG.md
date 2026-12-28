# Változások

A formátum a [Keep a Changelog](https://keepachangelog.com/) ajánlását, a verziószám a [szemantikus verziózást](https://semver.org/) követi.

## [Kiadatlan]

### Új

- Android-app, első változat: csatlakozás, galéria, letöltés.
- Videó lejátszása közvetlenül a kameráról, ha van, a kis felbontású előnézetből. Lassított és gyorsított felvételnél az eredeti indul, mert az előnézet más sebességű. A kettő között váltani lehet.
- Távkioldó: a kamera állapota, módváltás, fotózás, felvétel indítása és leállítása. A K28 TUTK-kapcsolaton, a rokon kamerák TCP-n vezérelhetők.
- A kamera beállításai módosíthatók, módonként. Az app visszaolvassa az értéket, és szól, ha a kamera nem vette át.
- Műszaki dokumentáció és a V316 lapkáról szóló kutatás a `docs` mappában.
- Arckövetés kapcsolója a távkioldóban, videó módban.
- Élőkép a távkioldóban, kérésre indítva.
- A kamera beállításai módonként, külön oldalon.
- Rövid, animált nyitóképernyő.
- Kameratesztek: a lencse forgatásának próbája a szabványos TUTK-üzenettel.
- Kameratesztek: átmeneti oldal, amely csak olvasó tesztekkel felderíti a kamera képességeit.
- Állandó aláírókulcs, hogy az új változat a régire telepíthető legyen.
- Bélyegképek helye a K28-profilban.

### Változott

- A fájllista útvonal-oszlopa névvel is megadható. A K28-profil a kameráról kapott szerkezetet követi.

### Javítva

- Élőkép: az app újra elkéri a wifin elveszett képcsomagokat. Eddig egy elveszett csomag akár egy másodpercre elrontotta a képet.
- Élőkép: a kamera órájának egységét felismeri, így a képek tényleg egyenletesen jelennek meg.
- Kamera beállításai: az értékek felirata eggyel el volt csúszva, például 0 helyett 1-es expozíció látszott.
- Élőkép: egyenletesebb mozgás kis, tizedmásodperces késleltetéssel.
- TUTK: az app a kamera üzeneteinek valódi sorszámát igazolja vissza. Eddig a 13. üzenet után a kamera elhallgatott, ezért a felvétel leállítása hibával ért véget.
- TUTK: a bejelentkezés szükség esetén tiszta kapcsolattal ismétlődik, az app kilépéskor elköszön a kamerától, és a parancsok három ismert formája közül magától megkeresi azt, amelyiket a kamera nyugtázza.
- A fotók bélyegképei a K28-on `.jpg` kiterjesztésűek, ezért nem kell többször próbálkozni.
- Kameratesztek: a beállítások neve és felirata helyes, a kapcsolat naplója is látszik.

## [0.1.0] - kiadás előtt

### Új

- Eszközprofilok, beépített K28-profillal, felülírható és menthető értékekkel.
- Csak olvasó HTTP-kliens újrapróbálkozással és választható helyi IP-címmel.
- Kapcsolatteszt lépésenként, érthető hibaüzenetekkel.
- Kamera keresése az élő hálózatokon.
- Felvételek listázása és letöltése.
- Megosztható jelentés, kitakart jelszavakkal és azonosítókkal.
- Magyar és angol felület, JSON-fájllal bővíthető nyelvek.
