# K28Cam

Eszközprofilokra épülő kliens wifis kamerákhoz. Az első támogatott eszköz az 5K Pocket Cam (K28), de az eszközfüggő adatok profilban vannak, nem a kódban.

**Állapot:** 0.1.0, korai próbaváltozat. A program egyelőre parancssoros, és **csak olvas**: listáz és letölt, a kamera beállításait és a kártyát nem módosítja. A tesztek egy utánzott kamerával futnak. Egy valódi K28 fájllistáját helyesen beolvassa, a letöltést még nem próbáltuk ki rajta.

A távlati cél egy androidos app magyar és angol felülettel. iPhone-változat nem készül.

## Kipróbálás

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
- [Változások](CHANGELOG.md)

A repóba nem kerülhet gyári app, visszafejtett kód, gyártói könyvtár, jelszó vagy aláírókulcs. A projekt független, nem áll kapcsolatban a kamera vagy a gyári appok készítőivel.
