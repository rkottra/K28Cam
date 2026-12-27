#!/bin/sh
# Telepíti az appot, lefuttatja a teljes próbát, és elmenti a képernyőképeket.
set -u
app=io.github.rkottra.k28cam
mkdir -p kepek
adb install -r apk/debug/app-debug.apk || exit 1
adb install -r apk/androidTest/debug/app-debug-androidTest.apk || exit 1
adb logcat -c
adb shell am instrument -w $app.test/androidx.test.runner.AndroidJUnitRunner | tee kepek/eredmeny.txt
adb pull /sdcard/Android/data/$app/files/. kepek/
adb logcat -d -v raw > kepek/naplo.txt
# Hibánál a képernyő szövegei, összeomlásnál a hibaüzenet.
adb logcat -d -v tag | grep -E "K28proba|AndroidRuntime" | head -n 1500
grep -q "^OK (" kepek/eredmeny.txt
