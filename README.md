name: Build APK
on:
  push:
  workflow_dispatch:
jobs:
  build:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
      - name: Arrange files into Android project layout
        run: |
          mkdir -p app/src/main/java/com/example/frameline
          mkdir -p app/src/main/res/layout app/src/main/res/values app/src/main/res/drawable
          mv MainActivity.kt Overlays.kt AutoFitTextureView.kt app/src/main/java/com/example/frameline/
          mv activity_main.xml app/src/main/res/layout/
          mv styles.xml app/src/main/res/values/
          mv chip_bg.xml chip_bg_active.xml record_idle.xml record_active.xml focus_ring.xml app/src/main/res/drawable/
          mv AndroidManifest.xml app/src/main/
          mv app-build.gradle app/build.gradle
      - uses: actions/setup-java@v4
        with:
          distribution: temurin
          java-version: '17'
      - uses: gradle/actions/setup-gradle@v4
        with:
          gradle-version: '8.7'
      - name: Build debug APK
        run: gradle assembleDebug --no-daemon
      - uses: actions/upload-artifact@v4
        with:
          name: Frameline-debug-apk
          path: app/build/outputs/apk/debug/*.apk
