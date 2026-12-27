# Új nyelv hozzáadása

A feliratok a `k28cam/locales` mappában vannak, nyelvenként egy JSON-fájlban. A fájl neve a nyelv kétbetűs kódja, például `de.json`. Kódot nem kell módosítani, a program magától felismeri az új fájlt.

1. Másold le az `en.json` fájlt az új nyelv kódjával, és fordítsd le a jobb oldali szövegeket.
2. A bal oldali kulcsokat és a kapcsos zárójeles részeket, például `{host}`, hagyd változatlanul.
3. Próbáld ki: `python -m k28cam test --lang de`
4. Futtasd a teszteket: `python -m unittest`

A fordítás lehet hiányos. Ami kimarad, angolul jelenik meg. A magyar és az angol mindig teljes, ezt teszt ellenőrzi.

## Android

Másold le az `android/app/src/main/res/values/strings.xml` fájlt egy `values-<nyelvkód>` mappába, például `values-de`, és fordítsd le. Az app nyelvválasztójába magától bekerül. Itt is angolul jelenik meg, ami kimarad.
