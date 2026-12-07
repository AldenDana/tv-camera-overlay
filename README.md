<p align="center"><img src="docs/banner.png" width="420" alt="Camera Overlay"></p>

# Camera Overlay for Android TV

A small picture-in-picture camera window that floats over whatever is playing on an Android TV / Google TV box. I built it as a baby monitor: the TV keeps playing, the camera sits in a corner, and you hear both.

- **Mixed sound.** The camera's audio plays *with* the TV app's audio. The TV app is not paused or ducked.
- **Own camera volume**, 0–200 % (above 100 % boosts quiet cameras), set from the remote.
- **Low delay.** A small buffer (about 250 ms by default), and if Wi-Fi makes it fall behind, it plays slightly faster until it is live again.
- **Always live.** Leave it open, turn the TV off, turn it on later: the window comes back with a fresh, live picture, never a frozen frame. It also reconnects by itself if the picture stops or the camera drops.
- **One remote button.** Short press shows or hides the camera. Long press opens the camera volume; change it with Left / Right.
- **Home Assistant control** over a tiny HTTP API (show the camera when the doorbell rings, for example).
- No title bar or info text over the picture unless you turn them on.

It plays RTSP streams (H.264 video, AAC audio; H.265 if your box can decode it). HLS and MJPEG are not supported.

## Install

1. Download `camera-overlay-<version>.apk` from [Releases](../../releases).
2. Sideload it on the TV, for example with `adb install camera-overlay-1.0.0.apk` or the *Downloader* / *Send Files to TV* apps.
3. Open **Camera Overlay** from the apps row and:
   - press **Allow display over other apps** and turn it on;
   - enter the **stream address** (see below) and press **Save**;
   - press **Show camera** to check the picture.
4. For the remote button, turn on **Settings > Accessibility > Camera Overlay**. Then, in the app, press **Remote button** and press the button you want to use (a spare one such as a colour, app or "Live" button; the navigation buttons are refused).

Some boxes hide the Accessibility settings. You can turn the service on with adb instead (this replaces the list of enabled services, so add any others you use after a `:`):

```sh
adb shell settings put secure enabled_accessibility_services com.alden.campip/com.alden.campip.KeyService
adb shell settings put secure accessibility_enabled 1
```

Requires Android 9 or newer. Tested on a Google TV box running Android 14.

## The stream address

Any RTSP URL works. With Home Assistant, the easiest is a [go2rtc](https://github.com/AlexxIT/go2rtc) restream (go2rtc add-on or standalone), so the camera only serves one connection:

```
rtsp://<home-assistant-ip>:8554/<stream name>
```

You can also use the camera's own RTSP URL, e.g. `rtsp://user:password@192.168.1.20:554/stream1`. Prefer the camera's sub-stream (640×480 or 720p): the window is small and a smaller stream starts faster.

## Home Assistant

The app listens on port **8766** on the TV. Add to `configuration.yaml`:

```yaml
rest_command:
  tv_camera_show:
    url: "http://192.168.1.30:8766/show"
  tv_camera_hide:
    url: "http://192.168.1.30:8766/hide"
  tv_camera_toggle:
    url: "http://192.168.1.30:8766/toggle"
  tv_camera_volume:
    url: "http://192.168.1.30:8766/volume?level={{ level }}"
```

(Replace `192.168.1.30` with the TV's address; a DHCP reservation for the TV helps.)

Example: show the front door camera on the TV when someone rings.

```yaml
automation:
  - alias: "Doorbell on the TV"
    triggers:
      - trigger: state
        entity_id: binary_sensor.doorbell
        to: "on"
    actions:
      - action: rest_command.tv_camera_show
      - delay: "00:01:00"
      - action: rest_command.tv_camera_hide
```

### HTTP API

All `GET`, all reply with the current status as JSON.

| Path | What it does |
|---|---|
| `/show`, `/hide`, `/toggle` | Open or close the camera window |
| `/status` | `{"showing":true,"volume":100,"bufferMs":260,"state":"playing",...}` |
| `/volume?level=0..200`, `/volume/up`, `/volume/down` | Camera sound level in % |
| `/size?s=0..2` | Small, medium, large |
| `/corner?c=0..3` | Top left, top right, bottom left, bottom right |
| `/stats?on=0\|1` | Delay info on the window |
| `/target?ms=100..2000` | Delay target |
| `/url?u=<url-encoded address>` | Change the stream |
| `/trigger?code=<Android key code>` | Set the remote button without the remote |

**The API has no password.** Anyone on your network can show the camera window on the TV or change its stream. Keep it on a trusted network and never forward port 8766 from your router.

## Notes

- If the window is black but you hear the sound, your box draws video on a hardware plane the overlay can't see through. This app renders into a `TextureView` for that reason; please open an issue with your box model if you still see black.
- The window never takes focus, so the remote keeps controlling the app underneath. While the volume bar is open, Left / Right / OK / Back go to the camera instead; any other button closes it.
- The TV's own volume still controls everything; the camera volume is relative to it.

## Building

```sh
./gradlew assembleRelease
```

JDK 17 is downloaded by Gradle if you don't have one. Without a signing key the release build is signed with the debug key, which is fine for sideloading your own build. To sign with your own key, point `CAMPIP_SIGNING` at a properties file with `storeFile`, `storePassword`, `keyAlias` and `keyPassword`.

## License

MIT, see [LICENSE](LICENSE).
