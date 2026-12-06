/**
 *  Devices Left On Alert
 *
 *  A Hubitat Elevation user app that checks the switches, lights and outlets
 *  you pick at a set time each day and, if any are still on, sends one
 *  notification listing them. Pick an email notification device (see the
 *  README) to get the alert by email.
 *
 *  This app is read-only: it only reads each device's "switch" attribute and
 *  never turns anything off. The only command it sends is
 *  deviceNotification() to the notification device(s) you pick.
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
@groovy.transform.Field static final Map DAYS = [
    "SUN": "Sunday", "MON": "Monday", "TUE": "Tuesday", "WED": "Wednesday",
    "THU": "Thursday", "FRI": "Friday", "SAT": "Saturday"
]

preferences {
    page(name: "mainPage")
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
            input "notifyWhenAllOff", "bool",
                title: "Also notify when everything is off", defaultValue: false, submitOnChange: true
        }
        section("Run now") {
            input "runCheckNow", "button", title: "Run check now"
            if (state.lastReport) {
                String report = escapeHtml(state.lastReport).replace("\n", "<br>")
                paragraph "<b>Last check (${state.lastRunTime}):</b><br>${report}"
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
    String timeLabel = formatTime(new Date())
    String message

    if (!switchDevices) {
        message = "Devices Left On Alert: no devices selected."
    } else if (onNames || unknownNames) {
        List sections = []
        if (onNames) {
            sections << renderList("${countPhrase(onNames.size(), true)} still on at ${timeLabel}:", onNames)
        }
        if (unknownNames) {
            sections << renderList("Couldn't tell whether ${countPhrase(unknownNames.size(), false)} on or off:", unknownNames)
        }
        message = sections.join("\n\n")
    } else {
        int count = switchDevices.size()
        message = (count == 1) ? "The checked device was off at ${timeLabel}." : "All ${count} checked devices were off at ${timeLabel}."
    }

    state.lastReport = message
    state.lastRunTime = formatDate(new Date())
    log.info "Devices Left On Alert: ${message}"

    if (onNames || unknownNames || notifyWhenAllOff) {
        sendNotification(message)
    } else {
        logDebug "Nothing is on; not sending a notification"
    }
}

// Sorted display names of the selected devices whose switch is "on", and of
// those whose switch is missing, unreadable or neither "on" nor "off".
// Read-only: currentValue() does not send anything to the device.
private Map findDeviceStates() {
    List on = []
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
        if (v == "on") on << dev.displayName
        else if (v != "off") unknown << dev.displayName
    }
    return [on: on.sort(), unknown: unknown.sort()]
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
