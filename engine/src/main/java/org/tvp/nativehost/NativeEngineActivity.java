package org.tvp.nativehost;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.AssetManager;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.SystemClock;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputConnectionWrapper;
import android.view.inputmethod.InputMethodManager;
import android.widget.FrameLayout;
import androidx.appcompat.widget.AppCompatEditText;

import org.tvp.krkrwgpu3.RendererArgs;
import org.tvp.wgpu.EngineOutput;
import org.tvp.wgpu.OutputLayer;
import org.tvp.wgpu.SoftwareOutput;
import android.view.Surface;
import androidx.appcompat.app.AppCompatActivity;
import androidx.annotation.RequiresApi;
import com.core.engine.EngineSurfaceReadyProbe;
import com.core.engine.EngineSurfaceStartupController;
import com.core.engine.KrkrStartupDialogPolicy;
import java.util.ArrayList;

/** JNI owner for the Rust session. The manifest entry stays in the dedicated TYN process. */
@SuppressLint("ClickableViewAccessibility")
public abstract class NativeEngineActivity extends AppCompatActivity {
    private volatile long hostGen;
    private boolean hostDestroyed;
    private final NativeHostUi hostUi = new NativeHostUi(this, () -> hostGen, this::nativeOnUiResult);
    private FrameLayout root;
    private SurfaceView surfaceView;
    private AppCompatEditText inputEdit;
    private Object gpuOutput;
    private SoftwareOutput softwareOutput;
    private Surface outputSurface;
    private long outputGeneration;
    private long launchTime;
    private boolean skipStartupDialogs;
    private EngineSurfaceStartupController startup;

    private static native String nativeDefaultRenderer();
    private native long nativeHostAttach(AssetManager assets);
    private native boolean nativeHostStart(long gen, String[] argv);
    private native void nativeHostDestroy(long gen);
    private native void nativePointer(long gen, int phase, int deviceId, int pointerId,
                                      float x, float y, long timestampNs);
    private native void nativeKey(long gen, boolean down, int scancode);
    private native void nativeText(long gen, String text);
    private native void nativeBack(long gen);
    private native void nativeForeground(long gen, boolean foreground);
    private native void nativeSurface(long gen, int width, int height, boolean destroyed);
    private native void nativeOnUiResult(long gen, long request, int kind, int code, String text);

    protected final boolean startSession(ArrayList<String> gameargs) {
        launchTime = SystemClock.elapsedRealtime();
        skipStartupDialogs = getIntent().getBooleanExtra(KrkrStartupDialogPolicy.EXTRA_ENABLED, false);
        hostGen = nativeHostAttach(getAssets());
        if (hostGen <= 0) return false;


        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        surfaceView = new SurfaceView(this);
        surfaceView.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override
            public void surfaceCreated(SurfaceHolder holder) {
            }

            @Override
            public void surfaceChanged(SurfaceHolder holder, int format, int w, int h) {
                final long gen = hostGen;
                if (gen != 0 && !hostDestroyed)
                    nativeSurface(gen, w, h, false);
            }

            @Override
            public void surfaceDestroyed(SurfaceHolder holder) {
                final long gen = hostGen;
                if (gen != 0 && !hostDestroyed)
                    nativeSurface(gen, 0, 0, true);
            }
        });
        inputEdit = new InputEditText(this);
        inputEdit.setAlpha(0f);
        inputEdit.setBackgroundColor(Color.TRANSPARENT);
        inputEdit.setFocusable(true);
        inputEdit.setFocusableInTouchMode(true);
        inputEdit.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        inputEdit.setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI
                | EditorInfo.IME_FLAG_NO_FULLSCREEN);
        root.addView(inputEdit, new FrameLayout.LayoutParams(1, 1,
                Gravity.BOTTOM | Gravity.START));


        surfaceView.getHolder().setFormat(PixelFormat.RGBA_8888);
        surfaceView.setOnTouchListener((v, event) -> handleTouchEvent(event));
        root.addView(surfaceView, 0, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);
        inputEdit.requestFocus();
        if ("wgpu".equals(RendererArgs.select(gameargs, nativeDefaultRenderer()).effective)) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false;
            gpuOutput = Api29Outputs.bind(surfaceView, this);
        }
        startup = new EngineSurfaceStartupController(this);
        startup.attachTo(root, surfaceView.getHolder(), new EngineSurfaceReadyProbe.SurfaceProvider() {
            @Override public Surface currentSurface() { return outputSurface; }
            @Override public long currentGeneration() { return outputGeneration; }
        });
        String[] argv = new String[gameargs.size() + 1];
        argv[0] = "krkrwgpu3";
        for (int i = 0; i < gameargs.size(); i++) argv[i + 1] = gameargs.get(i);
        if (nativeHostStart(hostGen, argv)) return true;
        shutdownHost();
        return false;
    }

    @Override protected void onResume() {
        super.onResume();
        if (hostGen != 0 && !hostDestroyed) nativeForeground(hostGen, true);
        if (startup != null) startup.onResume();
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (startup != null) startup.onWindowFocusChanged(focused);
    }

    @Override protected void onPause() {
        if (startup != null) startup.onPause();
        if (isFinishing()) shutdownHost();
        else if (hostGen != 0 && !hostDestroyed) nativeForeground(hostGen, false);
        super.onPause();
    }

    @Override protected void onDestroy() {
        shutdownHost();
        super.onDestroy();
    }

    private void shutdownHost() {
        if (hostDestroyed) return;
        hostDestroyed = true;
        if (startup != null) startup.dispose();
        hideIme();
        hostUi.close();
        if (softwareOutput != null) softwareOutput.detach();
        detachGpu();
        if (hostGen != 0) nativeHostDestroy(hostGen);
        hostGen = 0;
    }

    private void detachGpu() {
        if (gpuOutput == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
            Api29Outputs.detach(surfaceView, gpuOutput);
        gpuOutput = null;
    }

    private void onOutputSurface(Surface surface) {
        outputSurface = surface;
        outputGeneration++;
    }

    /** Keeps API 29 SurfaceControl classes out of the Activity's main class resolution. */
    @RequiresApi(29)
    private static final class Api29Outputs {
        static Object bind(SurfaceView parent, NativeEngineActivity activity) {
            return new OutputLayer(parent, new EngineOutput(), activity::onOutputSurface);
        }

        static void detach(SurfaceView parent, Object output) {
            if (parent != null) parent.getHolder().removeCallback((OutputLayer) output);
            ((OutputLayer) output).detach();
        }
    }

    private void hideIme() {
        if (inputEdit == null)
            return;
        InputMethodManager imm = (InputMethodManager) getSystemService(
                Context.INPUT_METHOD_SERVICE);
        if (imm != null)
            imm.hideSoftInputFromWindow(inputEdit.getWindowToken(), 0);
    }

    private boolean handleTouchEvent(MotionEvent ev) {
        if (ev == null)
            return false;
        final long gen = hostGen;
        if (gen == 0 || hostDestroyed)
            return false;
        View sizeView = root;
        int width = sizeView != null ? sizeView.getWidth() : 0;
        int height = sizeView != null ? sizeView.getHeight() : 0;
        if ((width <= 0 || height <= 0) && getWindow() != null) {
            View decor = getWindow().getDecorView();
            if (decor != null) {
                width = decor.getWidth();
                height = decor.getHeight();
            }
        }
        if (width <= 0 || height <= 0)
            return true;
        final int action = ev.getActionMasked();
        final long timestampNs = ev.getEventTime() * 1000000L;
        final int deviceId = ev.getDeviceId();
        if (action == MotionEvent.ACTION_MOVE) {
            for (int i = 0; i < ev.getPointerCount(); ++i) {
                sendPointer(gen, 1, deviceId, ev.getPointerId(i),
                        ev.getX(i) / width, ev.getY(i) / height, timestampNs);
            }
            return true;
        }
        if (action == MotionEvent.ACTION_CANCEL) {
            for (int i = 0; i < ev.getPointerCount(); ++i) {
                sendPointer(gen, 3, deviceId, ev.getPointerId(i),
                        ev.getX(i) / width, ev.getY(i) / height, timestampNs);
            }
            return true;
        }
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN
                || action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) {
            final int index = ev.getActionIndex();
            final boolean down = action == MotionEvent.ACTION_DOWN
                    || action == MotionEvent.ACTION_POINTER_DOWN;
            sendPointer(gen, down ? 0 : 2, deviceId, ev.getPointerId(index),
                    ev.getX(index) / width, ev.getY(index) / height, timestampNs);
            return true;
        }
        return true;
    }

    private void sendPointer(long gen, int phase, int deviceId, int pointerId,
                             float xNorm, float yNorm, long timestampNs) {
        final float x = Math.max(0f, Math.min(1f, xNorm));
        final float y = Math.max(0f, Math.min(1f, yNorm));
        nativePointer(gen, phase, deviceId, pointerId, x, y, timestampNs);
    }

    /** Android KeyEvent keyCode to SDL scancode numbering used by the engine. */
    private static int mapKeyCode(int keyCode) {
        if (keyCode >= KeyEvent.KEYCODE_A && keyCode <= KeyEvent.KEYCODE_Z)
            return 4 + (keyCode - KeyEvent.KEYCODE_A);
        if (keyCode >= KeyEvent.KEYCODE_0 && keyCode <= KeyEvent.KEYCODE_9) {
            if (keyCode == KeyEvent.KEYCODE_0)
                return 39;
            return 30 + (keyCode - KeyEvent.KEYCODE_1);
        }
        if (keyCode >= KeyEvent.KEYCODE_F1 && keyCode <= KeyEvent.KEYCODE_F12)
            return 58 + (keyCode - KeyEvent.KEYCODE_F1);
        switch (keyCode) {
            case KeyEvent.KEYCODE_ENTER:
                return 40;
            case KeyEvent.KEYCODE_ESCAPE:
                return 41;
            case KeyEvent.KEYCODE_DEL:
                return 42;
            case KeyEvent.KEYCODE_TAB:
                return 43;
            case KeyEvent.KEYCODE_SPACE:
                return 44;
            case KeyEvent.KEYCODE_DPAD_UP:
                return 82;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                return 81;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                return 80;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                return 79;
            default:
                return -1;
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event != null) {
            final int keyCode = event.getKeyCode();
            final long gen = hostGen;
            if (keyCode == KeyEvent.KEYCODE_BACK) {
                // Android default back behavior finishes the Activity; onPause/onDestroy
                // then request the session stop and release the host generation.
                if (event.getAction() == KeyEvent.ACTION_UP && !isFinishing())
                    finish();
                return true;
            }
            if (gen != 0 && !hostDestroyed) {
                final int scancode = mapKeyCode(keyCode);
                if (scancode >= 0) {
                    if (event.getAction() == KeyEvent.ACTION_DOWN)
                        nativeKey(gen, true, scancode);
                    else if (event.getAction() == KeyEvent.ACTION_UP)
                        nativeKey(gen, false, scancode);
                    return true;
                }
            }
        }
        return super.dispatchKeyEvent(event);
    }

    // ------------------------------------------------------------------
    // IME
    // ------------------------------------------------------------------

    private final class InputEditText extends AppCompatEditText {
        InputEditText(Context context) {
            super(context);
        }

        @Override
        public InputConnection onCreateInputConnection(EditorInfo outAttrs) {
            InputConnection base = super.onCreateInputConnection(outAttrs);
            if (base == null)
                base = new BaseInputConnection(this, true);
            return new HostInputConnection(base);
        }
    }

    private final class HostInputConnection extends InputConnectionWrapper {
        HostInputConnection(InputConnection target) {
            super(target, true);
        }

        @Override
        public boolean commitText(CharSequence text, int newCursorPosition) {
            if (text != null && text.length() > 0) {
                final long gen = hostGen;
                if (gen != 0 && !hostDestroyed)
                    nativeText(gen, text.toString());
            }
            return super.commitText(text, newCursorPosition);
        }

        @Override
        public boolean setComposingText(CharSequence text, int newCursorPosition) {
            return super.setComposingText(text, newCursorPosition);
        }

        @Override
        public boolean deleteSurroundingText(int beforeLength, int afterLength) {
            final long gen = hostGen;
            if (gen != 0 && !hostDestroyed) {
                final int count = Math.max(0, beforeLength) + Math.max(0, afterLength);
                for (int i = 0; i < count; ++i) {
                    nativeKey(gen, true, 42);
                    nativeKey(gen, false, 42);
                }
            }
            return super.deleteSurroundingText(beforeLength, afterLength);
        }

        @Override
        public boolean sendKeyEvent(KeyEvent event) {
            if (event != null) {
                final long gen = hostGen;
                if (gen != 0 && !hostDestroyed) {
                    final int keyCode = event.getKeyCode();
                    if (keyCode == KeyEvent.KEYCODE_BACK) {
                        if (event.getAction() == KeyEvent.ACTION_UP && !isFinishing())
                            finish();
                        return true;
                    }
                    final int scancode = mapKeyCode(keyCode);
                    if (scancode >= 0) {
                        if (event.getAction() == KeyEvent.ACTION_DOWN)
                            nativeKey(gen, true, scancode);
                        else if (event.getAction() == KeyEvent.ACTION_UP)
                            nativeKey(gen, false, scancode);
                        return true;
                    }
                }
            }
            return super.sendKeyEvent(event);
        }
    }

    public void hostShowInputBox(long gen, long id, String title, String prompt, String text,
                                 String[] buttons) {
        hostUi.hostShowInputBox(gen, id, title, prompt, text, buttons);
    }

    public void hostShowMessageBox(long gen, long id, String title, String text, String[] buttons) {
        if (gen == hostGen && KrkrStartupDialogPolicy.shouldAutoConfirm(skipStartupDialogs,
                launchTime, SystemClock.elapsedRealtime(), title, text, buttons)) {
            runOnUiThread(() -> {
                if (!hostDestroyed && gen == hostGen) nativeOnUiResult(gen, id, 1, 0, "");
            });
            return;
        }
        hostUi.hostShowMessageBox(gen, id, title, text, buttons);
    }

    public void hostShowMenu(long gen, long id, int x, int y, String[] captions, int[] types,
                             boolean[] checked) {
        hostUi.hostShowMenu(gen, id, x, y, captions, types, checked);
    }

    public void hostShowFileDialog(long gen, long id, int mode, String title, String initial) {
        hostUi.hostShowFileDialog(gen, id, mode, title, initial);
    }

    public void hostDismissRequest(long gen, long id) {
        hostUi.hostDismissRequest(gen, id);
    }

    public void hostCancelAll(long gen) {
        hostUi.hostCancelAll(gen);
    }

    public void hostShowIme(final long gen, final boolean show) {
        runOnUiThread(() -> {
            if (hostDestroyed || gen != hostGen || inputEdit == null)
                return;
            InputMethodManager imm = (InputMethodManager) getSystemService(
                    Context.INPUT_METHOD_SERVICE);
            if (show) {
                inputEdit.setFocusable(true);
                inputEdit.setFocusableInTouchMode(true);
                inputEdit.requestFocus();
                if (imm != null)
                    imm.showSoftInput(inputEdit, InputMethodManager.SHOW_IMPLICIT);
            } else if (imm != null) {
                imm.hideSoftInputFromWindow(inputEdit.getWindowToken(), 0);
            }
        });
    }


    public void hostRequestSoftwareOutput(long gen) {
        runOnUiThread(() -> {
            if (hostDestroyed || gen == 0 || gen != hostGen || isFinishing() || isDestroyed()) return;
            detachGpu();
            if (softwareOutput == null) softwareOutput = SoftwareOutput.bind(surfaceView);
        });
    }
}
