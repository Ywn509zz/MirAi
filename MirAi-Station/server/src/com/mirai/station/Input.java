package com.mirai.station;

import android.view.InputDevice;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.MotionEvent;

import java.text.Normalizer;

/** Rejoue la souris et le clavier du Mac sur l'écran virtuel. */
final class Input {
    static final int PRESS = 0, RELEASE = 1;   // 2 = déplacement (cas par défaut)

    private final int displayId;
    private final MotionEvent.PointerProperties[] props = { new MotionEvent.PointerProperties() };
    private final MotionEvent.PointerCoords[] coords = { new MotionEvent.PointerCoords() };
    private final KeyCharacterMap kcm = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD);
    private int buttons;
    private long downTime;

    Input(int displayId) {
        this.displayId = displayId;
        props[0].id = 0;
        props[0].toolType = MotionEvent.TOOL_TYPE_MOUSE;
    }

    /** action PRESS/RELEASE : `newButtons` = état des boutons après l'action. */
    void mouse(int action, int x, int y, int newButtons) {
        long now = Server.now();
        coords[0].x = x;
        coords[0].y = y;
        switch (action) {
            case PRESS: {
                int changed = newButtons & ~buttons;
                coords[0].pressure = 1f;
                if (buttons == 0) {
                    downTime = now;
                    send(MotionEvent.ACTION_DOWN, now, newButtons, 0);
                }
                send(MotionEvent.ACTION_BUTTON_PRESS, now, newButtons, changed);
                buttons = newButtons;
                break;
            }
            case RELEASE: {
                int changed = buttons & ~newButtons;
                send(MotionEvent.ACTION_BUTTON_RELEASE, now, newButtons, changed);
                if (newButtons == 0) {
                    coords[0].pressure = 0f;
                    send(MotionEvent.ACTION_UP, now, 0, 0);
                }
                buttons = newButtons;
                break;
            }
            default: {
                if (buttons != 0) {
                    send(MotionEvent.ACTION_MOVE, now, buttons, 0);
                } else {
                    coords[0].pressure = 0f;
                    send(MotionEvent.ACTION_HOVER_MOVE, now, 0, 0);
                }
            }
        }
    }

    void scroll(int x, int y, float h, float v) {
        long now = Server.now();
        MotionEvent.PointerCoords c = new MotionEvent.PointerCoords();
        c.x = x;
        c.y = y;
        c.setAxisValue(MotionEvent.AXIS_HSCROLL, h);
        c.setAxisValue(MotionEvent.AXIS_VSCROLL, v);
        MotionEvent ev = MotionEvent.obtain(now, now, MotionEvent.ACTION_SCROLL, 1, props,
                new MotionEvent.PointerCoords[] { c }, 0, buttons, 1f, 1f, 0, 0,
                InputDevice.SOURCE_MOUSE, 0);
        Sys.inject(ev, displayId);
        ev.recycle();
    }

    private void send(int action, long now, int state, int actionButton) {
        long down = (action == MotionEvent.ACTION_HOVER_MOVE) ? now : downTime;
        MotionEvent ev = MotionEvent.obtain(down, now, action, 1, props, coords, 0, state,
                1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0);
        if (actionButton != 0) Sys.setActionButton(ev, actionButton);
        Sys.inject(ev, displayId);
        ev.recycle();
    }

    void key(int action, int code, int meta) {
        long now = Server.now();
        KeyEvent ev = new KeyEvent(now, now,
                action == 0 ? KeyEvent.ACTION_DOWN : KeyEvent.ACTION_UP, code, 0, meta,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD);
        Sys.inject(ev, displayId);
    }

    /**
     * Texte déjà mis en forme par le clavier du Mac (AZERTY, majuscules…).
     * Les lettres accentuées passent par une touche morte : « é » = accent aigu puis « e ».
     */
    void text(String s) {
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            String ch = new String(Character.toChars(cp));
            if (!typeChars(ch)) {
                String nfd = Normalizer.normalize(ch, Normalizer.Form.NFD);
                if (nfd.length() == 2 && typeChars(nfd.substring(1) + nfd.charAt(0))) continue;
                Server.log("caractère non saisissable : " + ch);
            }
        }
    }

    private boolean typeChars(String s) {
        KeyEvent[] evs = kcm.getEvents(s.toCharArray());
        if (evs == null) return false;
        for (KeyEvent e : evs) Sys.inject(e, displayId);
        return true;
    }
}
