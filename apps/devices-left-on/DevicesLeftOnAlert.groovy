/**
 *  Devices Left On Alert
 *
 *  A Hubitat Elevation user app that checks the switches, lights and outlets
 *  you pick at a set time each day and, if any are still on, sends one
 *  notification listing them. Pick an email notification device (see the
 *  README) to get the alert by email.
 *
 *  By default the app is read-only: it only reads each device's "switch"
 *  attribute and sends deviceNotification() to the notification device(s)
 *  you pick. If you turn on "Include a 'Turn these off' link", the alert
 *  also has a link that, after you confirm on the page it opens, sends off()
 *  to the devices listed in that alert. Nothing else is ever turned off.
 */

definition(
    name: "Devices Left On Alert",
    namespace: "robkruns",
    author: "Rob Kaloustian",
    description: "Email me if selected devices are still on after a set time.",
    category: "Convenience",
    iconUrl: "",
    iconX2Url: "",
    singleInstance: false
)

@groovy.transform.Field static final String DEFAULT_TIME_LABEL = "10:00 PM"
@groovy.transform.Field static final String DEFAULT_CRON = "0 0 22 * * ?"  // 10:00 PM daily
@groovy.transform.Field static final Integer DEBUG_LOG_SECONDS = 1800     // 30 minutes
@groovy.transform.Field static final String DIVIDER = "------------------------------"
@groovy.transform.Field static final String DEFAULT_CONFIRM_IMAGE_URL =
    "https://raw.githubusercontent.com/robkruns/hubitat-apps/main/apps/devices-left-on/lights-left-on.gif"
@groovy.transform.Field static final Map DAYS = [
    "SUN": "Sunday", "MON": "Monday", "TUE": "Tuesday", "WED": "Wednesday",
    "THU": "Thursday", "FRI": "Friday", "SAT": "Saturday"
]

preferences {
    page(name: "mainPage")
}

// Web endpoint behind the "Turn these off" link. It needs OAuth enabled for
// this app in Apps Code, and every request must carry the app's access token.
// GET only shows a confirmation page; the devices are turned off by the POST
// that page's button sends, so link scanners that open links in emails can't
// turn anything off.
mappings {
    path("/turnOff") {
        action: [GET: "turnOffConfirmPage", POST: "turnOffDevices"]
    }
}

/* ---------------------------------------------------------------------------
 * Preferences page
 * ------------------------------------------------------------------------- */

// Inputs the check reads use submitOnChange so "Run check now" uses what is
// on screen without clicking Done first.
def mainPage() {
    dynamicPage(name: "mainPage", title: "Devices Left On Alert", install: true, uninstall: true) {
        section("Devices") {
            input "switchDevices", "capability.switch",
                title: "Devices to check (switches, lights, outlets)", multiple: true, required: true,
                submitOnChange: true
        }
        section("When to check") {
            input "checkTime", "time",
                title: "Check time", defaultValue: "22:00", required: true
            input "checkDays", "enum",
                title: "Only on these days (leave empty for every day)", options: DAYS,
                multiple: true, required: false
        }
        section("Notification") {
            input "notifyDevices", "capability.notification",
                title: "Notification device(s) - pick your email device here", multiple: true, required: true,
                submitOnChange: true
            input "emailSubject", "bool",
                title: "Put the result in the email subject (Hubitat's Email Notification driver). " +
                    "Turn off if other notification devices show \"Subject:\" in the message.",
                defaultValue: true, submitOnChange: true
            input "notifyWhenAllOff", "bool",
                title: "Also notify when everything is off", defaultValue: false, submitOnChange: true
            input "includeOffLink", "bool",
                title: "Include a 'Turn these off' link in the alert", defaultValue: false, submitOnChange: true
            if (includeOffLink) {
                input "confirmImageUrl", "text",
                    title: "Photo or GIF URL for the confirmation page (optional, https://)",
                    defaultValue: DEFAULT_CONFIRM_IMAGE_URL,
                    required: false
            }
            if (includeOffLink && !ensureAccessToken()) {
                paragraph "<b>OAuth is not enabled for this app.</b> In Apps Code, open Devices Left On Alert, " +
                    "click OAuth, then Enable OAuth in App, Update and Save. Then come back here and click Done."
            }
        }
        section("Run now") {
            input "runCheckNow", "button", title: "Run check now"
            if (state.lastReport) {
                String report = escapeHtml(state.lastReport).replace("\n", "<br>")
                String subject = (useSubject() && state.lastSubject) ? "Subject: ${escapeHtml(state.lastSubject)}<br><br>" : ""
                paragraph "<b>Last check (${state.lastRunTime}):</b><br>${subject}${report}"
            } else {
                paragraph "No check yet. Click \"Run check now\" or wait for the scheduled check."
            }
        }
        section("Logging") {
            input "logEnable", "bool",
                title: "Enable debug logging (turns off after 30 minutes)", defaultValue: false
        }
    }
}

/* ---------------------------------------------------------------------------
 * Lifecycle
 * ------------------------------------------------------------------------- */

def installed() {
    log.info "Devices Left On Alert installed"
    initialize()
}

def updated() {
    log.info "Devices Left On Alert updated"
    unschedule()
    initialize()
}

def initialize() {
    if (includeOffLink) ensureAccessToken()
    String cron = buildCron()
    logDebug "Scheduling check with cron '${cron}'"
    schedule(cron, "scheduledCheck")
    if (logEnable) runIn(DEBUG_LOG_SECONDS, "logsOff")
}

// Quartz cron: sec min hour day-of-month month day-of-week. When days of the
// week are chosen, day-of-month must be "?". Falls back to 10:00 PM if the
// time setting is missing or cannot be parsed.
private String buildCron() {
    String minute = "0"
    String hour = "22"
    if (checkTime) {
        try {
            Date t = timeToday(checkTime, tz())
            minute = t.format("m", tz())
            hour = t.format("H", tz())
        } catch (e) {
            log.warn "Could not parse check time '${checkTime}', using ${DEFAULT_TIME_LABEL}: ${e}"
        }
    }
    List days = selectedDays()
    if (days) return "0 ${minute} ${hour} ? * ${days.join(',')}"
    return "0 ${minute} ${hour} * * ?"
}

// Selected day codes in Sunday-first order, ignoring unknown values.
private List selectedDays() {
    def raw = checkDays
    if (raw == null) return []
    List chosen = (raw instanceof Collection) ? raw.collect { it.toString() } : [raw.toString()]
    return DAYS.keySet().findAll { chosen.contains(it) } as List
}

def logsOff() {
    log.info "Debug logging disabled"
    app.updateSetting("logEnable", [value: "false", type: "bool"])
}

/* ---------------------------------------------------------------------------
 * Button handler
 * ------------------------------------------------------------------------- */

def appButtonHandler(String btn) {
    if (btn == "runCheckNow") {
        logDebug "Run check now clicked"
        runCheck()
    }
}

/* ---------------------------------------------------------------------------
 * The check
 * ------------------------------------------------------------------------- */

def scheduledCheck() {
    runCheck()
}

private void runCheck() {
    Map states = findDeviceStates()
    List onNames = states.on
    List unknownNames = states.unknown
    // Each check gets a new id, so a "Turn these off" link only works for the
    // devices listed in the most recent alert. It is random so it can't be guessed.
    state.lastCheckId = UUID.randomUUID().toString()
    state.lastOnIds = states.onIds
    String timeLabel = formatTime(new Date())
    String message
    String subject
    String offLink = ""

    if (!switchDevices) {
        message = "Devices Left On Alert: no devices selected."
        subject = "Devices Left On Alert: no devices selected"
    } else if (onNames || unknownNames) {
        List sections = []
        if (onNames) {
            sections << renderList("${countPhrase(onNames.size(), true)} still on at ${timeLabel}:", onNames)
        }
        if (unknownNames) {
            sections << renderList("Couldn't tell whether ${countPhrase(unknownNames.size(), false)} on or off:", unknownNames)
        }
        message = sections.join("\n\n")
        subject = alertSubject(onNames.size(), unknownNames.size(), timeLabel)
        if (onNames && includeOffLink && ensureAccessToken()) {
            offLink = "\n\n${DIVIDER}\nTurn these off (you'll be asked to confirm):\n${offLinkUrl()}"
        }
    } else {
        int count = switchDevices.size()
        message = (count == 1) ? "The checked device was off at ${timeLabel}." : "All ${count} checked devices were off at ${timeLabel}."
        subject = "Everything was off at ${timeLabel}"
    }

    // The link carries the access token, so it is kept out of the log.
    log.info "Devices Left On Alert${offLink ? ' (with Turn these off link)' : ''}: ${message}"
    message += offLink
    state.lastReport = message
    state.lastSubject = subject
    state.lastRunTime = formatDate(new Date())

    if (onNames || unknownNames || notifyWhenAllOff) {
        sendNotification(useSubject() ? "Subject: ${subject},${message}" : message)
    } else {
        logDebug "Nothing is on; not sending a notification"
    }
}

// Read-only: currentValue() does not send anything to the device.
// Returns "on", "off", or "unknown".
private String readSwitchState(dev) {
    def value = null
    try {
        value = dev.currentValue("switch")
    } catch (e) {
        log.warn "Could not read switch for ${dev?.displayName}: ${e}"
    }
    logDebug "${dev.displayName}: switch=${value}"
    String v = value?.toString()?.trim()?.toLowerCase()
    if (v == "on" || v == "off") return v
    return "unknown"
}

// Sorted display names of the selected devices whose switch is "on", and of
// those whose switch is missing, unreadable or neither "on" nor "off", plus
// the ids of the "on" devices (as strings) for the "Turn these off" link.
private Map findDeviceStates() {
    List on = []
    List onIds = []
    List unknown = []
    (switchDevices ?: []).each { dev ->
        String v = readSwitchState(dev)
        if (v == "on") {
            on << dev.displayName
            onIds << dev.id.toString()
        } else if (v != "off") {
            unknown << dev.displayName
        }
    }
    return [on: on.sort(), onIds: onIds, unknown: unknown.sort()]
}

// Email subject, e.g. "3 devices still on at 10:00 PM". Devices with an
// unknown state are only in the body, unless nothing was on. It must not
// contain a comma: the Email Notification driver ends the subject at the
// first comma.
private String alertSubject(int onCount, int unknownCount, String timeLabel) {
    if (onCount) return "${deviceCount(onCount)} still on at ${timeLabel}"
    return "Couldn't tell whether ${deviceCount(unknownCount)} ${unknownCount == 1 ? 'was' : 'were'} on at ${timeLabel}"
}

private String deviceCount(int n) {
    return (n == 1) ? "1 device" : "${n} devices"
}

// Settings saved before this option existed have no value; treat that as on.
private boolean useSubject() {
    return emailSubject != false
}

// "This device was" / "These 3 devices were" (lowercase when not capitalized).
private String countPhrase(int n, boolean capitalized) {
    String phrase = (n == 1) ? "this device was" : "these ${n} devices were"
    return capitalized ? phrase.substring(0, 1).toUpperCase() + phrase.substring(1) : phrase
}

// A sentence followed by one "- name" line per device.
private String renderList(String heading, List names) {
    return ([heading] + names.collect { "- ${it}".toString() }).join("\n")
}

private void sendNotification(String message) {
    if (!notifyDevices) {
        log.warn "No notification devices selected; alert not sent"
        return
    }
    notifyDevices.each { it.deviceNotification(message) }
}

/* ---------------------------------------------------------------------------
 * "Turn these off" link
 * ------------------------------------------------------------------------- */

// Create the app's access token if needed. Returns false if OAuth is not
// enabled for this app in Apps Code (createAccessToken() throws then).
private boolean ensureAccessToken() {
    if (state.accessToken) return true
    try {
        state.accessToken = createAccessToken()
    } catch (e) {
        log.warn "Could not create an access token; enable OAuth for this app in Apps Code: ${e}"
        return false
    }
    return state.accessToken as boolean
}

// Cloud URL for the confirmation page of the most recent check.
private String offLinkUrl() {
    return "${getFullApiServerUrl()}/turnOff?access_token=${state.accessToken}&check=${state.lastCheckId}"
}

// The selected devices listed as on in the most recent alert, or null if the
// link is not from the most recent check (or the link option is off).
private List linkDevices() {
    if (!includeOffLink || !params?.check || params.check.toString() != state.lastCheckId) return null
    List ids = state.lastOnIds ?: []
    return (switchDevices ?: []).findAll { ids.contains(it.id.toString()) }
}

// Pull the checked device ids from the POST form. Each checkbox uses a unique
// name ("dev_<id>") so duplicate form keys are avoided, and we check both
// params and the raw request body in case Hubitat does not merge form fields
// into params.
private Set selectedIdsFromPost() {
    Set ids = [] as Set
    (params ?: [:]).each { k, v ->
        String key = k?.toString()
        if (key?.startsWith("dev_") && v) {
            ids << key.substring(4)
        }
    }
    if (!ids) {
        String body = null
        try {
            body = request?.body?.toString()
        } catch (e) {
            logDebug "Could not read request.body: ${e}"
        }
        if (body) {
            body.split("&").each { part ->
                int eq = part.indexOf("=")
                String key = (eq >= 0) ? part.substring(0, eq) : part
                String val = (eq >= 0) ? part.substring(eq + 1) : ""
                if (key.startsWith("dev_") && val) {
                    ids << key.substring(4)
                }
            }
        }
    }
    return ids
}

// Optional photo or GIF shown at the top of the confirmation page. Only
// https:// URLs are rendered because the cloud confirmation page is HTTPS
// and browsers block or upgrade plain http:// mixed content.
private String confirmImageHtml() {
    String url = confirmImageUrl?.toString()?.trim()
    if (!url) return ""
    if (!url.toLowerCase().startsWith("https://")) return ""
    return "<img src=\"${escapeHtml(url)}\" alt=\"\" style=\"max-width:100%;max-height:280px;border-radius:10px;display:block;margin:0 0 1em 0\">"
}

// GET /turnOff: check each device's live state, show pre-checked checkboxes
// for devices still on, and list any that are already off. The form posts
// back to the same URL (including the token and check id).
def turnOffConfirmPage() {
    List devs = linkDevices()
    if (devs == null) return renderPage(expiredText())
    if (!devs) return renderPage("<p>There is nothing to turn off.</p>")

    List stillOn = []
    List alreadyOff = []
    devs.sort { it.displayName.toString().toLowerCase() }.each { dev ->
        String st = readSwitchState(dev)
        if (st == "off") {
            alreadyOff << dev
        } else {
            stillOn << [dev: dev, unknown: (st == "unknown")]
        }
    }

    String img = confirmImageHtml()
    if (!stillOn) {
        return renderPage(img +
            "<p>All devices from this alert are already off.</p>" +
            mutedHtmlList(alreadyOff.collect { it.displayName }))
    }

    String what = (stillOn.size() == 1) ? "this device" : "these ${stillOn.size()} devices"
    String checkboxes = stillOn.collect { item ->
        String id = escapeHtml(item.dev.id.toString())
        String name = escapeHtml(item.dev.displayName.toString())
        String note = item.unknown ? " <span style=\"color:#666;font-size:0.9em\">(status unknown)</span>" : ""
        "<label style=\"display:flex;align-items:center;gap:0.6em;padding:0.45em 0;cursor:pointer;font-size:1.05em\">" +
            "<input type=\"checkbox\" name=\"dev_${id}\" value=\"1\" checked style=\"width:1.25em;height:1.25em\">" +
            "<span>${name}${note}</span></label>"
    }.join("")

    String html = img +
        "<p>Uncheck anything you want to leave on, then tap <b>Turn off selected</b> (${what}):</p>" +
        // Hubitat's cloud endpoint fails with a 500 on a form POST with an
        // empty body, so the form always sends a hidden field even if every
        // checkbox is unchecked.
        "<form method=\"post\">" +
        "<input type=\"hidden\" name=\"confirm\" value=\"1\">" +
        "<div style=\"margin:0.5em 0 1.2em 0\">${checkboxes}</div>" +
        "<button type=\"submit\" style=\"font-size:1.1em;padding:0.6em 1.2em;border:none;border-radius:8px;background:#1f6feb;color:#fff;cursor:pointer\">Turn off selected</button>" +
        "</form>"

    if (alreadyOff) {
        html += "<p style=\"color:#666;margin-top:1.5em\">Already off:</p>" +
            mutedHtmlList(alreadyOff.collect { it.displayName })
    }
    return renderPage(html)
}

// POST /turnOff: send off() only to the checked devices from the alert.
def turnOffDevices() {
    List devs = linkDevices()
    if (devs == null) return renderPage(expiredText())
    Set selected = selectedIdsFromPost()
    List chosen = devs.findAll { selected.contains(it.id.toString()) }
    if (!chosen) {
        return renderPage("<p>No devices were selected. Nothing was turned off.</p>" +
            "<p><a href=\"\">Go back</a></p>")
    }
    List done = []
    List failed = []
    chosen.each { dev ->
        try {
            dev.off()
            done << dev.displayName
        } catch (e) {
            log.warn "Could not turn off ${dev.displayName}: ${e}"
            failed << dev.displayName
        }
    }
    List leftOn = devs.findAll { !selected.contains(it.id.toString()) && readSwitchState(it) != "off" }
        .collect { it.displayName }
    log.info "Devices Left On Alert: turned off from link: ${done.join(', ')}"
    String html = done ? "<p>Sent the off command to:</p>" + htmlList(done) : "<p>There is nothing to turn off.</p>"
    if (failed) html += "<p>Could not turn off:</p>" + htmlList(failed)
    if (leftOn) html += "<p style=\"color:#666\">Left on:</p>" + mutedHtmlList(leftOn)
    return renderPage(html)
}

private String expiredText() {
    return "<p>This link has expired. Only the link in the most recent alert works.</p>"
}

private String htmlList(List names) {
    return "<ul>" + names.sort().collect { "<li>${escapeHtml(it.toString())}</li>" }.join("") + "</ul>"
}

private String mutedHtmlList(List names) {
    return "<ul style=\"color:#666\">" + names.sort().collect { "<li>${escapeHtml(it.toString())}</li>" }.join("") + "</ul>"
}

private def renderPage(String body) {
    String html = "<!DOCTYPE html><html><head><meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">" +
        "<title>Devices Left On Alert</title></head>" +
        "<body style=\"font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',sans-serif;max-width:480px;margin:1.5em auto;padding:0 1em;line-height:1.4\">" +
        "<h2>Devices Left On Alert</h2>${body}</body></html>"
    return render(contentType: "text/html", data: html, status: 200)
}

/* ---------------------------------------------------------------------------
 * Helpers
 * ------------------------------------------------------------------------- */

private TimeZone tz() {
    return location?.timeZone ?: TimeZone.getDefault()
}

private String formatDate(Date d) {
    return d.format("MMM d, yyyy h:mm a", tz())
}

private String formatTime(Date d) {
    return d.format("h:mm a", tz())
}

// Device names and URLs are user-entered; escape them before showing as HTML.
private String escapeHtml(String s) {
    return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&#39;")
}

private void logDebug(String msg) {
    if (logEnable) log.debug msg
}
