# Garage Door Alert

A [Hubitat Elevation](https://hubitat.com) app that emails you if a garage door is left open. It supports two independently configurable checks:

1. **Scheduled daily check** (default 9:30 PM, optional days of the week) — checks whether any monitored garage door is open at that time.
2. **Left-open duration alert** (default 120 minutes / 2 hours, any time of day) — watches open/close events and emails you if a door stays open longer than your threshold, with optional repeat reminders while it remains open.

Example scheduled alert:

```
Subject: 1 garage door still open at 9:30 PM

This garage door was still open at 9:30 PM:
- Garage Door
```

Example left-open duration alert:

```
Subject: Garage door open for over 2 hours

This garage door has been open for over 2 hours (as of 4:15 PM):
- Garage Door (open 2h)
```

By default this app is **read-only**: it only reads each device's `door` or `contact` attribute and listens to open/close events. You can opt in to a ["Close garage door" link](#close-garage-door-link) in the alert (off by default).

Devices whose state can't be read during a scheduled or manual check are listed separately ("Couldn't tell whether this garage door was open or closed") and still trigger an alert so a broken sensor isn't silently reported as closed.

## Requirements

- **Garage door device:** works with garage door controllers that implement `capability.garageDoorControl` (such as Konnected GDO blaQ / GDO White) and/or any door/contact sensor implementing `capability.contactSensor`. If a device implements both and you select it in both inputs, the app automatically deduplicates it and uses `door`.
- **Email notification device:** sends alerts to any `capability.notification` device:
  1. On hub version 2.5.0.157 or later, use Hubitat's built-in [Email Notification driver](https://docs2.hubitat.com/en/devices/email-notification), which also supports the subject line. On older hubs, install an email notification driver from the Hubitat community (search for "SMTP" or "SendGrid" on [community.hubitat.com](https://community.hubitat.com) or in Hubitat Package Manager).
  2. Create a virtual device using that driver and configure your email settings and recipient address.
  3. Test it from the device page (**Device Notification** command) and confirm the email arrives.

Any other notification device (Hubitat mobile app, Pushover, etc.) also works, and you can select more than one.

## Install

1. Open [`GarageDoorAlert.groovy`](GarageDoorAlert.groovy) and copy the entire file.
2. In the Hubitat web UI go to **Apps Code** → **New App**.
3. Paste the code and click **Save**.
4. Go to **Apps** → **Add User App** → **Garage Door Alert**.
5. Select your garage door opener (e.g. your Konnected device) and/or contact sensor(s).
6. Configure the scheduled check (default on, 9:30 PM) and left-open duration alert (default on, 120 minutes).
7. Pick your email notification device under **Notification device(s)** and click **Done**.

## Settings

| Setting | Default | What it does |
| --- | --- | --- |
| Garage door opener(s) | — | Garage door controllers (`capability.garageDoorControl`, e.g. Konnected). Reads the `door` attribute. |
| Door / contact sensor(s) | — | Optional contact sensors (`capability.contactSensor`). Reads the `contact` attribute. |
| Check at a set time each day | On | Turns the daily scheduled check on or off. |
| Daily check time | 9:30 PM | When the daily check runs (hub time zone). |
| Only on these days | Every day | Limit the daily check to specific days of the week. |
| Alert if a door stays open too long (any time) | On | Turns the anytime duration alert on or off. |
| Alert after open for (minutes) | 120 | How long a door must stay continuously open before an alert is sent (1–1440 minutes). |
| Send repeat reminders while still open | Off | If on, sends another alert every `openDurationMinutes` until the door closes. |
| Notification device(s) | — | Where alerts go — pick your email device (and/or phone). |
| Put the result in the email subject | On | Starts the message with `Subject: …,`, which Hubitat's built-in Email Notification driver uses as the email subject. Turn off if another notifier displays `Subject:` in the body. |
| Also notify when all doors are closed | Off | Sends a confirmation message on scheduled/manual checks even when every door is closed. |
| Include a 'Close garage door' link in the alert | Off | Adds a confirmation-page link to close the garage door opener(s) listed as open. Requires OAuth (see below). |
| Photo or GIF URL for the confirmation page | Bundled `garage-door-open.gif` | Pre-filled with the bundled `garage-door-open.gif`; replace with any public `https://` image URL or clear to hide. |
| Run check now | — | Runs the current-state check immediately and updates **Last check** on the page. |
| Enable debug logging | Off | Logs device readings, events, and scheduling. Automatically turns off after 30 minutes. |

## Testing

1. **Test the scheduled/manual check:** open the app, click **Run check now**, and verify **Last check** on the page shows the current state of your door. To force an email while the door is closed, temporarily turn on **Also notify when all doors are closed** and click **Run check now**, then turn it back off.
2. **Confirm the schedule:** click the gear icon (App Status) in the top right of the app page. Under **Scheduled Jobs**, you should see `scheduledCheck` at 9:30 PM (or your chosen time), and under **Event Subscriptions**, you should see `door` (or `contact`) for your selected device.
3. **Test the duration alert:** temporarily set **Alert after open for (minutes)** to `1`, click **Done**, open the garage door for 1 minute, confirm the email arrives, then set it back to `120` and click **Done**.

## "Close garage door" link

With **Include a 'Close garage door' link in the alert** turned on, alerts for open garage door openers (`capability.garageDoorControl`) end with:

```
------------------------------
Close garage door (you'll be asked to confirm):
https://cloud.hubitat.com/api/<hub id>/apps/<app id>/close?access_token=…&check=…
```

Opening the link checks each door's live state and shows pre-checked checkboxes for any door still open, plus a **Close selected** button. Doors that were already closed since the alert was sent are listed under **Already closed**. Nothing is closed on `GET` — the `close()` command only runs after you submit the confirmation form (`POST`), so email link scanners can never close your garage door.

- **OAuth setup (required only if you enable the link):**
  1. In Hubitat, go to **Apps Code** → **Garage Door Alert**.
  2. Click **OAuth** → **Enable OAuth in App** → **Update**, then click **Save**.
  3. Reopen the app under **Apps**, turn on **Include a 'Close garage door' link in the alert**, and click **Done**.
  4. Until OAuth is enabled, the app page displays a warning and alerts are sent without the link.
- **Optional photo or GIF:** pre-filled with the bundled `garage-door-open.gif` (served from GitHub once merged to `main`). You can swap it for any public `https://` image or GIF URL in **Photo or GIF URL for the confirmation page**, or clear the field to hide it, then click **Done**. Because the link opens through `cloud.hubitat.com`, the URL must be reachable from your phone or browser (not a local-only LAN address if you open it away from home).
- **What it closes:** only garage door openers (`capability.garageDoorControl`, e.g. Konnected) listed as open in that alert and left checked on the confirmation page. Contact-only sensors are never included because they have no `close()` command.
- **Expiry:** only the link from the most recent alert works. Every new check or duration alert expires older links, including **Run check now**.
- **Security:** anyone who receives the email can use the link. It can only close the garage door(s) listed in that alert.

## Troubleshooting

- **No email:** check **Logs** for `Garage Door Alert` lines. If the app logged an alert, test your email device directly from **Devices** → **Device Notification**.
- **"This link has expired":** a newer check or alert ran after that email was sent. Use the link in the latest alert.
- **Scheduled check didn't run:** open the app and click **Done** to recreate the schedule. Verify the hub time zone under **Settings** → **Location and Modes**.
- **Duration alert didn't fire:** confirm **Alert if a door stays open too long** is on and click **Done** so the app subscribes to `door` / `contact` events. Turn on **Enable debug logging** and open/close the door to confirm Hubitat is receiving events from the Konnected device.
