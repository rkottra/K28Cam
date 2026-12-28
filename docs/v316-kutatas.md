# Allwinner V316 – mélykutatás a K28Cam projekthez

> **Olvasás előtt:** ez a 2026. december 27-i netes kutatás, amely a kamera részletes mérései előtt készült. A valódi K28 több ponton eltér tőle. Ahol a kettő ellentmond, a [műszaki dokumentáció](k28-muszaki-dokumentacio.md) az érvényes:
>
> - A K28 vezérlése és élőképe TUTK-kapcsolaton megy (UDP 32761), nem a 0xABCD fejléces TCP 6666-os úton. Az a port zárva van.
> - A K28 parancskódjai mások: például fotó 1632, felvétel 1634, beállítás módosítása 1615. Az itt felsorolt 0xA0… kódok rokon kamerákéi.
> - A képkocka végén 16 bájtos leíró van. Az élőkép H.264, kb. 25 kép/mp.
> - A rangsorolt teendőlista első három pontja ezért a K28-ra nem így érvényes. A beállítások és az élőkép már elkészült.

**A lényeg:** a V316 kétmagos, 1,2 GHz-es Cortex-A7 lapka. A gyártó szerint legfeljebb 4K30-at kódol H.264/H.265-ben, egy 720p30-as második streammel együtt. [allwinnertech](https://www.allwinnertech.com/uploads/pdf/201908051552471b.pdf) A K28 „5K”-ja ezért nem valódi 5K, a 4K60 pedig szinte biztosan képkocka-interpoláció. A projekt szempontjából fontosabb, hogy a kamera vezérlőprotokollja (0xABCD fejléc, TCP 6666, 0x1FF élőkép, UDP 21600-as keresés) több, egymástól független nyilvános visszafejtésben is szerepel. Ezekből a beállítások és az élőkép hiánypótló része jórészt összerakható, gyári kód másolása nélkül.

## TL;DR
- **Hardver (igazolt, Allwinner-adatlap):** 2× Cortex-A7 @1,2 GHz, 28 nm. Kódolás: H.264 BP/MP/HP és H.265 Main, 3840×2160@30 + 720p@30 egyszerre. JPEG legfeljebb 8192×8192, ISP legfeljebb 4224×3168@30, 2F WDR, 3D zajszűrés, 6-DoF EIS, halszem- és torzításjavítás. NPU nincs. Tipikus fogyasztás 4K30 kódolásnál 1,1 W.
- **Protokoll (közösségi visszafejtés, több forrás egyezik):** a keret `AB CD | hossz (u16) | parancs (u32) | adat`. Bejelentkezés: 0x0110, a hardkódolt „admin/12345” párral. Életjel: a libipcamera Go-forrásában 0x0112/0x0113, Köritz blogjának táblázatában viszont 0x1112/0x1113 („0x11 0x12 Alive Request / 0x11 0x13 Alive Response”), ezt kamerán kell eldönteni. Keresés: 0x0114/0x0115 UDP-n a 21600-as vagy a 22600-as portra. Élőkép: 0x01FF. Fénykép: 0xA038. Felvétel: 0xA03A. Beállítások: 0xA001/0xA003/0xA005, konfiguráció lekérése: 0xA034/0xA035. A videó UDP-n érkezik a 6669+n portra, Annex-B H.264 formában.
- **Teendő:** először a beállítások (0xA034 lekérés, 0xA001–0xA005 írás, 0xA011 időbeállítás) jöjjenek, aztán az élőkép közvetlen `MediaCodec` + `SurfaceView` megoldással (nem ExoPlayerrel), `KEY_LOW_LATENCY` kulccsal, SPS/PPS/VPS-re és IDR-re várva. Firmware-t ne módosítsunk. Az RTSP-hez és az UVC-hez firmware-módosítás kell, vagy a gyári menüben nem igazolt mód.

## Megbízhatósági jelölés
- **[IGAZOLT]** gyártói adatlap, termékoldal, SDK-forráskód.
- **[KÖZÖSSÉGI]** nyilvános visszafejtés, fórum, nyílt repó, nem a gyártótól.
- **[FELTÉTELEZÉS]** saját következtetés, valódi kamerán ellenőrizni kell.

## 1. A V316 műszaki adatai [IGAZOLT]
Forrás: az Allwinner V316 termékismertetője (2019) és a V316-H termékoldal.

| Terület | Adat |
|---|---|
| CPU | 2× Cortex-A7 @1,2 GHz, NEON, FPU; 28 nm [allwinnertech](https://www.allwinnertech.com/uploads/pdf/2019080515505713.pdf) [allwinnertech](https://www.allwinnertech.com/uploads/pdf/201908051552471b.pdf) |
| Memória | 32 bites DDR3/DDR3L/LPDDR3/DDR4/LPDDR4, legfeljebb 800 MHz [allwinnertech](https://www.allwinnertech.com/uploads/pdf/201908051552471b.pdf) |
| Háttértár, indítás | SPI NOR (legfeljebb 32 MB), SPI NAND (legfeljebb 512 MB), NAND, eMMC 5.0; firmware-írás SD-kártyáról vagy USB-ről [allwinnertech](https://www.allwinnertech.com/uploads/pdf/201908051552471b.pdf) |
| Videóbemenet | 4 sávos MIPI / 12 sávos Sub-LVDS / 4 sávos HiSPi, legfeljebb 4224×3168 [allwinnertech](https://www.allwinnertech.com/uploads/pdf/2019080515505713.pdf) [allwinnertech](https://www.allwinnertech.com/uploads/pdf/201908051552471b.pdf) |
| ISP | 4224×3168@30; AE/AWB/AF; 2 képkockás WDR + helyi tónusleképezés; hibás pixel és lencsevignetta javítása; többszintű 3D zajszűrés; 6-DoF EIS; 4 skálázott kimenet (1/8×–1×); 8 OSD-régió; tükrözés, fordítás; PC-s hangolóeszköz [allwinnertech](https://www.allwinnertech.com/uploads/pdf/2019080515505713.pdf) [allwinnertech](https://www.allwinnertech.com/uploads/pdf/201908051552471b.pdf) |
| Geometria | lencsetorzítás-, halszem- és nagylátószög-javítás, 90/180/270°-os forgatás [wiki.lindeni.org](http://wiki.lindeni.org/index.php/Lindenis_V536) [allwinnertech](https://www.allwinnertech.com/uploads/pdf/201908051552471b.pdf) |
| Kódolás | H.264 BP/MP/HP, H.265 Main; I/P/kettős P képkocka; MJPEG/JPEG; **3840×2160@30 + 720p@30 egyidejűleg**; CBR/VBR; 8 ROI [allwinnertech](https://www.allwinnertech.com/uploads/pdf/2019080515505713.pdf) [allwinnertech](https://www.allwinnertech.com/uploads/pdf/201908051552471b.pdf) |
| Dekódolás | H.264/H.265 3840×2160@30; JPEG legfeljebb 8192×8192 [allwinnertech](https://www.allwinnertech.com/uploads/pdf/2019080515505713.pdf) [allwinnertech](https://www.allwinnertech.com/uploads/pdf/201908051552471b.pdf) |
| Kijelző | HDMI 1.4 4K30, MIPI DSI 1080p60, RGB888/666/565, CVBS, BT.656/BT.1120; 4 réteg [allwinnertech](https://www.allwinnertech.com/uploads/pdf/201908051552471b.pdf) |
| Hang | beépített kodek (16/20/24 bit), I2S, 2 differenciális mikrofonbemenet; G.711/G.726/ADPCM szoftveresen; AEC/ANR/ALC [allwinnertech](https://www.allwinnertech.com/uploads/pdf/201908051552471b.pdf) |
| Perifériák | 2× SD3.0/SDIO3.0 (a wifi tipikusan SDIO-n), 1× USB 2.0 OTG, RGMII gigabit MAC, 6 UART, TWI, SPI, PWM, GPADC, IR [allwinnertech](https://www.allwinnertech.com/uploads/pdf/201908051552471b.pdf) |
| Biztonság | AES/DES/3DES, RSA 1024–4096, SHA1/256, HMAC, 2 kbit OTP, TRNG [allwinnertech](https://www.allwinnertech.com/uploads/pdf/201908051552471b.pdf) |
| Fogyasztás | 4K30 kódolásnál tipikusan 1,1 W; 0,9 V-os mag; 14×14 mm-es TFBGA412 [allwinnertech](https://www.allwinnertech.com/uploads/pdf/201908051552471b.pdf) |
| SDK | Linux 4.9 [allwinnertech](https://www.allwinnertech.com/uploads/pdf/201908051552471b.pdf) |

- **AI/NPU:** a V316-ban nincs. A CNX Software 2019. május 26-i, a CES Asia 2019-ről szóló cikke szerint „apparently the same 4K @ 30 fps H.265/H.264 encoder as in V5, but without AI engine architecture”. A K28 „arcfelismerése” tehát CPU-n futó szoftver vagy a gimbal saját vezérlője [FELTÉTELEZÉS].
- **Ellentmondó forrás:** a Shelleyes wiki egymagos CPU-t és 5 MP-es ISP-t ír, ez a gyártói adatlappal ellentétes, ezért elvetendő. [shelleyes](https://shelleyes.com/wiki/allwinner-v316/)
- **A kódoló korlátja:** a gyártó a 4K30 + 720p30 párost nevezi meg. [allwinnertech](https://www.allwinnertech.com/uploads/pdf/201908051552471b.pdf) Valószínű, hogy a felvétel a fő stream, az élőkép pedig a második, kis felbontású kódolócsatorna [FELTÉTELEZÉS]. Ezt erősíti, hogy egy V316-os (sun8iw16) dashcam naplójában `main_enc_chn_:0 sub_enc_chn_:1` szerepel. [blog.danman.eu](https://blog.danman.eu/hacking-wowme-u300q-car-camera-to-actually-work/)

## 2. Mennyire valós az „5K”?
- **A K28 adatai (kereskedői oldal, TVCMALL):** Sony IMX486; „5K 15 fps (4096×2304)” és „4K 60 fps (3840×2160)”; LPDDR3 1 GB, 128 Mbit SPI; csak H.264; fotó 8–75 MP; XDV PRO app. [tvcmall](https://www.tvcmall.com/details/k28-5k-pocket-action-camera-outdoor-cycling-handheld-face-recognition-anti-shake-touch-sports-camera-sku6837000083a.html)
- **Értékelés [FELTÉTELEZÉS, adatokból levezetve]:**
  - A 4096×2304 nem 5K (az 5120×2880 lenne), hanem DCI 4K szélességű, 16:9-es kép. 15 fps-sel ez kb. 141 Mpx/s, ami belefér a V316 4K30-as kódolójának kb. 249 Mpx/s-os keretébe. Az IMX486 12 MP-es (kb. 4000×3000), így a 4096-os szélesség a natív szélesség körül van, felskálázás nélkül vagy minimális skálázással. [unite4buy](https://unite4buy.com/Sony-IMX486/) [techsectora](https://www.techsectora.com/2021/05/sony-imx363-vs-486.html)
  - A „4K60” túllépi a gyártói 4K30-as határt. A GoPrawn „Allwinner V316” szálának 3. oldalán petesimon 2019. december 1-jén MPC-BE-vel, képkockánként ellenőrizte egy V316-os kamerán, hogy „4k/60 mode is available but is fake because the real frame-rate is 30fps”. Ugyanebben a szálban (#37, 2019. október 12.) egy V316 + IMX386 specifikáció maga írja ki: „3840x2160 60fps (interpolation) / 3840x2160 30fps / 1920x1080 120fps”.
  - A 40/64/75 MP-es fotó egy 12 MP-es szenzorral csak interpolálással jöhet létre.
- **Tipikus szenzorpárok [KÖZÖSSÉGI]:** IMX386 (a Sunchip DV002 firmware-ben `imx278_mipi`, `imx317_mipi` és `imx386_mipi` meghajtó van), [goprawn](https://www.goprawn.com/forum/allwinner-cams/14697-allwinner-v316/page3) IMX179 [acpro](https://www.acpro.com.cn/en/action-cameras/86-acpro/action-camera/allwinner-v316.html) és IMX486 (K28). A Lindenis SDK menüjében IMX317/307/278/258/386 és SC2232 választható. [goprawn](https://www.goprawn.com/forum/allwinner-cams/14697-allwinner-v316/page3) [wiki.lindeni.org](http://wiki.lindeni.org/index.php/Lindenis_V536)

## 3. Rokon lapkák és használható dokumentáció
| Lapka | Család / rokonság | Megjegyzés |
|---|---|---|
| V313, **V316**, V526, **V536**, V5V200 | ugyanaz a lapka: sun8iw16, SoC ID 0x1816 [KÖZÖSSÉGI, linux-sunxi] [linux-sunxi](https://linux-sunxi.org/Sunxi) | A V536 ismertetője szinte szóról szóra azonos a V316-éval, csak dashcamre pozícionálva [IGAZOLT]. **A V536-os anyagok közvetlenül használhatók.** [allwinnertech](https://www.allwinnertech.com/uploads/pdf/2019080515505713.pdf) |
| V5 | 4× A7 @1,512 GHz, kettős ISP, AI-motor | A Lindenis V5 SDK és MPP-minták hasonlóak, de más lapkára készültek [cnx-software](https://www.cnx-software.com/category/processors/allwinner-v-series/page/4/) |
| V3 / V3s | sun8iw8, 1× A7 | Ugyanaz a „sdv” + XDV-protokollcsalád (F60B, SJ4000 Air, Q3H) – **a protokollhoz releváns** |
| V853 / V851S / V851SE | sun8iw21, A7 + RISC-V E907 + 0,5–1 TOPS NPU, 5 MP | Más lapka („nem ugyanaz a lapka”, sunxi-tools PR #254) [cnx-software](https://www.cnx-software.com/2022/10/06/allwinner-v851s-v851se-low-cost-camera-soc-embeds-64mb-ddr2-a-0-5-tops-npu/) [groundplanestudio](https://groundplanestudio.com/silicon/v853) [github](https://github.com/linux-sunxi/sunxi-tools/pull/254) |
| V831 / V833 | sun8i, 1× A7 [linux-sunxi](https://linux-sunxi.org/Sunxi) | A Lindenis V833 SDK is eyesee-mpp-alapú [github](https://github.com/lindenis-org/lindenis-v833-softwinner) |
| V533, V553 | — | **Nincs megbízható forrásom**, ezért kihagyom |

## 4. SDK-k és szoftverkörnyezet
- **Tina Linux + eyesee-mpp [IGAZOLT, forráskód]:** a `lindenis-org/lindenis-v536-softwinner` repó tartalmazza az `eyesee-mpp/middleware/v316`, `framework/v316` és `awcdr/apps/cdr/sdvcam` könyvtárakat. [github](https://github.com/lindenis-org/lindenis-v536-softwinner/blob/master/.gitignore) [bbs.aw-ol.com](https://bbs.aw-ol.com/user/jinxiangwzh/posts) Ez az Allwinner sport-DV/dashcam mintaalkalmazás, a „sdv” közeli rokona. A `tina.mk` egyik megjegyzése szerint a fa az Allwinner belső `tina-v316/out/v316-perfnor` buildjéből származik. [github](https://github.com/lindenis-org/lindenis-v536-softwinner/blob/master/eyesee-mpp/middleware/v316/media/tina.mk) Mintaprogramok: `sample_uvcout`, `sample_virvi2eis2venc`, `sample_virvi2venc2muxer`, `sample_timelapse`. [bbs.aw-ol.com](https://bbs.aw-ol.com/user/jinxiangwzh/posts)
- **Lindenis V536 SDK:** Linux 4.9, U-Boot 2014.07, repo-manifest a GitHubon, PhoenixSuit-tal írható képfájl, V5x6 adatlap (V1.2), „Default Sdvcam User Guide”. [wiki.lindeni.org](http://wiki.lindeni.org/index.php/Lindenis_V536)
- **Valós eszközön is igazolva [KÖZÖSSÉGI]:** danman 2024. november 18-i blogja szerint egy sun8iw16-os Wowme U300Q dashcamen Tina Linux fut, adb érhető el, és a fő folyamat a `/usr/bin/sdvcam`. A Lindenis repóról azt írja: „I would guess at least 80% of the code is used in my device”. A naplóban szerepel: „user set invalid gopSize[0], use idr interval[30] as default.”, vagyis megadott GOP nélkül a kódoló **IDR-időköze 30**.
- **A „sdv” forrása:** a gyártói/Sunchip-féle „sdv” (MiniGUI, Lua-konfiguráció, `libaw_net`) forrása **nem nyilvános**. A legközelebbi nyílt rokon az `awcdr/sdvcam`.
- **CamDroid:** az Android-alapú V3-as „Camdroid” (SJ4000 Air, Q3H) régebbi vonal. A V316 a Sunchip DV002 firmware szerint Linux 4.9.118 + xradio wifi. [goprawn](https://www.goprawn.com/forum/allwinner-cams/14697-allwinner-v316/page3)
- **FEL, mentés, visszaállítás [KÖZÖSSÉGI]:**
  - A `sunxi-fel` (sunxi-tools) a 0x1816-os SoC ID-t felismeri. A V536/V316-támogatás javítása a fő ágban még folyamatban van (PR #254). [github](https://github.com/linux-sunxi/sunxi-tools/pull/254)
  - A `radioman82/v316-cam-unbrick` repó (Sunchip DV002 / Crosstour CT9000) 16 MB-os SPI-képet ad, írható CH341A-val (`flashrom`) vagy a `sunxi-fel -p spiflash-write` paranccsal. [github](https://github.com/radioman82/v316-cam-unbrick)
  - A `petesimon/allwinner-V316` repóban firmware-ek és jegyzetek vannak. [github](https://github.com/petesimon/allwinner-V316)
- **Firmware-képek formátuma:** IMAGEWTY (PhoenixSuit/LiveSuit). Kibontó eszközök: `imagewty-tool`, `apritzel/sunxi-fw`, `OpenixSuit`; háttéranyag a linux-sunxi „LiveSuit images” oldalán. [github](https://github.com/fuxdasec/imagewty-tool) [github](https://github.com/YuzukiTsuru/OpenixSuit) [linux-sunxi](https://linux-sunxi.org/LiveSuit_images) [github](https://github.com/apritzel/sunxi-fw/blob/main/sunxi-img.c)

## 5. A hálózati protokoll [KÖZÖSSÉGI, több független forrás egyezik]
Források: Jonas Köritz `actioncam/libipcamera` (Go, Apache-2.0; Campark ACT76, TecTecTec XPro2), [github](https://github.com/jonas-koeritz/actioncam) `zernovtechno/F60B-RTSP` (V3, `sdv` + `libaw_net.so`) [github](https://github.com/zernovtechno/F60B-RTSP) és a keowu „Lelouch” SJCAM-elemzés (`libaw_net_client`, „AVIOCTRL”). [keowu](https://keowu.re/posts/Lelouch--Reverse-Engineering-of-an-SJCAM-Action-Camera-with-proprietary-Android--based-firmware-and-Rewriting-a-completely-OpenSource-CFW)

**Keret:** `AB CD | len u16 | kind u32 | payload`, a 8 bájtos fejléc nem számít bele a hosszba. [blog.jonaskoeritz.de](https://blog.jonaskoeritz.de/2017/02/21/hacking-the-xpro2-action-camera/)
- A hossz bájtsorrendjében ellentmondanak a források: Köritz little-endiant ír, az F60B big-endiant. [blog.jonaskoeritz.de](https://blog.jonaskoeritz.de/2017/02/21/hacking-the-xpro2-action-camera/) [github](https://github.com/zernovtechno/F60B-RTSP) A keowu bejelentkezési dumpja (`AB CD 00 81 00 00 01 10` + 129 bájt) alapján a hossz **big-endian** (0x0081 = 129 = 64 + 64 + 1) [FELTÉTELEZÉS, bájtokból levezetve]. [keowu](https://keowu.re/posts/Lelouch--Reverse-Engineering-of-an-SJCAM-Action-Camera-with-proprietary-Android--based-firmware-and-Rewriting-a-completely-OpenSource-CFW)
- A keowu „frame type” mezői (0x0004, 0x0008, 0x0081 stb.) valószínűleg ugyanezek a hosszértékek. [keowu](https://keowu.re/posts/Lelouch--Reverse-Engineering-of-an-SJCAM-Action-Camera-with-proprietary-Android--based-firmware-and-Rewriting-a-completely-OpenSource-CFW)
- A hasznos adaton belüli skalárok little-endianek (pl. `uint32_LE`). [keowu](https://keowu.re/posts/Lelouch--Reverse-Engineering-of-an-SJCAM-Action-Camera-with-proprietary-Android--based-firmware-and-Rewriting-a-completely-OpenSource-CFW)

| Kód | Jelentés |
|---|---|
| 0x0110 / 0x0111 | bejelentkezés / elfogadás (64 bájt „admin” + 64 bájt „12345” + 1 bájt; az F60B szerint az utolsó bájt a videóport eltolása: **port = 6669 + payload[128]**) [blog.jonaskoeritz.de](https://blog.jonaskoeritz.de/2017/02/21/hacking-the-xpro2-action-camera/) [github](https://github.com/zernovtechno/F60B-RTSP) |
| 0x0112 / 0x0113 (a Köritz-blog táblázatában 0x1112 / 0x1113) | életjelkérés / válasz (a kamera kérdez; ha nincs válasz, bontja a kapcsolatot); a két forrás eltér, a pontos kódot kamerán kell ellenőrizni |
| 0x0114 / 0x0115 | UDP-keresés, broadcast a **21600-as vagy a 22600-as** portra; a válasz a sorozatszámot tartalmazza [blog.jonaskoeritz.de](https://blog.jonaskoeritz.de/2019/09/11/revisiting-cheap-action-cams/) |
| 0x01FF | élőkép indítása (8 bájtos adat) [blog.jonaskoeritz.de](https://blog.jonaskoeritz.de/2017/02/21/hacking-the-xpro2-action-camera/) |
| 0x02FF | élőkép leállítása (TUTK-kód, keowu) [throughtek](https://throughtek.cn/documentcenter/698.html) [github](https://github.com/miguelangel-nubla/videoP2Proxy/blob/master/include/AVIOCTRLDEFs.h) [keowu](https://keowu.re/posts/Lelouch--Reverse-Engineering-of-an-SJCAM-Action-Camera-with-proprietary-Android--based-firmware-and-Rewriting-a-completely-OpenSource-CFW) |
| 0xA001 / A003 / A005 | felvételi minőség / klip hossza / fotóminőség (indexalapú int) [keowu](https://keowu.re/posts/Lelouch--Reverse-Engineering-of-an-SJCAM-Action-Camera-with-proprietary-Android--based-firmware-and-Rewriting-a-completely-OpenSource-CFW) |
| 0xA011 | idő beállítása (32 bájtos `aw_cdr_set_time`) [keowu](https://keowu.re/posts/Lelouch--Reverse-Engineering-of-an-SJCAM-Action-Camera-with-proprietary-Android--based-firmware-and-Rewriting-a-completely-OpenSource-CFW) |
| 0xA025 / A026 | fájllista [blog.jonaskoeritz.de](https://blog.jonaskoeritz.de/2019/09/11/revisiting-cheap-action-cams/) |
| 0xA02A | SD-kártya ellenőrzése [keowu](https://keowu.re/posts/Lelouch--Reverse-Engineering-of-an-SJCAM-Action-Camera-with-proprietary-Android--based-firmware-and-Rewriting-a-completely-OpenSource-CFW) |
| 0xA034 / A035 | firmware- és konfigurációs adatok (a keowu szerint 152 bájtos konfigurációs válasz) [blog.jonaskoeritz.de](https://blog.jonaskoeritz.de/2019/09/11/revisiting-cheap-action-cams/) [keowu](https://keowu.re/posts/Lelouch--Reverse-Engineering-of-an-SJCAM-Action-Camera-with-proprietary-Android--based-firmware-and-Rewriting-a-completely-OpenSource-CFW) |
| 0xA038 / A039 | fénykép / fénykép elmentve [blog.jonaskoeritz.de](https://blog.jonaskoeritz.de/2019/09/11/revisiting-cheap-action-cams/) |
| 0xA03A / A03B | felvétel indítása vagy leállítása (a 4 bájtos adat első bájtja dönt) / elfogadva [blog.jonaskoeritz.de](https://blog.jonaskoeritz.de/2019/09/11/revisiting-cheap-action-cams/) |
| 0xA03E | hálózati kapcsolat állapota [keowu](https://keowu.re/posts/Lelouch--Reverse-Engineering-of-an-SJCAM-Action-Camera-with-proprietary-Android--based-firmware-and-Rewriting-a-completely-OpenSource-CFW) |

- **TUTK-kapcsolat [IGAZOLT, ThroughTek-dokumentáció]:** a 0x01FF a TUTK nyilvános `IOTYPE_USER_IPCAM_START` kódja, [github](https://github.com/miguelangel-nubla/videoP2Proxy/blob/master/include/AVIOCTRLDEFs.h) `SMsgAVIoctrlAVStream { u32 channel; u8 reserved[4]; }` struktúrával. [throughtek](https://throughtek.cn/documentcenter/698.html) Ez pontosan a 8 bájtos élőkép-indító adat. Az Allwinner-protokoll tehát a TUTK AVIOCTRL kódkészletét veszi át, saját TCP-kerettel. A TUTK `FRAMEINFO_t` keretfejlécének pontos szerkezetére nem találtam megbízható nyilvános forrást.
- **Videócsomagok:** Köritz (XPro2) szerint UDP-n jönnek, sorszám + típus + hossz fejléccel; 0x0001 = nyers H.264, 0x0002 = ezredmásodperc-számláló, amely egy képkocka-csoport végét jelzi. [blog.jonaskoeritz.de](https://blog.jonaskoeritz.de/2017/02/21/hacking-the-xpro2-action-camera/) [blog.jonaskoeritz.de](https://blog.jonaskoeritz.de/2017/02/21/hacking-the-xpro2-action-camera/) Az F60B szerint a tartalom Annex-B H.264. [github](https://github.com/zernovtechno/F60B-RTSP) **A 0xBCDE fejlécet egyetlen nyilvános forrás sem írja le.** Ez a K28-on saját megfigyelés; valószínűleg a V316-os firmware újabb keretezése [FELTÉTELEZÉS].
- **Egy kliens egyszerre:** minden tesztelt kamera csak egy klienst fogad (Köritz), [github](https://github.com/jonas-koeritz/actioncam) ezért az app az élőkép alatt is ugyanazon a TCP-kapcsolaton vezérel.
- **A K28 megfigyelt adatai egyeznek ezzel:** 0xABCD, 6666, 21600, 0x114/0x115, 0x1FF.

## 6. Más V316-os kamerák és appjaik [KÖZÖSSÉGI]
- **Ismert V316-os modellek:** HDKing Q6H, AT-Q37E és AT-Q40C (Ausek, IMX386), Crosstour CT9000 (Sunchip DV002), C1 kétkijelzős kamera, [alibaba](https://www.alibaba.com/product-detail/Allwinner-v316-4K-60fps-action-camera_62454914908.html) [sunsky-online](https://www.sunsky-online.com/p/SV0064B/C1-Dual-Screen-2.0-inch-1.3-inch-Screen-Anti-shake-4K-WiFi-Sport-Action-Camera-Camcorder-with-Waterproof-Housing-Case-Allwinner-V316-170-Degrees-Wide-Angle-Black-.htm) [hdking8](https://www.hdking8.com/product/34.html) [sport-cameras](https://www.sport-cameras.com/product/ultra_hd_allwinner_4k_60fps_12mp_ips_screen_action_camera_at-q40c.html) [github](https://github.com/radioman82/v316-cam-unbrick) valamint a „5K Pocket Cam” gimbalos sorozat (K28) XDV PRO appal. [m.media-amazon.com](https://m.media-amazon.com/images/I/A1jKtA8Bu4L.pdf) [eskytek](https://www.eskytek.com/products-detail-5072835) [hdking8](https://www.hdking8.com/product/9.html) Appjaik: XDV, XDV PRO, DVKING 4K, Wimius-XDV. [hdking8](https://www.hdking8.com/product/34.html) [dashcamtalk](https://dashcamtalk.com/forum/threads/hacking-q3h-allwinner-v3-camdroid.20507/page-13)
- **Protokoll-kompatibilis (V3-as, de ugyanaz a családja):** Campark ACT76, TecTecTec XPro2, SJCAM SJ4000 Air, Rekam A320/F60B, Q3H. [github](https://github.com/jonas-koeritz/actioncam) [github](https://github.com/keowu/sjcam) [github](https://github.com/zernovtechno/F60B-RTSP) [dashcamtalk](https://dashcamtalk.com/forum/threads/hacking-q3h-allwinner-v3-camdroid.20507/page-18) Akaso-, Apexcam-, Thieye-, Wolfang- és Dragon Touch-modellek V316-os voltáról **nincs megbízható forrásom**.
- **Következtetés:** a „sport DV + XDV-app” vonal közös `libaw_net` protokollja miatt egy jól paraméterezett profil (IP-cím, port, keresési port, bájtsorrend, videófejléc) sok kamerát lefedhet [FELTÉTELEZÉS].

## 7. Élőkép Androidon (MediaCodec)
- **Közvetlen MediaCodec + Surface (SurfaceView), ne ExoPlayer:** az ExoPlayer pufferel, és nyers socketfolyamhoz egyedi DataSource és Extractor kellene. A Media3 maradjon meg a lejátszásra.
- **Kis késleltetés:** `MediaFormat.KEY_LOW_LATENCY = 1` (API 30+). Bekapcsolva a dekóder „nem tart vissza több bemenetet/kimenetet, mint amennyit a szabvány megkövetel”. [developer.android.com](https://developer.android.com/reference/android/media/MediaCodec) [learn.microsoft.com](https://learn.microsoft.com/en-us/dotnet/api/android.media.mediacodec.parameterkeylowlatency?view=net-android-34.0) Érdemes `FEATURE_LowLatency` kodeket választani. [github](https://github.com/JakeChampion/lang/issues/19788) A kimeneti puffert azonnal rendereljük (`releaseOutputBuffer(i, true)`).
- **Keretezés:** az UDP-csomagokat sorszám szerint rakjuk össze. A hozzáférési egységeket Annex-B kezdőkód (`00 00 00 01`) szerint bontsuk, egy `queueInputBuffer` egy teljes képkocka legyen. [py4u](https://www.py4u.net/discuss/611990) Csomagvesztésnél dobjuk el a képkockát, és várjunk a következő IDR-re.
- **Indulás:** H.264-nél SPS (7) + PPS (8) → `csd-0`/`csd-1`. H.265-nél VPS (32) + SPS (33) + PPS (34) együtt → `csd-0`. Amíg nincs IDR (5, illetve 19/20), ne etessük a dekódert. A SPS-ből vegyük a felbontást, a 720p-s második stream a valószínű [FELTÉTELEZÉS].
- **Allwinner-sajátosság:** az alapértelmezett IDR-időköz 30 képkocka (napló). [blog.danman.eu](https://blog.danman.eu/hacking-wowme-u300q-car-camera-to-actually-work/) Ilyenkor induláskor legfeljebb kb. 1 s a fekete kép. Az SPS/PPS jöhet csak az IDR előtt; ezeket gyorsítótárazzuk, és újracsatlakozáskor adjuk újra a dekódernek.
- **Késleltetés:** egyes dekóderek H.264 Main/High profilnál 3–7 képkockát is visszatartanak, Baseline-nál kevesebbet (fejlesztői tapasztalat). [programmersought](https://www.programmersought.com/article/66031484014/)
- **Minta:** a `Consti10/LiveVideo10ms` (UDP-n érkező nyers H.264, MediaCodec, natív parszolás) jó architektúra-minta. [github](https://github.com/Consti10/LiveVideo10ms)
- **Hálózat:** a kamera wifijén nincs internet, ezért a socketeket `ConnectivityManager.bindProcessToNetwork`/`Network.bindSocket` segítségével kössük hozzá. A cleartext HTTP-hez (8082) `networkSecurityConfig`-kivétel kell 192.168.10.1-re.

## 8. RTSP, UVC, firmware-módosítás
- **RTSP:** a K28-on ki van kapcsolva. Az F60B-RTSP (V3) módosítás bizonyítja, hogy egy saját `rtspd` a 6666-os loopbacken bejelentkezve átveheti a videót (UDP 6670), és RTSP-n kiadhatja a 8554-es porton. [github](https://github.com/zernovtechno/F60B-RTSP) Ehhez **firmware-csere** kell. Kockázatmentes alternatíva a klienseoldali áthidalás: az app vagy egy PC-s eszköz (`actioncam rtsp`) maga ad RTSP-t. [github](https://github.com/jonas-koeritz/actioncam) [github](https://github.com/jonas-koeritz/actioncam)
- **UVC:** sok V3-as kamera USB-n „PC Camera” módot kínál (szabványos UVC, 720p30 MJPEG). [dashcamtalk](https://dashcamtalk.com/forum/threads/q6-action-camera-review.27926/) [dashcamtalk](https://dashcamtalk.com/forum/threads/v60s-action-camera-review.28169/) A V316-os SDK-ban van `sample_uvcout` [IGAZOLT, forráskód], de a K28 gyári menüjében ez **nem igazolt**. [bbs.aw-ol.com](https://bbs.aw-ol.com/user/jinxiangwzh/posts) USB-csatlakoztatással ellenőrizhető.
- **Firmware-módosítás kockázatai:**
  - Téglásodás. Kicsi a SPI flash, a K28-on 128 Mbit = 16 MB. [tvcmall](https://www.tvcmall.com/details/k28-5k-pocket-action-camera-outdoor-cycling-handheld-face-recognition-anti-shake-touch-sports-camera-sku6837000083a.html)
  - A gimbal- és szenzorbeállítások elvesztése.
  - Garancia és rádiós (CE-RED) megfelelőség. [tvcmall](https://www.tvcmall.com/details/k28-5k-pocket-action-camera-outdoor-cycling-handheld-face-recognition-anti-shake-touch-sports-camera-sku6837000083a.html)
  - **Visszaállítás:** előtte teljes SPI-mentés FEL-módban vagy CH341A-val (a linux-sunxi FEL SD-kártyás módszerével), majd visszaírás `sunxi-fel spiflash-write` paranccsal vagy `flashrom`-mal. [blog.danman.eu](https://blog.danman.eu/hacking-wowme-u300q-car-camera-to-actually-work/) [github](https://github.com/radioman82/v316-cam-unbrick)
  - **Javaslat:** az app ne igényeljen firmware-módosítást.

## 9. Jogi és biztonsági szempontok (röviden; nem jogi tanács)
- **2009/24/EK irányelv, 6. cikk:** a dekompilálás engedély nélkül megengedett, ha (a) jogosult felhasználó végzi, (b) az interoperabilitáshoz szükséges információ máshonnan nem érhető el, és (c) csak a szükséges részekre korlátozódik. [eur-lex.europa.eu](https://eur-lex.europa.eu/legal-content/MT/TXT/?uri=CELEX%3A32009L0024)
- **A megszerzett információ (6. cikk (2) bekezdés):** nem használható más célra, nem adható tovább, hacsak nem az interoperabilitáshoz kell, és nem használható lényegében hasonló program készítésére. [eur-lex.europa.eu](https://eur-lex.europa.eu/legal-content/MT/TXT/?uri=CELEX%3A32009L0024)
- **Magyarország:** a magyar átültetés az Szjt. 59. §-a; a szövegét e kutatásban nem ellenőriztem.
- **A gyakorlatban:** csak a protokollt dokumentáljuk és valósítsuk meg saját kóddal. Gyári `.so`-fájlt, kódrészletet vagy firmware-t ne terjesszünk. Jó jel, hogy a nyilvános tiszta implementációk (libipcamera, Apache-2.0) is így működnek. [blog.jonaskoeritz.de](https://blog.jonaskoeritz.de/2019/09/11/revisiting-cheap-action-cams/)
- **Ismert gyengeségek [KÖZÖSSÉGI/IGAZOLT]:**
  - Hardkódolt „admin/12345” a vezérlésben. [keowu](https://keowu.re/posts/Lelouch--Reverse-Engineering-of-an-SJCAM-Action-Camera-with-proprietary-Android--based-firmware-and-Rewriting-a-completely-OpenSource-CFW)
  - Titkosítatlan TCP/UDP/HTTP; a 8082-es port hitelesítés nélkül ad fájlokat.
  - Gyakori a gyári wifijelszó. Köritz 2017. február 21-i XPro2-elemzése szerint „The ADB-daemon is running as root by default”, és a sun8iw16-os Wowme U300Q-n is van root `adb shell` (root@tina).
  - A TUTK Kalay SDK-ban ott a CVE-2021-28372 (CVSS 8.3). A Mandiant kutatói (Valletta, Barzdukas, Franke) jelentették, 2021. augusztus 17-én hozták nyilvánosságra. UID-hamisítással a kapcsolat eltéríthető, és a Help Net Security szerint „affects ThroughTek's Kalay SDK versions below version 3.1.10”. Ez a felhős P2P-módot érinti. [thehackernews](https://thehackernews.com/2021/08/critical-throughtek-sdk-bug-could-let.html)
  - Az NVD 2026. július 20-án közzétett, a keowu „Lelouch” cikkére hivatkozó CVE-2026-52656 bejegyzése (CVSS 9.8, CWE-94) szerint: „An issue in SJCAM AllWinner Tech products SJ4000-Air V1.4C and before and Whitelabel based v.1.4C and before allows an attacker to execute arbitrary code via a crafted FEX file”. Ez tehát kódfuttatás egy kreált FEX-fájlon keresztül, nem egyszerű firmware-feltöltés.
- **Az app tennivalói:**
  - A kamerát kezeljük megbízhatatlan félként: minden hossz- és indexmezőt ellenőrizzünk, legyen pufferkorlát és időtúllépés.
  - Ne kapcsoljunk TUTK-felhőt.
  - Ne tegyük ki a kamerát más hálózatra.
  - Figyelmeztessük a felhasználót a wifijelszó megváltoztatására.

## Rangsorolt teendőlista a K28Cam apphoz
1. **Protokollréteg egységesítése (most):** egy keretkódoló/dekódoló `AB CD | len | kind`-hoz, konfigurálható bájtsorrenddel. Kezelje az életjelet (0x0112 → 0x0113, illetve a Köritz-blog szerinti 0x1112 → 0x1113; mindkettőt fogadja el, amíg kamerán el nem dől), és legyen egyetlen TCP-kapcsolat a vezérlésnek és az élőképnek.
2. **Kamerabeállítások (következő lépés, ezzel érdemes kezdeni):**
   - 0xA034 küldése, a 0xA035 válasz nyers mentése, és a mezők feltérképezése menübeállítás-váltással és diffeléssel.
   - Az indexalapú setterek tesztelése: 0xA001, 0xA003, 0xA005.
   - Csatlakozáskor időszinkron (0xA011) és SD-ellenőrzés (0xA02A).
   - A beállítás-UI legyen adatvezérelt (JSON-profil kameránként).
3. **Élőkép:**
   - A bejelentkezésnél a payload[128] mezővel válasszunk videóportot, majd jöhet a 0x01FF (channel = 0).
   - UDP-vétel a 6669 + n porton, a 0xBCDE fejléc dekódolása.
   - Annex-B összerakás, `MediaCodec` + `KEY_LOW_LATENCY` + `SurfaceView`; a H.264/H.265 eldöntése a NAL-típusokból.
4. **Kompatibilitás:** UDP-keresés párhuzamosan a 21600-as és a 22600-as portra; kameraprofilok (IP, portok, bájtsorrend, videófejléc, kodek); teszt a nyilvános libipcamera-parancsokkal.
5. **Opcionális:** UVC-mód vizsgálata USB-n; RTSP-továbbítás az appból. Firmware-módosítás nem kell.

**Valódi kamerán ellenőrizendő:**
- (a) A hossz bájtsorrendje a K28-on.
- (b) A 0xA035 válasz mérete és szerkezete (152 bájt-e).
- (c) Változtatja-e a payload[128] a videóportot.
- (d) A 0xBCDE fejléc mezői: sorszám, képkocka-határ, kodekjelző.
- (e) Az élőkép felbontása és kodekje, az IDR-időköz.
- (f) A 0x02FF leállítás és az életjel időzítése.
- (g) Van-e UVC-mód USB-n.
- (h) Vált-e a kamera üzemmódot (videó/fotó) parancsra, és ez melyik kód.

## Közvetlenül használható források
- Allwinner V316 termékismertető (PDF): https://www.allwinnertech.com/uploads/pdf/201908051552471b.pdf
- Allwinner V316-H termékoldal: https://www.allwinnertech.com/index.php?c=product&a=index&id=87
- Allwinner V536 ismertető (azonos lapka): https://www.allwinnertech.com/uploads/pdf/2019080515505713.pdf
- Lindenis V536 wiki (SDK, V5x6 adatlap, PhoenixSuit): http://wiki.lindeni.org/index.php/Lindenis_V536
- Default Sdvcam User Guide: http://files.lindeni.org/lindenis-v536/Documents/Lindenis/Default_Sdvcam_User_Guide.pdf
- eyesee-mpp v316 + sdvcam forrás: https://github.com/lindenis-org/lindenis-v536-softwinner
- linux-sunxi SoC-tábla (sun8iw16): https://linux-sunxi.org/Sunxi
- linux-sunxi LiveSuit-képek: https://linux-sunxi.org/LiveSuit_images
- sunxi-tools V536 PR (0x1816): https://github.com/linux-sunxi/sunxi-tools/pull/254
- V316 visszaállítás (Sunchip DV002): https://github.com/radioman82/v316-cam-unbrick
- V316-os firmware-ek, jegyzetek: https://github.com/petesimon/allwinner-V316
- GoPrawn V316-szál: https://www.goprawn.com/forum/allwinner-cams/14697-allwinner-v316/page3
- IMAGEWTY-eszköz: https://github.com/fuxdasec/imagewty-tool
- libipcamera (Go, protokoll, Apache-2.0): https://github.com/jonas-koeritz/actioncam
- F60B-RTSP (sdv/libaw_net, RTSP-mod): https://github.com/zernovtechno/F60B-RTSP
- XPro2-protokoll blog: https://blog.jonaskoeritz.de/2017/02/21/hacking-the-xpro2-action-camera/
- keowu SJCAM/AVIOCTRL elemzés: https://keowu.re/posts/Lelouch--Reverse-Engineering-of-an-SJCAM-Action-Camera-with-proprietary-Android--based-firmware-and-Rewriting-a-completely-OpenSource-CFW
- Wowme U300Q (sun8iw16, sdvcam) blog: https://blog.danman.eu/hacking-wowme-u300q-car-camera-to-actually-work/
- TUTK IO-parancsok (0x01FF): https://throughtek.cn/documentcenter/698.html
- Android MediaCodec (low latency): https://developer.android.com/reference/android/media/MediaCodec
- LiveVideo10ms (alacsony késleltetésű minta): https://github.com/Consti10/LiveVideo10ms
- 2009/24/EK irányelv (HU): https://eur-lex.europa.eu/legal-content/HU/TXT/PDF/?uri=CELEX%3A32009L0024
- K28 kereskedői adatlap: https://www.tvcmall.com/details/k28-5k-pocket-action-camera-outdoor-cycling-handheld-face-recognition-anti-shake-touch-sports-camera-sku6837000083a.html

## Korlátok
- A K28 gyártói adatai kereskedői forrásból származnak, gyártói adatlap nincs.
- A V316 teljes felhasználói kézikönyve nem nyilvános, csak a V5x6 adatlap.
- A 0xBCDE videófejlécre és a TUTK `FRAMEINFO_t` szerkezetére nincs nyilvános forrás.
- A V533/V553-ra és több márka (Akaso, Apexcam stb.) lapkájára nem találtam megbízható adatot.
