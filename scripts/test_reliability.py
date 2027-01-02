"""Synthetic dumpsys regression cases; actual service/UI checks still run on the emulator."""
import unittest
from unittest.mock import patch
import reliability as r


class FocusTests(unittest.TestCase):
    def test_current_focus(self):
        text = "  mCurrentFocus=Window{f00 u0 com.example/.MainActivity}\n  mFocusedApp=ActivityRecord{old u0 com.other/.Main t4}\n"
        self.assertEqual(r.active_package(text, "mCurrentFocus"), ("com.example", True))

    def test_current_focus_other_package_does_not_match_prefix(self):
        text = "  mCurrentFocus=Window{f00 u0 com.example.other/.Main}\n"
        self.assertEqual(r.active_package(text, "mCurrentFocus"), ("com.example.other", True))

    def test_history_and_missing_fields_are_not_current(self):
        text = "  ActivityRecord{abc u0 com.example/.Main}\n  mLastFocusedApp=ActivityRecord{abc u0 com.example/.Main}"
        self.assertEqual(r.active_package(text, "mCurrentFocus"), (None, False))

    def test_explicit_null_never_falls_back(self):
        with patch.object(r, "shell", return_value="  mCurrentFocus=null") as call:
            self.assertIsNone(r.focus())
            call.assert_called_once_with("dumpsys window")

    def test_ambiguous_records_fail_closed(self):
        text = "  mCurrentFocus=Window{f00 u0 com.example/.Main}\n  mCurrentFocus=Window{f01 u0 com.other/.Main}"
        self.assertEqual(r.active_package(text, "mCurrentFocus"), (None, True))

    def test_full_window_then_top_resumed_when_current_field_unavailable(self):
        data = ["  mFocusedApp=ActivityRecord{abc u0 com.old/.Main}",
                "    topResumedActivity=ActivityRecord{def u0 com.example/.Main t1}"]
        with patch.object(r, "shell", side_effect=data):
            self.assertEqual(r.focus(), "com.example")

    def test_full_window_preferred_over_resumed_activity(self):
        with patch.object(r, "shell", return_value="  mCurrentFocus=Window{abc u0 com.android.launcher3/.Launcher}") as call:
            self.assertEqual(r.focus(), "com.android.launcher3")
            call.assert_called_once_with("dumpsys window")


class BackTests(unittest.TestCase):
    def test_retry_only_while_source_still_visible(self):
        import ui_tour as ui
        with patch.object(ui, "wait_for", side_effect=[object(), None, object(), object()]), patch.object(ui, "adb") as adb:
            self.assertTrue(ui.back_to("Source", "Destination"))
            self.assertEqual(adb.call_count, 2)

    def test_wrong_page_does_not_retry(self):
        import ui_tour as ui
        with patch.object(ui, "wait_for", side_effect=[object(), None, None]), patch.object(ui, "adb") as adb:
            self.assertFalse(ui.back_to("Source", "Destination"))
            adb.assert_called_once_with("shell", "input", "keyevent", "KEYCODE_BACK")

    def test_missing_source_fails_without_back(self):
        import ui_tour as ui
        with patch.object(ui, "wait_for", return_value=None), patch.object(ui, "adb") as adb:
            self.assertFalse(ui.back_to("Source", "Destination"))
            adb.assert_not_called()


class TapToTests(unittest.TestCase):
    def test_retry_missed_tap_only_while_source_still_visible(self):
        import ui_tour as ui
        source, target, destination = object(), object(), object()
        with patch.object(ui, "wait_for", side_effect=[
            source, None, source, target, None, source, target, destination
        ]), patch.object(ui, "tap") as tap:
            self.assertTrue(ui.tap_to("Updates", "Home", "Experimental updates"))
            self.assertEqual(tap.call_count, 2)

    def test_does_not_retry_from_wrong_page(self):
        import ui_tour as ui
        with patch.object(ui, "wait_for", side_effect=[
            object(), None, object(), object(), None, None
        ]), patch.object(ui, "tap") as tap:
            self.assertFalse(ui.tap_to("Updates", "Home", "Experimental updates"))
            self.assertEqual(tap.call_count, 1)

    def test_does_not_accept_already_open_destination(self):
        import ui_tour as ui
        with patch.object(ui, "wait_for", side_effect=[object(), object()]), patch.object(ui, "tap") as tap:
            self.assertFalse(ui.tap_to("Updates", "Home", "Experimental updates"))
            tap.assert_not_called()

    def test_still_fails_when_all_three_taps_miss(self):
        import ui_tour as ui
        source, target = object(), object()
        with patch.object(ui, "wait_for", side_effect=[
            source, None, source, target, None, source, target, None, source, target, None
        ]), patch.object(ui, "tap") as tap:
            self.assertFalse(ui.tap_to("Updates", "Home", "Experimental updates"))
            self.assertEqual(tap.call_count, 3)


class ManualUpdaterResultTests(unittest.TestCase):
    def test_successful_ui_result_and_unknown_failure(self):
        import ui_tour as ui
        with patch.object(ui, "nodes", return_value=[{"text": "New update available"}]), \
             patch.object(ui.time, "monotonic", side_effect=[0, 1]):
            self.assertEqual(ui.wait_updater_result(), "New update available")
        with patch.object(ui, "nodes", return_value=[{"text": "Metadata parser error"}]), \
             patch.object(ui.time, "monotonic", side_effect=[0, 1, 61]), patch.object(ui.time, "sleep"):
            self.assertIsNone(ui.wait_updater_result())


class UpdaterMarkerTests(unittest.TestCase):
    def test_actual_marker_required_with_bounded_polling(self):
        import ui_tour as ui
        with patch.object(ui, "adb", side_effect=["checking", "Rust metadata array scan active"]), \
             patch.object(ui.time, "monotonic", side_effect=[0, 0, 1]), patch.object(ui.time, "sleep"):
            self.assertTrue(ui.wait_log("Rust metadata array scan active"))
        with patch.object(ui, "adb", return_value="Rust metadata object scan active"), \
             patch.object(ui.time, "monotonic", side_effect=[0, 0, 46]), patch.object(ui.time, "sleep"):
            self.assertFalse(ui.wait_log("Rust metadata array scan active"))


if __name__ == "__main__":
    unittest.main()
