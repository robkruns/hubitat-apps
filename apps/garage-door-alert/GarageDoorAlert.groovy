/**
 *  Garage Door Alert
 *
 *  A Hubitat Elevation user app that emails you if a garage door is left open.
 *  Supports two independently configurable checks:
 *    1. A scheduled daily check (default 9:30 PM, optional days of the week).
 *    2. An anytime duration check that alerts if a door stays open longer than
 *       a set number of minutes (default 120 minutes / 2 hours), with optional
 *       repeat reminders while it remains open.
 *
 *  Works with garage door controllers such as Konnected (capability.garageDoorControl)
 *  as well as regular door/contact sensors (capability.contactSensor).
 *
 *  This app is strictly read-only: it only reads each device's "door" or
 *  "contact" attribute and listens to open/close events. It never sends open
 *  or close commands to your garage doors. The only commands it sends are
 *  deviceNotification() to the notification device(s) you pick.
 */

definition(
    name: "Garage Door Alert",
    namespace: "robkruns",
    author: "Rob Kaloustian",
    description: "Email me if a garage door is open at a set time or stays open too long.",
    category: "Convenience",
    iconUrl: "",
    iconX2Url: "",
    singleInstance: false,
    singleThreaded: true
)

@groovy.transform.Field static final String DEFAULT_TIME_LABEL = "9:30 PM"
@groovy.transform.Field static final String DEFAULT_CRON = "0 30 21 * * ?"   // 9:30 PM daily
@groovy.transform.Field static final Integer DEFAULT_OPEN_MINUTES = 120       // 2 hours
@groovy.transform.Field static final Integer DEBUG_LOG_SECONDS = 1800         // 30 minutes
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
// on screen without clicking Done first, and conditional sections show/hide
// right away when you toggle them.
def mainPage() {
    dynamicPage(name: "mainPage", title: "Garage Door Alert", install: true, uninstall: true) {
        section("Garage doors and sensors") {
            input "garageDoors", "capability.garageDoorControl",
                title: "Garage door opener(s) (e.g. Konnected)", multiple: true, required: false,
                submitOnChange: true
            input "contactSensors", "capability.contactSensor",
                title: "Door / contact sensor(s) (optional)", multiple: true, required: false,
                submitOnChange: true
            if (!garageDoors && !contactSensors) {
                paragraph "Select at least one garage door opener or contact sensor above."
            }
        }
        section("Scheduled check") {
            input "enableScheduledCheck", "bool",
                title: "Check at a set time each day", defaultValue: true, submitOnChange: true
            if (scheduledCheckEnabled()) {
                input "checkTime", "time",
                    title: "Daily check time", defaultValue: "21:30", required: true
                input "checkDays", "enum",
                    title: "Only on these days (leave empty for every day)", options: DAYS,
                    multiple: true, required: false
            }
        }
        section("Left-open duration alert") {
            input "enableOpenDurationAlert", "bool",
                title: "Alert if a door stays open too long (any time)", defaultValue: true,
                submitOnChange: true
            if (durationAlertEnabled()) {
                input "openDurationMinutes", "number",
                    title: "Alert after open for (minutes)", range: "1..1440",
                    defaultValue: DEFAULT_OPEN_MINUTES, required: true, submitOnChange: true
                input "repeatOpenAlert", "bool",
                    title: "Send repeat reminders while still open (at the same interval)",
                    defaultValue: false, submitOnChange: true
            }
        }
        section("Notification") {
            input "notifyDevices", "capability.notification",
                title: "Notification device(s) - pick your email device here", multiple: true, required: true,
                submitOnChange: true
            input "emailSubject", "bool",
                title: "Put the result in the email subject (Hubitat's Email Notification driver). " +
                    "Turn off if other notification devices show \"Subject:\" in the message.",
                defaultValue: true, submitOnChange: true
            input "notifyWhenAllClosed", "bool",
                title: "Also notify when all doors are closed (scheduled and manual checks)",
                defaultValue: false, submitOnChange: true
        }
        section("Run now") {
            input "runCheckNow", "button", title: "Run check now"
            if (state.lastReport) {
                String report = escapeHtml(state.lastReport).replace("\n", "<br>")
                String subject = (useSubject() && state.lastSubject) ? "Subject: ${escapeHtml(state.lastSubject)}<br><br>" : ""
                paragraph "<b>Last check (${state.lastRunTime}):</b><br>${subject}${report}"
            } else {
                paragraph "No check yet. Click \"Run check now\" or wait for a scheduled or duration alert."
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
    log.info "Garage Door Alert installed"
    initialize()
}

def updated() {
    log.info "Garage Door Alert updated"
    unsubscribe()
    unschedule()
    initialize()
}

def initialize() {
    if (scheduledCheckEnabled()) {
        String cron = buildCron()
        logDebug "Scheduling daily check with cron '${cron}'"
        schedule(cron, "scheduledCheck")
    } else {
        logDebug "Scheduled daily check is disabled"
    }

    if (durationAlertEnabled()) {
        if (garageDoors) {
            subscribe(garageDoors, "door", "doorEventHandler")
        }
        List extraContacts = contactOnlyDevices()
        if (extraContacts) {
            subscribe(extraContacts, "contact", "contactEventHandler")
        }
        syncOpenTracking()
        scheduleNextDurationCheck()
    } else {
        logDebug "Left-open duration alert is disabled"
        state.openSince = [:]
        state.alertedOpen = [:]
    }

    if (logEnable) runIn(DEBUG_LOG_SECONDS, "logsOff")
}

// Quartz cron: sec min hour day-of-month month day-of-week. When days of the
// week are chosen, day-of-month must be "?". Falls back to 9:30 PM if the
// time setting is missing or cannot be parsed.
private String buildCron() {
    String minute = "30"
    String hour = "21"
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
 * Scheduled / manual check
 * ------------------------------------------------------------------------- */

def scheduledCheck() {
    if (!scheduledCheckEnabled()) {
        logDebug "Scheduled check fired while disabled; ignoring"
        return
    }
    runCheck()
}

private void runCheck() {
    List monitored = allMonitoredDevices()
    Map states = findDoorStates(monitored)
    List openNames = states.open
    List unknownNames = states.unknown
    String timeLabel = formatTime(new Date())
    String message
    String subject

    if (!monitored) {
        message = "Garage Door Alert: no garage doors or sensors selected."
        subject = "Garage Door Alert: no devices selected"
    } else if (openNames || unknownNames) {
        List sections = []
        if (openNames) {
            sections << renderList("${doorCountPhrase(openNames.size(), true)} still open at ${timeLabel}:", openNames)
        }
        if (unknownNames) {
            sections << renderList("Couldn't tell whether ${doorCountPhrase(unknownNames.size(), false)} open or closed:", unknownNames)
        }
        message = sections.join("\n\n")
        subject = scheduledSubject(openNames.size(), unknownNames.size(), timeLabel)
    } else {
        int count = monitored.size()
        message = (count == 1) ?
            "Your garage door was closed at ${timeLabel}." :
            "All ${count} monitored garage doors were closed at ${timeLabel}."
        subject = (count == 1) ?
            "Garage door closed at ${timeLabel}" :
            "All garage doors closed at ${timeLabel}"
    }

    recordAndMaybeNotify(message, subject, (openNames || unknownNames || notifyWhenAllClosed) as boolean)
}

/* ---------------------------------------------------------------------------
 * Left-open duration tracking and alert
 * ------------------------------------------------------------------------- */

def doorEventHandler(evt) {
    handleDoorEvent(evt, true)
}

def contactEventHandler(evt) {
    handleDoorEvent(evt, false)
}

private void handleDoorEvent(evt, boolean isGarageDoor) {
    if (!durationAlertEnabled()) return
    String devId = evt?.device?.id?.toString() ?: evt?.deviceId?.toString()
    if (!devId) return
    // If a device was picked in both inputs, only track its "door" events.
    if (!isGarageDoor && isGarageDoorId(devId)) return

    String val = evt?.value?.toString()?.trim()?.toLowerCase()
    logDebug "Event from ${evt?.displayName ?: devId} (${isGarageDoor ? 'door' : 'contact'}): ${val}"

    Map openSince = openSinceMap()
    Map alertedOpen = alertedOpenMap()

    if (val == "open" || (isGarageDoor && val == "opening")) {
        if (!openSince.containsKey(devId)) {
            openSince[devId] = now()
            alertedOpen.remove(devId)
            state.openSince = openSince
            state.alertedOpen = alertedOpen
        }
        scheduleNextDurationCheck()
    } else if (val == "closed") {
        openSince.remove(devId)
        alertedOpen.remove(devId)
        state.openSince = openSince
        state.alertedOpen = alertedOpen
        scheduleNextDurationCheck()
    }
}

// Reconcile state.openSince with the currently selected devices so that:
//  - removed devices are dropped (keeps state bounded)
//  - doors already open when the app is saved start their timer immediately
//  - doors that are already closed are cleared
private void syncOpenTracking() {
    Map prevOpen = openSinceMap()
    Map prevAlerted = alertedOpenMap()
    Map nextOpen = [:]
    Map nextAlerted = [:]
    long nowMs = now()

    allMonitoredDevices().each { item ->
        String devId = item.dev.id.toString()
        String st = readDoorState(item.dev, item.isGarageDoor)
        if (st == "open") {
            nextOpen[devId] = prevOpen.containsKey(devId) ? toLong(prevOpen[devId], nowMs) : nowMs
            if (prevAlerted.containsKey(devId)) {
                nextAlerted[devId] = toLong(prevAlerted[devId], nowMs)
            }
        }
    }

    state.openSince = nextOpen
    state.alertedOpen = nextAlerted
}

// Called by runIn() when the soonest open-duration threshold (or repeat
// reminder) is reached. Combines all due doors into a single notification.
def durationCheck() {
    if (!durationAlertEnabled()) return

    long nowMs = now()
    int mins = durationMinutes()
    long thresholdMs = mins * 60L * 1000L
    // Small tolerance for Hubitat scheduler jitter so a timer firing 1s early
    // still triggers instead of rescheduling for 1s later.
    long jitterMs = 2000L

    Map openSince = openSinceMap()
    Map alertedOpen = alertedOpenMap()
    List dueLines = []

    allMonitoredDevices().each { item ->
        String devId = item.dev.id.toString()
        String st = readDoorState(item.dev, item.isGarageDoor)
        if (st == "closed") {
            openSince.remove(devId)
            alertedOpen.remove(devId)
            return
        }
        // Leave openSince intact when a door transiently reads "unknown" so
        // its original open time is preserved if it reports "open" again;
        // scheduleNextDurationCheck() skips non-open doors to avoid polling.
        if (st != "open") return

        long openedAt = openSince.containsKey(devId) ? toLong(openSince[devId], nowMs) : nowMs
        openSince[devId] = openedAt

        boolean alreadyAlerted = alertedOpen.containsKey(devId)
        long lastAlertAt = alreadyAlerted ? toLong(alertedOpen[devId], 0L) : 0L
        boolean isDue = (!alreadyAlerted && (nowMs - openedAt) >= (thresholdMs - jitterMs)) ||
                        (alreadyAlerted && repeatOpenAlert && (nowMs - lastAlertAt) >= (thresholdMs - jitterMs))

        if (isDue) {
            long elapsedMins = Math.max(1L, Math.round((nowMs - openedAt) / 60000.0) as long)
            dueLines << "${item.dev.displayName} (open ${formatDurationShort(elapsedMins)})".toString()
            alertedOpen[devId] = nowMs
        }
    }

    state.openSince = openSince
    state.alertedOpen = alertedOpen

    if (dueLines) {
        dueLines.sort()
        String durationLabel = formatDurationLong(mins)
        String timeLabel = formatTime(new Date(nowMs))
        String heading = (dueLines.size() == 1) ?
            "This garage door has been open for over ${durationLabel} (as of ${timeLabel}):" :
            "These ${dueLines.size()} garage doors have been open for over ${durationLabel} (as of ${timeLabel}):"
        String message = renderList(heading, dueLines)
        String subject = (dueLines.size() == 1) ?
            "Garage door open for over ${durationLabel}" :
            "${dueLines.size()} garage doors open for over ${durationLabel}"
        recordAndMaybeNotify(message, subject, true)
    }

    scheduleNextDurationCheck()
}

// Schedule a single runIn() for the next door that will reach its open
// threshold (or repeat interval). Cancels any pending durationCheck if no
// tracked doors need a future alert.
private void scheduleNextDurationCheck() {
    if (!durationAlertEnabled()) {
        unschedule("durationCheck")
        return
    }

    Map openSince = openSinceMap()
    if (!openSince) {
        unschedule("durationCheck")
        return
    }

    long nowMs = now()
    long thresholdMs = durationMinutes() * 60L * 1000L
    Map alertedOpen = alertedOpenMap()
    Long soonestWaitMs = null

    allMonitoredDevices().each { item ->
        String devId = item.dev.id.toString()
        if (!openSince.containsKey(devId)) return
        if (readDoorState(item.dev, item.isGarageDoor) != "open") return

        long openedAt = toLong(openSince[devId], nowMs)
        Long dueAt = null
        if (!alertedOpen.containsKey(devId)) {
            dueAt = openedAt + thresholdMs
        } else if (repeatOpenAlert) {
            dueAt = toLong(alertedOpen[devId], nowMs) + thresholdMs
        }
        if (dueAt != null) {
            long waitMs = Math.max(1000L, dueAt - nowMs)
            if (soonestWaitMs == null || waitMs < soonestWaitMs) {
                soonestWaitMs = waitMs
            }
        }
    }

    if (soonestWaitMs != null) {
        int delaySeconds = Math.max(1, Math.ceil(soonestWaitMs / 1000.0) as int)
        logDebug "Scheduling durationCheck in ${delaySeconds}s"
        runIn(delaySeconds, "durationCheck", [overwrite: true])
    } else {
        unschedule("durationCheck")
    }
}

/* ---------------------------------------------------------------------------
 * Device inspection
 * ------------------------------------------------------------------------- */

// Combine garageDoors and contactSensors without duplicates. If a device is
// selected in both, prefer its garageDoorControl ("door") attribute.
private List allMonitoredDevices() {
    List results = []
    Set seenIds = [] as Set
    (garageDoors ?: []).each { dev ->
        String id = dev.id.toString()
        if (seenIds.add(id)) {
            results << [dev: dev, isGarageDoor: true]
        }
    }
    (contactSensors ?: []).each { dev ->
        String id = dev.id.toString()
        if (seenIds.add(id)) {
            results << [dev: dev, isGarageDoor: false]
        }
    }
    return results
}

private List contactOnlyDevices() {
    Set gdoIds = ((garageDoors ?: []).collect { it.id.toString() }) as Set
    return (contactSensors ?: []).findAll { !gdoIds.contains(it.id.toString()) }
}

private boolean isGarageDoorId(String devId) {
    return (garageDoors ?: []).any { it.id.toString() == devId }
}

// Read-only: currentValue() does not send anything to the device.
// Returns "open", "closed", or "unknown".
private String readDoorState(dev, boolean isGarageDoor) {
    String attr = isGarageDoor ? "door" : "contact"
    def value = null
    try {
        value = dev.currentValue(attr)
    } catch (e) {
        log.warn "Could not read ${attr} for ${dev?.displayName}: ${e}"
    }
    logDebug "${dev.displayName}: ${attr}=${value}"
    String v = value?.toString()?.trim()?.toLowerCase()
    if (v == "open" || (isGarageDoor && v == "opening")) return "open"
    if (v == "closed" || (isGarageDoor && v == "closing")) return "closed"
    return "unknown"
}

private Map findDoorStates(List monitored) {
    List open = []
    List unknown = []
    monitored.each { item ->
        String st = readDoorState(item.dev, item.isGarageDoor)
        if (st == "open") {
            open << item.dev.displayName
        } else if (st != "closed") {
            unknown << item.dev.displayName
        }
    }
    return [open: open.sort(), unknown: unknown.sort()]
}

/* ---------------------------------------------------------------------------
 * Formatting and notifications
 * ------------------------------------------------------------------------- */

// Email subject for the scheduled/manual check. Must not contain a comma:
// Hubitat's Email Notification driver ends the subject at the first comma.
private String scheduledSubject(int openCount, int unknownCount, String timeLabel) {
    if (openCount) return "${doorCount(openCount)} still open at ${timeLabel}"
    return "Couldn't tell whether ${doorCount(unknownCount)} ${unknownCount == 1 ? 'was' : 'were'} open at ${timeLabel}"
}

private String doorCount(int n) {
    return (n == 1) ? "1 garage door" : "${n} garage doors"
}

private String doorCountPhrase(int n, boolean capitalized) {
    String phrase = (n == 1) ? "this garage door was" : "these ${n} garage doors were"
    return capitalized ? phrase.substring(0, 1).toUpperCase() + phrase.substring(1) : phrase
}

// A sentence followed by one "- name" line per device.
private String renderList(String heading, List items) {
    return ([heading] + items.collect { "- ${it}".toString() }).join("\n")
}

private void recordAndMaybeNotify(String message, String subject, boolean shouldSend) {
    log.info "Garage Door Alert: ${message}"
    state.lastReport = message
    state.lastSubject = subject
    state.lastRunTime = formatDate(new Date())

    if (shouldSend) {
        sendNotification(useSubject() ? "Subject: ${subject},${message}" : message)
    } else {
        logDebug "All doors closed; not sending a notification"
    }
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

private boolean scheduledCheckEnabled() {
    return enableScheduledCheck != false
}

private boolean durationAlertEnabled() {
    return enableOpenDurationAlert != false
}

private int durationMinutes() {
    try {
        int val = (openDurationMinutes != null) ? (openDurationMinutes as Integer) : DEFAULT_OPEN_MINUTES
        return Math.max(1, val)
    } catch (e) {
        return DEFAULT_OPEN_MINUTES
    }
}

private boolean useSubject() {
    return emailSubject != false
}

private Map openSinceMap() {
    return (state.openSince instanceof Map) ? new LinkedHashMap(state.openSince) : [:]
}

private Map alertedOpenMap() {
    return (state.alertedOpen instanceof Map) ? new LinkedHashMap(state.alertedOpen) : [:]
}

private long toLong(val, long fallback) {
    try {
        if (val instanceof Number) return ((Number) val).longValue()
        return Long.parseLong(val.toString())
    } catch (e) {
        return fallback
    }
}

// "2 hours", "1 hour 30 minutes", "45 minutes" (no commas, safe for email subject).
private String formatDurationLong(int totalMinutes) {
    int h = (totalMinutes / 60) as int
    int m = totalMinutes % 60
    List parts = []
    if (h > 0) parts << (h == 1 ? "1 hour" : "${h} hours")
    if (m > 0) parts << (m == 1 ? "1 minute" : "${m} minutes")
    return parts.join(" ")
}

// "2h 5m", "2h", "45m"
private String formatDurationShort(long totalMinutes) {
    long h = (totalMinutes / 60L) as long
    long m = totalMinutes % 60L
    if (h > 0 && m > 0) return "${h}h ${m}m"
    if (h > 0) return "${h}h"
    return "${m}m"
}

private TimeZone tz() {
    return location?.timeZone ?: TimeZone.getDefault()
}

private String formatDate(Date d) {
    return d.format("MMM d, yyyy h:mm a", tz())
}

private String formatTime(Date d) {
    return d.format("h:mm a", tz())
}

private String escapeHtml(String s) {
    return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
}

private void logDebug(String msg) {
    if (logEnable) log.debug msg
}
