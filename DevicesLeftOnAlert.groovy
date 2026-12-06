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
// Pushover rejects messages over 1,024 characters, so longer messages are
// truncated with "…and N more".
@groovy.transform.Field static final Integer MAX_NOTIFICATION_LENGTH = 1024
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
        if (onNames) sections << [prefix: "Still on at ${timeLabel} (${onNames.size()}): ".toString(), names: onNames]
        if (unknownNames) sections << [prefix: "Status unknown (${unknownNames.size()}): ".toString(), names: unknownNames]
        message = truncateMessage(sections, MAX_NOTIFICATION_LENGTH)
    } else {
        message = "All checked devices (${switchDevices.size()}) are off at ${timeLabel}."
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

// One line per section ("prefix" + comma-separated names). If the result is
// longer than maxLength, drop names from the end and add "…and N more".
private String truncateMessage(List sections, Integer maxLength) {
    String full = renderSections(sections, null)
    if (full.length() <= maxLength) return full
    int total = sections.sum { it.names.size() } as int
    for (int shown = total - 1; shown >= 0; shown--) {
        String text = renderSections(sections, shown) + " …and ${total - shown} more"
        if (text.length() <= maxLength) return text
    }
    return full.take(maxLength)
}

// Render sections, listing at most maxNames names in total (null = all).
// A section whose names are all cut is left out.
private String renderSections(List sections, Integer maxNames) {
    int remaining = (maxNames == null) ? (sections.sum { it.names.size() } as int) : maxNames
    List lines = []
    sections.each { s ->
        List shown = s.names.take(Math.min(remaining, s.names.size()))
        remaining -= shown.size()
        if (shown || maxNames == null) lines << (s.prefix + shown.join(", "))
    }
    return lines.join("\n")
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
