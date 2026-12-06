/**
 *  Device Health Monitor
 *
 *  A Hubitat Elevation user app that, once a day, looks for devices with low
 *  batteries or devices that have gone quiet, and sends one summary
 *  notification.
 *
 *  This app is read-only: it only reads attributes and last-activity times
 *  from the monitored devices and never sends them commands. The only
 *  commands it sends are deviceNotification() to the notification device(s)
 *  you pick.
 */

definition(
    name: "Device Health Monitor",
    namespace: "robkruns",
    author: "Rob Kaloustian",
    description: "Daily summary of devices with low batteries or no recent activity.",
    category: "Convenience",
    iconUrl: "",
    iconX2Url: "",
    singleInstance: false
)

// Defaults used whenever a setting has not been saved yet.
@groovy.transform.Field static final Integer DEFAULT_BATTERY_THRESHOLD = 25
@groovy.transform.Field static final Integer DEFAULT_INACTIVITY_HOURS = 24
@groovy.transform.Field static final String DEFAULT_CRON = "0 0 8 * * ?"   // 8:00 AM daily
@groovy.transform.Field static final Integer DEBUG_LOG_SECONDS = 1800      // 30 minutes
// Longest notification we send. Pushover rejects messages over 1,024
// characters, so longer reports are truncated with "…and N more".
@groovy.transform.Field static final Integer MAX_NOTIFICATION_LENGTH = 1024

preferences {
    page(name: "mainPage")
}

/* ---------------------------------------------------------------------------
 * Preferences page
 * ------------------------------------------------------------------------- */

// A dynamic page is rebuilt every time it is opened, so the latest report
// shown below is always current (including right after "Run check now").
// Inputs the check reads use submitOnChange so a change is saved right away
// and "Run check now" uses what is on screen without clicking Done first.
def mainPage() {
    dynamicPage(name: "mainPage", title: "Device Health Monitor", install: true, uninstall: true) {
        section("Devices") {
            input "batteryDevices", "capability.battery",
                title: "Battery devices to watch", multiple: true, required: false, submitOnChange: true
            input "activityDevices", "capability.*",
                title: "Devices to check for activity", multiple: true, required: false, submitOnChange: true
        }
        section("Thresholds") {
            input "batteryThreshold", "number",
                title: "Low battery threshold (%)", range: "1..100",
                defaultValue: DEFAULT_BATTERY_THRESHOLD, required: true, submitOnChange: true
            input "inactivityHours", "number",
                title: "Inactivity threshold (hours)", range: "1..8760",
                defaultValue: DEFAULT_INACTIVITY_HOURS, required: true, submitOnChange: true
        }
        section("Schedule and notifications") {
            input "checkTime", "time",
                title: "Daily check time", defaultValue: "08:00", required: true
            input "notifyDevices", "capability.notification",
                title: "Notification device(s)", multiple: true, required: false, submitOnChange: true
            input "onlyNotifyOnProblem", "bool",
                title: "Only notify if there's a problem", defaultValue: true, submitOnChange: true
        }
        section("Run now") {
            input "runCheckNow", "button", title: "Run check now"
            if (state.lastReport) {
                String report = escapeHtml(state.lastReport).replace("\n", "<br>")
                paragraph "<b>Last report (${state.lastRunTime}):</b><br>${report}"
            } else {
                paragraph "No report yet. Click \"Run check now\" or wait for the daily check."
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
    log.info "Device Health Monitor installed"
    initialize()
}

def updated() {
    log.info "Device Health Monitor updated"
    unschedule()     // drop the old daily schedule and any pending logsOff
    initialize()
}

def initialize() {
    scheduleDailyCheck()
    // Debug logging switches itself off after 30 minutes.
    if (logEnable) runIn(DEBUG_LOG_SECONDS, "logsOff")
}

// Schedule dailyCheck() at the chosen time. The time input normally stores an
// ISO-8601 string; we convert it to a Quartz cron expression (sec min hour
// day month weekday) so the schedule does not depend on the stored format.
// Falls back to 8:00 AM if the setting is missing or cannot be parsed.
private void scheduleDailyCheck() {
    String cron = DEFAULT_CRON
    if (checkTime) {
        try {
            Date t = timeToday(checkTime, tz())
            cron = "0 ${t.format('m', tz())} ${t.format('H', tz())} * * ?"
        } catch (e) {
            log.warn "Could not parse check time '${checkTime}', using 8:00 AM: ${e}"
        }
    }
    logDebug "Scheduling daily check with cron '${cron}'"
    schedule(cron, "dailyCheck")
}

// Called by the debug-logging timer.
def logsOff() {
    log.info "Debug logging disabled"
    app.updateSetting("logEnable", [value: "false", type: "bool"])
}

/* ---------------------------------------------------------------------------
 * Button handler
 * ------------------------------------------------------------------------- */

// Hubitat calls this when any "button" input on the page is clicked.
def appButtonHandler(String btn) {
    if (btn == "runCheckNow") {
        logDebug "Run check now clicked"
        runCheck()
    }
}

/* ---------------------------------------------------------------------------
 * The check
 * ------------------------------------------------------------------------- */

// Scheduled entry point.
def dailyCheck() {
    runCheck()
}

// Run the health check, store the report for the app page, and notify.
private void runCheck() {
    Integer threshold = (batteryThreshold ?: DEFAULT_BATTERY_THRESHOLD) as Integer
    Integer hours = (inactivityHours ?: DEFAULT_INACTIVITY_HOURS) as Integer

    List lowBattery = findLowBattery(threshold)        // [[name, level]]
    List unknownBattery = findUnknownBattery()         // [name]
    List inactive = findInactive(hours)                // [[name, lastSeen]]

    boolean hasProblem = lowBattery || unknownBattery || inactive
    List sections = buildSections(lowBattery, unknownBattery, inactive, hours)
    String message = renderReport(sections)

    // Save the report so the app page can show it.
    state.lastReport = message
    state.lastRunTime = formatDate(new Date())
    log.info "Device Health Monitor report: ${message}"

    if (hasProblem || onlyNotifyOnProblem == false) {
        sendReport(truncateReport(sections, MAX_NOTIFICATION_LENGTH))
    } else {
        logDebug "No problems found; not sending a notification"
    }
}

// Battery devices whose numeric battery level is below the threshold,
// sorted lowest first.
private List findLowBattery(Integer threshold) {
    List results = []
    (batteryDevices ?: []).each { dev ->
        BigDecimal level = batteryLevel(dev)
        logDebug "${dev.displayName}: battery=${level}"
        if (level != null && level < threshold) {
            results << [name: dev.displayName, level: level]
        }
    }
    return results.sort { it.level }
}

// Battery devices that report no (or a non-numeric) battery value.
private List findUnknownBattery() {
    return (batteryDevices ?: []).findAll { batteryLevel(it) == null }
        .collect { it.displayName }
        .sort()
}

// Devices whose last activity is older than the threshold, or unknown.
// Sorted oldest first, with "never seen" devices at the top.
private List findInactive(Integer hours) {
    long cutoff = now() - (hours * 60L * 60L * 1000L)
    List results = []
    (activityDevices ?: []).each { dev ->
        Date last = lastActivity(dev)
        logDebug "${dev.displayName}: lastActivity=${last}"
        if (last == null || last.time < cutoff) {
            results << [name: dev.displayName, lastSeen: last]
        }
    }
    return results.sort { it.lastSeen?.time ?: 0L }
}

// Read the battery attribute as a number, or null if missing/unparseable.
// Read-only: currentValue() does not send anything to the device.
private BigDecimal batteryLevel(dev) {
    try {
        def raw = dev.currentValue("battery")
        if (raw == null || raw.toString().trim() == "") return null
        return new BigDecimal(raw.toString().trim())
    } catch (e) {
        logDebug "Could not read battery for ${dev?.displayName}: ${e}"
        return null
    }
}

// Read the device's last activity time. getLastActivity() should return a
// Date or null; other types are handled defensively. Read-only.
private Date lastActivity(dev) {
    try {
        def last = dev.getLastActivity()
        if (last == null) return null
        if (last instanceof Date) return (Date) last
        if (last instanceof Number) return new Date(((Number) last).longValue())
        return toDateTime(last.toString())
    } catch (e) {
        logDebug "Could not read last activity for ${dev?.displayName}: ${e}"
        return null
    }
}

// Group the problems into report sections: [title, items], where each item
// is one device's text. Empty sections are left out.
private List buildSections(List lowBattery, List unknownBattery, List inactive, Integer hours) {
    List sections = []
    if (lowBattery) {
        sections << [title: "Low battery",
                     items: lowBattery.collect { "${it.name} ${it.level.stripTrailingZeros().toPlainString()}%".toString() }]
    }
    if (unknownBattery) {
        sections << [title: "Battery unknown", items: unknownBattery]
    }
    if (inactive) {
        sections << [title: "No activity in ${hours}h".toString(),
                     items: inactive.collect {
                         "${it.name} - last seen ${it.lastSeen ? formatDate(it.lastSeen) : 'never'}".toString()
                     }]
    }
    return sections
}

// Render the single summary message, e.g.
//   Device Health Monitor
//   Low battery (2): Front Door 12%, Back Door 18%
//   Battery unknown (1): Garage Sensor
//   No activity in 24h (1): Porch Motion - last seen Dec 3, 2026 7:15 PM
// If maxItems is given, only the first maxItems device entries are listed
// (section counts still show the full totals).
private String renderReport(List sections, Integer maxItems = null) {
    if (!sections) {
        if (!batteryDevices && !activityDevices) return "Device Health Monitor: no devices selected."
        return "Device Health Monitor: all devices OK."
    }
    List lines = ["Device Health Monitor"]
    int remaining = (maxItems == null) ? (sections.sum { it.items.size() } as int) : maxItems
    sections.each { s ->
        List shown = s.items.take(Math.min(remaining, s.items.size()))
        remaining -= shown.size()
        if (shown) lines << "${s.title} (${s.items.size()}): ${shown.join(', ')}".toString()
    }
    return lines.join("\n")
}

// Render the report so it fits in maxLength characters. If the full report
// is too long, drop device entries from the end and add "…and N more".
private String truncateReport(List sections, Integer maxLength) {
    String full = renderReport(sections)
    if (full.length() <= maxLength) return full
    int total = sections.sum { it.items.size() } as int
    for (int shown = total - 1; shown >= 0; shown--) {
        String text = renderReport(sections, shown) + "\n…and ${total - shown} more"
        if (text.length() <= maxLength) return text
    }
    return full.take(maxLength)
}

// Send the message to every selected notification device.
private void sendReport(String message) {
    if (!notifyDevices) {
        log.warn "No notification devices selected; report not sent"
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

// Device names are user-entered; escape them before showing as HTML.
private String escapeHtml(String s) {
    return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
}

private void logDebug(String msg) {
    if (logEnable) log.debug msg
}
