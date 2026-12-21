# Consumer manifest configuration

Choose each override only when neither your application nor an enabled biometric route needs
the feature. Library defaults retain legacy/OEM compatibility. Add `xmlns:tools="http://schemas.android.com/tools"`
to your application's `<manifest>` when using these overrides, then inspect the merged manifest.

| Declaration | Used by | Condition for removal |
| --- | --- | --- |
| `INTERNET`, `ACCESS_NETWORK_STATE` | Connectivity checks, translation fallback, dataset downloads | No application/SDK networking or OS network inspection needs these permissions |
| `CAMERA` | Legacy/OEM and software camera authentication routes | No selected route or application feature uses the camera |
| `WAKE_LOCK` | Legacy Facelock | No selected legacy route or other feature acquires a wake lock |
| `POST_NOTIFICATIONS` | Optional under-display authentication notification | Notifications are unused; `setEnabledNotification(true)` is not enabled |

## Offline library

Set `dev.skomlach.common.NETWORK_ENABLED=false` as shown in the [common network policy](../common/README.md#localization-and-network-policy).
This prevents HTTP downloads, online translation and connectivity probes even though the permission declarations remain merged.
Only when the whole application can also omit these permissions, add the following under `<manifest>`:

```xml
<uses-permission android:name="android.permission.INTERNET" tools:node="remove" />
<uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" tools:node="remove" />
```

The library policy does not disable traffic initiated by another SDK or by application code.
Localhost hook-detection sockets also remain active. Removing `INTERNET` can prevent those
socket checks; retain the permission when that detection capability is required.

## Camera, Facelock and notifications

These are independent overrides under `<manifest>`; include only the lines for unused features:

```xml
<uses-permission android:name="android.permission.CAMERA" tools:node="remove" />
<uses-permission android:name="android.permission.WAKE_LOCK" tools:node="remove" />
<uses-permission android:name="android.permission.POST_NOTIFICATIONS" tools:node="remove" />
```

Removing a declaration does not remove the associated provider. Keep selected routes and their
permission requirements consistent. Notifications remain disabled by default in the builder.

## Lockouts across reboot

The library no longer requests boot permissions or registers a manifest boot receiver.
The runtime unlock listener handles temporary lockouts. Permanent lockouts survive
reboot until an authorized reset. Startup can resume an interrupted credential reset,
but a known change of boot invalidates the pending operation.

On Android 15+ the library checks the system's last successful device credential
when reading a permanent lockout. It clears only records older than that PIN,
pattern or password confirmation. Hardware and custom provider records are
evaluated independently. Neither a boot nor an unlock broadcast proves a credential.
On older Android versions, for legacy records without timing information, or
when the system cannot provide evidence, use the explicit device credential flow.

After an offline reboot the clock uses the last HTTPS sample plus current uptime.
It cannot account for the interval between the sample and shutdown or time powered off.
A fresh HTTPS sample restores accurate UTC. Before the first sample, the device clock
is still used. Security timers use elapsed time independently of these UTC estimates.
