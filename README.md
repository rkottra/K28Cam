# K28Cam

Eszközprofilokra épülő kliens wifis kamerákhoz. Az első támogatott eszköz az 5K Pocket Cam (K28), de az eszközfüggő adatok profilban vannak, nem a kódban.

**Állapot:** 0.8.0, korai próbaváltozat. Van egy androidos app és egy parancssoros változat. A parancssoros **csak olvas**. Az app ezen felül módot vált, fotóz, felvételt indít, és módosítja a kamera beállításait. Formázni, törölni, gyári állapotot visszaállítani vagy wifit átnevezni egyik sem tud. A tesztek egy utánzott kamerával futnak. Az Android-app egy valódi K28-cal is működik: megtalálja a kamera wifijét, csatlakozik, mutatja a bélyegképeket és a nagy képet. A videókat is lejátssza. A távkioldó és az élőkép is működik vele. A beállítások módosítását eddig csak utánzott kamerával próbáltuk.

iPhone-változat nem készül.

## Android-app

Android 10 vagy újabb kell hozzá. Csatlakozik a kamerához, megmutatja a felvételeket, letöltés nélkül lejátssza a videókat, letölti a fájlokat a telefon `DCIM/K28Cam` mappájába, és távkioldóként is használható. Közben a mobilnet és a többi kapcsolat bekapcsolva maradhat. Magyarul és angolul tud.

A telepíthető APK minden módosításnál elkészül:

1. Nyisd meg az [Actions](https://github.com/rkottra/K28Cam/actions/workflows/android.yml) oldalt bejelentkezve, és azon a legutóbbi sikeres futást.
2. Az oldal alján töltsd le a `K28Cam.apk` fájlt, és telepítsd.

Az állandó kulccsal aláírt változat a régire telepíthető, a beállítások megmaradnak. A kulcs a repó titkos beállításai között van (`K28CAM_KEYSTORE_BASE64` és `K28CAM_KEYSTORE_PASSWORD`). Ha hiányzik, például egy másolt repóban, próbakulcs írja alá az appot, és telepítés előtt a régit törölni kell.

## Parancssoros változat

Python 3.10 vagy újabb kell hozzá, más csomag nem.

1. Töltsd le a repót, és nyiss benne egy terminált. Windowson a `python` helyett a `py` parancs is jó.
2. Kapcsold be a kamera wifijét, és csatlakozz rá a géppel.
3. Futtasd ezeket:

```
python -m k28cam test                 # lépésenként ellenőrzi a kapcsolatot
python -m k28cam list                 # felvételek, a legújabb elöl
python -m k28cam download --latest 1  # a legújabb felvétel a downloads mappába
```

## Ha nem csatlakozik

```
python -m k28cam discover             # megkeresi a kamerát az élő hálózatokon
python -m k28cam test --details       # technikai részletek
python -m k28cam report               # megosztható jelentés, kitakart jelszavakkal
```

Ha egyszerre több hálózat él, a program azt a saját címet használja, amelyik a kamerával egy hálózatban van. Kézzel is megadható: `--bind 192.168.10.100`.

## Más eszköz vagy más beállítás

Egyetlen értéket kapcsolóval is felülírhatsz: `--host`, `--port`, `--timeout`, `--bind`.

Tartós változtatáshoz ments saját profilt, szerkeszd, majd használd:

```
python -m k28cam export sajat.json
python -m k28cam test -p sajat.json
```

A profil mezőit a [docs/profilok.md](docs/profilok.md) írja le.

## Nyelvek

A felület magyarul és angolul beszél. A nyelvet a rendszer beállításából veszi, vagy a `--lang hu` és `--lang en` kapcsolóból. Új nyelvhez elég egy JSON-fájl: [docs/forditas.md](docs/forditas.md).

## Fejlesztés

```
python -m unittest
```

- [Fejlesztési szempontok](docs/szempontok.md)
- [Felépítés](docs/felepites.md)
- [A K28 műszaki dokumentációja](docs/k28-muszaki-dokumentacio.md): mérések, protokoll, beállítások
- [Az Allwinner V316 lapka](docs/v316-kutatas.md): netes kutatás a hardverről, a rokon kamerákról és a protokollokról
- [Változások](CHANGELOG.md)

A repóba nem kerülhet gyári app, visszafejtett kód, gyártói könyvtár, wifijelszó vagy más egyéni jelszó, és aláírókulcs sem. A K28-profilban lévő vezérlési bejelentkezés minden ilyen kamerán azonos gyári érték. A projekt független, nem áll kapcsolatban a kamera vagy a gyári appok készítőivel.
