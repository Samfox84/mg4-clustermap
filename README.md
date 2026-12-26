# Cluster Map (MG4 SWI68)

A clean-sheet background app. No centre-screen UI at all — it just paints a full-screen map with a
live location marker on the **instrument cluster**, fed by the car's own GPS. No phone, no CarPlay.

## How it works
- `MainActivity` is invisible: tapping the icon starts the service and finishes immediately.
- `ClusterService` (foreground service, also auto-starts on boot) finds the cluster — the first
  secondary Presentation display — and shows `ClusterPresentation` on it.
- `ClusterPresentation` is a full-screen WebView loading `app/assets/map/index.html` (Leaflet).
- GPS comes from `LocationManager` (platform signature self-grants location); each fix is pushed to
  the page via `setPos(lat,lon)`.
- Nothing is ever drawn on the main head-unit screen.

## Map tiles
`app/assets/map/index.html` shows online OpenStreetMap by default, with an **offline** raster layer on
top (`app/assets/map/tiles/{z}/{x}/{y}.png`) — drop pre-rendered tiles there for your area and they win
over the online layer, so it keeps working with no signal. Say which area and I'll bake the tile pack.

## Build
```
./build.sh
```
Reuses the `mg4-calm-launcher` toolchain + `keys/platform.p12` if this sits next to it. Platform signature
is required (cluster Presentation + location self-grant). Output: `build/ClusterMap-<VERSION_NAME>.apk`.

## To verify on the car
`ClusterService` logs every display it sees (`adb logcat -s ClusterMap`). If it picks the wrong screen,
that log tells us which display id is the real cluster and we pin it.
