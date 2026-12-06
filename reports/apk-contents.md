# APK contents

Built by scripts/build-apk.sh (2026-12-06), inspected with aapt2 and unzip.

Size: 43M, ABI: arm64-v8a only, models and ONNX Runtime bundled.

## Manifest
```
package: name='ocria.app' versionCode='1' versionName='1.0' platformBuildVersionName='13' platformBuildVersionCode='33' compileSdkVersion='33' compileSdkVersionCodename='13'
sdkVersion:'24'
targetSdkVersion:'33'
application: label='OCRia nano' icon=''
```

## Permissions
```
package: ocria.app
```

No permissions are declared: parsing is entirely offline and nothing leaves the device.

## Packaged entries
```
assets/models/det.onnx                             347580
assets/models/router.onnx                          159029
assets/models/tablenet.onnx                      17182635
assets/samples/receipt-scan.png                     43363
assets/samples/sample.pdf                           18810
assets/samples/scanned-table.jpg                   222610
classes.dex                                       2941076
lib/arm64-v8a/libonnxruntime.so                  34208680
lib/arm64-v8a/libonnxruntime4j_jni.so              122576
```
