# Eszközprofilok

Egy profil egy JSON-fájl. A beépítettek a `k28cam/profiles` mappában vannak.

| Mező | Jelentés |
| --- | --- |
| `id` | rövid azonosító, ezt várja a `-p` kapcsoló |
| `name` | megjelenő név |
| `adapter` | az illesztőmodul neve, most: `http_sqlite` |
| `host`, `http_port` | a kamera címe és portja |
| `timeout` | időkorlát másodpercben |
| `retries` | ennyiszer próbálkozik újra sikertelen kérés után |
| `wifi_name_prefix` | a kamera wifijének neve ezzel kezdődik; az androidos app ez alapján keresi |
| `bind_address` | a gép saját címe a kamera wifijén; üresen a program választ |
| `options` | az illesztőmodul saját beállításai |

## A `http_sqlite` beállításai

| Mező | Jelentés |
| --- | --- |
| `identity_path` | ebből ismeri fel a kamerát; kötelező |
| `info_paths` | hasznos, de nem kötelező fájlok |
| `language_path`, `language_codes` | a kamera nyelvi fájljai; hiányuk nem hiba |
| `database_paths` | a fájllista lehetséges helyei, sorrendben |
| `media_tables` | a felvételek táblái, a legújabb elöl |
| `path_column` | az útvonal oszlopának neve, vagy a sorszáma nullától |
| `media_prefixes` | a letöltési utak lehetséges eleje, sorrendben |
| `thumbnail_path` | a bélyegképek helye; `{name}` a fájl neve kiterjesztés nélkül, `{suffix}` a mappához tartozó jel; elhagyható |
| `preview_video_path` | a videók kis felbontású előnézetének helye; elhagyható, hiányában az eredeti videót játssza le |
| `mode_column` | a felvételi mód oszlopa a fájllistában; elhagyható |
| `original_first_modes` | azok a módok, amelyeknél az eredeti videó indul az előnézet helyett; a K28-nál a lassított és a gyorsított |
| `control_protocols` | a távkioldó lehetséges útjai, sorrendben: `tutk`, `tcp`; nélküle nincs távkioldó |
| `tutk_port`, `tutk_user`, `tutk_password` | a TUTK-kapcsolat keresőportja és gyári bejelentkezése |
| `control_port`, `control_search_port`, `control_user`, `control_password` | ugyanez a régebbi, TCP-s vezérléshez, például 6666 és 21600 |
| `setting_keys_path` | a kamera beállításainak listája módonként; a feliratok a `language_path` angol fájljából jönnek |
| `photo_thumbnail_path` | a fotók bélyegképének helye, ha a videókétól eltér; a K28-on `.jpg` a kiterjesztése |
| `thumbnail_suffixes` | mappánként a fotók bélyegképének jele; videónál üres |

A wifi jelszavát ne írd a profilba. Ismeretlen mezőre a program hibát jelez, így az elírás nem marad rejtve.
