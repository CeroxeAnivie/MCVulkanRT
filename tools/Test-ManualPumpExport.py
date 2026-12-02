"""Check a real JFR → current manual TSV exporter → JSONL round trip without launching MC."""

import argparse
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("launch", type=Path, help="Manual capture launch descriptor with the MC classpath")
    args = parser.parse_args()
    tools = Path(__file__).resolve().parent
    sources = tools / "manual-profile"
    launch = json.loads(args.launch.read_text(encoding="utf-8-sig"))
    with tempfile.TemporaryDirectory() as work:
        tmp = Path(work)
        cp = os.pathsep.join(map(str, [tmp, tools.parent / "build/classes/java/main",
                                       tools.parent / "build/classes/java/gametest", *launch["classpath"]]))
        compile_args = ["--release", "25", "-encoding", "UTF-8", "-proc:none", "-cp", cp, "-d", tmp,
                        *sources.glob("*.java"), *(sources / "tests").glob("*.java"), tools / "Export-ManualProfile.java"]
        argfile = tmp / "javac.args"
        argfile.write_text("\n".join('"' + str(arg).replace("\\", "/") + '"' for arg in compile_args), encoding="utf-8")
        subprocess.run(["javac", "-J-Dfile.encoding=UTF-8", "@" + str(argfile)], check=True, cwd=tmp)
        java = ["java", "-Xmx256m", "-XX:+UseSerialGC", "--enable-native-access=ALL-UNNAMED", "-cp", cp]
        subprocess.run([*java, "ManualPumpJfrCheck", "manual.jfr"], check=True, cwd=tmp)
        subprocess.run([*java, "ExportManualProfile", "manual.jfr", "events.tsv"], check=True, cwd=tmp)
        subprocess.run([sys.executable, tools / "Report-ManualProfile.py", tmp], check=True, stdout=subprocess.DEVNULL)
        rows = [json.loads(line) for line in (tmp / "manual-frame-timeline.jsonl").read_text().splitlines()]
        assert [r["ordinal"] for r in rows] == [4543, 4544, 4545]
        delivery, = rows[0]["frame_delivery"]
        assert delivery["delivery_frame"] == 41 and delivery["mode_change"] == 1 and delivery["history_reset"]
        assert delivery["stages_ms"]["present"] == 8
        assert not rows[1]["frame_delivery"] and not rows[2]["frame_delivery"]
        measured, split, untouched = (r["event_pump_gap"] for r in rows)
        assert measured["poll_calls"] == 1 and measured["client_ticks"] == 1
        assert measured["longest_callback"] == "onFramebufferResize"
        assert measured["callback_count"] == 2 and measured["callbacks"]["keyboard"]["count"] == 0
        assert measured["callbacks"]["mouse"] == {"count": 1, "outer_ms": 0}
        assert measured["callback_ms"] == measured["callbacks"]["window"]["outer_ms"]
        assert abs(sum(measured["phases_ms"].values()) - measured["gap_ms"]) < .001
        assert abs(measured["outside_measured_callbacks_ms"] + measured["callback_ms"] - measured["poll_wall_ms"]) < .001
        assert split["poll_wall_ms"] is None and split["phases_ms"] is None
        assert untouched["poll_calls"] == 0 and untouched["callback_count"] == 0
        print("JFR → events.tsv → manual-frame-timeline.jsonl OK", measured["win32_gui"])


if __name__ == "__main__":
    main()
