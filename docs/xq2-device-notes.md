# How the XQ2 actually behaves

From three captures of a real XQ2 (serial 67909, firmware v1.04) made on
2026-12-01 with `tools/CaptureXQ2.java`, `tools/CaptureXQ2Settings.java`
and `tools/CaptureXQ2Erase.java`. Where this differs from the manual
(252013 Rev 13), this is what the device did.

## Serial

57600 8-N-1. Commands end in CR LF. Upper or lower case, and a space
before the CR LF, are both accepted.

Opening the port produces a couple of stray bytes in each direction
(`\x00\x00` one time, `\x00\xF0` another). Ignore anything received
that isn't a line. The XQ2 receives strays too: on 2026-12-01 the first
command after opening, `/SRN?`, was answered `ERR01`. The plugin
therefore sends an empty line first and asks again if refused. An empty
line is itself answered `ERR01`.

## Replies

Every reply came within 10–70 ms, streaming or not. Three commands sent
with no pause between them were all answered, in order. Replies come
between data lines, never inside one.

| Sent | Reply | Notes |
|---|---|---|
| `/SRN?` | `SRN=00067909` | 8 digits, zero padded |
| `/DRR?` | `DRR=0001` | 4 digits, zero padded |
| `/MEM?` | `MEM=0999` | with the memory full; see below |
| `/CNT?` | `CNT=69905`, `CNT=00012` | 5 digits, zero padded |
| `/CHB?` | `CHB=+000` | the manual says `(int)/100` |
| `/FMO?` | `FMO=2` | not in the manual |
| `/ST0?` … `/ST3?` | `ST0=+9.069456e-04` | not in the manual; 7 significant digits, lower-case `e` |
| `/STP`, `/STA` | `OK` | upper case; the manual says `Ok` |
| `/DRR=0001` | `DRR=0001` | the manual says `Ok` |
| `/SRN=00067909` | `SRN=00067909` | |
| `/FMO=2` | `FMO=2` | |
| `/XYZ?`, an empty line | `ERR01` | invalid command |
| `/SRN`, `/MEM=5`, `/STA?`, `/SAV?` | `ERR02` | wrong command type |
| `/SAV` | `OK` | within 110 ms |
| `/RST` | `iMet-XQ2 v1.04` | at once; see Restart |

`/MEM?` is in tenths of a percent, not the 0–100 the manual gives:
`0999` with the memory full (69905 packets), `0001` from 70 packets and
`0002` from 140. 69905 packets is the capacity: 69905 × 30 bytes is the
16 Mbit flash. With logging on (`FMO=2`) the count rises by one a second
whether or not the stream is on.

## Settings

A setting is answered with the value now held, which is how to tell
whether it was taken. Several bad values are not refused but quietly
stored as something else, so the plugin must never send them.

| Setting | Accepted | Refused (`ERR03`) | Quietly wrong |
|---|---|---|---|
| `/SRN=` | 1 to 99999999, padded or not (`67909`) | `0`, `100000000` and up, `-1`, `abc` | |
| `/DRR=` | 1 to 9999, padded or not | `0`, `abc`, nothing, `65536` | `10000` is stored as `0000`; `-1` as `5535` |
| `/FMO=` | `0`, `1`, `2`, `02` | `3` | `abc` and nothing are stored as `0` |
| `/ST0=`–`/ST3=` | scientific notation: `+9.069456e-04`, `+9.06945600E-04`, `+9.06945600E-004`, `9.069456e-04` | | `0.0009069456` (not scientific) and `abc` are stored as `0`, answered `ST0=0` |
| `/CHB=` | −999 to +999, signed or not (`+500`, `500`, `-500`, `5`); zero as `0` or `000` only | `+1000`, `-1000`, `1.5`, `abc`, and zero as **`+000`**, `+0`, `-0`, `00`, `0000` | |

- **Serial number:** the SoW (#48) asks for any unsigned 32-bit integer,
  but the device takes 1 to 99999999. I have agreed to that limit.
- **Coefficients** are kept to 7 significant digits, cut off, not
  rounded: `+1.23456789E-03` came back `+1.234567e-03`. Writing back what
  the device reports is not always harmless: `/ST3=+2.429179e-07` came
  back `+2.429178e-07`. Only write a coefficient the user has changed.
- **Humidity offset** is in tenths of a percent of humidity, the units of
  the humidity field, not the hundredths the manual gives: `/CHB=+500`
  raised the humidity sent from `+0267` to `+0767`, and `-500` took it to
  `-0233`. Nothing stops the humidity sent going below 0 or above 100.
  `/CHB=+000`, the text the device itself reports for zero, is refused;
  zero has to be sent as `0`.
- **Data interval:** at `DRR=0003` data lines came every 3 s.

## Save and restart

- A setting takes effect at once but is lost at a restart unless `/SAV`
  was sent: `DRR=0004` unsaved was `0001` again after `/RST`, and `0004`
  after `/SAV` and `/RST`.
- `/RST` is answered `iMet-XQ2 v1.04` within 50 ms. Data lines start
  again about 3.6 s later, at first with a satellite count of `00`. The
  clock keeps its time. The device answered a query 12 s after `/RST`;
  sooner was not tried.
- The stream is always on after a restart, whether or not `/STP` was
  sent, or saved, before it.

## Data line

One a second (at `DRR=0001`), 85 characters plus CR LF:

    XQ,+099042,+2270,+0276,+2346,2026/12/01,22:04:17,-0852635365,+0428668582,+00269815,13

| Field | Example | Meaning |
|---|---|---|
| Pressure | `+099042` | 990.42 hPa (÷100) |
| Temperature | `+2270` | 22.70 °C (÷100) |
| Humidity | `+0276` | 27.6 % (÷10) |
| Humidity temperature | `+2346` | 23.46 °C (÷100) |
| Date, time | `2026/12/01`, `22:04:17` | UTC |
| Longitude | `-0852635365` | −85.2635365° (÷10⁷; the manual says 10⁶ and shows 9 digits) |
| Latitude | `+0428668582` | 42.8668582° (÷10⁷) |
| Altitude | `+00269815` | 269.815 m (÷1000) |
| Satellites | `13` | 2 digits |

Without a GPS fix: longitude and latitude `+0000000000`, altitude
`-00017000`, satellites `00`. The date starts at 2015/10/18 00:00:00 when
the XQ2 powers up and jumps to the real date once GPS gives the time,
which happens before there is a fix.

## Memory dumps

Neither dump has a header or an end marker: the bytes stop. With the
stream stopped (`/STP`) nothing follows; with it on, data lines follow
straight after the last packet, so stop the stream first. `/CNT?`
beforehand gives the number of packets, but logging goes on, so a packet
or two more can arrive than it said.

## Erase

`/ERA` is answered at once with a line feed and `Starting to erase...`,
with no line ending, in the middle of whatever data line was being sent.
Then nothing at all for 64 s (from a full memory): no data lines, and no
replies, though commands sent meanwhile are kept and answered afterwards.
Then `OK`, on the same line as the notice, and the stream and logging
start again from `CNT=00000`.

| | `/RDA` (text) | `/RDB` (binary) |
|---|---|---|
| Per packet | 87 bytes: a data line | 31 bytes |
| Speed | about 3350 bytes/s, 38 packets/s | 4464 bytes/s, 144 packets/s |
| Full memory | 6.1 MB, 30 minutes | 2.2 MB, 8 minutes |
| First byte after | 50 ms | 160 ms |

A binary packet, little-endian. All 69905 packets of the capture decode
to exactly the text dump's lines with this layout:

| Offset | Type | Field |
|---|---|---|
| 0 | u16 | year |
| 2 | u8 ×5 | month, day, hour, minute, second |
| 7 | i32 | pressure, hPa × 100 |
| 11 | i16 | temperature, °C × 100 |
| 13 | i16 | humidity, % × 10 |
| 15 | i16 | humidity temperature, °C × 100 |
| 17 | i32 | longitude, degrees × 10⁷ |
| 21 | i32 | latitude, degrees × 10⁷ |
| 25 | i32 | altitude, m × 1000 |
| 29 | u16 | satellites |

The capture has no negative pressure, temperature or humidity, so those
being signed is taken from the text format's sign, not seen.

## Not yet known

- whether data lines can land in the middle of a long dump when the
  stream is on (a 1.5 s dump came out whole, with the lines after it);
- how soon after `/RST` the device answers commands.
