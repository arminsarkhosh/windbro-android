# WindBro for Android (port)

Android port of [rasool-mrr/windbro](https://github.com/rasool-mrr/windbro) (GPL-3.0-or-later).
It routes the whole device through Windscribe's HTTPS proxy servers (port 443) using the
sing-box engine, via Android's `VpnService`.

## Layout

```
app/src/main/java/com/example/windbro/
  api/WindscribeApi.kt        port of windscribe_api.py (login, session, server list, credentials)
  secure/SecretStore.kt       port of secrets_store.py (EncryptedSharedPreferences, Android Keystore)
  ui/CaptchaDialog.kt         port of captcha.py (slider puzzle, the user drags the piece)
  ui/AppViewModel.kt          sign-in, captcha flow, restore saved session, sign out (from ui.py)
  ui/MainActivity.kt          Jetpack Compose UI: sign in, server list, connect
  vpn/SingBoxConfig.kt        port of config_builder.py (sing-box 1.12+ JSON)
  vpn/WindBroVpnService.kt    VpnService + libbox engine, foreground notification, kill switch
  WindBroApp.kt               Application class
```

## Build steps

1. **Get the engine.** Download `libbox.aar` from the sing-box Android release
   (the SagerNet/sing-box releases on GitHub) and put it in `app/libs/libbox.aar`.
   The `Libbox` / `PlatformInterface` calls in `WindBroVpnService.kt` must match that
   AAR version. Check its class signatures and adjust the marked lines.
2. Open the `WindBroAndroid` folder in Android Studio (Ladybug or newer), let Gradle sync,
   then Run on a device with Android 8.0 (API 26) or newer.

## Sign-in flow (same as the Windows app)

1. Enter username and password (and the 2FA code if you use it). The password is kept in
   memory only while signing in.
2. If Windscribe asks for the slider puzzle, it is shown. You drag the piece into the gap
   yourself. It is never solved automatically. The drag trail is sent with the session.
3. The session and proxy credentials are saved encrypted. On the next launch the app
   restores them, and retries a few times if the network is not ready yet.
4. Sign out deletes the saved data and the server-side session.

## Not done yet (known gaps)

- **Server ping / "Best servers":** the Windows app ping-checks all servers and sorts them
  fastest first. Not ported yet. Servers are listed in API order.
- **Failover/reconnect:** the Windows app restarts the engine if it dies. On Android the
  service stops and the system drops the VPN. Add a supervisor if you want auto-restart.
- **Domain cache:** the Windows app remembers which Windscribe domain worked. Not persisted
  on Android yet.
- **Libbox wiring:** `openTun`, `autoDetectInterfaceControl`, and the other
  `PlatformInterface` methods were written against the typical API and have not been
  compiled here. Expect small fixes when you build.
- **Not compiled or tested:** this code was written without an Android SDK, so it has not
  been built or run on a device. Captcha drag behaviour should be checked on a real phone.

## Notes

- UDP is blocked by design (HTTPS proxies carry TCP only), same as Windows.
- This uses Windscribe's private client API with your own account. It can break when
  Windscribe changes it, and Windscribe's terms of service may restrict it.
