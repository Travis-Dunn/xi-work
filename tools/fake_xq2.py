#!/usr/bin/env python3
"""A stand-in for an iMet-XQ2, for testing without hardware.

Replies, the data line, both memory dumps, the limits of the settings,
/SAV, /RST and /ERA follow captures from a real XQ2
(docs/xq2-device-notes.md).

  python3 tools/fake_xq2.py --link /tmp/xq2
  (then connect to /tmp/xq2)
"""
import argparse
import os
import select
import struct
import time
import tty


def main():
    p = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    p.add_argument("--link", help="make this path a symlink to the port")
    p.add_argument("--records", type=int, default=600,
                   help="packets in memory (default 600)")
    p.add_argument("--stopped", action="store_true",
                   help="start with the data stream stopped")
    p.add_argument("--real-speed", action="store_true",
                   help="send memory dumps as slowly as a real XQ2 does "
                        "(38 packets/s as text, 144 as binary)")
    p.add_argument("--no-gps", action="store_true",
                   help="report no GPS fix")
    args = p.parse_args()

    master, slave = os.openpty()
    tty.setraw(slave)
    name = os.ttyname(slave)
    if args.link:
        if os.path.islink(args.link):
            os.unlink(args.link)
        os.symlink(name, args.link)
    print("fake XQ2 on", name, flush=True)

    settings = {"SRN": 67909, "DRR": 1, "FMO": 2, "CHB": 0}
    formats = {"SRN": "%08d", "DRR": "%04d", "FMO": "%d", "CHB": "%+04d"}
    coefficients = ["+9.069456e-04", "+2.909300e-04", "-2.885396e-06", "+2.429179e-07"]
    capacity = 69905
    saved = {"settings": dict(settings), "coefficients": list(coefficients)}
    streaming = not args.stopped
    started = time.time()
    pending = b""
    next_line = time.time() + 1

    def send(data):
        os.write(master, data if isinstance(data, bytes) else data.encode("latin-1"))

    def packet(seconds):
        """(time, pressure, temperature, humidity, humidity temperature,
        longitude, latitude, altitude, satellites), as the XQ2 counts them."""
        t = time.gmtime(1_780_000_000 + seconds)
        ptu = (99042 + seconds % 7, 2270 + seconds % 5,
               276 + seconds % 3 + settings["CHB"], 2346 + seconds % 4)
        if args.no_gps:
            return (t,) + ptu + (0, 0, -17000, 0)
        return (t,) + ptu + (-852635365 + seconds % 90, 428668582 + seconds % 60,
                             269815 + seconds % 500, 13)

    def data_line(seconds):
        t, p_, temp, hum, ht, lon, lat, alt, sat = packet(seconds)
        return "XQ,%+07d,%+05d,%+05d,%+05d,%s,%s,%+011d,%+011d,%+09d,%02d\r\n" % (
            p_, temp, hum, ht, time.strftime("%Y/%m/%d", t),
            time.strftime("%H:%M:%S", t), lon, lat, alt, sat)

    def binary(seconds):
        t, p_, temp, hum, ht, lon, lat, alt, sat = packet(seconds)
        return struct.pack("<HBBBBBihhhiiiH", t.tm_year, t.tm_mon, t.tm_mday,
                           t.tm_hour, t.tm_min, t.tm_sec, p_, temp, hum, ht,
                           lon, lat, alt, sat)

    def handle(line):
        nonlocal streaming
        command = line.strip().upper()
        key = command[1:4]
        if command == "/STA":
            streaming = True
            send("OK\r\n")
        elif command == "/STP":
            streaming = False
            send("OK\r\n")
        elif command == "/SAV":
            saved.clear()
            saved.update(settings=dict(settings), coefficients=list(coefficients))
            send("OK\r\n")  # guess
        elif command == "/MEM?":
            # Tenths of a percent, by the look of it: 0999 when full.
            send("MEM=%04d\r\n" % min(999, args.records * 1000 // capacity))
        elif command == "/CNT?":
            send("CNT=%05d\r\n" % args.records)
        elif command == "/RDA":
            for i in range(args.records):
                send(data_line(i))
                if args.real_speed:
                    time.sleep(1 / 38)
                elif i % 64 == 63:
                    time.sleep(0.01)
        elif command == "/RDB":
            for i in range(args.records):
                send(binary(i))
                if args.real_speed:
                    time.sleep(1 / 144)
                elif i % 144 == 143:
                    time.sleep(0.01)
        elif command[4:] == "?" and key in settings:
            send("%s=%s\r\n" % (key, formats[key] % settings[key]))
        elif command[4:5] == "=" and key in settings:
            try:
                value = int(command[5:])
                limits = {"SRN": (1, 99999999), "DRR": (1, 9999),
                          "FMO": (0, 2), "CHB": (-999, 999)}[key]
                if not limits[0] <= value <= limits[1]:
                    raise ValueError
                if key == "CHB" and value == 0 and command[5:] not in ("0", "000"):
                    raise ValueError  # a real XQ2 takes zero only as 0 or 000
                settings[key] = value
                send("%s=%s\r\n" % (key, formats[key] % settings[key]))
            except ValueError:
                send("ERR03\r\n")
        elif key in ("ST0", "ST1", "ST2", "ST3") and command[4:] == "?":
            send("%s=%s\r\n" % (key, coefficients[int(key[2])]))
        elif key in ("ST0", "ST1", "ST2", "ST3") and command[4:5] == "=":
            # Kept to 7 digits. Anything not in scientific notation is
            # stored as 0, as a real XQ2 does.
            text = command[5:]
            try:
                number = float(text) if "E" in text else 0.0
            except ValueError:
                number = 0.0
            coefficients[int(key[2])] = ("%+.6e" % number) if number else "0"
            send("%s=%s\r\n" % (key, coefficients[int(key[2])]))
        elif command == "/ERA":
            # As a real XQ2: a notice with no line ending, silence while
            # it erases (64 s on a real one), then OK.
            send("\nStarting to erase...")
            time.sleep(64 if args.real_speed else 3)
            args.records = 0
            send("OK\r\n")
        elif command == "/RST":
            # What wasn't saved is lost, and the stream is on again a
            # few seconds later.
            settings.update(saved["settings"])
            coefficients[:] = saved["coefficients"]
            streaming = True
            send("iMet-XQ2 v1.04\r\n")
            return 3.6
        else:
            send("ERR01\r\n")

    while True:
        timeout = max(0, next_line - time.time())
        if select.select([master], [], [], timeout)[0]:
            pending += os.read(master, 1024)
            while b"\n" in pending:
                line, pending = pending.split(b"\n", 1)
                pause = handle(line.decode("latin-1"))
                if pause:  # restarting
                    next_line = time.time() + pause
        if time.time() >= next_line:
            next_line = time.time() + max(1, settings["DRR"])
            if settings["FMO"] != 0 and args.records < capacity:
                args.records += 1  # logging goes on whether or not streaming
            if streaming:
                send(data_line(int(time.time() - started)))


if __name__ == "__main__":
    main()
