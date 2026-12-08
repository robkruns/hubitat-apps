---
name: hubitat-app
description: Conventions for writing Hubitat Elevation user apps in Groovy for this repo. Use when creating or changing any Hubitat app.
---

# Writing Hubitat apps in this repo

## Platform basics
- Hubitat apps are Groovy and run in Hubitat's sandbox: no external
  libraries, no file access, no Thread.sleep. Use only Hubitat's built-in
  methods.
- Structure every app with definition() (name, namespace "robkruns",
  author, description, category), preferences with a single page,
  installed(), updated(), initialize().
- In updated(): unsubscribe() and unschedule(), then initialize().
- Use schedule() for recurring jobs and runIn() for delays. Never loop or
  wait inside a handler.
- Store data in state. Use atomicState only when several handlers update
  the same data at once. Keep stored data bounded (drop old entries).

## House rules
- Monitoring apps are read-only: never send commands to the devices they
  watch. Exception: an action the user opts in to with a setting (off by
  default), which only acts on the devices the alert listed and needs an
  explicit confirmation (e.g. a link that opens a confirm page; the action
  runs on POST, never on GET).
- Send alerts with deviceNotification(message) on the selected
  capability.notification devices (my phone and my email device).
- Combine findings into one message per check. No message per device.
- Include a "Run check now" button (input type "button", handled in
  appButtonHandler) and show the latest result on the app page.
- Add a debug logging option that turns itself off after 30 minutes.
- Comment the code for someone new to Hubitat.

## Delivering work
- Devin cannot reach my hub. Check Groovy syntax only; don't try to run
  against real devices.
- Open a PR whose description covers: what the app does, install steps
  (Apps Code > New App > paste > Save, then Apps > Add User App), how to
  test it, and any Hubitat APIs you weren't sure about.

## Lessons from earlier apps
- [Add what Devin got wrong the first time, e.g. an API name, a
  scheduling mistake, how getLastActivity() behaved, or a notification
  issue, and the correct approach.]
