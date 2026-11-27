# Builds the debug APK and runs the sync engine self-test on the connected phone.
# Uses (and removes) /sdcard/Download/gitdroid-selftest and /data/local/tmp/gitdroid-selftest*.
$ErrorActionPreference = 'Stop'
$adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
& "$PSScriptRoot\gradlew.bat" -p $PSScriptRoot --project-cache-dir "$env:LOCALAPPDATA\gitdroid-build\gradle-cache" :app:assembleDebug
if ($LASTEXITCODE) { exit $LASTEXITCODE }
& $adb push "$env:LOCALAPPDATA\gitdroid-build\app\outputs\apk\debug\app-debug.apk" /data/local/tmp/gitdroid-selftest.apk
& $adb shell "CLASSPATH=/data/local/tmp/gitdroid-selftest.apk app_process /system/bin dev.gitdroid.SelfTestKt /sdcard/Download/gitdroid-selftest /data/local/tmp/gitdroid-selftest"
$result = $LASTEXITCODE
& $adb shell rm -f /data/local/tmp/gitdroid-selftest.apk
exit $result
