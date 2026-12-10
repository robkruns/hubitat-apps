# Devices Left On Alert

A [Hubitat Elevation](https://hubitat.com) app that checks the switches, lights and outlets you choose at a set time each day and emails you a list of any that are still on.

Example alert:

```
Subject: 2 devices still on at 10:00 PM

These 2 devices were still on at 10:00 PM:
- Garage Outlet
- Kitchen Light
```

By default the app only reads each device's `switch` attribute and never turns anything off. You can opt in to a ["Turn these off" link](#turn-these-off-link) in the alert.

Devices whose on/off state can't be read are listed separately ("Couldn't tell whether this device was on or off") and also trigger the alert, so a broken device is never reported as off.

## Requirements: an email notification device

The app sends its alert to any **notification device** (`capability.notification`), so you need one that sends email:

1. On hub version 2.5.0.157 or later, use Hubitat's built-in [Email Notification driver](https://docs2.hubitat.com/en/devices/email-notification), which also supports the subject line. On older hubs, install an email notification driver from the Hubitat community (search for "SMTP" or "SendGrid" on [community.hubitat.com](https://community.hubitat.com) or in Hubitat Package Manager).
2. Create a virtual device that uses that driver and enter your email settings and address.
3. Test it from the device page (**Device Notification** command) and confirm the email arrives.

Any other notification device (Hubitat mobile app, Pushover, etc.) also works, and you can pick more than one. Some services limit message length (Pushover allows 1,024 characters), so a very long list may be cut off there.

## Install

1. In the Hubitat web UI go to **Apps Code** → **New App**.
2. Paste the contents of [`DevicesLeftOnAlert.groovy`](DevicesLeftOnAlert.groovy) and click **Save**.
3. Go to **Apps** → **Add User App** → **Devices Left On Alert**.
4. Fill in the settings below and click **Done**.

You can install the app more than once, e.g. one instance for lights at 11 PM and another for the garage heater at 9 AM on weekdays.

## Settings

| Setting | What it does |
| --- | --- |
| Devices to check | Switches, lights, outlets — anything with the Switch capability. |
| Check time | When to check each day. Default 10:00 PM (hub time zone). |
| Only on these days | Limit the check to certain days. Empty means every day. |
| Notification device(s) | Where the alert goes — pick your email device. |
| Put the result in the email subject | On by default. Sets the subject to e.g. "2 devices still on at 10:00 PM" by starting the message with `Subject: …,`, which Hubitat's built-in Email Notification driver understands. Turn it off if another notification device (e.g. Pushover) shows the "Subject:" text. |
| Include a 'Turn these off' link in the alert | Adds a link to turn off the devices listed as on. Off by default. Needs OAuth (see below). |
| Photo or GIF URL for the confirmation page | Shown when the link option is on. Pre-filled with the bundled `lights-left-on.gif`; replace with any public `https://` image URL or clear to hide. |
| Also notify when everything is off | Send an "all off" message too. Off by default, so you only hear about problems. |
| Run check now | Runs the check immediately and sends the alert if anything is on. |
| Enable debug logging | Logs each device's state. Turns itself off after 30 minutes. |

The page shows the result of the last check.

## "Turn these off" link

With this setting on, alerts that list devices still on end with:

```
------------------------------
Turn these off (you'll be asked to confirm):
https://cloud.hubitat.com/api/<hub id>/apps/<app id>/turnOff?access_token=…&check=…
```

Opening the link checks each device's current state and shows pre-checked checkboxes for anything still on, plus a **Turn off selected** button. Uncheck any device you want to leave on before pressing the button. Devices that were already turned off since the alert was sent are listed separately under **Already off**. Nothing is turned off until you press the button, so email security scanners that open links can't turn your devices off.

- **Setup:** in **Apps Code**, open Devices Left On Alert, click **OAuth** → **Enable OAuth in App** → **Update**, then **Save**. Then open the app, turn on the setting and click **Done**. Until OAuth is on, the app page shows a warning and alerts are sent without the link.
- **Optional photo or GIF:** pre-filled with the bundled `lights-left-on.gif` (served from GitHub once merged to `main`). You can swap it for any public `https://` image or GIF URL in **Photo or GIF URL for the confirmation page**, or clear the field to hide it, then click **Done**. Because the link opens through `cloud.hubitat.com`, the URL must be reachable from your phone or browser (not a local-only LAN address if you open it away from home).
- **What it turns off:** only the devices you leave checked from the ones listed as on in that alert. Devices with an unknown state at alert time aren't included.
- **Expiry:** only the link from the most recent check works. Every check makes older links expire, including **Run check now**.
- **Security:** anyone who has the email can use the link. It can only turn off the listed devices.

## Troubleshooting

- **No email:** check **Logs** for `Devices Left On Alert` lines. If the check ran and found devices on, the problem is the email device — test it from its device page.
- **"This link has expired":** a newer check ran after that email was sent. Use the link in the latest alert.
- **Check didn't run:** open the app and click **Done** to re-create the schedule. Make sure the hub's time zone is right under **Settings** → **Location and Modes**.
