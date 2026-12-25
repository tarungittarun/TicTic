package app.tictic.clock;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.app.Application;
import android.app.Instrumentation;
import android.app.Instrumentation.ActivityMonitor;
import android.app.UiAutomation;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.RemoteViews;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextClock;
import android.widget.TextView;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.FixMethodOrder;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.MethodSorters;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.util.Calendar;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/** Executes production RemoteViews on an Android emulator and retains real screen captures. */
@RunWith(AndroidJUnit4.class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
public final class WidgetConceptE2ETest {
    private static final int FIRST_WIDGET_ID = 8100;
    private static final int ALARM_ID = 92001;
    private static final int SECOND_ALARM_ID = 92002;
    private static final int ROUTINE_ID = 93001;
    private static final int MAX_SCREENSHOT_BYTES = 2800;
    private static final int MAX_SCREENSHOT_WIDTH = 320;
    private static final int MIN_SCREENSHOT_WIDTH = 96;
    private static final int MIN_SCREENSHOT_QUALITY = 10;
    private static final int CALENDAR_TEST_INK = 0xff6855a5;
    private static final WidgetCase[] CASES = {
            new WidgetCase("alarm_countdown", R.layout.widget_alarm_countdown,
                    R.id.widget_concept_heading, "NEXT WAKE IN", 202),
            new WidgetCase("alarm_stack", R.layout.widget_alarm_stack,
                    R.id.widget_alarm_row_0, "Morning focus", 202),
            new WidgetCase("wake_switch", R.layout.widget_wake_switch,
                    R.id.widget_wake_status, "Morning focus", 190),
            new WidgetCase("quick_alarm", R.layout.widget_quick_alarm,
                    R.id.widget_quick_alarm_10, "10 MIN", 174),
            new WidgetCase("world_grid", R.layout.widget_world_grid,
                    R.id.widget_zone_london, "LONDON", 222),
            new WidgetCase("meeting_window", R.layout.widget_meeting_window,
                    R.id.widget_meeting_status, "work hours", 188),
            new WidgetCase("week_strip", R.layout.widget_week_strip,
                    R.id.widget_week_date_0, "", 176),
            new WidgetCase("month_grid", R.layout.widget_month_grid,
                    R.id.widget_month_title, "", 238),
            new WidgetCase("year_pulse", R.layout.widget_year_pulse,
                    R.id.widget_year_day, "DAY", 186),
            new WidgetCase("day_balance", R.layout.widget_day_balance,
                    R.id.widget_day_elapsed, "elapsed", 186),
            new WidgetCase("routine_stack", R.layout.widget_routine_stack,
                    R.id.widget_routine_row_0, "Deep work", 202),
            new WidgetCase("routine_countdown", R.layout.widget_routine_countdown,
                    R.id.widget_routine_name, "Deep work", 196),
            new WidgetCase("focus_launch", R.layout.widget_focus_launch,
                    R.id.widget_focus_25, "25 MIN", 190),
            new WidgetCase("timer_live", R.layout.widget_timer_live,
                    R.id.widget_timer_live_action, "START / RESUME", 212),
            new WidgetCase("lap_insights", R.layout.widget_lap_insights,
                    R.id.widget_lap_last, "Latest", 190)
    };

    private Instrumentation instrumentation;
    private Context app;
    private MainActivity activity;
    private WidgetCatalogActivity catalogActivity;
    private File screenshotDirectory;

    @Before public void setUp() throws Exception {
        instrumentation = InstrumentationRegistry.getInstrumentation();
        UiAutomation automation = instrumentation.getUiAutomation();
        AccessibilityServiceInfo accessibility = automation.getServiceInfo();
        if (accessibility != null
                && (accessibility.flags & AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS) == 0) {
            accessibility.flags |= AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
            automation.setServiceInfo(accessibility);
        }
        app = instrumentation.getTargetContext();
        screenshotDirectory = new File(app.getFilesDir(), "widget-e2e");
        if (!screenshotDirectory.exists()) {
            assertTrue("Could not create emulator screenshot directory", screenshotDirectory.mkdirs());
        }
        DataStore.prefs(app).edit().clear().apply();
        seedScenarioData();
        // Launch screens lazily. MainActivity's live ticker can keep the UI queue non-idle,
        // so the E2E helper waits for lifecycle resume rather than a global idle barrier.
        activity = null;
        catalogActivity = null;
    }

    @After public void tearDown() {
        if (app != null) {
            AlarmScheduler.cancel(app, ALARM_ID);
            AlarmScheduler.cancel(app, SECOND_ALARM_ID);
            TimerReceiver.cancelAlarm(app);
            try {
                JSONArray disabledRoutine = new JSONArray().put(new JSONObject()
                        .put("id", ROUTINE_ID).put("enabled", false));
                DataStore.putArray(app, "routines", disabledRoutine);
                RoutineReceiver.scheduleAll(app);
            } catch (Exception e) {
                throw new AssertionError("Could not clean up the test routine alarm", e);
            }
            DataStore.prefs(app).edit().clear().apply();
        }
        if (activity != null || catalogActivity != null) {
            instrumentation.runOnMainSync(() -> {
                if (catalogActivity != null && !catalogActivity.isFinishing()) catalogActivity.finish();
                if (activity != null && !activity.isFinishing()) activity.finish();
            });
        }
        // Do not block on a process-wide UI-idle barrier: MainActivity owns a live ticker,
        // and finishing the activities on the main thread is sufficient for the next test.
        catalogActivity = null;
        activity = null;
    }

    @Test public void bAllFifteenProductionWidgetsRenderAndCaptureOnEmulator() throws Exception {
        assertEquals("Expected the complete new-concept traversal", 15, CASES.length);
        for (int i = 0; i < CASES.length; i++) {
            WidgetCase testCase = CASES[i];
            Capture capture = display(testCase.layout, testCase.heightDp, 340);
            assertTrue(testCase.name + " RemoteViews root is not attached", capture.widget.isAttachedToWindow());
            assertTrue(testCase.name + " has no rendered dimensions", capture.widget.getWidth() > 0 && capture.widget.getHeight() > 0);
            View marker = capture.widget.findViewById(testCase.markerId);
            assertNotNull(testCase.name + " missing expected rendered view", marker);
            String actual = text(marker);
            if (testCase.expectedText.isEmpty()) {
                assertTrue(testCase.name + " rendered an empty marker", !actual.trim().isEmpty());
            } else {
                assertTrue(testCase.name + " expected '" + testCase.expectedText + "' in '" + actual + "'",
                        actual.toLowerCase(java.util.Locale.ROOT).contains(testCase.expectedText.toLowerCase(java.util.Locale.ROOT)));
            }
            if (testCase.layout == R.layout.widget_world_grid) {
                assertEquals("Europe/London", ((TextClock) marker).getTimeZone());
                assertEquals("America/New_York", ((TextClock) capture.widget.findViewById(R.id.widget_zone_new_york)).getTimeZone());
                assertEquals("Asia/Tokyo", ((TextClock) capture.widget.findViewById(R.id.widget_zone_tokyo)).getTimeZone());
            } else if (testCase.layout == R.layout.widget_week_strip) {
                assertWeekStripCustomInk(capture);
            } else if (testCase.layout == R.layout.widget_month_grid) {
                assertMonthGridCustomInk(capture);
            }
            assertTrue(testCase.name + " screenshot marker is not a TextView", marker instanceof TextView);
            captureScreenshot(String.format(java.util.Locale.ROOT, "%02d_%s", i + 1, testCase.name),
                    capture, (TextView) marker);
        }
        assertTrue("One emulator screenshot per new widget concept",
                screenshotDirectory.listFiles((dir, name) -> name.matches("\\d{2}_.+\\.jpg")).length >= 15);
    }

    @Test public void cMonthGridUsesCompactWeekStripAtCompactWidgetHeight() throws Exception {
        Capture capture = display(R.layout.widget_month_grid, 176, 340);
        View fullGrid = capture.widget.findViewById(R.id.widget_month_grid);
        View compactWeek = capture.widget.findViewById(R.id.widget_month_compact);
        assertNotNull(fullGrid);
        assertNotNull(compactWeek);
        assertEquals(View.GONE, fullGrid.getVisibility());
        assertEquals(View.VISIBLE, compactWeek.getVisibility());
        for (int id : new int[]{R.id.widget_month_compact_day_0, R.id.widget_month_compact_day_1,
                R.id.widget_month_compact_day_2, R.id.widget_month_compact_day_3,
                R.id.widget_month_compact_day_4, R.id.widget_month_compact_day_5,
                R.id.widget_month_compact_day_6}) {
            assertTrue("Compact month strip has an empty day cell", !text(capture.widget.findViewById(id)).isEmpty());
        }
        assertCompactMonthInk(capture);
        TextView firstCompactDate = (TextView) capture.widget.findViewById(R.id.widget_month_compact_day_0);
        captureScreenshot("16_month_grid_compact_week", capture, firstCompactDate);
    }

    @Test public void dWakeSwitchFocusLaunchAndTimerLiveCompleteTheirTapFlows() throws Exception {
        Capture wakeOn = display(R.layout.widget_wake_switch, 190, 340);
        View wakeButton = wakeOn.widget.findViewById(R.id.widget_wake_switch);
        assertTrue("Wake Switch action needs an accessibility label", text(wakeButton).contains("TAP TO PAUSE"));
        assertTrue("Wake Switch action is not clickable", wakeButton.isClickable());
        click(wakeButton);
        await(() -> alarmEnabled(ALARM_ID, false), "Wake Switch did not disable the selected alarm");
        Capture wakeOff = display(R.layout.widget_wake_switch, 190, 340);
        assertTrue(text(wakeOff.widget.findViewById(R.id.widget_wake_switch)).contains("TAP TO ENABLE"));
        View offButton = wakeOff.widget.findViewById(R.id.widget_wake_switch);
        assertTrue("Wake Switch screenshot marker is not a TextView", offButton instanceof TextView);
        captureScreenshot("17_wake_switch_disabled_after_tap", wakeOff, (TextView) offButton);
        assertTrue(String.valueOf(offButton.getContentDescription()).startsWith("Enable Morning focus at"));
        assertTrue("Wake Switch lost its action after changing the alarm state", offButton.isClickable());
        click(offButton);
        await(() -> alarmEnabled(ALARM_ID, true), "Wake Switch did not re-enable the selected alarm");

        Capture focus = display(R.layout.widget_focus_launch, 190, 340);
        View focus25 = focus.widget.findViewById(R.id.widget_focus_25);
        assertTrue("Focus preset must announce its duration", String.valueOf(focus25.getContentDescription()).contains("25 minute"));
        click(focus25);
        await(() -> TimerReceiver.isRunning(app), "Focus Launch did not start the timer", 20000L);
        assertEquals(25L * 60_000L, DataStore.prefs(app).getLong("timer_duration", 0L));
        Capture running = display(R.layout.widget_timer_live, 212, 340);
        View timerAction = running.widget.findViewById(R.id.widget_timer_live_action);
        assertTrue(text(timerAction).contains("PAUSE TIMER"));
        assertTrue("Timer Live screenshot marker is not a TextView", timerAction instanceof TextView);
        captureScreenshot("18_timer_live_running_after_focus_launch", running, (TextView) timerAction);
        assertTrue("Timer Live action must be clickable", timerAction.isClickable());
        click(timerAction);
        await(() -> !TimerReceiver.isRunning(app), "Timer Live did not pause the running timer");
        Capture paused = display(R.layout.widget_timer_live, 212, 340);
        TextView pausedAction = (TextView) paused.widget.findViewById(R.id.widget_timer_live_action);
        assertTrue(text(pausedAction).contains("START / RESUME"));
        captureScreenshot("19_timer_live_paused_after_tap", paused, pausedAction);
    }

    @Test public void eQuickAlarmTapEntersTheExistingSaveAndPermissionPreflight() throws Exception {
        int originalAlarms = DataStore.array(app, "alarms").length();
        Capture quick = display(R.layout.widget_quick_alarm, 174, 340);
        View tenMinutes = quick.widget.findViewById(R.id.widget_quick_alarm_10);
        assertTrue("Quick Alarm button must announce its action", String.valueOf(tenMinutes.getContentDescription()).contains("10 minutes"));
        assertTrue("Quick Alarm action is not clickable", tenMinutes.isClickable());
        click(tenMinutes);
        await(() -> pendingQuickAlarm() != null, "Quick Alarm tap did not enter MainActivity alarm preflight");
        JSONObject pending = pendingQuickAlarm();
        assertNotNull(pending);
        assertEquals("Quick · 10 min", pending.optString("label"));
        assertEquals("Quick Alarm must not silently bypass the existing save flow", originalAlarms,
                DataStore.array(app, "alarms").length());
        AccessibilityNodeInfo preflight = waitForAccessibilityTexts(10000L, true,
                "No time for an early ping this time");
        try {
            captureFullScreenWithAccessibilityText("20_quick_alarm_save_preflight", preflight,
                    "No time for an early ping this time");
            if (pendingQuickAlarm() != null && accessibilityContains(preflight, "Cancel")) {
                assertTrue("Could not dismiss the Quick Alarm preflight for test cleanup",
                        clickAccessibilityText(preflight, "Cancel"));
                await(() -> pendingQuickAlarm() == null, "Quick Alarm preflight did not cancel cleanly");
            }
        } finally {
            preflight.recycle();
        }
    }

    @Test public void zAllTwentyFourEmulatorCapturesArePresentAndDecodable() {
        String[] expected = {
                "01_alarm_countdown", "02_alarm_stack", "03_wake_switch", "04_quick_alarm",
                "05_world_grid", "06_meeting_window", "07_week_strip", "08_month_grid",
                "09_year_pulse", "10_day_balance", "11_routine_stack", "12_routine_countdown",
                "13_focus_launch", "14_timer_live", "15_lap_insights", "16_month_grid_compact_week",
                "17_wake_switch_disabled_after_tap", "18_timer_live_running_after_focus_launch",
                "19_timer_live_paused_after_tap", "20_quick_alarm_save_preflight",
                "21_widget_catalog_new_concepts", "22_quick_alarm_pin_confirmation",
                "23_quick_alarm_widget_studio", "24_quick_alarm_widget_placed"
        };
        StringBuilder missing = new StringBuilder();
        for (String name : expected) {
            File image = new File(screenshotDirectory, name + ".jpg");
            if (!image.isFile()) {
                if (missing.length() > 0) missing.append(", ");
                missing.append(name);
                continue;
            }
            assertTrue("Emulator capture is unexpectedly small: " + name, image.length() > 1000L);
            Bitmap decoded = BitmapFactory.decodeFile(image.getAbsolutePath());
            assertNotNull("Emulator capture is not a decodable JPEG: " + name, decoded);
            decoded.recycle();
        }
        File[] actual = screenshotDirectory.listFiles((dir, filename) -> filename.endsWith(".jpg"));
        assertNotNull("Emulator screenshot directory could not be listed", actual);
        assertTrue("Missing emulator captures: " + missing, missing.length() == 0);
        assertEquals("Expected exactly 24 uniquely named emulator screenshots", 24, actual.length);
    }

    @Test public void aCatalogPinConfigureAndPlacementCompleteTheUserJourney() throws Exception {
        // Exercise the same visible Settings → Browse widgets route as a real user. The last
        // direct launch resumed a 0x0 catalog window alongside a System UI ANR; its root cause
        // is unresolved, so prefer the actual foreground user path for this qualification.
        MainActivity host = ensureMainActivity();
        View settings = findContentDescription(host, "Settings");
        assertNotNull("MySpace home is missing its Settings action", settings);
        await(() -> isTapTargetFullyVisible(settings), "Settings action did not become visible", 15000L);
        click(settings);
        await(() -> findText(host, "Browse widgets") != null,
                "Settings page did not render its Browse widgets action", 15000L);

        View browseWidgets = findText(host, "Browse widgets");
        assertNotNull("Settings is missing the Browse widgets action", browseWidgets);
        ScrollView settingsScroll = findScrollView(host.getWindow().getDecorView());
        assertNotNull("Settings must scroll to the widget catalog action", settingsScroll);
        await(() -> isScrollContentLaidOut(settingsScroll, browseWidgets),
                "Settings did not finish layout before opening the widget catalog", 15000L);
        scrollTargetToTop(settingsScroll, browseWidgets, dp(16));
        await(() -> isTapTargetFullyVisible(browseWidgets),
                "Browse widgets action did not become fully visible", 15000L);

        ActivityMonitor catalogMonitor = instrumentation.addMonitor(
                WidgetCatalogActivity.class.getName(), null, false);
        click(browseWidgets);
        WidgetCatalogActivity catalog = (WidgetCatalogActivity) instrumentation
                .waitForMonitorWithTimeout(catalogMonitor, 15000L);
        instrumentation.removeMonitor(catalogMonitor);
        catalogActivity = catalog;
        assertNotNull("Widget catalog did not open from Settings", catalog);
        String[] conceptNames = {"Wake Countdown", "Alarm Stack", "Wake Switch", "Quick Alarm", "World Grid",
                "Meeting Window", "Week Strip", "Month Grid", "Year Pulse", "Day Balance", "Routine Stack",
                "Routine Countdown", "Focus Launch", "Timer Live", "Lap Insights"};
        for (String name : conceptNames) assertNotNull("Catalog is missing " + name, findText(catalog, name));
        assertNotNull("Catalog is missing the new-concepts section", findText(catalog, "NEW CONCEPTS · 15"));

        ScrollView scroll = findScrollView(catalog.getWindow().getDecorView());
        assertNotNull("Catalog must scroll through all 35 widget designs", scroll);
        TextView newConceptsTitle = (TextView) findText(catalog, "NEW CONCEPTS · 15");
        assertNotNull("Catalog is missing the new-concepts section heading", newConceptsTitle);
        TextView quickAlarmTitle = (TextView) findText(catalog, "Quick Alarm");
        assertNotNull("Catalog is missing the Quick Alarm card", quickAlarmTitle);
        View card = (View) quickAlarmTitle.getParent().getParent();
        assertTrue("Quick Alarm catalog card must start the placement flow", card.isClickable());
        await(() -> isScrollContentLaidOut(scroll, newConceptsTitle, card),
                "Widget catalog did not finish layout before scrolling; " + catalogScrollState(scroll, card),
                15000L);
        scrollTargetToTop(scroll, newConceptsTitle, dp(16));
        await(() -> isScrollTargetReady(scroll, newConceptsTitle, dp(16), false),
                "New-concepts section heading did not become fully visible after scrolling; "
                        + catalogScrollState(scroll, newConceptsTitle), 15000L);
        captureFullScreenWithVisibleText("21_widget_catalog_new_concepts", newConceptsTitle);

        scrollTargetToTop(scroll, card, dp(16));
        await(() -> isScrollTargetReady(scroll, card, dp(16), true),
                "Quick Alarm catalog card did not become fully visible after scrolling; "
                        + catalogScrollState(scroll, card), 15000L);
        ActivityMonitor configMonitor = instrumentation.addMonitor(WidgetConfigActivity.class.getName(), null, false);
        AppWidgetManager manager = AppWidgetManager.getInstance(app);
        assertTrue("The API 34 emulator launcher must support widget pin requests",
                manager.isRequestPinAppWidgetSupported());
        ComponentName provider = new ComponentName(app, WidgetVariants.QuickAlarm.class);
        int previousCount = manager.getAppWidgetIds(provider).length;
        click(card);

        AccessibilityNodeInfo pinPrompt = waitForAccessibilityTexts(30000L, false, "Add");
        try {
            captureFullScreenWithAccessibilityText("22_quick_alarm_pin_confirmation", pinPrompt, "Add");
            String pinPromptDetails = describeAccessibilityTree(pinPrompt, new StringBuilder(), 0);
            assertTrue("Could not confirm the Android home-screen pin request; active window was "
                    + pinPromptDetails, clickAccessibilityText(pinPrompt, "Add"));
        } finally {
            pinPrompt.recycle();
        }

        WidgetConfigActivity studio = (WidgetConfigActivity) instrumentation.waitForMonitorWithTimeout(configMonitor, 15000L);
        instrumentation.removeMonitor(configMonitor);
        if (studio == null) {
            int[] placedIds = manager.getAppWidgetIds(provider);
            await(() -> manager.getAppWidgetIds(provider).length > previousCount,
                    "Launcher did not allocate the Quick Alarm widget after pin confirmation");
            placedIds = manager.getAppWidgetIds(provider);
            assertTrue("No Quick Alarm widget ID was allocated", placedIds.length > previousCount);
            int widgetId = placedIds[placedIds.length - 1];
            Intent configure = new Intent(app, WidgetConfigActivity.class)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            // The launcher starts configuration outside the test process, which the first
            // ActivityMonitor can miss. Resume callbacks observe our explicit fallback without
            // requiring Instrumentation's global UI-idle barrier.
            studio = launchActivityWithoutWaitingForIdle(WidgetConfigActivity.class, configure);
        }
        assertNotNull("Android did not launch Widget Studio for the pinned concept", studio);
        final WidgetConfigActivity studioActivity = studio;
        int widgetId = studioActivity.getIntent().getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, -1);
        assertTrue("Widget Studio did not receive the allocated launcher widget ID", widgetId >= 0);
        TextView studioTitle = (TextView) findText(studioActivity, "Quick Alarm");
        assertNotNull("Widget Studio is showing the wrong provider", studioTitle);

        CheckBox label = (CheckBox) findText(studioActivity, "Widget label");
        assertNotNull("Widget Studio must expose the concept label setting", label);
        assertTrue("Widget label should start enabled for Quick Alarm", label.isChecked());
        instrumentation.runOnMainSync(() -> label.setChecked(false));
        Field surfaceField = WidgetConfigActivity.class.getDeclaredField("surfaceSpinner");
        surfaceField.setAccessible(true);
        AtomicReference<Spinner> surface = new AtomicReference<>();
        instrumentation.runOnMainSync(() -> {
            try {
                surface.set((Spinner) surfaceField.get(studioActivity));
                surface.get().setSelection(6);
            } catch (Exception e) {
                throw new AssertionError("Could not configure the widget surface", e);
            }
        });
        captureFullScreenWithVisibleText("23_quick_alarm_widget_studio", studioTitle);
        AtomicReference<Integer> selectedSurfacePosition = new AtomicReference<>(-1);
        instrumentation.runOnMainSync(() -> selectedSurfacePosition.set(surface.get().getSelectedItemPosition()));
        assertEquals("Widget Studio did not retain the selected No panel option before Apply",
                Integer.valueOf(6), selectedSurfacePosition.get());
        View apply = findText(studioActivity, "Apply");
        assertNotNull("Widget Studio must provide an Apply action", apply);
        click(apply);

        await(() -> manager.getAppWidgetIds(provider).length > previousCount,
                "Quick Alarm was not placed on the Android launcher");
        String key = "widget_" + widgetId + "_";
        assertTrue("Applying Widget Studio must persist configured state",
                DataStore.prefs(app).getBoolean(key + "configured", false));
        assertEquals("Widget Studio surface selection was not saved", 6,
                DataStore.prefs(app).getInt(key + "panel_treatment", -1));
        assertFalse("Widget label choice was not saved", DataStore.prefs(app).getBoolean(key + "show_caption", true));
        assertNotNull("Launcher did not bind the requested Quick Alarm provider", manager.getAppWidgetInfo(widgetId));
        assertEquals("Launcher bound the wrong widget provider", R.layout.widget_quick_alarm,
                manager.getAppWidgetInfo(widgetId).initialLayout);
        assertTrue("Could not return to the Android home screen after placement",
                instrumentation.getUiAutomation().performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME));
        AccessibilityNodeInfo placedWidget = waitForVisibleAccessibilityTexts(15000L, false, "10 MIN");
        try {
            SystemClock.sleep(300L);
            captureFullScreenWithAccessibilityText("24_quick_alarm_widget_placed", placedWidget, "10 MIN");
        } finally {
            placedWidget.recycle();
        }
        instrumentation.runOnMainSync(catalog::finish);
        catalogActivity = null;
    }

    private <T extends Activity> T launchActivityWithoutWaitingForIdle(
            Class<T> activityClass, Intent intent) throws Exception {
        Application application = (Application) app.getApplicationContext();
        CountDownLatch resumed = new CountDownLatch(1);
        AtomicReference<T> launched = new AtomicReference<>();
        AtomicReference<RuntimeException> launchFailure = new AtomicReference<>();
        Application.ActivityLifecycleCallbacks callbacks = new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityCreated(Activity candidate, Bundle state) { }
            @Override public void onActivityStarted(Activity candidate) { }
            @Override public void onActivityResumed(Activity candidate) {
                if (activityClass.isInstance(candidate)) {
                    launched.compareAndSet(null, activityClass.cast(candidate));
                    resumed.countDown();
                }
            }
            @Override public void onActivityPaused(Activity candidate) { }
            @Override public void onActivityStopped(Activity candidate) { }
            @Override public void onActivitySaveInstanceState(Activity candidate, Bundle state) { }
            @Override public void onActivityDestroyed(Activity candidate) { }
        };
        application.registerActivityLifecycleCallbacks(callbacks);
        Thread starter = new Thread(() -> {
            try {
                app.startActivity(intent);
            } catch (RuntimeException error) {
                launchFailure.set(error);
                resumed.countDown();
            }
        }, "widget-e2e-launch-" + activityClass.getSimpleName());
        starter.setDaemon(true);
        try {
            starter.start();
            if (!resumed.await(45000L, TimeUnit.MILLISECONDS)) {
                starter.interrupt();
                AccessibilityNodeInfo active = instrumentation.getUiAutomation().getRootInActiveWindow();
                String window = describeAccessibilityTree(active, new StringBuilder(), 0);
                if (active != null) active.recycle();
                throw new AssertionError("Android did not resume " + activityClass.getSimpleName()
                        + " within 45 seconds; active window was " + window
                        + "; startActivity error=" + launchFailure.get());
            }
            T result = launched.get();
            if (result != null) return result;
            throw new AssertionError("Android could not start " + activityClass.getSimpleName()
                    + "; startActivity error=" + launchFailure.get());
        } finally {
            application.unregisterActivityLifecycleCallbacks(callbacks);
        }
    }

    private MainActivity ensureMainActivity() throws Exception {
        if (activity != null && !activity.isFinishing() && isMainActivityFocused()) return activity;
        Intent launch = new Intent(app, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        activity = launchActivityWithoutWaitingForIdle(MainActivity.class, launch);
        assertNotNull("MainActivity did not launch on the emulator", activity);
        await(this::isMainActivityForeground,
                "MainActivity resumed but its app window did not become active; " + activeWindowDescription(),
                20000L);
        return activity;
    }

    private boolean isMainActivityForeground() {
        if (isMainActivityFocused()) return true;
        AccessibilityNodeInfo active = instrumentation.getUiAutomation().getRootInActiveWindow();
        boolean appWindow = isTargetAppWindow(active);
        if (active != null) active.recycle();
        return appWindow;
    }

    private boolean isMainActivityFocused() {
        AtomicBoolean focused = new AtomicBoolean(false);
        instrumentation.runOnMainSync(() -> focused.set(activity != null && !activity.isFinishing()
                && activity.hasWindowFocus()));
        return focused.get();
    }

    private Capture display(int layout, int heightDp, int widthDp) throws Exception {
        ensureMainActivity();
        int widgetId = FIRST_WIDGET_ID + layout;
        String name = app.getResources().getResourceEntryName(layout);
        WidgetEngine.PreviewStyle style = previewStyle(name);
        RemoteViews remoteViews = WidgetEngine.previewViews(app, widgetId, layout, style, widthDp, heightDp);
        WidgetConcepts.render(app, remoteViews, widgetId, name, true);
        // previewViews applies style before interactive PendingIntents are installed. Reapply
        // after the interactive render so calendar refreshes cannot reset configured ink.
        WidgetConcepts.applyStyle(app, remoteViews, widgetId, name, style, widthDp, heightDp);
        AtomicReference<Capture> result = new AtomicReference<>();
        instrumentation.runOnMainSync(() -> {
            FrameLayout page = new FrameLayout(activity);
            page.setBackgroundColor(0xffeaf0ed);
            LinearLayout column = new LinearLayout(activity);
            column.setOrientation(LinearLayout.VERTICAL);
            column.setPadding(dp(18), dp(14), dp(18), dp(14));
            column.setBackgroundColor(0xffeaf0ed);
            column.setGravity(Gravity.CENTER_HORIZONTAL);
            TextView eyebrow = new TextView(activity);
            eyebrow.setText("TICTIC  /  WIDGET E2E");
            eyebrow.setTextColor(0xff477168);
            eyebrow.setTextSize(10);
            eyebrow.setLetterSpacing(.14f);
            eyebrow.setTypeface(null, android.graphics.Typeface.BOLD);
            column.addView(eyebrow, new LinearLayout.LayoutParams(-1, -2));
            TextView title = new TextView(activity);
            title.setText(prettyName(name));
            title.setTextColor(0xff18312f);
            title.setTextSize(23);
            title.setTypeface(null, android.graphics.Typeface.BOLD);
            LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(-1, -2);
            titleParams.topMargin = dp(3);
            column.addView(title, titleParams);
            TextView device = new TextView(activity);
            device.setText("ANDROID EMULATOR  ·  API " + Build.VERSION.SDK_INT + "  ·  LIVE REMOTEVIEWS");
            device.setTextColor(0xff60726c);
            device.setTextSize(9);
            device.setLetterSpacing(.06f);
            LinearLayout.LayoutParams deviceParams = new LinearLayout.LayoutParams(-1, -2);
            deviceParams.topMargin = dp(3);
            deviceParams.bottomMargin = dp(12);
            column.addView(device, deviceParams);

            FrameLayout container = new FrameLayout(activity);
            container.setBackgroundColor(Color.TRANSPARENT);
            column.addView(container, new LinearLayout.LayoutParams(-1, dp(heightDp)));
            FrameLayout.LayoutParams columnParams = new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER);
            page.addView(column, columnParams);
            activity.setContentView(page);
            View widget = remoteViews.apply(app, container);
            container.addView(widget, new FrameLayout.LayoutParams(-1, -1));
            result.set(new Capture(page, column, container, widget, eyebrow, title));
        });
        Capture capture = result.get();
        assertNotNull("RemoteViews host did not attach", capture);
        await(() -> isCaptureReady(capture),
                "Widget E2E preview did not become the visible, focused MainActivity window; "
                        + activeWindowDescription(), 10000L);
        return capture;
    }

    private boolean isCaptureReady(Capture capture) {
        AtomicBoolean ready = new AtomicBoolean(false);
        instrumentation.runOnMainSync(() -> {
            Rect headerBounds = new Rect();
            Rect titleBounds = new Rect();
            Rect widgetBounds = new Rect();
            boolean headerVisible = capture.eyebrow.getGlobalVisibleRect(headerBounds)
                    && headerBounds.width() == capture.eyebrow.getWidth()
                    && headerBounds.height() == capture.eyebrow.getHeight();
            boolean titleVisible = capture.title.getGlobalVisibleRect(titleBounds)
                    && titleBounds.width() == capture.title.getWidth()
                    && titleBounds.height() == capture.title.getHeight();
            boolean widgetVisible = capture.widget.getGlobalVisibleRect(widgetBounds)
                    && widgetBounds.width() == capture.widget.getWidth()
                    && widgetBounds.height() == capture.widget.getHeight();
            ready.set(capture.page.isAttachedToWindow() && capture.page.isLaidOut()
                    && capture.page.isShown() && capture.page.hasWindowFocus()
                    && capture.column.isShown() && headerVisible && titleVisible
                    && capture.widget.isAttachedToWindow() && capture.widget.isShown()
                    && capture.widget.getWidth() > 0 && capture.widget.getHeight() > 0
                    && widgetVisible);
        });
        return ready.get();
    }

    private String activeWindowDescription() {
        AccessibilityNodeInfo root = instrumentation.getUiAutomation().getRootInActiveWindow();
        String details = describeAccessibilityTree(root, new StringBuilder(), 0);
        if (root != null) root.recycle();
        return details;
    }

    private void assertWeekStripCustomInk(Capture capture) {
        int highlighted = 0;
        for (int i = 0; i < 7; i++) {
            TextView weekday = (TextView) capture.widget.findViewById(calendarCellId("widget_week_day_", i));
            TextView date = (TextView) capture.widget.findViewById(calendarCellId("widget_week_date_", i));
            assertNotNull("Week Strip weekday cell is missing", weekday);
            assertNotNull("Week Strip date cell is missing", date);
            int dayInk = weekday.getCurrentTextColor();
            int dateInk = date.getCurrentTextColor();
            assertTrue("Week Strip weekday lost configured ink in slot " + i,
                    dayInk == Color.WHITE || dayInk == CALENDAR_TEST_INK);
            assertEquals("Week Strip date/weekday highlight differs in slot " + i, dayInk, dateInk);
            if (dayInk == Color.WHITE) highlighted++;
        }
        assertEquals("Week Strip must highlight today exactly once", 1, highlighted);
    }

    private void assertMonthGridCustomInk(Capture capture) {
        int highlighted = 0;
        int currentMonth = 0;
        int adjacentMonth = 0;
        int muted = mutedCalendarInk();
        for (int i = 0; i < 7; i++) {
            TextView weekday = (TextView) capture.widget.findViewById(calendarCellId("widget_month_weekday_", i));
            assertNotNull("Month Grid weekday cell is missing at slot " + i, weekday);
            assertFalse("Month Grid weekday cell has no text at slot " + i, text(weekday).trim().isEmpty());
            assertTrue("Month Grid weekday cell has no rendered width at slot " + i,
                    weekday.isShown() && weekday.getWidth() > 0 && weekday.getHeight() > 0);
        }
        for (int i = 0; i < 42; i++) {
            TextView date = (TextView) capture.widget.findViewById(calendarCellId("widget_month_day_", i));
            assertNotNull("Month Grid date cell is missing at slot " + i, date);
            assertFalse("Month Grid date cell has no date at slot " + i, text(date).trim().isEmpty());
            assertTrue("Month Grid date cell has no rendered width at slot " + i,
                    date.isShown() && date.getWidth() > 0 && date.getHeight() > 0);
            int ink = date.getCurrentTextColor();
            if (ink == Color.WHITE) highlighted++;
            else if (ink == CALENDAR_TEST_INK) currentMonth++;
            else if (ink == muted) adjacentMonth++;
            else assertTrue("Month Grid has unexpected ink at slot " + i + ": " + ink, false);
        }
        assertEquals("Month Grid must highlight today exactly once", 1, highlighted);
        assertTrue("Month Grid must preserve custom ink for current-month dates", currentMonth > 0);
        assertTrue("Month Grid must mute adjacent-month dates", adjacentMonth > 0);
    }

    private void assertCompactMonthInk(Capture capture) {
        int highlighted = 0;
        for (int i = 0; i < 7; i++) {
            TextView date = (TextView) capture.widget.findViewById(calendarCellId("widget_month_compact_day_", i));
            assertNotNull("Compact Month Grid date cell is missing", date);
            int ink = date.getCurrentTextColor();
            assertTrue("Compact Month Grid lost configured ink in slot " + i,
                    ink == Color.WHITE || ink == CALENDAR_TEST_INK);
            if (ink == Color.WHITE) highlighted++;
        }
        assertEquals("Compact Month Grid must highlight today exactly once", 1, highlighted);
    }

    private int mutedCalendarInk() {
        return Color.argb(Math.min(Color.alpha(CALENDAR_TEST_INK), 0x99),
                Color.red(CALENDAR_TEST_INK), Color.green(CALENDAR_TEST_INK), Color.blue(CALENDAR_TEST_INK));
    }

    private int calendarCellId(String prefix, int index) {
        int id = app.getResources().getIdentifier(prefix + index, "id", app.getPackageName());
        assertTrue("Missing calendar view ID " + prefix + index, id != 0);
        return id;
    }

    private WidgetEngine.PreviewStyle previewStyle(String layout) {
        WidgetEngine.PreviewStyle style = new WidgetEngine.PreviewStyle();
        style.textColor = "widget_week_strip".equals(layout) || "widget_month_grid".equals(layout)
                ? CALENDAR_TEST_INK : textColor(layout);
        style.background = background(layout);
        style.opacity = 255;
        style.font = 0;
        style.size = 56;
        style.dateFormat = 0;
        style.alarmDetail = 0;
        style.alignment = -1;
        style.panelTreatment = 0;
        style.layoutDensity = 1;
        style.layoutPriority = 0;
        style.glassFinish = 45;
        style.glassPreset = 0;
        style.transparent = false;
        style.showDate = false;
        style.showAlarm = false;
        style.showCaption = true;
        style.showContext = false;
        style.wallpaperColors = false;
        style.weatherEnabled = false;
        return style;
    }

    private int textColor(String layout) {
        switch (layout) {
            case "widget_wake_switch": case "widget_quick_alarm": case "widget_routine_countdown": return Color.WHITE;
            case "widget_month_grid": return 0xff574b39;
            case "widget_timer_live": return 0xff173a52;
            case "widget_lap_insights": return 0xff202b32;
            default: return 0xff183a34;
        }
    }

    private int background(String layout) {
        switch (layout) {
            case "widget_alarm_countdown": return 0xfff6e9c9;
            case "widget_alarm_stack": return 0xfff7ebcb;
            case "widget_wake_switch": return 0xff263b38;
            case "widget_quick_alarm": return 0xff101920;
            case "widget_world_grid": return 0xffdde7f7;
            case "widget_meeting_window": return 0xffddebf8;
            case "widget_week_strip": return 0xfff2eee2;
            case "widget_month_grid": return 0xfffff1c7;
            case "widget_year_pulse": return 0xffddf1e9;
            case "widget_day_balance": return 0xffd9ecec;
            case "widget_routine_stack": return 0xffe2efe2;
            case "widget_routine_countdown": return 0xff1d2b39;
            case "widget_focus_launch": return 0xffe7e2fa;
            case "widget_timer_live": return 0xffdcebf8;
            case "widget_lap_insights": return 0xffe6e9ed;
            default: return 0xffe8ece7;
        }
    }

    private AccessibilityNodeInfo findSystemPrompt(String... markers) {
        UiAutomation ui = instrumentation.getUiAutomation();
        AccessibilityNodeInfo active = ui.getRootInActiveWindow();
        int activeWindowId = active == null ? -1 : active.getWindowId();
        if (active != null) {
            boolean targetAppWindow = isTargetAppWindow(active);
            if (!targetAppWindow && containsAnyAccessibilityText(active, markers)) return active;
            active.recycle();
        }
        // A system dialog can be a secondary accessibility window even while Android reports
        // the app's surface as active. Avoid traversing launcher/application trees: inspect only
        // system windows or windows titled as an Android error dialog, then discard target roots.
        for (AccessibilityWindowInfo window : ui.getWindows()) {
            if (activeWindowId != -1 && window.getId() == activeWindowId) {
                window.recycle();
                continue;
            }
            CharSequence title = window.getTitle();
            String lowerTitle = title == null ? "" : title.toString().toLowerCase(java.util.Locale.ROOT);
            boolean titledError = lowerTitle.contains("application error") || lowerTitle.contains("error dialog");
            for (String marker : markers) titledError |= lowerTitle.contains(marker.toLowerCase(java.util.Locale.ROOT));
            if (!titledError && window.getType() != AccessibilityWindowInfo.TYPE_SYSTEM) {
                window.recycle();
                continue;
            }
            AccessibilityNodeInfo root = window.getRoot();
            window.recycle();
            if (isTargetAppWindow(root)) {
                if (root != null) root.recycle();
                continue;
            }
            if (containsAnyAccessibilityText(root, markers)) return root;
            if (root != null) root.recycle();
        }
        return null;
    }

    private boolean isTargetAppWindow(AccessibilityNodeInfo root) {
        CharSequence packageName = root == null ? null : root.getPackageName();
        return packageName != null && app != null && app.getPackageName().contentEquals(packageName);
    }

    private boolean containsAnyAccessibilityText(AccessibilityNodeInfo node, String... markers) {
        if (node == null) return false;
        CharSequence text = node.getText();
        CharSequence description = node.getContentDescription();
        for (String marker : markers) {
            String expected = marker.toLowerCase(java.util.Locale.ROOT);
            if (text != null && text.toString().toLowerCase(java.util.Locale.ROOT).contains(expected)) return true;
            if (description != null && description.toString().toLowerCase(java.util.Locale.ROOT).contains(expected)) return true;
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) continue;
            try {
                if (containsAnyAccessibilityText(child, markers)) return true;
            } finally {
                child.recycle();
            }
        }
        return false;
    }

    private boolean promptNamesTargetApp(String details) {
        String label = String.valueOf(app.getApplicationInfo().loadLabel(app.getPackageManager()))
                .toLowerCase(java.util.Locale.ROOT);
        String lower = details.toLowerCase(java.util.Locale.ROOT);
        return (!label.isEmpty() && lower.contains(label))
                || lower.contains(app.getPackageName().toLowerCase(java.util.Locale.ROOT));
    }

    private boolean respondToSystemPrompt() throws Exception {
        String[] markers = {"isn't responding", "keeps stopping", "keeps crashing"};
        AccessibilityNodeInfo initial = findSystemPrompt(markers);
        if (initial == null) return false;
        String initialDetails = describeAccessibilityTree(initial, new StringBuilder(), 0);
        boolean anr = accessibilityContains(initial, "isn't responding");
        if (promptNamesTargetApp(initialDetails)) {
            initial.recycle();
            throw new AssertionError((anr ? "Android displayed the target app ANR dialog: "
                    : "Android displayed the target app crash dialog: ") + initialDetails);
        }
        initial.recycle();

        String action = anr ? "Wait" : "Close app";
        boolean systemUiAnr = anr && initialDetails.toLowerCase(java.util.Locale.ROOT).contains("system ui");
        StringBuilder recovery = new StringBuilder();
        int attempts = anr ? 3 : 2;
        for (int attempt = 1; attempt <= attempts; attempt++) {
            AccessibilityNodeInfo prompt = findSystemPrompt(markers);
            if (prompt == null) {
                System.out.println((anr ? "E2E requested Wait for unrelated Android system ANR: "
                        : "E2E dismissed unrelated-app crash dialog: ") + initialDetails
                        + (recovery.length() == 0 ? "" : " · recovery=" + recovery));
                return true;
            }
            String details = describeAccessibilityTree(prompt, new StringBuilder(), 0);
            if (promptNamesTargetApp(details)) {
                prompt.recycle();
                throw new AssertionError((anr ? "Android displayed the target app ANR dialog: "
                        : "Android displayed the target app crash dialog: ") + details);
            }
            String attemptAction = systemUiAnr && attempt > 1 ? "Close app" : action;
            boolean accessibilityTap = false;
            boolean coordinateTap = false;
            boolean shellTap = false;
            try {
                if (attempt == 1 || !anr || (systemUiAnr && attempt > 1)) {
                    accessibilityTap = clickAccessibilityText(prompt, attemptAction);
                    if (!accessibilityTap && !anr) accessibilityTap = clickAccessibilityText(prompt, "OK");
                }
                if (!accessibilityTap && attempt > 1) {
                    Rect actionBounds = accessibilityTextBounds(prompt, attemptAction);
                    coordinateTap = actionBounds != null
                            && injectTap(actionBounds.exactCenterX(), actionBounds.exactCenterY());
                }
                if (!accessibilityTap && !coordinateTap) {
                    shellTap = injectTapViaShell(prompt, attemptAction);
                    if (!shellTap && !anr) shellTap = injectTapViaShell(prompt, "OK");
                }
            } finally {
                prompt.recycle();
            }
            if (recovery.length() > 0) recovery.append("; ");
            recovery.append("attempt").append(attempt).append(" action=").append(attemptAction)
                    .append(" accessibility=").append(accessibilityTap)
                    .append(" coordinate=").append(coordinateTap).append(" shell=").append(shellTap);
            // A successful input injection is not proof the system dialog consumed the tap.
            // Reacquire the accessibility window after the framework has had time to respond.
            boolean inputAccepted = accessibilityTap || coordinateTap || shellTap;
            SystemClock.sleep(inputAccepted ? (anr ? 1200L : 600L) : 300L);
        }

        AccessibilityNodeInfo remaining = findSystemPrompt(markers);
        if (remaining == null) {
            System.out.println((anr ? "E2E requested Wait for unrelated Android system ANR: "
                    : "E2E dismissed unrelated-app crash dialog: ") + initialDetails
                    + " · recovery=" + recovery);
            return true;
        }
        String remainingDetails = describeAccessibilityTree(remaining, new StringBuilder(), 0);
        boolean remainingIsTarget = promptNamesTargetApp(remainingDetails);
        remaining.recycle();
        if (remainingIsTarget) {
            throw new AssertionError((anr ? "Android displayed the target app ANR dialog: "
                    : "Android displayed the target app crash dialog: ") + remainingDetails);
        }
        throw new AssertionError((anr
                ? "Android displayed an ANR prompt that remained visible after three recovery inputs: "
                : "Android displayed an unrelated-app crash prompt that remained visible after two close inputs: ")
                + remainingDetails + "; recovery=" + recovery);
    }

    private void waitForResponsiveAndroidUi() throws Exception {
        int recoveries = 0;
        while (recoveries < 4 && respondToSystemPrompt()) recoveries++;
        if (recoveries < 4) return;
        AccessibilityNodeInfo prompt = findSystemPrompt(
                "isn't responding", "keeps stopping", "keeps crashing");
        if (prompt == null) return;
        String details = describeAccessibilityTree(prompt, new StringBuilder(), 0);
        boolean anr = accessibilityContains(prompt, "isn't responding");
        prompt.recycle();
        if (anr) {
            throw new AssertionError("Android remained unresponsive after four Wait actions: " + details);
        }
        throw new AssertionError("Android kept showing an app crash dialog after four recoveries: " + details);
    }

    private Bitmap takeEmulatorScreenshot() throws Exception {
        UiAutomation ui = instrumentation.getUiAutomation();
        for (int attempt = 0; attempt < 4; attempt++) {
            waitForResponsiveAndroidUi();
            Bitmap screenshot = ui.takeScreenshot();
            if (screenshot == null) {
                SystemClock.sleep(300L);
                continue;
            }
            if (!respondToSystemPrompt()) return screenshot;
            screenshot.recycle();
        }
        waitForResponsiveAndroidUi();
        ParcelFileDescriptor output = ui.executeShellCommand("screencap -p");
        assertNotNull("Android shell did not open an emulator screen capture", output);
        Bitmap screenshot;
        try (ParcelFileDescriptor.AutoCloseInputStream stream =
                     new ParcelFileDescriptor.AutoCloseInputStream(output)) {
            screenshot = BitmapFactory.decodeStream(stream);
        }
        assertNotNull("UiAutomation and screencap both failed to provide an emulator image", screenshot);
        AccessibilityNodeInfo remainingPrompt = findSystemPrompt(
                "isn't responding", "keeps stopping", "keeps crashing");
        if (remainingPrompt != null) {
            String details = describeAccessibilityTree(remainingPrompt, new StringBuilder(), 0);
            boolean anr = accessibilityContains(remainingPrompt, "isn't responding");
            remainingPrompt.recycle();
            screenshot.recycle();
            throw new AssertionError((anr ? "System ANR" : "System crash")
                    + " overlay remained in the emulator capture: " + details);
        }
        return screenshot;
    }

    private void verifyScreenshotFile(File output, String name) {
        assertTrue("Emulator screenshot was not written: " + name, output.length() > 1000L);
        assertTrue("Emulator screenshot exceeds the intact GitHub annotation budget: " + name,
                output.length() <= MAX_SCREENSHOT_BYTES);
        Bitmap decoded = BitmapFactory.decodeFile(output.getAbsolutePath());
        assertNotNull("Emulator screenshot is not a decodable JPEG: " + name, decoded);
        assertTrue("Emulator screenshot has invalid dimensions: " + name,
                decoded.getWidth() > 0 && decoded.getHeight() > 0);
        decoded.recycle();
    }

    private void saveEmulatorScreenshot(Bitmap source, String name) throws Exception {
        Bitmap image = source;
        boolean ownsImage = false;
        if (source.getWidth() > MAX_SCREENSHOT_WIDTH) {
            int height = Math.max(1, source.getHeight() * MAX_SCREENSHOT_WIDTH / source.getWidth());
            image = Bitmap.createScaledBitmap(source, MAX_SCREENSHOT_WIDTH, height, true);
            ownsImage = true;
        }
        try {
            int quality = 40;
            while (true) {
                ByteArrayOutputStream encoded = new ByteArrayOutputStream();
                assertTrue("Could not encode emulator screenshot: " + name,
                        image.compress(Bitmap.CompressFormat.JPEG, quality, encoded));
                byte[] bytes = encoded.toByteArray();
                if (bytes.length <= MAX_SCREENSHOT_BYTES) {
                    File output = new File(screenshotDirectory, name + ".jpg");
                    try (FileOutputStream stream = new FileOutputStream(output)) {
                        stream.write(bytes);
                    }
                    verifyScreenshotFile(output, name);
                    return;
                }
                if (quality > MIN_SCREENSHOT_QUALITY) {
                    quality = Math.max(MIN_SCREENSHOT_QUALITY, quality - 6);
                    continue;
                }
                if (image.getWidth() <= MIN_SCREENSHOT_WIDTH) {
                    throw new AssertionError("Emulator screenshot cannot fit intact in a GitHub annotation: "
                            + name + " (" + bytes.length + " bytes)");
                }
                int width = Math.max(MIN_SCREENSHOT_WIDTH, image.getWidth() * 4 / 5);
                int height = Math.max(1, image.getHeight() * width / image.getWidth());
                Bitmap smaller = Bitmap.createScaledBitmap(image, width, height, true);
                if (ownsImage) image.recycle();
                image = smaller;
                ownsImage = true;
                quality = 40;
            }
        } finally {
            if (ownsImage) image.recycle();
        }
    }

    private void captureFullScreenWithAccessibilityText(String name, AccessibilityNodeInfo root,
                                                         String... expectedText) throws Exception {
        assertTrue("Accessibility root did not contain the expected visible text for " + name,
                containsAccessibilityTexts(root, expectedText));
        for (String expected : expectedText) {
            Rect bounds = accessibilityTextBounds(root, expected);
            assertNotNull("Accessibility text has no screen bounds for " + name + ": " + expected, bounds);
            assertTrue("Accessibility text has empty screen bounds for " + name + ": "
                    + expected + " " + bounds, !bounds.isEmpty());
        }
        SystemClock.sleep(180L);
        Bitmap full = takeEmulatorScreenshot();
        try {
            for (String expected : expectedText) {
                Rect bounds = accessibilityTextBounds(root, expected);
                assertAccessibilityTextHasFramebufferPixels(full, bounds, name, expected);
            }
            saveEmulatorScreenshot(full, name);
        } finally {
            full.recycle();
        }
    }

    private void assertAccessibilityTextHasFramebufferPixels(Bitmap screenshot, Rect bounds,
                                                               String name, String expected) {
        assertNotNull("Missing accessibility bounds for screenshot " + name, bounds);
        int left = Math.max(0, bounds.left);
        int top = Math.max(0, bounds.top);
        int right = Math.min(screenshot.getWidth(), bounds.right);
        int bottom = Math.min(screenshot.getHeight(), bounds.bottom);
        assertTrue("Accessibility text bounds do not intersect the framebuffer for " + name
                + ": " + expected + " " + bounds, right > left && bottom > top);
        int visiblePixels = 0;
        for (int y = top; y < bottom; y += 2) {
            for (int x = left; x < right; x += 2) {
                int pixel = screenshot.getPixel(x, y);
                if (Color.red(pixel) + Color.green(pixel) + Color.blue(pixel) > 96) visiblePixels++;
            }
        }
        assertTrue("Expected emulator text region was black/unrendered in screenshot " + name
                + ": text=" + expected + " bounds=" + bounds + " litPixels=" + visiblePixels,
                visiblePixels >= 8);
    }

    private void captureFullScreenWithVisibleText(String name, TextView expectedText) throws Exception {
        Bitmap full = takeVerifiedEmulatorScreenshot(name, expectedText);
        try {
            saveEmulatorScreenshot(full, name);
        } finally {
            full.recycle();
        }
    }

    private Bitmap takeVerifiedEmulatorScreenshot(String name, TextView... expectedText) throws Exception {
        AssertionError lastMismatch = null;
        for (int attempt = 1; attempt <= 6; attempt++) {
            Bitmap screenshot = takeEmulatorScreenshot();
            try {
                for (TextView expected : expectedText) {
                    assertNotNull("Missing visible-text screenshot marker for " + name, expected);
                    assertTextRenderedInScreenshot(screenshot, expected, name);
                }
                return screenshot;
            } catch (AssertionError mismatch) {
                lastMismatch = mismatch;
                screenshot.recycle();
                System.out.println("E2E screenshot frame " + attempt + "/6 did not contain expected "
                        + "foreground text for " + name + ": " + mismatch.getMessage());
                SystemClock.sleep(300L);
            }
        }
        throw new AssertionError("Emulator never rendered the expected foreground text for screenshot "
                + name + " after six framebuffer captures", lastMismatch);
    }

    private void assertTextRenderedInScreenshot(Bitmap screenshot, TextView expectedText, String name) {
        AtomicBoolean visible = new AtomicBoolean(false);
        AtomicReference<Rect> bounds = new AtomicReference<>(new Rect());
        AtomicReference<Integer> ink = new AtomicReference<>(Color.TRANSPARENT);
        AtomicReference<String> label = new AtomicReference<>("");
        instrumentation.runOnMainSync(() -> {
            Rect screenBounds = new Rect();
            boolean hasBounds = expectedText.isLaidOut() && expectedText.getWidth() > 0
                    && expectedText.getHeight() > 0 && expectedText.getGlobalVisibleRect(screenBounds);
            visible.set(hasBounds);
            bounds.set(screenBounds);
            ink.set(expectedText.getCurrentTextColor());
            label.set(String.valueOf(expectedText.getText()));
        });
        Rect pixels = bounds.get();
        assertTrue("Catalog text has no visible screen bounds in " + name + ": " + label.get()
                        + " bounds=" + pixels,
                visible.get() && pixels.intersect(0, 0, screenshot.getWidth(), screenshot.getHeight()));
        int expected = ink.get();
        int matchingPixels = 0;
        for (int y = pixels.top; y < pixels.bottom; y++) {
            for (int x = pixels.left; x < pixels.right; x++) {
                int actual = screenshot.getPixel(x, y);
                if (Math.abs(Color.red(actual) - Color.red(expected)) <= 48
                        && Math.abs(Color.green(actual) - Color.green(expected)) <= 48
                        && Math.abs(Color.blue(actual) - Color.blue(expected)) <= 48) {
                    matchingPixels++;
                }
            }
        }
        assertTrue("Catalog heading was not rendered into the emulator screenshot " + name
                        + ": text=" + label.get() + " expectedInk=#" + Integer.toHexString(expected)
                        + " bounds=" + pixels + " matchingPixels=" + matchingPixels,
                matchingPixels >= 8);
    }

    private void captureScreenshot(String name, Capture capture, TextView expectedWidgetText) throws Exception {
        Bitmap full = takeVerifiedEmulatorScreenshot(name,
                capture.eyebrow, capture.title, expectedWidgetText);
        Bitmap crop = null;
        try {
            // Validate pixels from the actual device framebuffer, not only the off-screen
            // View objects: after an interrupted activity transition, stale views can remain
            // attached while the emulator is displaying the ordinary MySpace home screen.
            int[] location = new int[2];
            capture.column.getLocationOnScreen(location);
            int left = Math.max(0, location[0]);
            int top = Math.max(0, location[1]);
            int right = Math.min(full.getWidth(), left + capture.column.getWidth());
            int bottom = Math.min(full.getHeight(), top + capture.column.getHeight());
            assertTrue("Widget capture bounds are empty", right > left && bottom > top);
            crop = Bitmap.createBitmap(full, left, top, right - left, bottom - top);
            saveEmulatorScreenshot(crop, name);
        } finally {
            if (crop != null) crop.recycle();
            full.recycle();
        }
    }

    private View findText(Activity target, String expected) {
        return target == null || target.getWindow() == null ? null
                : findText(target.getWindow().getDecorView(), expected);
    }

    private View findText(View root, String expected) {
        if (root instanceof TextView
                && expected.contentEquals(((TextView) root).getText())) return root;
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findText(group.getChildAt(i), expected);
                if (found != null) return found;
            }
        }
        return null;
    }

    private View findContentDescription(Activity target, String expected) {
        return target == null || target.getWindow() == null ? null
                : findContentDescription(target.getWindow().getDecorView(), expected);
    }

    private View findContentDescription(View root, String expected) {
        CharSequence description = root.getContentDescription();
        if (description != null && expected.contentEquals(description)) return root;
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findContentDescription(group.getChildAt(i), expected);
                if (found != null) return found;
            }
        }
        return null;
    }

    private ScrollView findScrollView(View root) {
        if (root instanceof ScrollView) return (ScrollView) root;
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                ScrollView found = findScrollView(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private AccessibilityNodeInfo waitForAccessibilityTexts(long timeoutMs, boolean includeTargetAppWindow,
            String... expected) throws Exception {
        long end = SystemClock.uptimeMillis() + timeoutMs;
        long nextPromptCheck = SystemClock.uptimeMillis();
        int promptRecoveries = 0;
        while (SystemClock.uptimeMillis() < end) {
            long now = SystemClock.uptimeMillis();
            if (now >= nextPromptCheck) {
                nextPromptCheck = now + 900L;
                if (respondToSystemPrompt()) {
                    if (++promptRecoveries > 4) {
                        throw new AssertionError("Android repeatedly interrupted the UI wait with system prompts");
                    }
                    continue;
                }
            }
            AccessibilityNodeInfo root = findAccessibilityRootContaining(includeTargetAppWindow, expected);
            if (root != null) return root;
            Thread.sleep(300L);
        }
        AccessibilityNodeInfo active = instrumentation.getUiAutomation().getRootInActiveWindow();
        String details = describeAccessibilityTree(active, new StringBuilder(), 0);
        if (active != null) active.recycle();
        throw new AssertionError("Timed out waiting for Android UI text "
                + java.util.Arrays.toString(expected) + "; active window was " + details);
    }

    private AccessibilityNodeInfo waitForVisibleAccessibilityTexts(long timeoutMs,
            boolean includeTargetAppWindow, String... expected) throws Exception {
        long end = SystemClock.uptimeMillis() + timeoutMs;
        String lastMatchingWindow = "no accessibility window contained the requested text";
        while (SystemClock.uptimeMillis() < end) {
            AccessibilityNodeInfo root = findAccessibilityRootContaining(
                    includeTargetAppWindow, true, expected);
            if (root != null) return root;
            AccessibilityNodeInfo candidate = findAccessibilityRootContaining(
                    includeTargetAppWindow, false, expected);
            if (candidate != null) {
                lastMatchingWindow = describeAccessibilityTree(candidate, new StringBuilder(), 0);
                candidate.recycle();
            }
            Thread.sleep(250L);
        }
        throw new AssertionError("Timed out waiting for visible Android UI text "
                + java.util.Arrays.toString(expected) + "; matching window was " + lastMatchingWindow);
    }

    private AccessibilityNodeInfo findAccessibilityRootContaining(boolean includeTargetAppWindow,
            String... expected) {
        return findAccessibilityRootContaining(includeTargetAppWindow, false, expected);
    }

    private AccessibilityNodeInfo findAccessibilityRootContaining(boolean includeTargetAppWindow,
            boolean requireVisibleBounds, String... expected) {
        UiAutomation ui = instrumentation.getUiAutomation();
        AccessibilityNodeInfo active = ui.getRootInActiveWindow();
        int activeWindowId = active == null ? -1 : active.getWindowId();
        boolean activeIsTarget = isTargetAppWindow(active);
        if (active != null && (includeTargetAppWindow || !activeIsTarget)
                && matchesAccessibilityRoot(active, requireVisibleBounds, expected)) return active;
        if (active != null) active.recycle();
        for (AccessibilityWindowInfo window : ui.getWindows()) {
            if (activeWindowId != -1 && window.getId() == activeWindowId) {
                window.recycle();
                continue;
            }
            AccessibilityNodeInfo root = window.getRoot();
            window.recycle();
            if (!includeTargetAppWindow && isTargetAppWindow(root)) {
                if (root != null) root.recycle();
                continue;
            }
            if (matchesAccessibilityRoot(root, requireVisibleBounds, expected)) return root;
            if (root != null) root.recycle();
        }
        return null;
    }

    private boolean matchesAccessibilityRoot(AccessibilityNodeInfo root, boolean requireVisibleBounds,
            String... expected) {
        if (!containsAccessibilityTexts(root, expected)) return false;
        if (!requireVisibleBounds) return true;
        for (String value : expected) {
            Rect bounds = accessibilityTextBounds(root, value);
            if (bounds == null || bounds.isEmpty()) return false;
        }
        return true;
    }

    private boolean containsAccessibilityTexts(AccessibilityNodeInfo node, String... expected) {
        if (node == null) return false;
        for (String value : expected) {
            if (!accessibilityContains(node, value)) return false;
        }
        return true;
    }

    private boolean accessibilityContains(AccessibilityNodeInfo node, String expected) {
        return containsAnyAccessibilityText(node, expected);
    }

    private boolean clickAccessibilityText(AccessibilityNodeInfo node, String expected) {
        if (node == null) return false;
        CharSequence text = node.getText();
        CharSequence description = node.getContentDescription();
        boolean matches = text != null && text.toString().toLowerCase(java.util.Locale.ROOT)
                .contains(expected.toLowerCase(java.util.Locale.ROOT));
        matches |= description != null && description.toString().toLowerCase(java.util.Locale.ROOT)
                .contains(expected.toLowerCase(java.util.Locale.ROOT));
        if (matches) {
            AccessibilityNodeInfo candidate = node;
            boolean ownsCandidate = false;
            while (candidate != null) {
                if (candidate.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    if (ownsCandidate) candidate.recycle();
                    return true;
                }
                AccessibilityNodeInfo parent = candidate.getParent();
                if (ownsCandidate) candidate.recycle();
                candidate = parent;
                ownsCandidate = parent != null;
            }
            if (injectTap(node)) return true;
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) continue;
            boolean clicked;
            try {
                clicked = clickAccessibilityText(child, expected);
            } finally {
                child.recycle();
            }
            if (clicked) return true;
        }
        return false;
    }

    private boolean injectTap(AccessibilityNodeInfo node) {
        Rect bounds = new Rect();
        node.getBoundsInScreen(bounds);
        return !bounds.isEmpty() && injectTap(bounds.exactCenterX(), bounds.exactCenterY());
    }

    private Rect accessibilityTextBounds(AccessibilityNodeInfo node, String expected) {
        if (node == null) return null;
        CharSequence text = node.getText();
        CharSequence description = node.getContentDescription();
        boolean matches = text != null && text.toString().toLowerCase(java.util.Locale.ROOT)
                .contains(expected.toLowerCase(java.util.Locale.ROOT));
        matches |= description != null && description.toString().toLowerCase(java.util.Locale.ROOT)
                .contains(expected.toLowerCase(java.util.Locale.ROOT));
        if (matches) {
            Rect bounds = new Rect();
            node.getBoundsInScreen(bounds);
            if (!bounds.isEmpty()) return bounds;
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) continue;
            try {
                Rect bounds = accessibilityTextBounds(child, expected);
                if (bounds != null) return bounds;
            } finally {
                child.recycle();
            }
        }
        return null;
    }

    private boolean injectTapViaShell(AccessibilityNodeInfo root, String expected) throws Exception {
        Rect bounds = accessibilityTextBounds(root, expected);
        return bounds != null && injectTapViaShell(bounds.exactCenterX(), bounds.exactCenterY());
    }

    private boolean injectTapViaShell(float x, float y) throws Exception {
        int px = Math.round(x);
        int py = Math.round(y);
        String marker = "__TICTIC_INPUT_EXIT__:";
        ParcelFileDescriptor output = instrumentation.getUiAutomation().executeShellCommand(
                "input tap " + px + " " + py + "; echo " + marker + "$?");
        if (output == null) return false;
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        try (ParcelFileDescriptor.AutoCloseInputStream stream =
                     new ParcelFileDescriptor.AutoCloseInputStream(output)) {
            byte[] buffer = new byte[256];
            int read;
            while ((read = stream.read(buffer)) != -1) result.write(buffer, 0, read);
        }
        String text = result.toString("UTF-8").trim();
        boolean success = text.contains(marker + "0");
        System.out.println("E2E shell input tap at " + px + "," + py + " result=" + text
                + " accepted=" + success);
        return success;
    }

    private boolean injectTap(float x, float y) {
        long downTime = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0);
        down.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        boolean accepted;
        try {
            accepted = instrumentation.getUiAutomation().injectInputEvent(down, true);
        } finally {
            down.recycle();
        }
        if (!accepted) return false;
        SystemClock.sleep(60L);
        MotionEvent up = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, y, 0);
        up.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        try {
            return instrumentation.getUiAutomation().injectInputEvent(up, true);
        } finally {
            up.recycle();
        }
    }

    private String describeAccessibilityTree(AccessibilityNodeInfo node, StringBuilder out, int depth) {
        if (node == null || depth > 12 || out.length() > 2400) return out.toString();
        CharSequence text = node.getText();
        CharSequence description = node.getContentDescription();
        if ((text != null && text.length() > 0) || (description != null && description.length() > 0)) {
            if (out.length() > 0) out.append(" | ");
            out.append(text == null ? "" : text);
            if (description != null && description.length() > 0) out.append(" [").append(description).append(']');
            Rect bounds = new Rect();
            node.getBoundsInScreen(bounds);
            out.append(" <").append(node.getClassName()).append(">");
            out.append(" pkg=").append(node.getPackageName());
            out.append(" clickable=").append(node.isClickable());
            out.append(" bounds=").append(bounds);
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) continue;
            try {
                describeAccessibilityTree(child, out, depth + 1);
            } finally {
                child.recycle();
            }
        }
        return out.toString();
    }

    private void click(View view) throws Exception {
        waitForResponsiveAndroidUi();
        AtomicBoolean ready = new AtomicBoolean(false);
        AtomicReference<Rect> bounds = new AtomicReference<>();
        AtomicReference<String> targetState = new AtomicReference<>("uninspected");
        instrumentation.runOnMainSync(() -> {
            Rect visible = new Rect();
            boolean hasVisibleBounds = view.getGlobalVisibleRect(visible);
            targetState.set("class=" + view.getClass().getName()
                    + ", attached=" + view.isAttachedToWindow()
                    + ", shown=" + view.isShown()
                    + ", enabled=" + view.isEnabled()
                    + ", clickable=" + view.isClickable()
                    + ", size=" + view.getWidth() + "x" + view.getHeight()
                    + ", visible=" + visible);
            bounds.set(visible);
            ready.set(view.isAttachedToWindow() && view.isShown() && view.isEnabled()
                    && view.isClickable() && view.getWidth() > 0 && view.getHeight() > 0
                    && hasVisibleBounds && visible.width() == view.getWidth()
                    && visible.height() == view.getHeight());
        });
        assertTrue("Android tap target is detached, hidden, clipped, or not clickable: "
                + targetState.get(), ready.get());
        Rect target = bounds.get();
        assertTrue("Android tap did not reach the widget or app control at " + target,
                injectTap(target.exactCenterX(), target.exactCenterY()));
        SystemClock.sleep(350L);
        waitForResponsiveAndroidUi();
    }

    private boolean isScrollContentLaidOut(ScrollView scroll, View... targets) {
        AtomicBoolean ready = new AtomicBoolean(false);
        instrumentation.runOnMainSync(() -> {
            View content = scroll.getChildCount() == 0 ? null : scroll.getChildAt(0);
            boolean laidOut = scroll.isLaidOut() && scroll.isShown() && scroll.hasWindowFocus()
                    && scroll.getWidth() > 0 && scroll.getHeight() > 0 && content != null
                    && content.isLaidOut() && content.getWidth() > 0
                    && content.getHeight() > scroll.getHeight();
            for (View target : targets) {
                laidOut &= target != null && target.isLaidOut() && target.getWidth() > 0
                        && target.getHeight() > 0;
            }
            ready.set(laidOut);
        });
        return ready.get();
    }

    private void scrollTargetToTop(ScrollView scroll, View target, int inset) {
        AtomicReference<String> result = new AtomicReference<>("scroll content is missing");
        instrumentation.runOnMainSync(() -> {
            View content = scroll.getChildCount() == 0 ? null : scroll.getChildAt(0);
            if (!(content instanceof ViewGroup) || !target.isLaidOut()
                    || target.getWidth() <= 0 || target.getHeight() <= 0) return;
            int[] viewportLocation = new int[2];
            int[] targetLocation = new int[2];
            scroll.getLocationOnScreen(viewportLocation);
            target.getLocationOnScreen(targetLocation);
            int targetTop = viewportLocation[1] + scroll.getPaddingTop() + inset;
            int targetBottom = targetLocation[1] + target.getHeight();
            int before = scroll.getScrollY();
            int delta = targetLocation[1] - targetTop;
            scroll.scrollBy(0, delta);

            Rect visible = new Rect();
            boolean fullyVisible = target.getGlobalVisibleRect(visible)
                    && visible.width() == target.getWidth() && visible.height() == target.getHeight();
            boolean requestedChildReveal = false;
            if (!fullyVisible) {
                requestedChildReveal = target.requestRectangleOnScreen(
                        new Rect(0, 0, target.getWidth(), target.getHeight()), true);
            }
            result.set("scrollY=" + before + "→" + scroll.getScrollY() + ", requestedDelta=" + delta
                    + ", targetScreenTop=" + targetLocation[1] + ", targetScreenBottom=" + targetBottom
                    + ", alignedTop=" + targetTop + ", requestedChildReveal=" + requestedChildReveal
                    + ", fullyVisible=" + fullyVisible);
        });
        assertTrue("Catalog scroll target was not laid out or was not inside the scroll content: "
                + result.get(), !"scroll content is missing".equals(result.get()));
    }

    private boolean isScrollTargetReady(ScrollView scroll, View target, int inset,
                                        boolean requireTapTarget) {
        boolean fullyVisible = requireTapTarget
                ? isTapTargetFullyVisible(target) : isViewFullyVisible(target);
        if (fullyVisible) return true;
        if (!isTargetInsideScrollViewport(scroll, target, inset)) {
            scrollTargetToTop(scroll, target, inset);
        }
        return false;
    }

    private boolean isTargetInsideScrollViewport(ScrollView scroll, View target, int inset) {
        AtomicBoolean inside = new AtomicBoolean(false);
        instrumentation.runOnMainSync(() -> {
            if (!target.isLaidOut() || target.getWidth() <= 0 || target.getHeight() <= 0
                    || scroll.getWidth() <= 0 || scroll.getHeight() <= 0) return;
            int[] viewportLocation = new int[2];
            int[] targetLocation = new int[2];
            scroll.getLocationOnScreen(viewportLocation);
            target.getLocationOnScreen(targetLocation);
            int viewportTop = viewportLocation[1] + scroll.getPaddingTop() + inset;
            int viewportBottom = viewportLocation[1] + scroll.getHeight()
                    - scroll.getPaddingBottom() - inset;
            int targetBottom = targetLocation[1] + target.getHeight();
            inside.set(targetLocation[1] >= viewportTop && targetBottom <= viewportBottom
                    && targetLocation[0] >= viewportLocation[0]
                    && targetLocation[0] + target.getWidth() <= viewportLocation[0] + scroll.getWidth());
        });
        return inside.get();
    }

    private String catalogScrollState(ScrollView scroll, View target) {
        AtomicReference<String> result = new AtomicReference<>("unavailable");
        instrumentation.runOnMainSync(() -> {
            View content = scroll.getChildCount() == 0 ? null : scroll.getChildAt(0);
            Rect visible = new Rect();
            boolean hasVisibleBounds = target.getGlobalVisibleRect(visible);
            int[] targetLocation = new int[2];
            int[] viewportLocation = new int[2];
            target.getLocationOnScreen(targetLocation);
            scroll.getLocationOnScreen(viewportLocation);
            int range = content == null ? -1 : Math.max(0, content.getHeight() - scroll.getHeight());
            result.set("scrollY=" + scroll.getScrollY() + "/" + range + ", shown=" + scroll.isShown()
                    + ", windowFocus=" + scroll.hasWindowFocus() + ", viewport=" + scroll.getWidth()
                    + "x" + scroll.getHeight() + "@" + viewportLocation[0] + "," + viewportLocation[1]
                    + ", content=" + (content == null ? "missing"
                            : content.getWidth() + "x" + content.getHeight())
                    + ", target=" + target.getClass().getSimpleName() + "@" + targetLocation[0] + ","
                    + targetLocation[1] + " size=" + target.getWidth() + "x" + target.getHeight()
                    + " attached=" + target.isAttachedToWindow() + " laidOut=" + target.isLaidOut()
                    + " shown=" + target.isShown() + " enabled=" + target.isEnabled()
                    + " clickable=" + target.isClickable()
                    + " insideViewport=" + isTargetInsideViewportOnMain(scroll, target)
                    + " visible=" + (hasVisibleBounds ? visible.toString() : "none"));
        });
        return result.get();
    }

    private boolean isTargetInsideViewportOnMain(ScrollView scroll, View target) {
        int[] viewportLocation = new int[2];
        int[] targetLocation = new int[2];
        scroll.getLocationOnScreen(viewportLocation);
        target.getLocationOnScreen(targetLocation);
        int viewportTop = viewportLocation[1] + scroll.getPaddingTop();
        int viewportBottom = viewportLocation[1] + scroll.getHeight() - scroll.getPaddingBottom();
        return targetLocation[1] >= viewportTop
                && targetLocation[1] + target.getHeight() <= viewportBottom
                && targetLocation[0] >= viewportLocation[0]
                && targetLocation[0] + target.getWidth() <= viewportLocation[0] + scroll.getWidth();
    }

    private boolean isViewFullyVisible(View view) {
        AtomicBoolean visible = new AtomicBoolean(false);
        instrumentation.runOnMainSync(() -> {
            Rect bounds = new Rect();
            visible.set(view.isLaidOut() && view.isAttachedToWindow() && view.isShown()
                    && view.getWidth() > 0 && view.getHeight() > 0
                    && view.getGlobalVisibleRect(bounds)
                    && bounds.width() == view.getWidth() && bounds.height() == view.getHeight());
        });
        return visible.get();
    }

    private boolean isTapTargetFullyVisible(View view) {
        AtomicBoolean visible = new AtomicBoolean(false);
        instrumentation.runOnMainSync(() -> {
            Rect bounds = new Rect();
            visible.set(view.isLaidOut() && view.isAttachedToWindow() && view.isShown() && view.isEnabled()
                    && view.isClickable() && view.getWidth() > 0 && view.getHeight() > 0
                    && view.getGlobalVisibleRect(bounds)
                    && bounds.width() == view.getWidth() && bounds.height() == view.getHeight());
        });
        return visible.get();
    }

    private void await(Check check, String failure) throws Exception {
        await(check, failure, 5000L);
    }

    private void await(Check check, String failure, long timeoutMs) throws Exception {
        long end = SystemClock.uptimeMillis() + timeoutMs;
        long nextPromptCheck = SystemClock.uptimeMillis();
        while (SystemClock.uptimeMillis() < end) {
            long now = SystemClock.uptimeMillis();
            if (now >= nextPromptCheck) {
                waitForResponsiveAndroidUi();
                nextPromptCheck = SystemClock.uptimeMillis() + 900L;
            }
            if (check.ok()) return;
            Thread.sleep(100L);
        }
        AccessibilityNodeInfo root = instrumentation.getUiAutomation().getRootInActiveWindow();
        throw new AssertionError(failure + "; timer state={running=" + TimerReceiver.isRunning(app)
                + ", end=" + DataStore.prefs(app).getLong("timer_end", 0L)
                + ", duration=" + DataStore.prefs(app).getLong("timer_duration", 0L)
                + ", remaining=" + DataStore.prefs(app).getLong("timer_remaining", 0L) + "}"
                + "; stored alarms=" + DataStore.array(app, "alarms")
                + "; recent app events=" + DataStore.array(app, "events")
                + "; active window=" + describeAccessibilityTree(root, new StringBuilder(), 0));
    }

    private boolean alarmEnabled(long alarmId, boolean expected) {
        JSONArray alarms = DataStore.array(app, "alarms");
        for (int i = 0; i < alarms.length(); i++) {
            JSONObject alarm = alarms.optJSONObject(i);
            if (alarm != null && alarm.optLong("id", -1) == alarmId) {
                return alarm.optBoolean("enabled", true) == expected;
            }
        }
        return false;
    }

    private JSONObject pendingQuickAlarm() {
        AtomicReference<JSONObject> result = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        instrumentation.runOnMainSync(() -> {
            try {
                Field field = MainActivity.class.getDeclaredField("pendingAlarmSave");
                field.setAccessible(true);
                result.set((JSONObject) field.get(activity));
            } catch (Exception e) {
                failure.set(e);
            }
        });
        if (failure.get() != null) {
            throw new AssertionError("Could not inspect normal Quick Alarm save flow", failure.get());
        }
        return result.get();
    }

    private void seedScenarioData() throws Exception {
        Calendar now = Calendar.getInstance();
        Calendar firstAlarm = (Calendar) now.clone();
        firstAlarm.add(Calendar.MINUTE, 72);
        Calendar secondAlarm = (Calendar) now.clone();
        secondAlarm.add(Calendar.MINUTE, 128);
        JSONArray alarms = new JSONArray();
        alarms.put(new JSONObject().put("id", ALARM_ID).put("hour", firstAlarm.get(Calendar.HOUR_OF_DAY))
                .put("minute", firstAlarm.get(Calendar.MINUTE)).put("days", 127).put("enabled", true)
                .put("label", "Morning focus").put("reminder_enabled", false).put("vibrate", false));
        alarms.put(new JSONObject().put("id", SECOND_ALARM_ID).put("hour", secondAlarm.get(Calendar.HOUR_OF_DAY))
                .put("minute", secondAlarm.get(Calendar.MINUTE)).put("days", 127).put("enabled", true)
                .put("label", "Stretch break").put("reminder_enabled", false).put("vibrate", false));
        DataStore.putArray(app, "alarms", alarms);

        Calendar nextRoutine = (Calendar) now.clone();
        nextRoutine.add(Calendar.MINUTE, 42);
        JSONArray routines = new JSONArray();
        routines.put(new JSONObject().put("id", ROUTINE_ID).put("name", "Deep work")
                .put("hour", nextRoutine.get(Calendar.HOUR_OF_DAY)).put("minute", nextRoutine.get(Calendar.MINUTE))
                .put("days", 127).put("enabled", true).put("duration", 45));
        DataStore.putArray(app, "routines", routines);

        JSONArray laps = new JSONArray();
        laps.put(new JSONObject().put("n", 1).put("ms", 83_420L).put("split", 83_420L));
        laps.put(new JSONObject().put("n", 2).put("ms", 158_920L).put("split", 75_500L));
        laps.put(new JSONObject().put("n", 3).put("ms", 247_820L).put("split", 88_900L));
        DataStore.putArray(app, "laps", laps);
        DataStore.prefs(app).edit().putLong("timer_duration", 25L * 60_000L)
                .putLong("timer_remaining", 25L * 60_000L).putLong("timer_end", 0L)
                .putBoolean("adaptive_power_saver", false).apply();
    }

    private String text(View view) {
        if (view instanceof TextView) return String.valueOf(((TextView) view).getText());
        return "";
    }

    private String prettyName(String layout) {
        String name = layout.replace("widget_", "").replace('_', ' ');
        String[] words = name.split(" ");
        StringBuilder result = new StringBuilder();
        for (String word : words) {
            if (result.length() > 0) result.append(' ');
            result.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1));
        }
        return result.toString();
    }

    private int dp(int value) {
        return Math.round(value * app.getResources().getDisplayMetrics().density);
    }

    private interface Check { boolean ok(); }

    private static final class WidgetCase {
        final String name;
        final int layout;
        final int markerId;
        final String expectedText;
        final int heightDp;
        WidgetCase(String name, int layout, int markerId, String expectedText, int heightDp) {
            this.name = name;
            this.layout = layout;
            this.markerId = markerId;
            this.expectedText = expectedText;
            this.heightDp = heightDp;
        }
    }

    private static final class Capture {
        final View page;
        final View column;
        final View container;
        final View widget;
        final TextView eyebrow;
        final TextView title;
        Capture(View page, View column, View container, View widget, TextView eyebrow, TextView title) {
            this.page = page;
            this.column = column;
            this.container = container;
            this.widget = widget;
            this.eyebrow = eyebrow;
            this.title = title;
        }
    }
}
