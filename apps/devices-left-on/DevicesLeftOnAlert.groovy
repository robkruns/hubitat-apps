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

// Sorted display names of the selected devices whose switch is "on", and of
// those whose switch is missing, unreadable or neither "on" nor "off", plus
// the ids of the "on" devices (as strings) for the "Turn these off" link.
// Read-only: currentValue() does not send anything to the device.
private Map findDeviceStates() {
    List on = []
    List onIds = []
    List unknown = []
    (switchDevices ?: []).each { dev ->
        def value = null
        try {
            value = dev.currentValue("switch")
        } catch (e) {
            log.warn "Could not read switch for ${dev?.displayName}: ${e}"
        }
        logDebug "${dev.displayName}: switch=${value}"
        String v = value?.toString()?.trim()?.toLowerCase()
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

// GET /turnOff: list the devices and ask for confirmation. The form posts
// back to the same URL (including the token and check id).
def turnOffConfirmPage() {
    List devs = linkDevices()
    if (devs == null) return renderPage(expiredText())
    if (!devs) return renderPage("<p>There is nothing to turn off.</p>")
    String what = (devs.size() == 1) ? "this device" : "these ${devs.size()} devices"
    return renderPage("<p>Turn off ${what}?</p>" +
        htmlList(devs.collect { it.displayName }) +
        // Hubitat's cloud endpoint fails with a 500 on a form POST with an
        // empty body, so the form sends a field.
        "<form method=\"post\"><input type=\"hidden\" name=\"confirm\" value=\"1\"><button type=\"submit\" style=\"font-size:1.2em;padding:0.5em 1em\">Turn off</button></form>")
}

// POST /turnOff: send off() to the listed devices.
def turnOffDevices() {
    List devs = linkDevices()
    if (devs == null) return renderPage(expiredText())
    List done = []
    List failed = []
    devs.each { dev ->
        try {
            dev.off()
            done << dev.displayName
        } catch (e) {
            log.warn "Could not turn off ${dev.displayName}: ${e}"
            failed << dev.displayName
        }
    }
    log.info "Devices Left On Alert: turned off from link: ${done.join(', ')}"
    String html = done ? "<p>Sent the off command to:</p>" + htmlList(done) : "<p>There is nothing to turn off.</p>"
    if (failed) html += "<p>Could not turn off:</p>" + htmlList(failed)
    return renderPage(html)
}

private String expiredText() {
    return "<p>This link has expired. Only the link in the most recent alert works.</p>"
}

private String htmlList(List names) {
    return "<ul>" + names.sort().collect { "<li>${escapeHtml(it.toString())}</li>" }.join("") + "</ul>"
}

private def renderPage(String body) {
    String html = "<!DOCTYPE html><html><head><meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">" +
        "<title>Devices Left On Alert</title></head><body style=\"font-family:sans-serif\">" +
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

// Device names are user-entered; escape them before showing as HTML.
private String escapeHtml(String s) {
    return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
}

private void logDebug(String msg) {
    if (logEnable) log.debug msg
}
