"""Regression tests for the shared desktop/mobile device fingerprint catalogue."""
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import profile_pools


class DeviceCatalogueTests(unittest.TestCase):
    def test_every_platform_has_a_complete_registry_entry(self):
        self.assertEqual(set(profile_pools.PLATFORMS), {"windows", "macos", "android", "ios"})
        for key, platform in profile_pools.PLATFORMS.items():
            with self.subTest(platform=key):
                self.assertTrue(platform["label"])
                self.assertTrue(platform["kind"] in {"desktop", "mobile"})
                self.assertTrue(platform["device_classes"])
                self.assertTrue(platform["fonts"])

    def test_mobile_device_records_are_complete_and_unique(self):
        for key in ("android", "ios"):
            platform = profile_pools.PLATFORMS[key]
            labels = []
            for device_class in platform["device_classes"]:
                devices = platform["devices"][device_class]
                self.assertTrue(devices)
                for device in devices:
                    labels.append(device["label"])
                    self.assertIn("Mozilla/5.0", device["ua"])
                    self.assertGreater(device["viewport"]["width"], 0)
                    self.assertGreater(device["viewport"]["height"], 0)
                    self.assertGreater(device["hardware_concurrency"], 0)
                    self.assertGreater(device["device_memory"], 0)
                    self.assertGreater(device["device_scale_factor"], 0)
                    self.assertTrue(device["gpu_vendor"])
                    self.assertTrue(device["gpu_renderer"])
            self.assertEqual(len(labels), len(set(labels)), f"duplicate {key} device labels")

    def test_catalogue_contains_recent_device_families(self):
        android = profile_pools.PLATFORMS["android"]["devices"]
        android_labels = {d["label"] for group in android.values() for d in group}
        for expected in ("Google Pixel 9", "Google Pixel 10", "Samsung Galaxy S25",
                         "Samsung Galaxy Z Fold6", "Google Pixel Tablet",
                         "Samsung Galaxy Tab S10 Ultra"):
            self.assertIn(expected, android_labels)
        ios = profile_pools.PLATFORMS["ios"]["devices"]
        ios_labels = {d["label"] for group in ios.values() for d in group}
        self.assertIn("iPhone 17 (weak spoof)", ios_labels)

    def test_desktop_hardware_options_are_valid(self):
        for device_class in ("desktop", "laptop"):
            options = profile_pools.hardware_options(device_class)
            self.assertTrue(options)
            for option in options:
                self.assertGreater(option["hardware_concurrency"], 0)
                self.assertGreater(option["device_memory"], 0)
                self.assertGreater(option["viewport"]["width"], 0)
                self.assertGreater(option["viewport"]["height"], 0)

    def test_locale_records_keep_required_fields_together(self):
        self.assertTrue(profile_pools.LOCALES)
        for locale in profile_pools.LOCALES:
            self.assertTrue(locale["locale"])
            self.assertTrue(locale["timezone_id"])
            self.assertIn("latitude", locale["geolocation"])
            self.assertIn("longitude", locale["geolocation"])


if __name__ == "__main__":
    unittest.main(verbosity=2)
