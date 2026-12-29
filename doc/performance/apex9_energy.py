"""Read numeric Apex energy counters only. No therapy event extraction or network."""
import argparse
import json
import zipfile


def snapshot(path):
    with zipfile.ZipFile(path) as archive:
        matching = [f for f in archive.infolist() if f.filename == "build-provenance.json"]
        if len(matching) != 1 or matching[0].file_size > 2_000_000:
            raise ValueError("Missing or invalid build provenance")
        data = json.loads(archive.read(matching[0]))
    result = data["energyRuntime"]
    if not isinstance(result["elapsedMs"], int) or result["elapsedMs"] <= 0:
        raise ValueError("Invalid elapsed time")
    if any(type(n) is not int or n < 0 for n in result["counters"].values()):
        raise ValueError("Invalid process counters")
    return result


def compare(end, start=None):
    if start is not None:
        if not end.get("intervalId") or start.get("intervalId") != end["intervalId"]:
            raise ValueError("Two endpoints need the same process id. Use one snapshot for legacy archives.")
    elapsed = end["elapsedMs"] - (start["elapsedMs"] if start else 0)
    if elapsed <= 0:
        raise ValueError("Non-positive interval")
    a = start["counters"] if start else {}
    b = end["counters"]
    counts = {k: b.get(k, 0) - a.get(k, 0) for k in sorted(a.keys() | b.keys())}
    if any(value < 0 for value in counts.values()):
        raise ValueError("Counters reset during interval")
    return dict(scope="same_process_delta" if start else "process_lifetime",
                hours=elapsed / 3_600_000, counts=counts,
                perHour={k: v * 3_600_000 / elapsed for k, v in counts.items()},
                endRollingDurations=end.get("durations", {}),
                limits="Operation counts only. Duration percentiles cover the latest process window. No OS energy measurement.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("end")
    parser.add_argument("--start")
    args = parser.parse_args()
    print(json.dumps(compare(snapshot(args.end), snapshot(args.start) if args.start else None), indent=2))
