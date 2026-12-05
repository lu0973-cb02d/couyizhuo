package board.audit;

import android.os.Environment;
import android.os.SystemClock;
import android.graphics.Rect;
import android.util.Xml;
import android.view.accessibility.AccessibilityNodeInfo;
import com.android.uiautomator.core.Configurator;
import com.android.uiautomator.core.UiObject;
import com.android.uiautomator.core.UiSelector;
import com.android.uiautomator.testrunner.UiAutomatorTestCase;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import org.xmlpull.v1.XmlSerializer;

/** Keeps one UIAutomator session open while the external runner performs ordinary UI gestures. */
public final class TreeProbe extends UiAutomatorTestCase {
    private static final class WindowRoot extends UiObject {
        WindowRoot() { super(new UiSelector().instance(0)); }
        AccessibilityNodeInfo current() {
            AccessibilityNodeInfo node = findAccessibilityNodeInfo(500);
            if (node == null) return null;
            AccessibilityNodeInfo parent;
            while ((parent = node.getParent()) != null) {
                node.recycle();
                node = parent;
            }
            return node;
        }
    }

    private static String value(CharSequence text) { return text == null ? "" : text.toString(); }

    private static void writeNode(XmlSerializer xml, AccessibilityNodeInfo node, int index, Rect screen) throws IOException {
        Rect bounds = new Rect();
        node.getBoundsInScreen(bounds);
        if (!bounds.intersect(screen)) return;
        xml.startTag(null, "node");
        xml.attribute(null, "index", Integer.toString(index));
        xml.attribute(null, "text", value(node.getText()));
        xml.attribute(null, "resource-id", value(node.getViewIdResourceName()));
        xml.attribute(null, "class", value(node.getClassName()));
        xml.attribute(null, "package", value(node.getPackageName()));
        xml.attribute(null, "content-desc", value(node.getContentDescription()));
        xml.attribute(null, "checkable", Boolean.toString(node.isCheckable()));
        xml.attribute(null, "checked", Boolean.toString(node.isChecked()));
        xml.attribute(null, "clickable", Boolean.toString(node.isClickable()));
        xml.attribute(null, "enabled", Boolean.toString(node.isEnabled()));
        xml.attribute(null, "focusable", Boolean.toString(node.isFocusable()));
        xml.attribute(null, "focused", Boolean.toString(node.isFocused()));
        xml.attribute(null, "scrollable", Boolean.toString(node.isScrollable()));
        xml.attribute(null, "long-clickable", Boolean.toString(node.isLongClickable()));
        xml.attribute(null, "password", Boolean.toString(node.isPassword()));
        xml.attribute(null, "selected", Boolean.toString(node.isSelected()));
        xml.attribute(null, "bounds", "[" + bounds.left + "," + bounds.top + "][" + bounds.right + "," + bounds.bottom + "]");
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) continue;
            try {
                if (child.isVisibleToUser()) writeNode(xml, child, i, screen);
            } finally { child.recycle(); }
        }
        xml.endTag(null, "node");
    }

    private void captureWindow(File destination) throws Exception {
        try {
            getUiDevice().dumpWindowHierarchy(destination.getName());
            if (destination.isFile() && destination.length() > 0) return;
        } catch (NullPointerException missingAccessibilityChild) {
            // Android 9's NAF checker can dereference a child that a live window no longer exposes.
        }
        // A changing active window also makes the platform return without writing a file.
        try (FileOutputStream out = new FileOutputStream(destination)) {
            XmlSerializer xml = Xml.newSerializer();
            xml.setOutput(out, "UTF-8");
            xml.startDocument("UTF-8", true);
            xml.startTag(null, "hierarchy");
            AccessibilityNodeInfo root = new WindowRoot().current();
            if (root != null) {
                try {
                    writeNode(xml, root, 0, new Rect(0, 0, getUiDevice().getDisplayWidth(), getUiDevice().getDisplayHeight()));
                } finally { root.recycle(); }
            }
            xml.endTag(null, "hierarchy");
            xml.endDocument();
        }
    }

    public void testCaptureHierarchy() throws Exception {
        String tag = getParams().getString("tag");
        if (tag == null || !tag.matches("kboard-[0-9a-f]{12}")) throw new IllegalArgumentException("test run tag required");
        File root = new File("/data/local/tmp");
        File input = new File(root, tag + ".request");
        File ack = new File(root, tag + ".ack");
        File ready = new File(root, tag + ".ready");
        File dumpFolder = new File(Environment.getDataDirectory(), "local/tmp");
        if (!dumpFolder.isDirectory() && !dumpFolder.mkdirs()) throw new IllegalStateException("Cannot create hierarchy directory " + dumpFolder);
        File captured = new File(dumpFolder, tag + ".xml");
        File output = new File(root, tag + ".xml");
        System.out.println("Hierarchy directory " + dumpFolder);
        Configurator.getInstance().setWaitForIdleTimeout(300);
        try (FileOutputStream marker = new FileOutputStream(ready)) {
            marker.write("input-v1".getBytes("US-ASCII"));
        }
        String previous = "";
        long lastRequest = SystemClock.uptimeMillis();
        try {
            while (SystemClock.uptimeMillis() - lastRequest < 120000) {
                if (!input.isFile()) { SystemClock.sleep(65); continue; }
                byte[] bytes = new byte[96];
                String request;
                try (FileInputStream reader = new FileInputStream(input)) {
                    int n = reader.read(bytes);
                    request = n < 1 ? "" : new String(bytes, 0, n, "US-ASCII").trim();
                }
                if (request.equals("stop")) break;
                String[] fields = request.split(" ");
                if (fields[0].matches("[0-9]{1,7}") && !fields[0].equals(previous)) {
                    if (fields.length == 1) {
                        captured.delete();
                        if (!captured.equals(output)) output.delete();
                        captureWindow(captured);
                        if (captured.isFile() && !captured.equals(output)) {
                            try (FileInputStream source = new FileInputStream(captured);
                                 FileOutputStream target = new FileOutputStream(output)) {
                                byte[] block = new byte[8192];
                                int length;
                                while ((length = source.read(block)) != -1) target.write(block, 0, length);
                            }
                        }
                    } else if (fields.length == 4 && fields[1].equals("tap")) {
                        getUiDevice().click(Integer.parseInt(fields[2]), Integer.parseInt(fields[3]));
                    } else if (fields.length == 2 && fields[1].equals("back")) {
                        getUiDevice().pressBack();
                    } else if (fields.length == 7 && fields[1].equals("swipe")) {
                        getUiDevice().swipe(Integer.parseInt(fields[2]), Integer.parseInt(fields[3]),
                                Integer.parseInt(fields[4]), Integer.parseInt(fields[5]), Integer.parseInt(fields[6]));
                    } else {
                        throw new IllegalArgumentException("Unsupported UI action");
                    }
                    try (FileOutputStream response = new FileOutputStream(ack)) {
                        response.write(fields[0].getBytes("US-ASCII"));
                    }
                    previous = fields[0];
                    lastRequest = SystemClock.uptimeMillis();
                }
                SystemClock.sleep(65);
            }
        } finally {
            ready.delete();
            if (!captured.equals(output)) captured.delete();
        }
    }
}
