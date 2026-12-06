# hubitat-device-health

**Device Health Monitor** is a Hubitat Elevation user app. Once a day it checks your devices and sends one summary notification listing:

- **Low battery**: battery devices below your threshold
- **Battery unknown**: battery devices reporting no battery value
- **No activity**: devices that haven't reported anything within your inactivity window

Example notification:

```
Device Health Monitor
Low battery (1): Garage Door 18%
No activity in 24h (1): Porch Motion - last seen Dec 3, 2026 7:15 PM
```

The app is read-only. It only reads battery levels and last-activity times, and it never sends commands to the devices it monitors.

## Install

1. In the Hubitat web UI, go to **Apps Code > New App**.
2. Paste the contents of [`DeviceHealthMonitor.groovy`](DeviceHealthMonitor.groovy) and click **Save**. Because this repo is private, open the file on GitHub, click **Raw**, and copy everything. Hubitat's **Import** button can't fetch files from private repos.
3. Go to **Apps > Add User App > Device Health Monitor**.
4. Choose your settings (see below) and click **Done**.

## Settings

| Setting | Default | Notes |
|---|---|---|
| Battery devices to watch | none | Devices with the Battery capability |
| Devices to check for activity | none | Any devices |
| Low battery threshold (%) | 25 | Reported when the battery is below this |
| Inactivity threshold (hours) | 24 | Reported when the device has been quiet longer than this; devices that have never reported count as inactive |
| Daily check time | 8:00 AM | Click **Done** to apply a change |
| Notification device(s) | none | For example the Hubitat mobile app device for your phone |
| Only notify if there's a problem | on | When off, healthy days send "all devices OK" |
| Enable debug logging | off | Turns itself off after 30 minutes. Click **Done** to apply a change |

All other settings save as soon as you change them.

## Test it

1. Open the app and click **Run check now**. The check runs immediately, and the page shows the latest report and the time it ran.
2. To force a notification, temporarily set the low battery threshold to 99. Set it back afterwards.
3. Check **Logs**. Each run writes a "Device Health Monitor report" line.
4. To confirm the daily schedule, open the app's info page (the gear icon). `dailyCheck` should appear under **Scheduled Jobs**.

## Troubleshooting

- **No notification on your phone:** open the phone's device under **Devices** and use **Device Notification** to send a test message. If it doesn't arrive, make sure notifications are allowed for the Hubitat app in your phone's settings, then log out of the Hubitat app and back in. Also make sure the right device is selected under "Notification device(s)".
- **"All devices OK" but you expected a problem:** check the thresholds. A battery is reported only when it is strictly below the threshold.
- **Long reports:** notifications are limited to 1,024 characters, which is Pushover's limit. Longer reports are cut short and end with "…and N more". The app page always shows the full report.
