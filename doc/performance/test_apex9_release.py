"""Offline release-report checks. No Android device or signing material is needed."""
import unittest
import tempfile
from pathlib import Path
from xml.etree import ElementTree as ET
from unittest.mock import patch

import check_apex9_release as check


class ReleaseReportTest(unittest.TestCase):
    def setUp(self):
        self.rev = "a" * 40
        self.watch = dict(APPLICATION_ID="info.nightscout.androidaps", BUILD_TYPE="release", FLAVOR="full",
                          VERSION_NAME="sample-dev", VERSION_CODE=2012, SOURCE_SHA=self.rev, DEBUG=False)
        self.phone = dict(self.watch, VERSION=self.watch["VERSION_NAME"])
        self.line = f"A9_VERSION version=sample-dev code=2012 build=release dev=true loop=false smb=false sha={self.rev}"

    def test_full_release_can_legitimately_report_blocked(self):
        result = check.validate(self.phone, self.watch, self.line, self.rev)
        self.assertEqual("release", result["testedBuild"])
        self.assertFalse(result["versionGateClosedLoop"])
        self.assertFalse(result["versionGateSMB"])

    def test_beta_release_can_report_eligible_with_matching_debug(self):
        phone = dict(self.phone, VERSION="4.0.2-beta-apex9", VERSION_NAME="4.0.2-beta-apex9")
        watch = dict(self.watch, VERSION_NAME="4.0.2-beta-apex9")
        release = self.line.replace("sample-dev", "4.0.2-beta-apex9") \
            .replace("dev=true loop=false smb=false", "dev=false loop=true smb=true")
        debug = release.replace("build=release", "build=debug")
        with patch.object(check, "metadata", side_effect=[phone, watch]), \
                patch.object(check, "test_output", side_effect=[release, debug]):
            result = check.assess(None, self.rev)
        self.assertEqual("ELIGIBLE", result["versionStatus"])
        self.assertFalse(result["development"])
        self.assertTrue(result["versionGateClosedLoop"])
        self.assertTrue(result["versionGateSMB"])

    def test_missing_duplicate_debug_or_stale_output_cannot_confirm_release(self):
        for report in ("", self.line + "\n" + self.line, self.line.replace("build=release", "build=debug"),
                       self.line.replace(self.rev, "b" * 40), self.line.replace("2012", "2010")):
            with self.subTest(report=report), self.assertRaises(ValueError):
                check.validate(self.phone, self.watch, report, self.rev)

    def test_reject_inconsistent_safety_result(self):
        for report in (self.line.replace("smb=false","smb=true"), self.line.replace("loop=false","loop=true")):
            with self.assertRaises(ValueError):
                check.validate(self.phone, self.watch, report, self.rev)

    def test_phone_and_wear_identity_must_match(self):
        for key in self.watch:
            with self.subTest(field=key), self.assertRaises(ValueError):
                check.validate(self.phone, dict(self.watch, **{key: "mismatch"}), self.line, self.rev)

    def test_debug_and_release_cannot_disagree_silently(self):
        debug = self.line.replace("build=release", "build=debug")
        for record in (debug, debug.replace("dev=true", "dev=false")):
            with patch.object(check, "metadata", side_effect=[self.phone, self.watch]), \
                    patch.object(check, "test_output", side_effect=[self.line, record]):
                if record == debug:
                    self.assertEqual("BLOCKED", check.assess(None, self.rev)["versionStatus"])
                else:
                    with self.assertRaises(ValueError):
                        check.assess(None, self.rev)


class ReleaseInputTest(unittest.TestCase):
    def setUp(self):
        self.report = dict(version="4.0.2-beta-apex9", code=2012, applicationId="info.nightscout.androidaps",
                           versionStatus="ELIGIBLE", development=False, engineeringMode=False, debugCrossChecked=True,
                           versionGateClosedLoop=True, versionGateSMB=True, revision="a"*40)

    def manifest(self, module="app", variant="Release"):
        a = check.ANDROID
        root = ET.Element("manifest", {"package": self.report["applicationId"], a+"versionCode": "2012",
                                      a+"versionName": self.report["version"]})
        lo, target = ("31", "35") if module == "app" else ("30", "30")
        ET.SubElement(root, "uses-sdk", {a+"minSdkVersion": lo, a+"targetSdkVersion": target})
        app = ET.SubElement(root, "application", {a+"debuggable": str(variant == "Debug").lower()})
        permissions = ["WAKE_LOCK", "POST_NOTIFICATIONS"]
        if module == "app":
            permissions += ["BLUETOOTH_CONNECT", "BLUETOOTH_SCAN", "health.READ_HEART_RATE", "health.READ_STEPS",
                            "health.READ_HEALTH_DATA_IN_BACKGROUND"]
            receiver = ET.SubElement(app, "receiver", {a+"name": "app.aaps.receivers.DataReceiver", a+"exported": "true"})
            ET.SubElement(ET.SubElement(receiver, "intent-filter"), "action",
                          {a+"name": "com.microtechmd.cgms.aidex.action.BgEstimate"})
        else:
            permissions += ["BODY_SENSORS", "BODY_SENSORS_BACKGROUND", "ACTIVITY_RECOGNITION"]
            service = ET.SubElement(app, "service", {a+"name": "app.aaps.wear.comm.DataLayerListenerServiceWear",
                                                     a+"exported": "true"})
            ET.SubElement(ET.SubElement(service, "intent-filter"), "action",
                          {a+"name": "com.google.android.gms.wearable.MESSAGE_RECEIVED"})
        for perm in permissions:
            ET.SubElement(root, "uses-permission", {a+"name": "android.permission."+perm})
        return root

    def test_strict_release_rejects_stale_version_and_either_blocked_result(self):
        check.require_release(self.report)
        for field, value in (("version", "sample-dev"), ("code", 2010), ("development", True),
                             ("versionGateSMB", False), ("versionGateClosedLoop", False),
                             ("engineeringMode", True), ("versionStatus", "BLOCKED"), ("debugCrossChecked", False)):
            with self.subTest(field=field), self.assertRaises(ValueError):
                check.require_release(dict(self.report, **{field:value}))

    def test_app_and_wear_must_keep_their_own_sdk_and_variant(self):
        for module in ("app", "wear"):
            for variant in ("Debug", "Release"):
                manifest = self.manifest(module, variant)
                self.assertEqual(variant, check.verify_manifest(manifest, module, variant, self.report)["variant"])
                with self.assertRaises(ValueError):
                    check.verify_manifest(manifest, module, "Release" if variant == "Debug" else "Debug", self.report)
                manifest.find("uses-sdk").set(check.ANDROID+"targetSdkVersion", "29")
                with self.assertRaises(ValueError):
                    check.verify_manifest(manifest, module, variant, self.report)

    def test_missing_lumi_action_or_watch_permission_rejects_the_pair(self):
        manifest = self.manifest()
        manifest.find(".//action").set(check.ANDROID+"name", "unexpected")
        with self.assertRaises(ValueError):
            check.verify_manifest(manifest, "app", "Release", self.report)
        manifest = self.manifest("wear")
        manifest.remove(manifest.findall("uses-permission")[-1])
        with self.assertRaises(ValueError):
            check.verify_manifest(manifest, "wear", "Release", self.report)

    def test_wear_service_owns_the_sensors_and_accepts_phone_updates(self):
        a = check.ANDROID
        for invalid in ("heartrate.HeartRateListener", "wearStepCount.StepCountListener"):
            manifest = self.manifest("wear")
            ET.SubElement(manifest.find("application"), "service", {a+"name": "app.aaps.wear."+invalid})
            with self.subTest(invalid=invalid), self.assertRaisesRegex(ValueError, "sensor listener"):
                check.verify_manifest(manifest, "wear", "Release", self.report)
        for key in ("enabled", "exported", "name", "action"):
            manifest = self.manifest("wear")
            service = manifest.find("application/service")
            if key == "action":
                service.find("intent-filter/action").set(a+"name", "OTHER")
            else:
                service.set(a+key, "false")
            with self.subTest(key=key), self.assertRaisesRegex(ValueError, "Wear data service"):
                check.verify_manifest(manifest, "wear", "Release", self.report)

    def test_phone_keeps_the_glance_list_crash_workaround(self):
        for name in ("ActionTrampolineActivity", "InvisibleActionTrampolineActivity"):
            manifest = self.manifest()
            ET.SubElement(manifest.find("application"), "activity",
                          {check.ANDROID+"name": "androidx.glance.appwidget.action."+name})
            with self.subTest(name=name), self.assertRaisesRegex(ValueError, "Glance"):
                check.verify_manifest(manifest, "app", "Release", self.report)

    def test_stale_wear_debug_buildconfig_cannot_pass_a_current_phone_test(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            for module in ("app", "wear"):
                for variant in ("Release", "Debug"):
                    destination = root/module/f"build/intermediates/merged_manifest/full{variant}/processFull{variant}MainManifest"
                    destination.mkdir(parents=True)
                    ET.ElementTree(self.manifest(module, variant)).write(destination/"AndroidManifest.xml")
            def metadata(root, module, variant):
                result = dict(APPLICATION_ID=self.report["applicationId"], FLAVOR="full", BUILD_TYPE=variant,
                              VERSION_CODE=2012, VERSION_NAME=self.report["version"],
                              SOURCE_SHA=self.report["revision"], DEBUG=variant=="debug")
                if module == "app":
                    result["VERSION"] = result["VERSION_NAME"]
                if module == "wear" and variant == "debug":
                    result["SOURCE_SHA"] = "1" * 40
                return result
            with patch.object(check, "metadata", side_effect=metadata), self.assertRaisesRegex(ValueError, "wear Debug"):
                check.verify_inputs(root, self.report)


if __name__ == "__main__":
    unittest.main()
