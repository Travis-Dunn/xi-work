#!/usr/bin/env python3
"""A stand-in for an iMet-XQ2, for testing without hardware.

GUESSWORK, written from the manual (252013 Rev 13) before anything was
captured from a real XQ2. The manual doesn't say how replies are spelt,
whether settings can be read back, or what the binary dump (/RDB) holds;
what this does for those is invented. Correct it against a capture from
tools/CaptureXQ2.java.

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
    args = p.parse_args()

    master, slave = os.openpty()
    tty.setraw(slave)
    name = os.ttyname(slave)
    if args.link:
        if os.path.islink(args.link):
            os.unlink(args.link)
        os.symlink(name, args.link)
    print("fake XQ2 on", name, flush=True)

    settings = {"SRN": "112804", "DRR": "1", "FMO": "1", "CHB": "0"}
    streaming = not args.stopped
    started = time.time()
    pending = b""
    next_line = time.time() + 1

    def send(data):
        os.write(master, data if isinstance(data, bytes) else data.encode("latin-1"))

    def data_line(seconds):
        t = time.gmtime(1_780_000_000 + seconds)
        return "XQ,+098177,+2494,+0430,+2498,%s,%s,-855702219,+428939479,+00242872,13\r\n" % (
            time.strftime("%Y/%m/%d", t), time.strftime("%H:%M:%S", t))

    def handle(line):
        nonlocal streaming
        command = line.strip().upper()
        if command == "/STA":
            streaming = True
            send("Ok\r\n")
        elif command == "/STP":
            streaming = False
            send("Ok\r\n")
        elif command == "/SAV":
            send("Ok\r\n")
        elif command == "/MEM?":
            send("MEM=%d\r\n" % min(100, args.records * 100 // 54000))
        elif command == "/CNT?":
            send("CNT=%d\r\n" % args.records)
        elif command == "/CHB?":
            send("%.2f\r\n" % (int(settings["CHB"]) / 100))
        elif command == "/RDA":
            for i in range(args.records):
                send(data_line(i))
                if i % 8 == 7:
                    time.sleep(0.1)  # about 57600 baud
        elif command == "/RDB":
            for i in range(args.records):
                # Invented layout: pressure, temperature, humidity,
                # humidity temperature, time, longitude, latitude,
                # altitude, satellites.
                send(struct.pack("<ihhhIiiiB", 98177, 2494, 430, 2498,
                                 1_780_000_000 + i, -855702219, 428939479,
                                 242872, 13))
                if i % 32 == 31:
                    time.sleep(0.1)
        elif command[:5] in ("/SRN?", "/DRR?", "/FMO?"):
            send("%s=%s\r\n" % (command[1:4], settings[command[1:4]]))
        elif command[:5] in ("/SRN=", "/DRR=", "/FMO=", "/CHB="):
            value = command[5:]
            if not value.lstrip("-").isdigit():
                send("ERR03\r\n")
            else:
                settings[command[1:4]] = value
                send(("%s=%s\r\n" % (command[1:4], value))
                     if command[1:4] in ("SRN", "FMO") else "Ok\r\n")
        elif command[:4] in ("/ST0", "/ST1", "/ST2", "/ST3"):
            send("Ok\r\n" if command[4:5] == "=" else "ERR02\r\n")
        elif command in ("/ERA", "/RST"):
            if command == "/ERA":
                args.records = 0
                send("Ok\r\n")
        else:
            send("ERR01\r\n")

    while True:
        timeout = max(0, next_line - time.time())
        if select.select([master], [], [], timeout)[0]:
            pending += os.read(master, 1024)
            while b"\n" in pending:
                line, pending = pending.split(b"\n", 1)
                handle(line.decode("latin-1"))
        if time.time() >= next_line:
            next_line += 1
            if streaming:
                send(data_line(int(time.time() - started)))


if __name__ == "__main__":
    main()
