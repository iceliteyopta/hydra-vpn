package io.github.iceliteyopta.hydra.test;

import android.app.Activity;
import android.app.Instrumentation;
import android.app.UiAutomation;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.Base64;
import android.view.accessibility.AccessibilityNodeInfo;
import java.nio.charset.StandardCharsets;

/** Performs atomic text input and label-based clicks through Android accessibility. */
public final class HydraTextInput extends Instrumentation {
    private String text;
    private boolean click;

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        click = "click".equals(arguments.getString("action"));
        text = new String(Base64.decode(arguments.getString("value"), Base64.URL_SAFE), StandardCharsets.UTF_8);
        start();
    }

    private boolean setText(AccessibilityNodeInfo node, Bundle value) {
        if (node == null) return false;
        if (TextUtils.equals("io.github.iceliteyopta.hydra.vpn", node.getPackageName())
                && TextUtils.equals("android.widget.EditText", node.getClassName())
                && node.isEditable() && node.isEnabled()) {
            return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, value);
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            if (setText(node.getChild(i), value)) return true;
        }
        return false;
    }

    private boolean clickLabel(AccessibilityNodeInfo node) {
        if (node == null) return false;
        if (TextUtils.equals("io.github.iceliteyopta.hydra.vpn", node.getPackageName())
                && (TextUtils.equals(text, node.getText()) || TextUtils.equals(text, node.getContentDescription()))) {
            for (AccessibilityNodeInfo parent = node; parent != null; parent = parent.getParent()) {
                if (parent.isClickable() && parent.isEnabled()) {
                    return parent.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                }
            }
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            if (clickLabel(node.getChild(i))) return true;
        }
        return false;
    }

    @Override public void onStart() {
        UiAutomation ui = getUiAutomation();
        Bundle value = new Bundle();
        value.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
        long until = SystemClock.uptimeMillis() + 8000;
        while (SystemClock.uptimeMillis() < until) {
            AccessibilityNodeInfo root = ui.getRootInActiveWindow();
            if (click ? clickLabel(root) : setText(root, value)) {
                finish(Activity.RESULT_OK, new Bundle());
                return;
            }
            SystemClock.sleep(150);
        }
        Bundle result = new Bundle();
        result.putString("failure", click ? "Control rejected ACTION_CLICK" : "Hydra link field rejected ACTION_SET_TEXT");
        finish(Activity.RESULT_CANCELED, result);
    }
}
