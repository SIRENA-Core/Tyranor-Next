package com.core.mkxp;

import android.view.KeyEvent;

import com.core.input.CanonicalKeys;
import com.core.input.InputSink;

import java.util.HashMap;
import java.util.Map;

/**
 * InputSink for mkxp-z: canonical Android key codes are translated to SDL
 * scancodes and pushed into the engine's SDL event queue through NativeMkxp.
 *
 * Ownership of physical input:
 *  - SDLActivity/SDLSurface (org.libsdl.mkxp) delivers physical touch, mouse,
 *    keyboard and gamepad events directly to the SDL2 Android backend.
 *  - InputRemapController intercepts gamepad events in MkxpActivity before SDL
 *    sees them and routes them through this sink (virtual pad uses the same
 *    sink). Events consumed by the remapper therefore never reach SDL twice.
 *  - Physical touch/mouse coordinates are owned by SDLSurface; this sink only
 *    exposes coordinate helpers for virtual pointer actions and never injects
 *    duplicate physical events.
 */
public final class MkxpInputSink implements InputSink {
    /** Test seam; the default implementation forwards to NativeMkxp. */
    public interface Dispatcher {
        boolean sendKey(int scancode, boolean down);

        boolean sendMouseButton(int button, boolean down);

        boolean sendMouseMove(float x, float y);

        boolean sendTouch(int phase, float x, float y);
    }

    private static final class NativeDispatcher implements Dispatcher {
        @Override public boolean sendKey(int scancode, boolean down) {
            return NativeMkxp.nativeSendKey(scancode, down);
        }

        @Override public boolean sendMouseButton(int button, boolean down) {
            return NativeMkxp.nativeSendMouseButton(button, down);
        }

        @Override public boolean sendMouseMove(float x, float y) {
            return NativeMkxp.nativeSendMouseMove(x, y);
        }

        @Override public boolean sendTouch(int phase, float x, float y) {
            return NativeMkxp.nativeSendTouch(phase, x, y);
        }
    }

    private static final int SDL_SCANCODE_A = 4;
    private static final int SDL_SCANCODE_1 = 30;
    private static final int SDL_SCANCODE_2 = 31;
    private static final int SDL_SCANCODE_0 = 39;
    private static final int SDL_SCANCODE_RETURN = 40;
    private static final int SDL_SCANCODE_ESCAPE = 41;
    private static final int SDL_SCANCODE_BACKSPACE = 42;
    private static final int SDL_SCANCODE_TAB = 43;
    private static final int SDL_SCANCODE_SPACE = 44;
    private static final int SDL_SCANCODE_MINUS = 45;
    private static final int SDL_SCANCODE_EQUALS = 46;
    private static final int SDL_SCANCODE_LEFTBRACKET = 47;
    private static final int SDL_SCANCODE_RIGHTBRACKET = 48;
    private static final int SDL_SCANCODE_BACKSLASH = 49;
    private static final int SDL_SCANCODE_SEMICOLON = 51;
    private static final int SDL_SCANCODE_APOSTROPHE = 52;
    private static final int SDL_SCANCODE_GRAVE = 53;
    private static final int SDL_SCANCODE_COMMA = 54;
    private static final int SDL_SCANCODE_PERIOD = 55;
    private static final int SDL_SCANCODE_SLASH = 56;
    private static final int SDL_SCANCODE_CAPSLOCK = 57;
    private static final int SDL_SCANCODE_F1 = 58;
    private static final int SDL_SCANCODE_PRINTSCREEN = 70;
    private static final int SDL_SCANCODE_SCROLLLOCK = 71;
    private static final int SDL_SCANCODE_PAUSE = 72;
    private static final int SDL_SCANCODE_INSERT = 73;
    private static final int SDL_SCANCODE_HOME = 74;
    private static final int SDL_SCANCODE_PAGEUP = 75;
    private static final int SDL_SCANCODE_DELETE = 76;
    private static final int SDL_SCANCODE_END = 77;
    private static final int SDL_SCANCODE_PAGEDOWN = 78;
    private static final int SDL_SCANCODE_RIGHT = 79;
    private static final int SDL_SCANCODE_LEFT = 80;
    private static final int SDL_SCANCODE_DOWN = 81;
    private static final int SDL_SCANCODE_UP = 82;
    private static final int SDL_SCANCODE_NUMLOCKCLEAR = 83;
    private static final int SDL_SCANCODE_KP_DIVIDE = 84;
    private static final int SDL_SCANCODE_KP_MULTIPLY = 85;
    private static final int SDL_SCANCODE_KP_MINUS = 86;
    private static final int SDL_SCANCODE_KP_PLUS = 87;
    private static final int SDL_SCANCODE_KP_ENTER = 88;
    private static final int SDL_SCANCODE_KP_1 = 89;
    private static final int SDL_SCANCODE_KP_0 = 98;
    private static final int SDL_SCANCODE_KP_PERIOD = 99;
    private static final int SDL_SCANCODE_KP_COMMA = 133;
    // Keyboard scancodes for the virtual scroll wheel are intentionally unmapped:
    // NativeMkxp has no mouse-wheel JNI entry yet, so SCROLL_UP/SCROLL_DOWN are
    // consumed without injecting a key that would be misread as PageUp/PageDown.
    private static final int SDL_SCANCODE_APPLICATION = 101;
    private static final int SDL_SCANCODE_POWER = 102;
    private static final int SDL_SCANCODE_KP_EQUALS = 103;
    private static final int SDL_SCANCODE_MUTE = 127;
    private static final int SDL_SCANCODE_VOLUMEUP = 128;
    private static final int SDL_SCANCODE_VOLUMEDOWN = 129;
    private static final int SDL_SCANCODE_LCTRL = 224;
    private static final int SDL_SCANCODE_LSHIFT = 225;
    private static final int SDL_SCANCODE_LALT = 226;
    private static final int SDL_SCANCODE_LGUI = 227;
    private static final int SDL_SCANCODE_RCTRL = 228;
    private static final int SDL_SCANCODE_RSHIFT = 229;
    private static final int SDL_SCANCODE_RALT = 230;
    private static final int SDL_SCANCODE_RGUI = 231;

    private final Dispatcher dispatcher;
    private final Map<Integer, Integer> heldScancodes = new HashMap<>();
    private final Map<Integer, Integer> heldMouseButtons = new HashMap<>();
    private float pointerX;
    private float pointerY;
    private boolean pointerKnown;
    private int viewportWidth;
    private int viewportHeight;

    public MkxpInputSink() {
        this(new NativeDispatcher());
    }

    public MkxpInputSink(Dispatcher dispatcher) {
        if (dispatcher == null) throw new IllegalArgumentException("dispatcher must not be null");
        this.dispatcher = dispatcher;
    }

    @Override
    public synchronized void send(int key, boolean down) {
        if (key == CanonicalKeys.MOUSE_LEFT || key == CanonicalKeys.MOUSE_RIGHT
                || key == CanonicalKeys.MOUSE_MIDDLE) {
            int button = key == CanonicalKeys.MOUSE_LEFT ? 0
                    : key == CanonicalKeys.MOUSE_RIGHT ? 1 : 2;
            updateButton(button, down);
            return;
        }
        if (key == CanonicalKeys.SCROLL_UP || key == CanonicalKeys.SCROLL_DOWN) return;
        int scancode = scancodeOf(key);
        if (scancode < 0) return;
        if (down) {
            Integer count = heldScancodes.get(scancode);
            heldScancodes.put(scancode, count == null ? 1 : count + 1);
            if (count == null) dispatcher.sendKey(scancode, true);
        } else {
            Integer count = heldScancodes.get(scancode);
            if (count == null) return;
            if (count <= 1) {
                heldScancodes.remove(scancode);
                dispatcher.sendKey(scancode, false);
            } else {
                heldScancodes.put(scancode, count - 1);
            }
        }
    }

    private void updateButton(int button, boolean down) {
        if (down) {
            Integer count = heldMouseButtons.get(button);
            if (count == null && heldMouseButtons.isEmpty()) {
                ensurePointerKnown();
                dispatcher.sendMouseMove(pointerX, pointerY);
            }
            heldMouseButtons.put(button, count == null ? 1 : count + 1);
            if (count == null) {
                dispatcher.sendMouseButton(button, true);
            }
        } else {
            Integer count = heldMouseButtons.get(button);
            if (count == null) return;
            if (count <= 1) {
                heldMouseButtons.remove(button);
                dispatcher.sendMouseButton(button, false);
            } else {
                heldMouseButtons.put(button, count - 1);
            }
        }
    }

    /**
     * Records the current surface size so normalized touch coordinates can be
     * converted to the logical pixel pointer used by virtual mouse buttons.
     */
    public synchronized void setViewportSize(int width, int height) {
        if (width > 0) viewportWidth = width;
        if (height > 0) viewportHeight = height;
        if (!pointerKnown && viewportWidth > 0 && viewportHeight > 0) {
            pointerX = viewportWidth / 2f;
            pointerY = viewportHeight / 2f;
            pointerKnown = true;
        }
    }

    /** Records the logical pointer position used by subsequent virtual mouse buttons. */
    public synchronized void updatePointer(float x, float y) {
        pointerX = x;
        pointerY = y;
        pointerKnown = true;
    }

    private void ensurePointerKnown() {
        if (pointerKnown) return;
        if (viewportWidth > 0 && viewportHeight > 0) {
            pointerX = viewportWidth / 2f;
            pointerY = viewportHeight / 2f;
        } else {
            /* Never leave a virtual click at native's initial (0, 0). */
            pointerX = 1f;
            pointerY = 1f;
        }
        pointerKnown = true;
    }

    /** Injects a logical pointer move (virtual pointer only; physical events belong to SDL). */
    public synchronized boolean sendMouseMove(float x, float y) {
        updatePointer(x, y);
        return dispatcher.sendMouseMove(x, y);
    }

    /**
     * Injects a logical touch phase (0 down, 1 move, 2 up) with normalized
     * coordinates and updates the virtual mouse pointer to the same location.
     * Coordinates outside [0,1] are treated as already-pixel logical pointers.
     */
    public synchronized boolean sendTouch(int phase, float x, float y) {
        final boolean normalized = x >= 0f && x <= 1f && y >= 0f && y <= 1f;
        if (normalized && viewportWidth > 0 && viewportHeight > 0) {
            updatePointer(x * viewportWidth, y * viewportHeight);
        } else if (!normalized) {
            updatePointer(x, y);
        } else {
            /* No viewport yet: keep a non-zero pointer fallback instead of (0,0). */
            ensurePointerKnown();
        }
        return dispatcher.sendTouch(phase, x, y);
    }

    @Override
    public synchronized void releaseAll() {
        for (Integer scancode : heldScancodes.keySet()) {
            dispatcher.sendKey(scancode, false);
        }
        heldScancodes.clear();
        for (Integer button : heldMouseButtons.keySet()) {
            dispatcher.sendMouseButton(button, false);
        }
        heldMouseButtons.clear();
    }

    @Override
    public boolean performAction(int action) {
        return false;
    }

    public static int scancodeOf(int key) {
        if (key >= KeyEvent.KEYCODE_A && key <= KeyEvent.KEYCODE_Z) {
            return SDL_SCANCODE_A + (key - KeyEvent.KEYCODE_A);
        }
        if (key >= KeyEvent.KEYCODE_1 && key <= KeyEvent.KEYCODE_9) {
            return SDL_SCANCODE_1 + (key - KeyEvent.KEYCODE_1);
        }
        if (key == KeyEvent.KEYCODE_0) return SDL_SCANCODE_0;
        if (key >= KeyEvent.KEYCODE_F1 && key <= KeyEvent.KEYCODE_F12) {
            return SDL_SCANCODE_F1 + (key - KeyEvent.KEYCODE_F1);
        }
        if (key >= KeyEvent.KEYCODE_NUMPAD_1 && key <= KeyEvent.KEYCODE_NUMPAD_9) {
            return SDL_SCANCODE_KP_1 + (key - KeyEvent.KEYCODE_NUMPAD_1);
        }
        switch (key) {
            case KeyEvent.KEYCODE_DPAD_UP: return SDL_SCANCODE_UP;
            case KeyEvent.KEYCODE_DPAD_DOWN: return SDL_SCANCODE_DOWN;
            case KeyEvent.KEYCODE_DPAD_LEFT: return SDL_SCANCODE_LEFT;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return SDL_SCANCODE_RIGHT;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                return SDL_SCANCODE_RETURN;
            case KeyEvent.KEYCODE_NUMPAD_ENTER: return SDL_SCANCODE_KP_ENTER;
            case KeyEvent.KEYCODE_ESCAPE: return SDL_SCANCODE_ESCAPE;
            case KeyEvent.KEYCODE_SPACE: return SDL_SCANCODE_SPACE;
            case KeyEvent.KEYCODE_TAB: return SDL_SCANCODE_TAB;
            case KeyEvent.KEYCODE_DEL: return SDL_SCANCODE_BACKSPACE;
            case KeyEvent.KEYCODE_FORWARD_DEL: return SDL_SCANCODE_DELETE;
            case KeyEvent.KEYCODE_INSERT: return SDL_SCANCODE_INSERT;
            case KeyEvent.KEYCODE_MOVE_HOME: return SDL_SCANCODE_HOME;
            case KeyEvent.KEYCODE_MOVE_END: return SDL_SCANCODE_END;
            case KeyEvent.KEYCODE_PAGE_UP: return SDL_SCANCODE_PAGEUP;
            case KeyEvent.KEYCODE_PAGE_DOWN: return SDL_SCANCODE_PAGEDOWN;
            case KeyEvent.KEYCODE_MINUS: return SDL_SCANCODE_MINUS;
            case KeyEvent.KEYCODE_EQUALS: return SDL_SCANCODE_EQUALS;
            case KeyEvent.KEYCODE_LEFT_BRACKET: return SDL_SCANCODE_LEFTBRACKET;
            case KeyEvent.KEYCODE_RIGHT_BRACKET: return SDL_SCANCODE_RIGHTBRACKET;
            case KeyEvent.KEYCODE_BACKSLASH: return SDL_SCANCODE_BACKSLASH;
            case KeyEvent.KEYCODE_SEMICOLON: return SDL_SCANCODE_SEMICOLON;
            case KeyEvent.KEYCODE_APOSTROPHE: return SDL_SCANCODE_APOSTROPHE;
            case KeyEvent.KEYCODE_GRAVE: return SDL_SCANCODE_GRAVE;
            case KeyEvent.KEYCODE_COMMA: return SDL_SCANCODE_COMMA;
            case KeyEvent.KEYCODE_PERIOD: return SDL_SCANCODE_PERIOD;
            case KeyEvent.KEYCODE_SLASH: return SDL_SCANCODE_SLASH;
            // KEYCODE_AT is produced by a Shift+2 gesture; without a Shift modifier
            // the scancode would reach the game as plain '2', so leave it unmapped.
            case KeyEvent.KEYCODE_CAPS_LOCK: return SDL_SCANCODE_CAPSLOCK;
            case KeyEvent.KEYCODE_NUM_LOCK: return SDL_SCANCODE_NUMLOCKCLEAR;
            case KeyEvent.KEYCODE_SCROLL_LOCK: return SDL_SCANCODE_SCROLLLOCK;
            case KeyEvent.KEYCODE_SYSRQ: return SDL_SCANCODE_PRINTSCREEN;
            case KeyEvent.KEYCODE_BREAK: return SDL_SCANCODE_PAUSE;
            case KeyEvent.KEYCODE_NUMPAD_0: return SDL_SCANCODE_KP_0;
            case KeyEvent.KEYCODE_NUMPAD_DIVIDE: return SDL_SCANCODE_KP_DIVIDE;
            case KeyEvent.KEYCODE_NUMPAD_MULTIPLY: return SDL_SCANCODE_KP_MULTIPLY;
            case KeyEvent.KEYCODE_NUMPAD_SUBTRACT: return SDL_SCANCODE_KP_MINUS;
            case KeyEvent.KEYCODE_NUMPAD_ADD: return SDL_SCANCODE_KP_PLUS;
            case KeyEvent.KEYCODE_NUMPAD_DOT: return SDL_SCANCODE_KP_PERIOD;
            case KeyEvent.KEYCODE_NUMPAD_EQUALS: return SDL_SCANCODE_KP_EQUALS;
            case KeyEvent.KEYCODE_NUMPAD_COMMA: return SDL_SCANCODE_KP_COMMA;
            case KeyEvent.KEYCODE_MENU: return SDL_SCANCODE_APPLICATION;
            case KeyEvent.KEYCODE_POWER: return SDL_SCANCODE_POWER;
            case KeyEvent.KEYCODE_MUTE: return SDL_SCANCODE_MUTE;
            case KeyEvent.KEYCODE_VOLUME_UP: return SDL_SCANCODE_VOLUMEUP;
            case KeyEvent.KEYCODE_VOLUME_DOWN: return SDL_SCANCODE_VOLUMEDOWN;
            case KeyEvent.KEYCODE_SHIFT_LEFT: return SDL_SCANCODE_LSHIFT;
            case KeyEvent.KEYCODE_SHIFT_RIGHT: return SDL_SCANCODE_RSHIFT;
            case KeyEvent.KEYCODE_CTRL_LEFT: return SDL_SCANCODE_LCTRL;
            case KeyEvent.KEYCODE_CTRL_RIGHT: return SDL_SCANCODE_RCTRL;
            case KeyEvent.KEYCODE_ALT_LEFT: return SDL_SCANCODE_LALT;
            case KeyEvent.KEYCODE_ALT_RIGHT: return SDL_SCANCODE_RALT;
            case KeyEvent.KEYCODE_META_LEFT: return SDL_SCANCODE_LGUI;
            case KeyEvent.KEYCODE_META_RIGHT: return SDL_SCANCODE_RGUI;
            default: return -1;
        }
    }
}
