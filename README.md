# iMet-XI

Desktop application for configuring InterMet's X-series devices and reading
their data: the iMet-X4 hub and the iMet-XQ2. Java 17, Swing. Each device is
driven through a plugin and described by a lexicon, both loaded at startup.

Part number 600703. Governed by Statement of Work 205196.

## Layout

| Path | What it is |
|---|---|
| `plugin-api` | The plugin and transport interfaces. No app or hardware dependencies. |
| `app` | The application: screens, serial connections, plugin loading, the Graph tab. |
| `plugins/x4` | The X4 plugin (`X4Plugin.jar`) and its lexicon. |
| `plugins/xq2` | The XQ2 plugin (`XQ2Plugin.jar`) and its lexicon. |
| `distribution` | Assembles the runnable folder, the zip and, on Windows, the installer. |
| `tools` | Stand-ins for the devices and test harnesses that need no hardware. |
| `docs` | Working notes: `HANDOFF.md`, the X4 data format, how a real XQ2 behaves. |

The app depends on the API, never on a plugin. A plugin jar holds only its
implementation and takes the API and the serial library from the app.

## Build

Requires JDK 17 or later and Maven.

```sh
mvn clean verify
```

This runs the unit tests, then produces:

- `distribution/target/xi-work/`, the runnable folder
- `distribution/target/xi-work-<version>.zip`, the same as a zip

`verify` also checks the packaged folder: that the app and plugins are
separate jars sharing one API, and that a plugin loads and completes a
handshake over a simulated port. It opens no hardware and no window.

The version is the `<version>` in the six POMs. The build writes it into the
window title and the part number shown in the menu.

## Run

```sh
./distribution/target/xi-work/run.sh
```

On Windows, `distribution\target\xi-work\run.bat`.

The folder must stay together: `xi-app.jar`, `plugins/`, `lexicons/` and
`lib/`. Log files and downloads default to a `Data` folder beside them.
On Linux, serial ports need membership of the `dialout` group.

`lib/` holds JFreeChart, which draws the Graph tab. It is LGPL and kept as
a separate jar; see `lib/README.txt`.

### From IntelliJ

Open the root `pom.xml` as a project with JDK 17. Run the root Maven
`package` once, then use the shared **IMet XI** run configuration, which
runs the app from the assembled folder. After changing a plugin or a
lexicon, run `mvn package` again: the IDE does not refresh the copies in
that folder.

## Windows installer

On Windows with the JDK's `jpackage` and the WiX toolset installed:

```bat
build-installer.bat
```

The MSI is written to `distribution/target/installer`. This profile has not
been exercised since the XQ2 and the Graph tab were added; see the Deferred
section of `docs/HANDOFF.md`.

## Testing without hardware

`tools/fake_x4.py` and `tools/fake_xq2.py` stand in for the devices on
pseudo-terminals (Linux). The scripts in `tools/harness/` run the real
application against them under Xvfb and print what each screen shows:

```sh
mvn clean package
tools/harness/run.sh normal      # an X4: connect, Configuration, Data
tools/harness/xq2.sh             # an XQ2
tools/harness/two.sh             # two X4s in two tabs
tools/harness/graph.sh           # the Graph tab
```

Each script's header lists its options. `tools/Capture*.java` are the
programs that recorded how the real devices behave.
