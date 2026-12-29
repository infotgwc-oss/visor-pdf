#!/bin/bash
# Prepara un móvil simulado con fotos en sus carpetas, pasa las pruebas y recoge las capturas.
A=app/src/androidTest/assets
adb shell settings put secure immersive_mode_confirmations confirmed
adb shell settings put global hide_error_dialogs 1
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
adb shell settings put secure show_ime_with_hard_keyboard 1
W="/sdcard/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images"
# el almacenamiento tarda en estar listo después de arrancar
for i in $(seq 60); do adb shell "mkdir -p /sdcard/DCIM/Camera && touch /sdcard/DCIM/Camera/.listo && rm /sdcard/DCIM/Camera/.listo" && break; sleep 2; done
adb shell "mkdir -p /sdcard/DCIM/Camera /sdcard/Pictures/Screenshots '$W'"
for i in 1 2 3 4 5 6; do adb push $A/camara1.jpg $A/camara2.jpg /sdcard/DCIM/Camera/ && break; sleep 5; done
for i in 1 2 3 4 5 6; do adb push $A/captura1.png /sdcard/Pictures/Screenshots/ && break; sleep 5; done
for i in 1 2 3 4 5 6; do adb push $A/wasap1.jpg "$W/" && break; sleep 5; done
if [ "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" -ge 29 ]; then
  adb shell content call --method scan_volume --uri content://media --arg external_primary
else
  for f in DCIM/Camera/camara1.jpg DCIM/Camera/camara2.jpg Pictures/Screenshots/captura1.png "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/wasap1.jpg"; do
    adb shell "am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d 'file:///sdcard/${f// /%20}'"
  done
fi
sleep 5
adb shell ls -l /sdcard/DCIM/Camera /sdcard/Pictures/Screenshots "'$W'"
adb logcat -c
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell "cmd locale set-app-locales es.carlos.documentos --locales es-ES" || true
adb shell am instrument -w es.carlos.documentos.test/androidx.test.runner.AndroidJUnitRunner | tee salida/pruebas.txt
adb logcat -d -s VISOR AndroidRuntime:E > salida/log.txt
adb pull /sdcard/Download/shots salida/ || true
grep -q "^OK (" salida/pruebas.txt
