# K28 kamera és XDV PRO: műszaki dokumentáció

Frissítve: 2026-12-28, a 0.8.0-s apphoz. A felhasználónak szóló leírás a [README](../README.md).

## Összefoglaló

A K28 kamera saját appal kiváltható. A fájlkezelés sima HTTP, a vezérlés és az élőkép TUTK-kapcsolaton megy.

- **Valódi K28-on működik:** csatlakozás, bélyegképek, nagy kép, videólejátszás, módváltás, fotó, felvétel, élőkép, a beállítások kiolvasása.
- **Csak utánzott kamerával próbált:** a beállítások módosítása és az élőkép elveszett csomagjainak pótlása.
- **Nem megy:** a lencse távoli forgatása. Nem ismert olyan parancs, amelyre a kamera mozdulna.

A forrás a valódi kamera mérése, valamint az XDV PRO 2.0.46 és az XDV 2.0.49 androidos APK-jának vizsgálata jadx és androguard eszközzel. A cél a kompatibilitás, az eredeti kódot nem másoljuk át.

## A kamera

A kamera saját wifi-hálózatot ad, internet nélkül, és a telefon csatlakozik hozzá.

| Adat | Érték | Honnan tudjuk |
| --- | --- | --- |
| Név a házon | 5K Pocket Cam | fotó |
| Wifi neve | `K28 CAM-` és 4 karakter | kijelző |
| Wifi jelszava | a kamera WiFi Info képernyőjén olvasható | kijelző |
| Kamera címe | 192.168.10.1 | Fing |
| Telefon címe | 192.168.10.100-tól, DHCP | telefon |
| Átjáró | nincs (0.0.0.0) | telefon |
| Nyitott port a Fing szerint | 8082 | Fing |
| Platform a nyelvi fájl szerint | V316 TP SDV, gyártó: Sunchip | zh-EN.xml |
| Firmware | v2.0rc3, 2026-06-17 | build_info.lua |
| Rendszer | Linux 4.9, MiniGUI felület | build_info.lua |
| Firmware-kapcsolók | rtsp = false, onvif = false, tutk = true, bluetooth = false | build_info.lua |

A Fing csak a 8082-t jelezte. A 6666-os TCP-port zárva van, a kamera 2026-12-27-én minden kísérletet elutasított.

### A kamera típusa

A K28 az app szerint V316 típusú, ezért a V316-os parancstábla érvényes rá. Az app ezt a `net_config.lua` alapján dönti el, amelyet 2026-12-27-én töltöttünk le a kameráról. A terméktípus K28, a termékcsalád Dv-Tp, és egyik sem a külön kezelt típusok egyike.

| Adat | Érték |
| --- | --- |
| Lapka | Allwinner V316 |
| Terméktípus, termékcsalád | K28, Dv-Tp |
| Szoftververzió | V3.0 |
| Képérzékelő | IMX386 |
| Kijelzővezérlő | ST7789V |
| Gyártó, megrendelő | Sunchip, xdv |
| Wifi nevének eleje | `K28 CAM-`, utána 4 karakteres azonosító |

A fájl általános gyári sablon is lehet: a dátuma 2019-es, és tesztadatok is vannak benne. Az érzékelő és a kijelző típusát ezért csak valószínűnek vegyük.

## A mostani program

Az XDV PRO natív androidos app: Java-kód, hagyományos XML-felület és hat zárt C/C++ könyvtár. A gyártói rész (`com.weapons18.api`) végzi a kamera kezelését, a képernyők (`com.xdvpro.view`) csak ezt hívják.

| Réteg | Technológia | Feladata |
| --- | --- | --- |
| Képernyők | Java, Activity, XML, AndroidX (AppCompat 1.6.1, Core 1.9.0) | csatlakozás, élőkép, fájlok, beállítások, letöltés |
| Videólejátszás | ExoPlayer 2.11.4 | letöltött és távoli videók |
| Bélyegképek | Universal Image Loader (nostra13) | képek betöltése, gyorsítótár |
| QR-olvasó | ZXing | wifi csatlakozás QR-kóddal |
| Engedélykérés | EasyPermissions | futásidejű engedélyek |
| Fájlletöltés | HttpURLConnection, egy szálon | konfiguráció, adatbázis, média |
| Vezérlés | `libaw_net_client.so` | keresés, bejelentkezés, parancsok, videócsomagok |
| Élőkép | `libipcamera.so`: FFmpeg 3.4.12 és OpenGL ES 2 | H.264 és H.265 dekódolás, kirajzolás |
| Távoli elérés | TUTK: `libIOTCAPIs`, `libAVAPIs`, `libNebulaAPIs`, `libTUTKGlobalAPIs` | P2P-kapcsolat más kameráknál |

### Technológiai követelmények

| Terület | Követelmény |
| --- | --- |
| Android | legalább 4.4 (API 19), célverzió: API 36 |
| Processzor | arm64-v8a vagy armeabi-v7a, x86 nincs |
| Csomagnév | `com.xforce.v5.xdvpro` |
| Hálózat | titkosítatlan HTTP engedélyezve minden címre |
| Engedélyek | internet, wifi és hálózat állapota és módosítása, kamera, telefonállapot, tárhely |
| Tájolás | álló képernyő |

A natív könyvtár ellenőrzi a csomagnevet, és csak három nevet fogad el. Ezért a zárt könyvtárakat egy saját, más nevű app nem tudja egyszerűen átvenni, saját kliens kell.

### Beállítások, amelyekkel működik

1. A telefon a K28 wifin van, DHCP-vel. Statikus IP nem kell.
2. A mobilnet és a VPN ki van kapcsolva.
3. A kamera a WiFi Info képernyőn áll. Az M gomb kikapcsolja a wifit.
4. Egyszerre egy telefon csatlakozik.
5. Az app nyelve angol, vagy a javított APK fut magyar telefonon.

A QR-kódos csatlakozás helyadat-engedélyt vár, de az app ezt nem deklarálja. Emiatt ez az út várhatóan nem működik.

## XDV és XDV PRO összevetése

A K28-hoz az XDV PRO való. A sima XDV 2.0.49 a kódja szerint nem tud csatlakozni hozzá, mert csak a 192.168.100.1 címen keres kamerát, a K28 pedig a 192.168.10.1 címen van. Ezt kamerával nem próbáltuk ki.

| Szempont | XDV PRO 2.0.46 | XDV 2.0.49 |
| --- | --- | --- |
| Csomagnév | `com.xforce.v5.xdvpro` | `com.aidewin.x1.view` |
| Keresett kamera | V316-os család, 192.168.10.1:8082 | V3-as család, 192.168.100.1:80 |
| Első kért fájlok | `build_info.lua`, majd `net_config.lua` | `build.prop`, `menu.cfg` |
| Csatlakozási időkorlát | 20 mp | 15 mp |
| Legkisebb Android | 4.4 (API 19) | 6.0 (API 23) |
| Videólejátszó | ExoPlayer 2.11.4 | AndroidX Media3 1.10.0 |
| Wifi átnevezése az appból | nincs hozzá felület | van |
| Aláírás | azonos kulcs | azonos kulcs |

### Amit a második app megerősít

- **Közös alap:** mind a hat natív könyvtár bájtra azonos a két appban. Az élőképről ezért az XDV nem ad új adatot.
- **Azonos parancsok:** a V316-os család és a V316_H parancskódjai, a fájllista kezelése és a letöltési utak megegyeznek.
- **Maradványkód:** az XDV-ben benne van a V316-os parancskészlet, de a felismerés soha nem jut el odáig.
- **Csomagnév-ellenőrzés:** a natív könyvtár három elfogadott neve a két app neve és a `com.weapons18.demo`.
- **Kiváltás:** a gyártó az XDV-ben már Media3-ra cserélte a régi ExoPlayert, vagyis ez a csere ennél a kódnál működő út.

A V3-as kamerák fájllistája a `http://192.168.100.1:80/data/sunxi.db` címen van. Ez a K28-ra nem vonatkozik.

## A csatlakozás menete

Az app csak akkor kezd kapcsolódni, ha a kameráról minden szükséges fájlt le tudott tölteni.

```mermaid
flowchart TD
    A["build_info.lua letöltése<br>ebből tudja, hogy V316-os család"] --> B["net_config.lua, setting_keys.xml, zh-EN.xml<br>és a telefon nyelvének fájlja"]
    B --> C{"Mind a négy megjött?"}
    C -- nem --> D["Csatlakozási hiba<br>magyar telefonon: zh-HG.xml, 404"]
    C -- igen --> E{"Kameratípus"}
    E -- "V316, v553, V316_V3H3" --> F["Keresés, bejelentkezés, parancsok<br>a K28-nál TUTK-kapcsolaton"]
    E -- "V316_H" --> G["HTTP-parancsok és RTSP"]
```

Az app legfeljebb 20 másodpercig vár, utána jelenik meg a „Connect to the camera’s WiFi in Settings” üzenet.

### A magyar nyelvi hiba

Magyar telefonon az app a `zh-HG.xml` fájlt kéri, de az a K28-on nincs meg. A kérés 404-et ad, ezért a kamera típusa üres marad, és a csatlakozás megszakad. Angol nyelvvel működik.

A javítás egyetlen szöveges hivatkozás a `h.c` osztályban: `zh-HG.xml` helyett `zh-EN.xml`. A javított APK magyar telefonon 2026-12-26-án működött. Az eredetitől ebben és az aláírásban tér el.

Saját appban ez a lépés nem kell: a felirat a mi appunké, a hiányzó nyelvi fájl pedig nem lehet végzetes hiba.

## HTTP: fájlok és fájllista

Minden út a `http://192.168.10.1:8082` alatt van. Az app hitelesítés nélkül kéri őket.

| Út | Tartalma | Állapot |
| --- | --- | --- |
| `/usr/share/app/sdv/build_info.lua` | firmware-adatok | letöltve |
| `/usr/share/minigui/res/lang/zh-EN.xml` | angol menüszövegek | letöltve |
| `/usr/share/minigui/res/lang/zh-HG.xml` | magyar menüszövegek | 404 |
| `/usr/share/app/sdv/net_config.lua` | terméktípus, verzió, gyártó | letöltve |
| `/usr/share/minigui/res/lang/setting_keys.xml` | a beállítások kulcsai | letöltve |
| `/tmp/data/.data/sqlite/sunxi.db` | fájllista (V316, v553, V316_V3H3) | letöltve |
| `/tmp/.data/sqlite/sunxi.db` | fájllista (V316_H) | nem próbált |
| `/file/media/<útvonal>` | kép vagy videó letöltése (V316, v553, V316_V3H3) | fotóval működik |

### A fájllista adatbázisa

A `sunxi.db` egy SQLite-fájl. Az app letölti, majd helyben kérdezi le.

- **Tábla:** `MediaFile100`, a v553 és a V316_H típusnál `MediaFile101` és `MediaFile102` is.
- **Sorrend:** `SELECT * FROM MediaFile100 ORDER BY id DESC`, a legújabb elöl.
- **Fájl útvonala:** a harmadik oszlop. Ha `jpg` van benne, fotó, különben videó.
- **Bélyegkép:** ugyanaz a név `.thm` kiterjesztéssel.
- **Kísérővideó:** ugyanaz a név `.sec` kiterjesztéssel, az app `url_sec_video` néven kezeli. Valószínűleg kisebb felbontású előnézet.
- **Alapmappa:** `/mnt/extsd/DCIM/100MEDIA/`. A v553 típusnál a bélyegképek a `/mnt/extsd/DCIM/.thumb/` mappában vannak.

**Letöltés a K28-ról (2026-12-27):** egy fotót mindhárom kipróbált út visszaadott: a `/file/media/` előtaggal dupla és szimpla perjellel, és előtag nélkül is.

Bélyegképek: a valódi K28-on a fotók bélyegképe a `/mnt/extsd/DCIM/.thumb/<név>.jpg` helyen van, például `ANMP0033.jpg` (mérve 2026-12-27-én). A gyári app kódjában szereplő `…a.thm` alak ezen a kamerán nem létezik, 404-et ad. Videónál `<név>.thm` a bélyegkép, ugyanebben a mappában. Ha egyik sincs meg, az app a képfájlba ágyazott bélyegképet olvassa ki.

A K28-ról 2026-12-27-én letöltött adatbázis ezt a szerkezetet megerősítette. A `MediaFile100` tábla oszlopai:

| Oszlop | Jelentés | Érték a hét fotónál |
| --- | --- | --- |
| `id` | sorszám, nullától | 0–6 |
| `group_id` | valószínűleg a sorozatképek csoportja | 0 |
| `file` | teljes útvonal | `/mnt/extsd/DCIM/100MEDIA/ANMP0000.jpg` |
| `mode` | felvételi mód, az 5 az app szerint automata fotó | 5 |
| `type` | valószínűleg a fájl típusa | 1 |
| `time` | valószínűleg a videó hossza | 0 |

Fájlméret és készítési idő nincs benne. A méretet a letöltés HTTP-fejlécéből, a dátumot a fotó saját adataiból lehet kiolvasni. A `MediaDir` tábla a mappákat sorolja fel, most egyetlen elemű: `100MEDIA`.

## Vezérlés és élőkép

A V316-os család saját bináris protokollt használ UDP-n és TCP-n. **A K28 ezt a kapcsolatot nem használja:** a 6666-os TCP-port zárva van rajta. A gyári app TUTK-kapcsolaton vezérli, a lenti parancskódok és tartalmak viszont ott is érvényesek.

### Az üzenet szerkezete

Minden vezérlőüzenet 8 bájtos fejléccel kezdődik, utána jön a tartalom.

| Eltolás | Méret | Mező | Bájtsorrend |
| --- | --- | --- | --- |
| 0 | 2 bájt | azonosító: `0xABCD` | big-endian |
| 2 | 2 bájt | a tartalom hossza | big-endian |
| 4 | 4 bájt | üzenettípus vagy parancskód | big-endian |
| 8 | változó | tartalom, az egész számok 4 bájtosak | little-endian |

### Kapcsolódás

1. **Keresés:** UDP-üzenet a 21600-as portra, típus `0x114`, 72 bájt nulla tartalommal.
2. **Válasz:** típus `0x115`, a tartalom elején a kamera azonosítójával.
3. **Kapcsolat:** TCP a 6666-os portra.
4. **Bejelentkezés:** típus `0x110`, 129 bájt: név 64 bájton (`admin`), jelszó 64 bájton (`12345`), a végén egy jelzőbájt.
5. **Életben tartás:** típus `0x112`, üres tartalommal. A válasz `0x113`.

### Parancskódok a V316-os családhoz

A tartalom oszlopa a kérésre vonatkozik. A vastag sorok adatvesztéssel járhatnak.

| Kérés | Válasz | Művelet | Tartalom |
| --- | --- | --- | --- |
| 1599 | 1600 | óra beállítása | 32 bájt: év, hónap, nap, 0, óra, perc, mp, 0 |
| **1605** | 1606 | **kártya formázása** | 12 bájt, érték: 1 |
| 1607 | 1608 | kártya mérete, szabad hely, állapot | 12 bájt, érték: 0 |
| 1613 | 1614 | módváltás | 12 bájt, érték: a mód száma |
| 1615 | 1616 | beállítás módosítása | 76 bájt: mód, érték, a beállítás kulcsa |
| 1617 | 1618 | egy mód beállításai | a mód száma |
| 1619 | 1620 | rendszerbeállítások | érték: 8 |
| 1632 | 1633 | fotó készítése | 12 bájt, érték: 1 |
| 1634 | 1635 | felvétel indítása | 12 bájt, érték: 1 |
| 1636 | 1637 | mód, kártya és akku lekérdezése | üres |
| nincs | 1638 | állapotváltozás, a kamera küldi | nincs |
| **1808** | 1809 | **gyári visszaállítás** | 12 bájt, érték: 1 |
| **1828** | ismeretlen | **fájl törlése** | 256 bájt: útvonal |
| 1832 | ismeretlen | wifi nevének és jelszavának cseréje | 100 bájt: név, régi és új jelszó |
| 1841 | 1842 | bélyegkép kérése | 128 bájt: útvonal |

A 12 bájtos tartalomban az érték a 4. bájttól kezdődik, a többi nulla.

**Wifi átnevezése (1832):** a V316-os kód csak akkor küldi el, ha a régi jelszó is meg van adva, és az új legalább 8 karakteres. Az XDV felülete 8–16 karaktert enged: betűt, számot, `_` és `-` jelet.

**Fájl törlése (1828):** az XDV PRO a teljes útvonalat küldi. Ha csak fájlnevet kap, a kód a `/mnt/extsd/DCIM/100MEDIA/` mappát teszi elé, ezért saját appban mindig teljes útvonalat adjunk meg.

**Módok:** 0 normál videó, 1 lassított, 2 hurok, 3 gyorsított, 4 fotó, 5 automata fotó, 6 sorozat, 7 időzített, 8 rendszer.

**A válaszok tartalma:**

- **Bejelentkezés:** a kamera 0x111 típussal fogadja el. Tétlenségnél 5 másodpercenként kell életjelet küldeni.
- **1637, állapot:** sorban a mód, a munkaállapot, a kártya állapota, az akku százalékban (-1: töltődik), a hátralévő videóidő és a még készíthető fotók száma.
- **1608, kártya:** teljes és szabad hely MB-ban, majd az állapot: 0 rendben, 1 formázatlan, 2 hibás, 3 rossz fájlrendszer, 4 alszik, 5 nincs kártya, 6 formázás alatt.
- **1638, esemény:** 0 kártya be, 1 kártya ki, 4 fotó kész, 5 felvétel vége, 6 eltelt idő, 8 visszaszámlálás. A második szám az érték.
- **Leállítás:** a felvételt az 1634-es, az automata fotózást az 1632-es parancs állítja le, 0 értékkel.

**TUTK-kapcsolat, ezt használja a K28:**

- **Keresés:** UDP-üzenet üres azonosítóval a 32761-es portra. A kamera a válaszban adja meg a 20 bájtos azonosítóját (UID), és másik portról folytatja.
- **Bejelentkezés:** a gyári app az `admin` nevet és a `123456` jelszót küldi. Ez gyári érték, nem a wifi jelszava.
- **Parancsok:** a kód 4 bájton, little-endian, utána a fenti tartalom. Minden üzenetet nyugtázni kell, nyugta nélkül a küldő ismétel.

- **Változat:** a K28 TUTK-protokollja 23-as, SDK-ja 3.1.10.6. A bejelentkezés nem mindig sikerül elsőre, ezért az app szükség esetén tiszta kapcsolattal újrakezdi, kilépéskor pedig elköszön a kamerától.
- **Parancsforma:** a kamera a 28 bájtos fejlécű formát nyugtázza. Az app három ismert formát próbál végig, és annál marad, amelyikre nyugta jön.
- **Leírás:** a [go2rtc](https://github.com/AlexxIT/go2rtc/tree/master/pkg/tutk) MIT-licencű megvalósítása. A saját app ezt követi, felhőhöz nem csatlakozik.

**A nyugta (09 00) mezői.** Hibás érték esetén a kamera a következő nyugtázatlan üzenetnél elhallgat.

| Eltolás | Tartalom |
| --- | --- |
| 8 | az utolsó képcsomag, ameddig semmi sem hiányzik |
| 10 | a legújabb megkapott képcsomag |
| 12 | az utolsó megkapott vezérlőüzenet, 0xffff: még semmi |
| 14 | a hiányzó képcsomagok száma |
| 22-től | a hiányzók sorszáma a 8. bájton lévőhöz képest, egyenként 2 bájton |

**Élőkép TUTK-n.** A 0xFF, majd a 0x1FF kód indítja, a 0x2FF állítja le. A K28 H.264 képet küld, kb. 25 képet másodpercenként, 2 Mbit/s sebességgel, nagyjából másodpercenként egy teljes képkockával. A képkocka végén 16 bájtos leíró van: a 0. bájttól a kodek (78), a 2. bájton a teljes képkocka jele, a 12. bájttól az idő, valószínűleg milliomod másodpercben.

**Beállítás olvasása.** Az 1617 a mód számával, az 1619 az általános beállításokhoz. A válasz: a mód, a darabszám, majd érték és sorszám párok. A sorszám a `setting_keys.xml` listájában mutat helyet, az érték a feliratok között, nullától. A mínusz egy érték parancsot jelöl, például a formázást.

**Beállítás módosítása.** Az 1615 tartalma 76 bájt: a mód, az érték, majd a beállítás neve. Az általános beállítások módja a 8. A kamera 1616-tal válaszol, az app utána visszaolvassa az értéket. Az app csak egy rögzített listán szereplő beállítást küld el, a formázás, a gyári és a wifi-visszaállítás nincs rajta.

**Lencse forgatása.** A [kézikönyv](https://m.media-amazon.com/images/I/A1jKtA8Bu4L.pdf) szerint a kamera gombjaival és a fizikai távirányítóval forgatható, kb. 270 fokban. A gyári appban nincs ilyen parancs. A szabványos TUTK-mozgatóüzenetre (0x1001) a lencse nem mozdult. Videó módban az arckövetés (`ml_device_motor`) forgatja a lencsét.

**Lassított felvétel.** Az eredeti 66,7, az előnézete 16,4 másodperces volt. Az előnézet tehát valós idejű, az eredeti négyszeresen lassított.

**Beállítások módonként:** a `setting_keys.xml` sorolja fel, melyik módban mi állítható. A fehéregyensúly, az expozíció, a fénymérés és az élesség minden módban megvan.

A választható értékek a kamera saját nyelvi fájljából, a képernyőn látható sorrendben:

| Kulcs | Értékek |
| --- | --- |
| ml_record_resolution | 5K, 4K60, 4K30, 2.7K30, 1080P60, 1080P30, 720P120, 720P60, 720P30 |
| ml_record_slowmotion | 1080P 4X, 1080P 2X, 720P 4X |
| ml_record_length | 2, 3, 5 perc |
| ml_timelapse_resolution | 4K, 2.7K, 1080P, 720P |
| ml_record_interval | 0,5, 1, 2, 5, 10, 30, 60 mp |
| ml_video_length | korlátlan, 6, 8, 10, 20, 30, 60, 120 mp |
| ml_photo_resolution | 75M, 64M, 40M, 24M, 20M, 16M, 13M, 8M |
| ml_photo_countdown | 3, 5, 10, 20 mp |
| ml_photo_interval | 3, 10, 15, 20, 30 mp |
| ml_photo_freq | 3 vagy 5 kép/mp |
| ml_camera_whitebalance | automata, napos, felhős, izzólámpa, fénycső |
| ml_camera_exposure | -3-tól 3-ig, egyesével |
| ml_camera_metering | átlag, középre súlyozott, pont, mátrix |
| ml_camera_iso | automata, 100, 200, 400, 800, 1600, 3200, 6400 |
| ml_camera_sharpness, ml_video_quality | magas, közepes, alacsony |
| ml_record_eis, ml_camera_distortioncalibration, ml_device_motor (arckövetés), ml_record_audio, ml_camera_timewatermark | ki, be |

A nyelvi fájlban a beállítás neve külön string elem, az értékek az azonos nevű string-array elemben vannak. A TUTK-n kapott szám nullától számozza az értékeket.

| Mód | További beállítások |
| --- | --- |
| Normál videó | felbontás, EIS, torzításjavítás, arckövetés, minőség, ISO, vízjel, hang |
| Lassított | lassítás mértéke, minőség |
| Hurok | felbontás, hossz, EIS, torzításjavítás, minőség, ISO, vízjel, hang |
| Gyorsított | felbontás, időköz, torzításjavítás, videóhossz, minőség, ISO |
| Fotó | felbontás, ISO, vízjel |
| Időzített fotó | a fotó beállításai és a visszaszámlálás |
| Automata fotó | a fotó beállításai és az időköz |
| Sorozat | a fotó beállításai és a képsebesség |
| Rendszer | képforgatás, wifi-visszaállítás, hálózati frekvencia, jelzőfény, képernyőkímélő, mikrofon, automatikus kikapcsolás, gombhang, nyelv, dátumformátum, idő, **formázás**, **gyári visszaállítás** |

Egy beállítás lehetséges értékeit a `zh-EN.xml` azonos nevű listája adja meg. Az 1615-ös parancs értéke a listában elfoglalt sorszám, nullától.

**Vigyázat:** ugyanaz a szám mást jelenthet. Az 1607 itt adatlekérés, a V316_H HTTP-parancsai között viszont a kártya formázása. A K28-ra ez a tábla érvényes.

### HTTP-parancsok a V316_H típushoz

Lekérdezés: `/api/getdeviceinfo/?custom=1&cmd=<kód>`. Módosítás: `/api/setdeviceinfo/?custom=1&cmd=<kód>&par=<érték>`.

| Kód | Művelet |
| --- | --- |
| 2003 | felvétel ideje |
| 2004 | kártya állapota |
| 2005 | felvétel állapota |
| 2024 | aktuális mód |
| **1607** | **kártya formázása** |
| 1632 | fotó |
| 1634 | felvétel |
| 1654 | hang |
| 1680 | expozíció |
| 1682 | fehéregyensúly |
| 1688 | vízjel |
| **1808** | **gyári visszaállítás** |
| 1814 | szűrő |
| 1841 | bélyegkép |
| 3005 | dátum beállítása |
| 3006 | idő beállítása |

### Élőkép

- **V316-os család:** a `0x1FF` kód (8 bájt) indítja. A könyvtár TCP-n `0xBCDE` azonosítójú csomagokat is fogad, és UDP-s videófogadást is tud. A kép H.264 vagy H.265.
- **V316_H:** `rtsp://192.168.10.1:8554/ch01`. Ezen a kamerán a firmware szerint az RTSP ki van kapcsolva, ezért ez az út valószínűleg nem működik.

**Az UDP-videó portja:** 6669 és a bejelentkezés utolsó bájtjának összege. Ezt a gyári könyvtár kódja és egy [nyilvános projekt rokon kamerához](https://github.com/zernovtechno/F60B-RTSP) is így mutatja. A K28-on még nem próbáltuk.

## Fejlesztési szempontok

A saját app önálló, általános kameraapp: nem az XDV PRO másolata, és nem csak a K28-hoz készül. Egy hiányzó fájl ne állítsa meg, és mindig derüljön ki, mi a hiba.

### Több eszköz, állítható csatlakozás

- Az eszközök adatai profilban vannak, nem a kódban. A K28 csak az első beépített profil.
- Egy profil tartalma: név, wifi neve és jelszava, a kamera címe, HTTP- és TCP-port, felhasználónév, jelszó, időkorlát, fájlútvonalak, parancskészlet.
- Csatlakozás előtt minden érték megnézhető és módosítható. Ismert eszköznél ez a lépés átugorható.
- Új eszköz felvehető üres profillal, egy meglévő másolásával vagy automatikus felismeréssel. A felismert értékeket a felhasználó pontosíthatja.
- A „Kapcsolat tesztelése” gomb mentés előtt lépésenként ellenőrzi a beállításokat.
- A profilok fájlba menthetők és betölthetők, jelszó nélkül is. A beépített profil alapértékei visszaállíthatók.
- Ha egy firmware-frissítés után változik valamelyik érték, a profil módosítása elég, nem kell új appverzió.
- Új kameracsalád külön illesztőmodulként kerül be, a felület és a galéria változatlan marad.

### Működés más élő kapcsolatok mellett

A felhasználónak semmit sem kell kikapcsolnia. Az app csak a kamera forgalmát irányítja a kamera wifijére, a telefon többi kapcsolatát nem módosítja.

| Kapcsolat | Elvárt viselkedés |
| --- | --- |
| Mobilnet | Bekapcsolva marad, és a többi app ezen internetezik. A kamera kérései akkor sem mennek mobilnetre, ha a kamera wifijén nincs internet. |
| Otthoni vagy más wifi | Ha a telefon két wifit is tud egyszerre (Android 12-től, készülékfüggő), mindkettő él. Ha nem, az app előre jelzi a váltást, és bontás után a telefon visszatérhet az előző hálózatra. |
| VPN | Az app megpróbálja a VPN megkerülésével elérni a kamerát. Ha a VPN ezt tiltja, megnevezi az okot. |
| Bluetooth | Óra és fejhallgató csatlakoztatva marad, az app nem nyúl hozzá. |
| GPS, helymeghatározás | Bekapcsolva és kikapcsolva is működik. Helyadat-engedélyt csak akkor kér, ha egy adott Android-verzión a wifi felismeréséhez kell. |
| NFC | Nem zavarja a működést, az app nem használja. |

- Kapcsolatváltáskor, például ha a telefon közben másik wifire lép, az app észreveszi a változást, és felajánlja az újracsatlakozást.
- Ha azonos IP-tartományt használ az otthoni hálózat és a kamera, az app akkor is a kamera hálózatán keres.
- Ezeket a helyzeteket kiadás előtt külön teszteljük: mobilnet be, VPN be, Bluetooth-óra csatlakoztatva, helymeghatározás ki, otthoni wifi a közelben.

### Automatikus rugalmasság

- Az app a telefon kapott IP-címéből következtet a kamera címére, és végigpróbálja a profilokban szereplő címeket is.
- Ha a profil értékeivel nem sikerül csatlakozni, megmutatja, mit talált helyettük, és felajánlja a profil frissítését.
- Sikertelen kérésnél néhányszor újrapróbálkozik, megszakadás után pedig újra csatlakozik.
- Ha egy nem létfontosságú fájl hiányzik, továbbmegy. Ha a vezérlés nem érhető el, a galéria és a letöltés attól még működik.
- Ismeretlen kameratípusnál csak olvasó parancsokat küld.

### Részletes hibaüzenetek

- Minden üzenet megmondja, melyik lépés akadt el, mi volt a hiba, és mit tehet a felhasználó.
- A lépések külön látszanak: wifi, a kamera elérése, konfiguráció, bejelentkezés, fájllista, élőkép.
- A technikai részletek lenyithatók: cím, port, HTTP-kód, eltelt idő.
- A napló egy gombbal megosztható, a jelszavak kitakarásával.

Példa: „A kamera válaszol, de a zh-HG.xml fájl hiányzik róla (404). Az app angol feliratokkal folytatja.”

### Nyelvek kezelése

- A felület magyarul és angolul készül, saját feliratokkal. Új nyelvhez egy fordítási fájl elég, a kódot nem kell módosítani, és a hiányzó szövegek angolul jelennek meg.
- A kameráról jövő szövegeknél a sorrend: a telefon nyelve, angol, végül a beállítás nyers kulcsa.
- Hiányzó fordítás soha nem akadályozza a csatlakozást.
- Az app nyelve a telefonétól függetlenül is állítható, az Android 13 alkalmazásonkénti nyelvbeállításából is.

### Egyszerű felület

- A felületet a saját igényeink szerint tervezzük meg, nem kell az XDV PRO-hoz hasonlítania.
- A kezdőképernyőn az eszközök listája, egy nagy Csatlakozás gomb és a kapcsolat állapota látszik. Az eszköz csatlakozási adatai is innen nyílnak meg.
- Csatlakozás után három fő rész van: Galéria, Kamera, Beállítások. Ami az adott eszközön nem érhető el, nem jelenik meg.
- A formázás, a törlés és a gyári visszaállítás előtt megerősítést kér.
- Csak azt az engedélyt kéri, amelyik az adott művelethez kell.

### Verziókezelés, Git és GitHub

- A projekt repója: [github.com/rkottra/K28Cam](https://github.com/rkottra/K28Cam). Nyilvános.
- A `main` ág mindig működő állapotú. Minden változtatás külön ágon, pull requesttel kerül bele.
- A verziószám szemantikus, például 0.1.0. Minden kiadás címkét és bejegyzést kap a `CHANGELOG.md` fájlban.
- A GitHub Actions minden pull requestnél lefordítja az appot és lefuttatja a teszteket. Címkézéskor elkészíti az aláírt APK-t, és a Releases oldalra teszi.
- A hibák és ötletek GitHub Issues alatt vannak, a hibajegysablon kéri a megosztott naplót.
- Az app névjegyében látszik a verziószám és a commit azonosítója.
- Nem kerül a repóba: aláírókulcs, jelszó, gyári APK, visszafejtett kód és a gyártó könyvtárai.

## Kiváltás más technológiával

Javaslat: natív Android-app Kotlinban, zárt könyvtárak nélkül. A wifi kezelése, a nyers TCP és a gyors videódekódolás natívan a legegyszerűbb.

| Mostani elem | Kiváltás | Nehézség |
| --- | --- | --- |
| Java és XML-felület | Kotlin, Jetpack Compose | kicsi |
| Kézi wifi-csatlakozás | `WifiNetworkSpecifier` és `Network.getSocketFactory()`, Android 10-től. A mobilnet így bekapcsolva maradhat. | közepes |
| HttpURLConnection | OkHttp vagy Ktor | kicsi |
| ExoPlayer 2.11.4 | AndroidX Media3 | kicsi |
| Universal Image Loader | Coil | kicsi |
| `libaw_net_client.so` | saját TCP-kliens Kotlin korutinokkal | közepes |
| `libipcamera.so` (FFmpeg, OpenGL) | Android MediaCodec és SurfaceView | nagy |
| TUTK-könyvtárak | elhagyható, helyi wifin várhatóan nem kell | kicsi |

Csak androidos app készül, iPhone-változat nem, ezért többplatformos keretrendszer nem kell. Böngészős app nem alkalmas, mert nem nyit nyers TCP-kapcsolatot. Asztali próbákhoz a Python a leggyorsabb.

### Állapot

| Rész | Valódi K28-on |
| --- | --- |
| Csatlakozás, galéria, letöltés | működik |
| Videólejátszás letöltés nélkül | működik |
| Távkioldó, módváltás | működik |
| Beállítások olvasása | működik |
| Élőkép | működik, a pótlás hatása még nem ismert |
| Beállítások módosítása | még nem próbáltuk |
| Lencse forgatása | nem ismert hozzá parancs |

**Aláírás:** az APK-t állandó kulcs írja alá, amely a repó titkos beállításaiban van.

### Nyitott kérdések

- [ ] Átveszi-e a kamera a beállítások módosítását, más mód beállításait is?
- [ ] Simább lett-e az élőkép az elveszett csomagok pótlásával?
- [ ] Van-e a kamerának olyan parancsa, amely forgatja a lencsét? A választ egy firmware-frissítő fájl adhatná meg.

### Jogi keret

Az EU-ban a visszafejtés szűk feltételekkel megengedett, ha a kompatibilitáshoz szükséges. Az eredeti kódot, ikonokat és könyvtárakat ne vegyük át, és a javított APK-t ne terjesszük. Közzététel előtt jogásszal érdemes egyeztetni.
