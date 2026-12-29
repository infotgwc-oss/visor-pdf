i(){ echo "INST $1: $(adb install "$2" 2>&1 | tr '\n' ' ')"; }
echo "INST Android $(adb shell getprop ro.build.version.release)"
i "3.0 en limpio" n30.apk; adb uninstall es.carlos.visorpdf
i "v13 en limpio" v13.apk
i "3.0 encima de v13" n30.apk
i "3.1 con v13 puesta" n31.apk
i "3.1 encima de 3.1" "-r n31.apk" ; adb install -r n31.apk
adb shell am start -W -n es.carlos.documentos/es.carlos.visorpdf.MainActivity
sleep 4; echo "INST abierta: $(adb shell pidof es.carlos.documentos)"
adb logcat -d -s AndroidRuntime:E | tail -20
adb shell pm list packages | grep carlos
