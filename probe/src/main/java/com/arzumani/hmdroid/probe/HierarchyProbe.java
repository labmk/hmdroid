package com.arzumani.hmdroid.probe;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Instrumentation;
import android.app.UiAutomation;
import android.graphics.Rect;
import android.util.Xml;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import org.xmlpull.v1.XmlSerializer;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** Separate emulator-only package: one connection keeps WebView accessibility enabled across loads. */
public final class HierarchyProbe extends Instrumentation {
    @Override public void onCreate(android.os.Bundle arguments) {
        super.onCreate(arguments);
        start();
    }

    @Override public void onStart() {
        UiAutomation automation = getUiAutomation();
        AccessibilityServiceInfo info = automation.getServiceInfo();
        info.flags |= AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
            | AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
            | AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
        automation.setServiceInfo(info);
        File cache = getTargetContext().getCacheDir();
        File request = new File(cache, "request");
        String previous = "";
        try {
            Files.writeString(new File(cache, "ready").toPath(), "ready", StandardCharsets.UTF_8);
            long deadline = android.os.SystemClock.elapsedRealtime() + 30 * 60 * 1000;
            while (android.os.SystemClock.elapsedRealtime() < deadline) {
                if (!request.isFile()) { Thread.sleep(30); continue; }
                String[] asked = Files.readString(request.toPath(), StandardCharsets.UTF_8).trim().split(" ");
                String id = asked[0];
                if (!id.matches("[a-f0-9]{32}") || id.equals(previous)) { Thread.sleep(30); continue; }
                previous = id;
                if (asked.length == 6 && asked[1].equals("pinch")) pinch(automation, Integer.parseInt(asked[2]), Integer.parseInt(asked[3]), Integer.parseInt(asked[4]), Integer.parseInt(asked[5]));
                // No wait-for-idle: repeated native renewal is valid while the view stays readable.
                // Keep the connection, but refresh cached virtual nodes before each snapshot.
                // Compose can repaint an existing keyed row before its cached label changes.
                automation.clearCache();
                AccessibilityNodeInfo root = automation.getRootInActiveWindow();
                File pending = new File(cache, id + ".pending");
                try (FileOutputStream output = new FileOutputStream(pending)) {
                    XmlSerializer xml = Xml.newSerializer();
                    xml.setOutput(output, "UTF-8");
                    xml.startDocument("UTF-8", true);
                    xml.startTag(null, "hierarchy");
                    if (root != null) writeNode(xml, root, 0);
                    xml.endTag(null, "hierarchy");
                    xml.endDocument();
                }
                if (!pending.renameTo(new File(cache, id + ".xml"))) throw new java.io.IOException("Cannot publish hierarchy");
            }
            finish(0, new android.os.Bundle());
        } catch (Exception failure) {
            android.os.Bundle result = new android.os.Bundle();
            result.putString("failure", failure.getClass().getSimpleName());
            finish(1, result);
        }
    }

    /** Two fingers side by side, from one half distance to another, which adb's input cannot do. */
    private static void pinch(UiAutomation automation, int x, int y, int from, int to) throws InterruptedException {
        MotionEvent.PointerProperties[] fingers = { new MotionEvent.PointerProperties(), new MotionEvent.PointerProperties() };
        for (int i = 0; i < 2; i++) { fingers[i].id = i; fingers[i].toolType = MotionEvent.TOOL_TYPE_FINGER; }
        long down = android.os.SystemClock.uptimeMillis();
        int second = 1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT;
        send(automation, fingers, 1, down, MotionEvent.ACTION_DOWN, x, y, from);
        send(automation, fingers, 2, down, MotionEvent.ACTION_POINTER_DOWN | second, x, y, from);
        for (int step = 1; step <= 24; step++) { Thread.sleep(16); send(automation, fingers, 2, down, MotionEvent.ACTION_MOVE, x, y, from + (to - from) * step / 24); }
        send(automation, fingers, 2, down, MotionEvent.ACTION_POINTER_UP | second, x, y, to);
        send(automation, fingers, 1, down, MotionEvent.ACTION_UP, x, y, to);
        Thread.sleep(700);
    }
    private static void send(UiAutomation automation, MotionEvent.PointerProperties[] fingers, int count, long down, int action, int x, int y, int half) {
        MotionEvent.PointerCoords[] places = { new MotionEvent.PointerCoords(), new MotionEvent.PointerCoords() };
        for (int i = 0; i < 2; i++) { places[i].x = i == 0 ? x - half : x + half; places[i].y = y; places[i].pressure = 1; places[i].size = 1; }
        MotionEvent event = MotionEvent.obtain(down, android.os.SystemClock.uptimeMillis(), action, count, fingers, places, 0, 0, 1, 1, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0);
        automation.injectInputEvent(event, true);
        event.recycle();
    }

    private void writeNode(XmlSerializer xml, AccessibilityNodeInfo node, int depth) throws java.io.IOException {
        if (depth > 100) return;
        xml.startTag(null, "node");
        attribute(xml, "text", node.getText());
        attribute(xml, "content-desc", node.getContentDescription());
        xml.attribute(null, "clickable", Boolean.toString(node.isClickable()));
        xml.attribute(null, "on", Boolean.toString(node.isSelected() || node.isChecked()));
        attribute(xml, "state", node.getStateDescription());
        xml.attribute(null, "enabled", Boolean.toString(node.isEnabled()));
        xml.attribute(null, "heading", Boolean.toString(node.isHeading()));
        xml.attribute(null, "focused", Boolean.toString(node.isFocused()));
        xml.attribute(null, "password", Boolean.toString(node.isPassword()));
        attribute(xml, "class", node.getClassName());
        attribute(xml, "package", node.getPackageName());
        xml.attribute(null, "visible", Boolean.toString(node.isVisibleToUser()));
        xml.attribute(null, "scrollable", Boolean.toString(node.isScrollable()));
        xml.attribute(null, "forward", Boolean.toString(node.getActionList().stream().anyMatch(a -> a.getId() == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)));
        xml.attribute(null, "backward", Boolean.toString(node.getActionList().stream().anyMatch(a -> a.getId() == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)));
        Rect rect = new Rect();
        node.getBoundsInScreen(rect);
        xml.attribute(null, "bounds", "[" + rect.left + "," + rect.top + "][" + rect.right + "," + rect.bottom + "]");
        for (int index = 0; index < node.getChildCount(); index++) {
            AccessibilityNodeInfo child = node.getChild(index);
            if (child != null) writeNode(xml, child, depth + 1);
        }
        xml.endTag(null, "node");
    }

    private void attribute(XmlSerializer xml, String key, CharSequence value) throws java.io.IOException {
        xml.attribute(null, key, value == null ? "" : value.toString());
    }
}
