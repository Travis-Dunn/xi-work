# Handoff: iMet-XI (as of 2026-12-16)

## Who and what

I'm a contractor for InterMet Systems (the client), working on **iMet-XI**, a
Java/Swing rewrite of the client's iMet-XS app (XS source is lost). XI
configures and reads data from InterMet's X-series devices (X4 first, then
XQ2, maybe XF) through device plugins. Work is governed by SoW 205196 Rev 05
(Rev 04 added the XQ2, #40–#56; Rev 05 defined #22).
The X4 manual is 252100.0200 Rev 12 and the XQ2 manual 252013 Rev 13. Ask
me for a PDF if it's not attached.

How I like to work: go slowly and explain every step and why. Keep changes
small, and let me review diffs before anything big. Use your judgement where
the SoW is silent. Where the SoW's wording and its pictures disagree, go with
the wording.

Billing: the SoW tracks hours per category (XQ2 plugin, X4 plugin, XF plugin,
iMet-XI software, and Mycelium/pluginBase on a separate PO). Point it out
when work drifts into pluginBase/framework territory.

## Repos

- **`Travis-Dunn/xi-work`**: the single multi-module Maven repo. Work is
  merged to `master` by pull request; check that the last session's branch
  was merged before starting (one was left unmerged once).
- `Travis-Dunn/xi` and `Travis-Dunn/X4-Plugin`: old repos, superseded. Their
  work (branch `plugin-transport-ack`) was carried into xi-work.
- `InterMet-Systems/iMet-XI`: the client's repo; Claude can't reach it. I work
  from a private copy, with the client's OK.
- `InterMet-Systems/pluginBase` (public): the plugin-interface spec
  (`com.intermet.mycelium.*`). The client has cooled on following it
  strictly. Take its narrow interfaces, not the whole framework.

## Layout, build, conventions

- Modules:
  - `plugin-api`: shared `PluginTest` and `PluginTransport`
  - `app`: the Swing app
  - `plugins/x4`: the X4 plugin and `lexicons/lexicon.json`
  - `plugins/xq2`: the XQ2 plugin and `lexicons/lexicon-xq2.json`
  - `distribution`: stages a runnable folder plus a zip
- Stack: Java 17, jssc 2.9.5 (serial), FlatLaf, Jackson, JFreeChart.
  `slf4j-nop` silences jssc's SLF4J warning.
- **Build:** from the root, `mvn clean package` (or `verify`). That produces:
  - the runnable folder `distribution/target/xi-work/`
  - the portable zip `distribution/target/xi-work-0.3.1.zip` (needs Java 17+)
- **Version:** set once, in the six POMs (`<version>`, the root and each
  module's `<parent>`). The build writes it into the app's
  `version.properties`, which the title and the part number read
  (`AppInfo`). Bump it for each build sent to QA.
- **Stale-copy trap:** building or running from IntelliJ does NOT refresh
  `plugins/X4Plugin.jar` or `lexicons/` in the distribution folder. After any
  plugin or lexicon change, run the root Maven build. A stale plugin caused a
  confusing "port busy" error once.
- **Linux:**
  - If `./run.sh` says permission denied, use `sh run.sh`. The zip stores
    755, but some unzip tools or noexec drives lose it.
  - Serial access needs the `dialout` group.
- **Line endings:** Java sources use CRLF, and several have no final newline.
  Keep both; don't reformat files. The lexicon, POMs and docs use LF.
- `AppPaths` gives the app's home (for the lexicon/plugin indicators, the
  Data folder and error messages), in this order: the `imet.home` property,
  then jpackage's `app.dir`, then `user.dir`. **`Loader` does not use it**:
  it reads `plugins.dir` / `lexicons.dir`, else the working directory. The
  zip's scripts and the installer set things so both agree; see Deferred.
- `Loader` loads each lexicon, then the jar it names. The plugin's class
  comes from the jar's `Plugin-Class` manifest entry; a jar without one
  (the X4's) is taken to hold `com.imet.plugin.PluginTestExample`. A jar
  that doesn't match this build is skipped with a console message.
- **Tabs:** each tab is its own device. Every J1 connection gets a plugin
  object of its own (`Loader.NewPluginX4()`): a plugin object holds one
  device's transport, and when the tabs shared one, both tabs' commands
  went to whichever X4 connected last. `Loader.GetPluginX4()` now only
  says the plugin is available. Closing a tab disconnects its J1 and J3.
  A new tab is told which lexicons and plugins the scanner has already
  found (before, a second tab reported them all missing and refused to
  select a product). `tools/harness/two.sh` runs two fake X4s in two tabs.

## Architecture (agreed)

**The app owns the connection**: ports, open/close, baud, threads, UI state
and errors. **The plugin owns the protocol**: commands, reply parsing and
skipping streamed data lines.

- **`X4Connection`** (J1, 115200 8-N-1) opens the port and starts a reader
  thread right away; it's the only reader of the port. Then it hands the
  plugin a `SerialPortTransport` and calls `startComm()` (the ACK handshake).
  `getPlugin()` gives panels the plugin bound to the connection. On
  disconnect: `plugin.stopComm()` first, then stop the reader, then close.
- **The reader thread** passes each chunk to:
  - the transport's 64 KB ring buffer, which the plugin reads, with the
    oldest bytes dropped when full
  - receive listeners (the Data screen's J1 terminal)
- **Message calls** (`PluginTest`, all ASCII):
  - `messageType_q("name")` → value
  - `messageType_c("name=value")` → nothing
  - `messageType_p("name=arg")` → value
  - They never throw (my decision). Failure returns `null` (for `_c`, nothing
    is sent). For `configurePortTo…`, an empty result means "the port is set
    to a different sensor".
- **The plugin** (`PluginTestExample`):
  - prefix-matches replies, skips data lines and ignores a leading `/`
  - runs one call at a time (`synchronized`)
  - ACK and query timeouts are both 2 s (see open item 1)
- **Supported messages:**
  - query + command: `serialNumber`, `dataPublishingFrequency`,
    `pressureBias`, `toggleDataPublishing` (1/0 in the lexicon, ON/OFF on the
    device), `j3BaudRate`
  - query only: `boardDataFormat` (/CBD?, returns e.g. `0,30720`)
  - query only: `acknowledgeDevice` (/ACK?, returns 1 or 0)
  - command only: `resetBoardData` (/CBD=0,0)
  - query only: `sdCardDataSize` (/GET?, bytes in log.dat, or -1)
  - query + command: `eraseSDCardData` (/ERD). Both wait for the X4's
    answer (up to 30 s); the query returns 1 for "Complete", 0 for "Card
    not detected", 2 for "Data publishing must be turned OFF before card
    can be erased..." (a real X4 refuses while publishing; QA,
    2026-12-02; not in the manual).
  - command only: `getSDCardData` (/GET). It only starts the X4 sending;
    the app reads what follows from J1 itself.
  - parameterized + command: `configurePortToEmpty` / `AirThermistor` /
    `HYT271` / `SerialForward` for ports 4–9. The queries return the values
    the lexicon lists; the trailing bitmask is NOT returned. The commands
    take the port, then those same values, and always send a bitmask of 0.
- **Lexicon** (`lexiconVersion` 0.5.0, 15 messages): 0.5.0 removed the
  eight messages the plugin never implemented (`serialPort`,
  `forwardByteStream`, `restartDevice`, `firmwareVersion`,
  `remoteFirmwareUpdate`, `enablePort`, `forwardBytesToJ6`/`J7`). 0.4.0 added
  `eraseSDCardData`'s third answer, 2 (refused, publishing is on). 0.3.0 added
  `sdCardDataSize`, gave `eraseSDCardData` a query form, and turned
  `getSDCardData` from a query into a command (my changes, not yet put to
  the client). 0.2.0 added `j3BaudRate` and
  `boardDataFormat`. Fixed `serialNumber`'s `return_q`, and the duplicate
  `return_p` → `return_p_len` in all four `configurePortTo…`.
- **App use of the plugin:**
  - J1 connect reads every setting once (`X4Connection.readSettings`, SoW
    #14) into an `X4Settings`, including `boardDataFormat`. The Hardware,
    Configuration and Data screens all use that one read
    (`connection.getSettings()`); nothing re-reads while connected.
  - Each port needs up to four `_p` calls: "empty?", then each sensor,
    starting with the one the port is meant for.
  - A setting with no reply is named in `X4Settings.missing()` and reported
    on screen. After two unanswered queries in a row the rest are skipped.
  - `X4Connection.sendCommand` has been removed.
- **Configure X4 (#26):** `X4Connection.configure(wanted)` sends the
  settings that differ from what the X4 was last known to hold
  (`X4SettingsWriter`), reads all the settings back, and repeats for any
  that still differ, up to three passes. It returns the names of any the X4
  still doesn't hold. The other screens are then given the new settings.
  - If the settings held are incomplete (a query went unanswered), they are
    read again first; if they still are, nothing is sent and the screen
    says which could not be read.
  - Numbers are compared to the seven significant digits both devices keep
    (`SevenDigits`): a value is sent if it is a unit or more of the seventh
    digit from the one held, and one just written is confirmed if it reads
    back within two units.
  - The X4 never acknowledges an assignment, so the read-back is the check.
  - The plugin waits 1.5 s after every assignment before anything else can
    be sent (`ASSIGNMENT_SETTLE_MS`); see "How the X4 handles commands".
    That is why only differing settings are sent.
  - Order: board data format and ports first, then serial number, bias, J3
    baud, frequency, and data on/off last.
  - A port showing "Other (left unchanged)" is not written.
  - Board data is always `/CBD=0,0` (SoW #16), so a device on the factory
    `0,30720` gains the four battery columns the first time.
- **Restore Data Defaults (#22):** asks first, then writes
  `X4Settings.dataDefaults(...)` through the same `configure` as Configure
  X4: J3 at 115200, J4–J9 to no sensor, DPF 1, `/CBD=0,0`, TDP on. The
  serial number and pressure bias are passed in as the X4 holds them, so
  they are never sent. It is the one thing on the screen that writes
  without Configure X4 (my reading of #22 against #26), hence the
  confirmation.
- **Load from File, Save to File (#24, #25):** `X4SettingsFile`. The
  format is ours: `name=value` lines, described in that class. They read
  and fill the screen only; nothing reaches the X4 until Configure X4.
  - Save writes the screen, not the X4, and refuses a screen with a
    mistake on it. A port showing "Other (left unchanged)" is left out.
  - Load leaves alone any setting the file leaves out, and changes
    nothing if the file has a mistake (reported with its line number) or
    names a sensor the screen doesn't offer on that port.
  - A file carries its X4's serial number and pressure bias, so it works
    as a backup. Loaded onto a different X4, the status line warns in
    orange that Configure X4 will replace that X4's. To share a setup
    without them, delete those two lines from the file.
- **The microSD card (#35, #36):** `X4Connection.eraseCard`,
  `cardDataSize`, `startCardData`; `CardDownload` saves the stream.
  - A real X4 refuses `/ERD` while it is publishing (QA, 2026-12-02).
    `eraseCard` tries first; on the plugin's "refused" answer it sends
    `toggleDataPublishing=0`, erases again, then always sends
    `toggleDataPublishing=1` and reads it back. If the X4 doesn't confirm
    it is back on, the Data screen says so in red. The sequence is the
    app's, built from three lexicon messages; the plugin only reports the
    refusal.
  - While the card is being erased or downloaded, Configure X4 and
    Restore Data Defaults are disabled, and the card buttons are
    disabled while those two write (`setCardBusyListener`,
    `setWritingListener`, wired in `TabContentPanel`).
  - The plugin interface has no call that returns a stream, and log.dat
    can be megabytes (about 11 kB/s at 115200 baud), so the plugin only
    sends `/GET` and the app's J1 listener takes the bytes, counting them
    against `/GET?` for the progress bar.
  - Nothing marks the end of the stream, so `CardDownload` decides: once
    the expected bytes are in, the first 300 ms pause is the end; before
    that, 5 s of silence, or of a trickle under a tenth of the peak rate
    (data lines), is an early stop. Slightly more than `/GET?` said can
    arrive, since the X4 logs to the card until `/GET` is acted on; it is
    all kept.
  - While it runs: the button reads Cancel; the fields ignore J1 (the
    card's lines are old data); the J1 terminal and any PC log still get
    everything. Cancel only stops saving: the manual has no command to
    stop the X4 sending. So after Cancel, or a failed write, the download
    stays in place with its file closed, counting bytes, until
    `CardDownload` sees the end; only then do the fields and buttons come
    back.
  - Unknown until tried on a real X4: whether `/GET?` matches the bytes
    sent, how fast and how evenly the X4 sends, how long `/ERD` takes, and
    whether a data line can slip in just after `/GET` is sent (it would
    land at the start of the file).
- **Calibration files:** `ThermistorCalibration` is not X4-specific; the
  XQ2's "Load Coefficients From File" (#50) names the same file.
- **How the X4 handles commands** (worked out from real-X4 logs,
  2026-11-12; not from the manual):
  - While publishing, the X4 acts on commands once per publishing cycle,
    just before it sends a data line. A cycle takes about 0.7 s however
    high DPF is set (at DPF=3 the uptime still steps by 0.70).
  - At DPF=1 there is a gap of about 0.3 s after each line in which
    commands are answered within 20 ms. At DPF of about 1.4 and above
    there is no gap, and every reply takes up to 0.7 s.
  - Only one command can wait. `/DPF=4` followed 150 ms later by `/DPF?`
    got the reply to `/DPF?` and the 4 was never taken.
  - This also explains the reply latency in open item 1: a 500 ms timeout
    is shorter than a cycle.
  - `tools/fake_x4.py` behaves this way by default (`--busy`).
- **Activity indicator** (not in the SoW; my request, 2026-11-23): a
  line along the bottom of the window, shown only while manufacturing
  features are enabled. It shows what the selected tab last sent to its
  device:
  "Sending /DPF?" for 2.5 s after each send, then "Idle. Last sent /DPF?
  at 14:03:22" in grey; blank when the tab isn't connected. The bytes
  come from `X4Connection.addSendListener`, attached before connecting so
  the handshake shows too (`ActivityBar`, `TabContentPanel.getLastSent`).
- **Console:** every J1 op, raw byte, reply and plugin decision is logged
  with timestamps. The lines don't say which tab they are from.

## Wording

The client asked for on-screen text (statuses, dialogs, tooltips) to be
short and formal: no "Please", no chatty explanations, "did not confirm"
rather than "did not say". Keep new text to that, and to these habits:

- A full sentence ends in a full stop. A bare state ("Synced", "Card
  erased", "Not connected") has none, and neither does a message that ends
  in a reason after a colon.
- An ellipsis is one character (`\u2026`), for something in progress.
- US spelling ("Canceled"). "OK", not "Ok".
- An unexpected failure shows `ErrorHandler.reason(e)`, never the
  exception's class name.
- Errors on the Hardware screen are dialogs (my choice; the SoW's #6
  suggests red text by the control. Revisit only if the client asks).

The exception is the Restore Data Defaults info bubble, whose text is the
SoW's (#22). QA's first report quotes some older wording.

The window opens at 1500 × 950, or the screen's size if that is smaller.

## Graph tab (not in the SoW; a stretch goal agreed verbally, 2026-12-15)

Opened from the three-dots menu ("Graph"); there can be several. It plots
values from the devices connected in the other tabs, against time or one
against another. All of it is app-side, in `com.imet.graph`: the client
was clear that plugins and lexicons have nothing to do with graphing.

- **Where the numbers come from:** each Data screen owns a `DataFeed`
  (name such as "X4 923812", and its channels) and publishes every data
  line it has parsed, so a graph shows what the screen shows. `DataFeeds`
  is the list of connected devices' feeds. A feed exists only while its
  device is connected and its data can be read; nothing is published
  during a card download. The time of a point is the PC's clock when the
  line arrived, so two devices share one time axis.
  - X4 channels: the board columns from Run Time on, and each port's
    sensor values ("J8 Temperature"). XQ2: its eight live values.
  - `9999`, an empty field, or text that isn't a number is a gap in the
    line, not a point.
- **Series** (`GraphSeries`, up to eight, one fixed color each): a device
  and a channel, left or right axis, line / points / both. A series whose
  device disconnects stays, marked "(not connected)", and carries on
  after a gap when a device of that name connects again.
- **Memory** (`SampleBuffer`): each series keeps its newest N points in
  arrays allocated in full when the size is applied or the series added
  (16 bytes a point; default 100,000). If the allocation fails
  (`OutOfMemoryError`), nothing changes and the status line suggests a
  smaller size. The JVM's default heap is a quarter of the PC's RAM.
- **Axis limits** (`NiceScale`, the client's pet peeve): always multiples
  of 1, 2 or 5 × 10ⁿ sized to the data: 10 to 60 for data from 11 to 59,
  never 8.9 to 61. A box zoom opens out to whole tick steps; a drag or
  wheel zoom rounds to a fifth of a step. Typed limits are used as typed.
  Log axes get 1-2-5 limits and labels (`NiceLogAxis`), since JFreeChart
  labels only powers of ten.
- **Drawing** (`GraphChart`): JFreeChart 1.5.6, given points already
  thinned to the plot's width (first/min/max/last per pixel column), so
  two days at 1 Hz redraws in under 0.1 s. No tooltips; the pointer's
  position reads out in a line under the graph. JFreeChart's own
  auto-range and popup menu are not used.
- **Scatter:** "Plot against" another series. Each point is paired with
  the other series' nearest in time, within "Pair within (s)".
- **Saving:** the image as JPEG (or PNG), at 1–4× the on-screen size; all
  the points held as CSV, one row per time, one column per series.
- **JFreeChart is LGPL 2.1.** It is not merged into `xi-app.jar`: it
  ships as `lib/jfreechart-1.5.6.jar`, named on the app jar's
  `Class-Path`, with `lib/README.txt` saying what it is.
  `VerifyDistribution` checks both. **The client hasn't been asked about
  the licence yet.** The Windows installer profile is untested with it.
- **Tests:** unit tests for `NiceScale`, `SampleBuffer`, `GraphExport`.
  `tools/harness/graph.sh` drives the tab on made-up feeds (screenshots
  `out/graph-*.png`); `tools/harness/graph-devices.sh` runs it on the two
  fakes in two tabs.
- **Gaps:** a Data screen calls `DataFeed.gap()` when its device is about
  to go quiet (a card or memory download, an erase, the XQ2's stream
  turned off), so the lines break there.
- **Labels:** tick labels follow the size of the values as well as the
  step (`NiceScale.format(step, largest)`), so a stationary latitude
  reads 42.0000010, 42.0000015, not 4.2E1 throughout. Log-axis ticks are
  written in full; log limits reached by scrolling or dragging are
  rounded to two digits.
- **Not done:** remembering a graph's setup between runs.

## Guards and housekeeping (2026-12-16, pre-handoff sweep)

- **Port auto-detection is gone.** The scanner that probed every serial
  port for an X4 (the Hardware screen's "Detected" column, shown with
  manufacturing features) was removed: it collided with the app's own
  connections and wrote to unrelated devices. Manufacturing features now
  show only the activity indicator, the XQ2's Erase Memory and its
  terminal.
- **Asking before interrupting.** Disconnect, closing a tab and closing
  the window ask first ("Operation in Progress": the action, or Wait)
  while settings are being written, a card or memory is being erased, or
  a download is being saved. Each screen says what it is doing through
  `activity()`; `TabContentPanel.confirmInterrupt` asks.
- **Closing the window** (`MainFrame.exit`) disconnects every tab, so
  logs and downloads are closed properly, then exits.
- **A forced disconnect doesn't wait for the plugin.** `stopComm` is
  given half a second; if the plugin is mid-call (an erase can hold it
  for a minute or two), the transport is ended under it
  (`X4Connection.stopPlugin`, `XQ2Connection.stopPlugin`). Interrupting
  an X4 erase this way leaves data publishing off; the prompt says so.
- **Product choice.** Clicking the selected product again does nothing,
  and the other products are disabled while the tab is connected or
  connecting.
- **Nothing carries over between devices.** The X4 Configuration screen
  is emptied when a connection arrives, and the XQ2's Configuration
  section when one arrives or goes.
- **Number fields** (`ui/NumberInput`): the four device spinners take
  only a plain decimal number in range, with a full stop as the decimal
  point on every system. Anything else stays in the field, a dialog
  states the rule, and Configure refuses until it is corrected.
- **The menu button** is one component (`ui/MenuButton`), on device tabs
  and Graph tabs alike.
- **Remembered between runs** (`AppSettings`): the window's size and
  whether it was maximized, and the folder last used by each kind of file
  dialog (data, X4 configuration files, calibration files). Kept in
  `settings.properties` in the application's folder when that is
  writable, else in `%APPDATA%\iMet-XI` (or `~/.config/iMet-XI`). The
  data dialogs still open in `<install dir>/Data` (#37) until the user
  picks another folder.
- **Status text is by the heading** on every screen; the X4 Data screen's
  log and card status moved there from beside the buttons.
- **The X4 Data screen's date label is "(MM/DD/YY)"**, what the device
  sends, not XS's "(YYYY-MM-DD)" (my call, against #28's wording).
- **Removed:** the stdin console test, unused dialogs, the empty
  `com.imet.temp` package. Comments were pruned to those that record
  something the code can't say.

## Deferred

Decided 2026-12-16 to leave these for after handoff, or for the client.

Packaging and licence:
- **jSSC is LGPL 3 and is merged into `xi-app.jar`.** JFreeChart (LGPL
  2.1) was kept as a separate jar for that reason; jSSC should be treated
  the same way, or the client told. Neither licence has been put to the
  client yet.
- **byte-buddy rides along by accident.** `jackson-databind` 2.17.0
  declares it as a dependency by mistake, so about half of `xi-app.jar`
  (10 MB unpacked) is unused. 2.17.1 or later drops it.
- **`Loader` and `AppPaths` look in different places** (see Layout). Make
  `Loader` use `AppPaths`; the `plugins.dir` / `lexicons.dir` options in
  the installer profile then go.
- **The installer's Data folder is `<install>\app\Data`**, not the SoW's
  `[install directory]\Data` (#37), and not writable under Program
  Files. The installer profile is untested since the Graph tab and the
  XQ2 were added.
- **Names on the deliverable:** `xi-work-<version>.zip` and its `xi-work`
  folder, the app module's name "IMet-XI DEV", copyright 2025.
- **No window icon** is set (XS shows InterMet's).

Behaviour:
- **Timestamps on graphed points** are when the screen handled the line,
  not when it arrived, so lines that arrive together share a time.
- **Graph series follow a channel by position.** After an X4 port's
  sensor is changed, a series on that port continues under its old name.
  Two devices with the same serial number can swap series when one
  reconnects.
- **CSV export** writes numbers as Java prints them (`5.0E-4`) and local
  times without an offset.
- **A card download that pauses for five seconds** is taken as ended;
  what the X4 sends after that is shown as live data.
- **A mark waiting for a line's end** is lost if the log is closed first.
- **`DataLog` writes marks as ISO-8859-1**; other characters become `?`.
- **Error dialogs are non-modal and always on top**, one per failure.
- **The plugin class names** (`PluginTestExample`, `PluginTest`,
  `LexiconTest`) are left as they are.
- **Tests** cover parsing, formats and comparisons; nothing tests
  `X4Connection`, `XQ2Connection` or the screens except the harnesses.

## XQ2 (SoW #10, #40–#56) status

Started 2026-12-01. The X4 build (v0.2.0) is with the client for QA, so
X4 code is left alone where possible: `XQ2Connection` copies
`X4Connection`'s port handling rather than sharing it.

| # | Status |
|---|---|
| 10, 41 Hardware screen | Done: Connect opens 57600 8-N-1, the plugin asks `/SRN?`, the settings are read. Fake XQ2 only. |
| 40 Plugin and lexicon | Done: `plugins/xq2`, 16 messages, lexicon `lexicon-xq2.json` 0.4.0 (device ID 1, my guess). Replies follow the capture, not the manual. The SoW says to commit the plugin to the client's XQ2 plugin repo; it lives here in `plugins/xq2` until that is arranged. |
| 42 One screen or two | One: `XQ2DataPanel`, with Configuration, Data and Memory sections. |
| 43 Refresh the configuration | Done: on connect, after Configure XQ2 and after Restart XQ2. |
| 44 Configure XQ2 | Done: sends only the settings that differ, then `/SAV`, reads back, names any not held. Everything is checked first, because the XQ2 stores some bad values as 0 instead of refusing them. Nothing is sent if the settings can't all be read. `saveConfiguration` has a query form that says whether the XQ2 answered `OK`; a save not confirmed is retried once, reported in red, and sent again by the next Configure XQ2 (`XQ2Connection.isSaveOwed`). |
| 45 Data stream | Done: a switch, applied by Configure XQ2. It shows on when data lines are arriving (the XQ2 can't be asked). Not saved by the XQ2: it always streams after a restart. Until a data interval has passed since connecting or the last change, the screen can't tell whether it is streaming, and sends the switch's state to be sure. |
| 46 Logging mode | Done: Disabled / GPS Only / Always. |
| 47 Restart XQ2 | Done: `/RST`, waits 5 s, reads the settings again. |
| 48 Serial number | Done, 1 to 99999999: the XQ2 refuses more than 8 digits. Agreed with me 2026-12-02; differs from the SoW's 32 bits. |
| 49 Coefficients | Done. Nine digits are sent; the XQ2 keeps seven. A coefficient is only written if it differs in those seven. |
| 50 Load Coefficients From File | Done: fills the serial number and the four coefficients. |
| 51 Data rate | Done as "Seconds Between Data Points", 1 to 9999. |
| 52 Humidity offset | Done, in percent, −99.9 to 99.9 (the XQ2 counts tenths, not the manual's hundredths). |
| 53 Live data | Done, in #54's units (`XQ2Packet`). |
| 54 Get From Memory | Done: `/CNT?`, a save dialog, the file created, `/STP` (always), `/RDB`, rows written as packets arrive, progress bar and Cancel, then `/STA` unless the stream was known to be off (`XQ2MemoryDownload`). The header leaves out the stray spaces the SoW's text has after some commas. |
| 55 Memory usage and packet count | Done: on connect and every 30 s; `/MEM?` is tenths of a percent. |
| 56 Serial number display | Done: on connect and after each change. |
| Not in the SoW | Erase Memory (`/ERA`), with a confirmation; shown only with manufacturing features on. |
| Not in the SoW | A read-only terminal of what the XQ2 sends (the X4's `TerminalPane`), under Memory; shown only with manufacturing features on. The memory's binary packets are left out of it. Added 2026-12-15 at my request. |

All of this has run only against `tools/fake_xq2.py`, which follows the
three captures. Nothing but the captures and a Connect has touched a real
XQ2.

- **Loader:** takes the XQ2's lexicon as well as the X4's, reads the
  plugin class from the jar's `Plugin-Class` manifest entry, and gives
  each connection its own plugin object (`Loader.NewPlugin(deviceID)`).
- **What the device does:** `docs/xq2-device-notes.md`. The manual
  (252013 Rev 13) is wrong or silent on much of it.
- **Second capture (2026-12-01)** settled the settings' formats and
  limits, `/SAV` and `/RST`; see the notes. Things it changes for the
  screen: the serial number is 8 digits at most (the SoW says 32 bits);
  the humidity offset is in tenths of a percent; coefficients are kept to
  7 digits and must only be written when changed; the stream is always
  on after a restart; several bad values are stored as 0 rather than
  refused, so the plugin checks everything first.
- **It also left my XQ2's ST3 one digit lower** in the seventh place
  (`+2.429178e-07`, was `+2.429179e-07`), saved: writing back the
  reported value is not exact. Negligible, but not as found.
- **Third capture (2026-12-01)** settled the rest: zero humidity offset
  goes as `0`; the erase takes about a minute of silence; `/MEM?` is
  tenths of a percent. It erased my XQ2's memory (the first capture has a
  copy).
- **Tests:** `tools/harness/xq2.sh` runs the app against
  `tools/fake_xq2.py`; the plugin has unit tests that replay the
  capture's replies.

## SoW #27–#39 (X4 Data screen) status

| # | Status |
|---|---|
| 27 No data until settings read | Done: fields fill only once the settings have been read at connect. The J1 terminal shows raw data regardless. |
| 28 Board fields | Done (XS labels; ground speed m/s per my answer). |
| 29 Port fields | Done for the temperature and humidity sensors. |
| 30 Fields stay when a column is off | Done by design. |
| 31 Show exactly as sent | Done (`X4DataFormat`, with unit tests from a real capture). |
| 32 Ignore header | Done as a precaution: a real X4 sends no header on J1 (captured 2026-11-12). |
| 33 J1 terminal | Done (ASCII, 2000-line history, follows only at the bottom). |
| 34 J3 terminal | Done: `J3Connection` has its own reader thread feeding the J3 terminal. Tested on the fake X4 only (no J3 cable). |
| 35 Erase Card | Done: asks first, sends `/ERD` (pausing data publishing if the X4 refuses for it), then shows "Card erased" or "Card not detected". The pause has run on the fake X4 only. |
| 36 Get from Card + progress | Done: `/GET?` for the size, a save dialog, then `/GET`; the bytes are saved as they arrive, with a progress bar and Cancel. After Cancel the file is closed at once, but the screen goes on treating J1 as card data (fields, graphs and buttons held) until the X4 stops sending. Fake X4 only; see "The microSD card". |
| 37 Start/Stop Logging | Done. Records J1 byte for byte (`DataLog`); the save dialog opens in `<install dir>/Data` with a timestamped `.txt` name. Stops on disconnect. |
| 38 Mark | Done. `Mark: <text>\r\n` on a line of its own: a mark made mid-line waits for that line's end. Enter in the field also marks. |
| 39 X4 picture | Done. |

I checked the layout against XS on Windows; it looks good.

## SoW #14–#26 (X4 Configuration screen) status

| # | Status |
|---|---|
| 14 Poll at connect | Done. |
| 15 X4 image | Done. |
| 16 Sensor options and fields | Done. A temperature sensor's "Load from File" reads InterMet's calibration file (`ThermistorCalibration`: serial number, then four coefficients, one per line; e.g. `112804_AT.tcal`). |
| 17–21 Serial, frequency, bias, J3 baud, data toggle | Read and write done. |
| 22 Restore Data Defaults | Done per Rev 05, with the info bubble. Tested on the fake X4 only. |
| 23 Fetch | Not implemented, as the SoW says. |
| 24, 25 Load from File, Save to File | Done; the client left the file format to us. |
| 26 Configure X4 | Done. Two real-X4 tries lost `/DPF=` because another command followed it too closely; the paced version is not yet tried on a real X4. |

## Open items, most pressing first

1. **Reply latency (the J3 baud and occasional ACK failures).**
   - With TDP on at DPF ≥ 1 Hz, replies sometimes take longer than the 500 ms
     timeout. With TDP off or DPF 0.5, they come in under 70 ms.
   - Confirmed late, not lost: after a J3 failure, the `CJ3=` reply shows up
     in the J1 terminal.
   - It varies day to day (one evening, everything was fast).
   - Measured, 10 queries each:

     | Setting | Replies (ms) | Timeouts |
     |---|---|---|
     | As found | 90–350 | 1 |
     | DPF 1 | 30–425 | 4 |
     | DPF 5 | 100–480 | 1 |
     | TDP off | 7–50 | 0 |
     | DPF 0.5 | 14–70 | 0 |

   - Done 2026-11-12: both timeouts raised to 2 s. The client doesn't see
     the latency as a problem. Retrying was discussed and deferred as
     polish.
   - Longer term: turn TDP off while reading the configuration, if the
     client says XS did.
   - Draft client questions:
     - Is this expected from the firmware?
     - What's the longest a reply can take?
     - Can commands be dropped while publishing?
     - Did XS turn TDP off for configuration reads?
     - Could GPS state matter? (0 vs 10 satellites on different days.)
2. **DPF=10 gives `DPF=ERR`.** The manual says "between 0 and 10" in
   3.3.6, and "a maximum of five (5) Hz" in 2.2.3. The Configuration
   spinner stops at 9.99 (QA's note on #18). What the firmware's real
   upper limit is, is still a question for the client.
3. **#14: poll on connect.** Done 2026-11-12 (see Architecture). Still
   open: the client asked for a cache that re-reads whenever something
   changes; for now it is read once per connection.
4. **Port bitmask.** The `configurePortTo…` returns omit each sensor's
   trailing bitmask, which the Data screen needs if a port masks columns.
   Lexicon decision pending.
5. **Data parser (#28–#32).** Done 2026-11-12; rules and limits are in
   `docs/x4-data-format.md`. Still open there: serial
   forward, reserved IDs, and port bitmasks (assumed 0, see item 4).
6. **Connect error handling.** Done 2026-12-16: the J1, J3 and XQ2
   connect workers report a `LinkageError` (a stale plugin jar, jssc's
   `UnsatisfiedLinkError`) as a failed connection. Still an offer: warn at
   load time if the plugin jar's build version doesn't match the app's.
7. **Unplugged cable.** Done 2026-12-15 (QA's note on #6), for J1, J3 and
   the XQ2. jSSC doesn't announce a port that has gone: it reports -1
   bytes waiting, and a write returns false. Both were being ignored
   (the reader never did stop). Now either marks the connection lost
   (`PortLoss`, `setLostListener`), and the Hardware screen does what
   Disconnect does and shows "The connection to the X4 on COM8 was
   lost". No automatic reconnect. Tried only by killing the fakes
   (`UNPLUG=1` on both harness scripts); a real cable on Windows is still
   to be tried.
8. **J3** (#34) is read by the app directly, with no plugin involved:
   nothing is ever sent on J3, and its baud comes from the J1 settings. That
   sidesteps pluginBase's one-transport-per-device model rather than
   fitting it. If Configure X4 changes the J3 baud while J3 is connected,
   J3 is disconnected with a notice.
9. **Lexicon odds and ends.** Done 2026-12-16: the unimplemented
   messages are gone (0.5.0). Left: every `messagePanelClass` is `"..."`,
   and the token types are loose (`configurePortToHYT271` is typed `int`
   but takes `0x28`).
10. **`notes.txt`** (SoW requirement status and client questions) didn't come
    across from the old repo.
11. **Test tools.** The rounded-button code is duplicated per panel; a shared
    helper would be a small cleanup. The hardware-free test tools are now
    under `tools/`:
    - `tools/fake_x4.py`: a fake X4 on two pseudo-terminals, J1 and J3
      (`--help` lists
      its options, e.g. `--silent`, `--no-srn`, `--delay`, `--set`). Its
      header text and `/VER?` reply are guesses.
    - `tools/CaptureHeader.java`: records what a real X4 sends on J1 when
      its data format changes.
    - `tools/harness/run.sh`: runs the real app against the fake under
      Xvfb, drives the panels through reflection, and prints what they show.
      `FILES=1` and `RESTORE=1` cover #22, #24 and #25; `CAL=<file>` loads
      a calibration file; `CARD=1` and `CARD=cancel` cover #35 and #36.
      The fake's card grows as it publishes, and `--card-stall` cuts a
      download short. `--tdp off` erases without the pause;
      `--tdp-stuck-off` shows what is said when publishing won't come
      back on.

    - `tools/CaptureXQ2.java`: records how a real XQ2 answers (replies,
      timing, both memory dumps) into an `xq2-capture-...` folder. The XQ2
      manual, 252013 Rev 13, leaves most of that out.
    - `tools/CaptureXQ2Settings.java`: the second capture. It changes
      settings (and restores them), restarts, saves and, after asking,
      erases the memory, to learn what the first capture left alone.
    - `tools/CaptureXQ2Erase.java`: the third capture: zero humidity
      offset, limits, and the erase.
    - `tools/fake_xq2.py`: a fake XQ2, matched to the capture of
      2026-12-01. What the real one does, including the binary dump's
      layout, is in `docs/xq2-device-notes.md`.

    Gotchas:
    - Run GUI harnesses with the distribution folder as the working
      directory, or `Loader` won't find the plugin.
    - A root container ignores jssc's exclusive port lock, so "port busy"
      can't be reproduced there.

## Suggested next steps

1. A session on a real X4: Configure X4 (paced), Restore Data Defaults,
   Erase Card, Get from Card and Cancel part way (compare the saved file
   with the card's log.dat), and J3 with the J3-to-USB cable.
2. A session on a real XQ2: everything past Connect. Configure, Restart
   (it waits 5 s; the captures show one reply at 12 s), Get From Memory,
   Erase Memory.
3. Pull a real cable on Windows (open item 7).
4. Settle the frequency limit (open item 2).
5. Tell the client about the lexicon changes: X4 0.3.0 to 0.5.0, XQ2
   0.4.0 (`saveConfiguration`'s query form).
6. The Deferred list below.
