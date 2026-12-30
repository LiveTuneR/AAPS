"""Cross-check both Full Release identities and the real Full Release and Full Debug host tests.
This command never assembles, signs, installs or modifies an APK.
"""
import argparse
import json
from pathlib import Path
import re
import subprocess
from xml.etree import ElementTree as ET


def metadata(root, module, variant="release"):
    suffix = "app/aaps/wear" if module == "wear" else "app/aaps"
    path = root / module / "build/generated/source/buildConfig/full" / variant / suffix / "BuildConfig.java"
    constants = dict(re.findall(r"public static final (?:String|int|boolean) (\w+) = ([^;]+);", path.read_text("utf8")))
    fields = ("APPLICATION_ID", "BUILD_TYPE", "FLAVOR", "VERSION_NAME", "VERSION_CODE", "SOURCE_SHA", "DEBUG")
    # AGP writes DEBUG as a literal in Release and Boolean.parseBoolean("true") in Debug.
    debug = re.fullmatch(r'Boolean\.parseBoolean\("(true|false)"\)', constants["DEBUG"])
    if debug:
        constants["DEBUG"] = debug[1]
    return {f: json.loads(constants[f]) for f in (*fields, "VERSION") if f != "VERSION" or module == "app"}


ANDROID = "{http://schemas.android.com/apk/res/android}"


def verify_manifest(manifest, module, variant, report):
    """Verify final merged inputs, including the actual AiDEX action and passive Wear permissions."""
    app = manifest.find("application")
    sdk = manifest.find("uses-sdk")
    if sdk is None or app is None:
        raise ValueError(f"{module} {variant} missing application or SDK")
    required_sdk = ("31", "35") if module == "app" else ("30", "30")
    if (manifest.get("package") != report["applicationId"] or
            manifest.get(ANDROID + "versionCode") != str(report["code"]) or
            manifest.get(ANDROID + "versionName") != report["version"] or
            (sdk.get(ANDROID + "minSdkVersion"), sdk.get(ANDROID + "targetSdkVersion")) != required_sdk or
            app.get(ANDROID + "debuggable", "false") != ("true" if variant == "Debug" else "false")):
        raise ValueError(f"{module} {variant} manifest differs from the intended update")
    required = {"WAKE_LOCK", "POST_NOTIFICATIONS"}
    if module == "app":
        required.update(("BLUETOOTH_CONNECT", "BLUETOOTH_SCAN", "health.READ_HEART_RATE",
                         "health.READ_STEPS", "health.READ_HEALTH_DATA_IN_BACKGROUND"))
        receivers = [r for r in app.findall("receiver") if r.get(ANDROID + "name") == "app.aaps.receivers.DataReceiver"]
        if (len(receivers) != 1 or receivers[0].get(ANDROID + "exported") != "true" or
                receivers[0].get(ANDROID + "enabled", "true") != "true" or not any(
                    x.get(ANDROID + "name") == "com.microtechmd.cgms.aidex.action.BgEstimate"
                    for x in receivers[0].findall("intent-filter/action"))):
            raise ValueError("Merged phone manifest cannot receive the Lumi/AiDEX broadcast as expected")
        # The app removes both list trampolines, even though the library supplies them.
        removed = {"androidx.glance.appwidget.action.ActionTrampolineActivity",
                   "androidx.glance.appwidget.action.InvisibleActionTrampolineActivity"}
        if any(a.get(ANDROID + "name") in removed for a in app.findall("activity")):
            raise ValueError("Glance list trampoline unexpectedly registered")
    else:
        required.update(("BODY_SENSORS", "BODY_SENSORS_BACKGROUND", "ACTIVITY_RECOGNITION"))
        # The listener service owns the two sensor subscriptions. Neither sensor
        # listener is an Android service that the OS can instantiate.
        services = app.findall("service")
        invalid = {"app.aaps.wear.heartrate.HeartRateListener", "app.aaps.wear.wearStepCount.StepCountListener"}
        if any(s.get(ANDROID + "name") in invalid for s in services):
            raise ValueError("Wear sensor listener incorrectly registered as a service")
        owner = [s for s in services if s.get(ANDROID + "name") == "app.aaps.wear.comm.DataLayerListenerServiceWear"]
        if (len(owner) != 1 or owner[0].get(ANDROID + "enabled", "true") != "true" or
                owner[0].get(ANDROID + "exported") != "true" or not any(
                    x.get(ANDROID + "name") == "com.google.android.gms.wearable.MESSAGE_RECEIVED"
                    for x in owner[0].findall("intent-filter/action"))):
            raise ValueError("Missing or unavailable Wear data service")
    declared = {p.get(ANDROID + "name") for p in manifest.findall("uses-permission")}
    missing = {"android.permission." + p for p in required} - declared
    if missing:
        raise ValueError(f"{module} {variant} missing permissions: {sorted(missing)}")
    return dict(module=module, variant=variant, minSdk=int(required_sdk[0]), targetSdk=int(required_sdk[1]))


def verify_inputs(root, report):
    inputs = []
    for module in ("app", "wear"):
        for variant in ("Debug", "Release"):
            generated = metadata(root, module, variant.lower())
            expected = {"APPLICATION_ID": report["applicationId"], "BUILD_TYPE": variant.lower(),
                        "FLAVOR": "full", "VERSION_NAME": report["version"], "VERSION_CODE": report["code"],
                        "SOURCE_SHA": report["revision"], "DEBUG": variant == "Debug"}
            if module == "app":
                expected["VERSION"] = report["version"]
            if generated != expected:
                raise ValueError(f"Stale or inconsistent {module} {variant} generated metadata")
            directory = root / module / "build/intermediates/merged_manifest" / f"full{variant}"
            manifest = ET.parse(directory / f"processFull{variant}MainManifest/AndroidManifest.xml").getroot()
            inputs.append(verify_manifest(manifest, module, variant, report))
    return inputs


def require_release(report):
    if (report["version"] != "4.0.2-beta-apex9" or report["code"] != 2012 or
            report["versionStatus"] != "ELIGIBLE" or report["development"] or
            report["engineeringMode"] or not report["debugCrossChecked"] or
            not report["versionGateClosedLoop"] or not report["versionGateSMB"]):
        raise ValueError("The tested configuration is not the expected Apex9 Full Release pair")


def validate(phone, watch, output, revision, expected_build="release"):
    for field, value in watch.items():
        if phone[field] != value:
            raise ValueError(f"Different phone and watch {field}")
    if phone["SOURCE_SHA"] != revision or phone["VERSION"] != phone["VERSION_NAME"]:
        raise ValueError("Stale revision or inconsistent runtime version")
    if phone["APPLICATION_ID"] != "info.nightscout.androidaps" or phone["FLAVOR"] != "full":
        raise ValueError("Unexpected application or flavor")
    if phone["BUILD_TYPE"] != "release" or phone["DEBUG"] or phone["VERSION_CODE"] <= 2011:
        raise ValueError("Not a release configuration for upgrading both previous versions")
    found = re.findall(r"A9_VERSION version=(\S+) code=(\d+) build=(\w+) dev=(true|false) loop=(true|false) smb=(true|false) sha=([0-9a-f]{40})", output)
    if len(found) != 1:
        raise ValueError("Expected exactly one completed eligibility test")
    version, code, variant, dev, loop, smb, tested_revision = found[0]
    if variant != expected_build:
        raise ValueError(f"Expected {expected_build} host test, received {variant}")
    if (version, int(code), tested_revision) != (phone["VERSION"], phone["VERSION_CODE"], revision):
        raise ValueError("Runtime test used a different version or revision")
    if (smb == "true" and loop != "true") or (dev == "true" and loop == "true"):
        raise ValueError("Unexpected ordinary-mode safety result")
    return dict(revision=revision, applicationId=phone["APPLICATION_ID"], version=version, code=int(code),
                metadataBuild="fullRelease", testedBuild=variant, development=dev=="true",
                versionGateClosedLoop=loop=="true", versionGateSMB=smb=="true",
                engineeringMode=False, hardwareTested=False, clinicalReadinessAssessed=False)


def test_output(root, variant):
    xml = root / f"app/build/test-results/testFull{variant}UnitTest/TEST-app.aaps.implementations.ApexReleaseContractTest.xml"
    test = ET.parse(xml).getroot()
    if (test.get("name") != "app.aaps.implementations.ApexReleaseContractTest" or
            test.get("tests") != "1" or any(test.get(k) != "0" for k in ("skipped", "errors", "failures"))):
        raise ValueError("The runtime version check did not pass")
    return test.findtext("system-out", "")


def assess(root, revision):
    phone, watch = metadata(root, "app"), metadata(root, "wear")
    release = validate(phone, watch, test_output(root, "Release"), revision)
    debug = validate(phone, watch, test_output(root, "Debug"), revision, "debug")
    for field in ("versionGateClosedLoop", "versionGateSMB", "development"):
        if release[field] != debug[field]:
            raise ValueError(f"Debug and Release disagree on {field}")
    return dict(release, debugCrossChecked=True,
                versionStatus="ELIGIBLE" if release["versionGateClosedLoop"] and release["versionGateSMB"] else "BLOCKED")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--require-eligible", action="store_true", help="Stop before packaging if either version check fails")
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[2]
    dest = root / "app/build/reports/apex9-release-check.json"
    dest.unlink(missing_ok=True)
    revision = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root, text=True).strip()
    report = assess(root, revision)
    report["mergedManifests"] = verify_inputs(root, report)
    if args.require_eligible:
        require_release(report)
    dest.parent.mkdir(parents=True, exist_ok=True)
    dest.write_text(json.dumps(report, indent=2) + "\n", encoding="utf8")
    print(json.dumps(report))
    if not (report["versionGateClosedLoop"] and report["versionGateSMB"]):
        print("::warning::This build does not provide closed loop and SMB under ordinary APS settings.")


if __name__ == "__main__":
    main()
