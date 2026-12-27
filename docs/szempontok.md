# Fejlesztési szempontok

1. **Több eszköz.** Az eszközfüggő értékek profilban vannak. Csatlakozás előtt minden megnézhető, módosítható és tesztelhető.
2. **Más élő kapcsolatok.** Mobilnet, másik wifi, VPN, Bluetooth, GPS és NFC mellett is működjön. A felhasználónak ne kelljen semmit kikapcsolnia, csak a kamera forgalma menjen a kamera wifijére.
3. **Automatikus rugalmasság.** Keresse meg a kamerát, próbálkozzon újra, és egy nem létfontosságú hiba ne állítsa meg.
4. **Részletes hibaüzenetek.** Mondja meg, melyik lépés akadt el, miért, és mi a teendő.
5. **Nyelvek.** Magyar és angol felület, szabadon bővíthető. Hiányzó fordítás nem akadályozhatja a működést.
6. **Egyszerű, saját felület.** Nem kell a gyári apphoz hasonlítania.
7. **Csak Android.** iPhone-változat nem készül.
8. **Verziókezelés.** Szemantikus verziószám, változásnapló, pull requestek, automatikus tesztek.

## Sorrend

- [x] Parancssoros próba: kapcsolatteszt, lista, letöltés
- [x] A fájllista beolvasása valódi K28-ról
- [x] A letöltési út ellenőrzése valódi K28-on
- [x] Az Android-app kipróbálása valódi K28-cal: wifi megkeresése, csatlakozás, bélyegképek, nagy kép
- [x] Videó lejátszásának kipróbálása valódi K28-cal
- [x] Állandó aláírókulcs, hogy az új változat a régire telepíthető legyen
- [x] Android, első változat: csatlakozás, galéria, letöltés
- [x] Android, második változat: távkioldó, módváltás
- [ ] A távkioldó kipróbálása valódi K28-cal
- [ ] A kamera beállításai az appból
- [ ] Android, harmadik változat: élőkép
