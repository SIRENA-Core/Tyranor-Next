package com.core.mkxp;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Host-side launch specification extracted from LaunchContract extras.
 *
 * The App prepares canonical local paths, managed RTP/font/runtime roots and
 * the whitelisted managed configuration. This class only validates them; the
 * native contract validates again before creating a session.
 */
public final class MkxpLaunchSpec {
    public interface PathProbe {
        String canonical(String raw) throws IOException;

        boolean isDirectory(String canonical);

        boolean isFile(String canonical);

        boolean canRead(String canonical);

        boolean canWrite(String canonical);
    }

    public static final PathProbe FILE_PROBE = new PathProbe() {
        @Override public String canonical(String raw) throws IOException {
            return new File(raw).getCanonicalPath();
        }

        @Override public boolean isDirectory(String canonical) {
            return new File(canonical).isDirectory();
        }

        @Override public boolean isFile(String canonical) {
            return new File(canonical).isFile();
        }

        @Override public boolean canRead(String canonical) {
            return new File(canonical).canRead();
        }

        @Override public boolean canWrite(String canonical) {
            return new File(canonical).canWrite();
        }
    };

    private static final int MAX_PATH_LENGTH = 4096;
    private static final int MAX_ROOTS = 16;
    private static final int MAX_TITLE_LENGTH = 512;
    private static final int MAX_CONFIG_LENGTH = 64 * 1024;

    public String sessionId = "";
    public String gameRoot = "";
    public String overlayRoot = "";
    public String runtimeRoot = "";
    public List<String> rtpRoots = new ArrayList<>();
    public List<String> fontRoots = new ArrayList<>();
    public List<String> preloadScripts = new ArrayList<>();
    public List<String> rubyLoadpaths = new ArrayList<>();
    public int rgssMode;
    public String managedConfigJson = "{}";
    public String windowTitle = "";
    public int width;
    public int height;

    public int validate() {
        return validate(FILE_PROBE);
    }

    /** Validates and canonicalizes paths in place; returns a MkxpErrorCode value. */
    public int validate(PathProbe probe) {
        if (probe == null) return MkxpErrorCode.INVALID_ARGUMENT;
        if (!validSessionId(sessionId)) return MkxpErrorCode.INVALID_SESSION;
        if (rgssMode < 1 || rgssMode > 3) return MkxpErrorCode.UNSUPPORTED_RGSS_MODE;
        if (!validTitle(windowTitle)) return MkxpErrorCode.INVALID_WINDOW;
        if (width < 0 || width > 8192 || height < 0 || height > 8192) {
            return MkxpErrorCode.INVALID_WINDOW;
        }
        if (managedConfigJson == null || MkxpUtf8.byteLength(managedConfigJson) < 0
                || MkxpUtf8.byteLength(managedConfigJson) > MAX_CONFIG_LENGTH) {
            return MkxpErrorCode.INVALID_CONFIG;
        }

        String game = canonicalPath(probe, gameRoot);
        if (game == null || game.equals("/") || !probe.isDirectory(game) || !probe.canRead(game)) {
            return MkxpErrorCode.INVALID_GAME_ROOT;
        }
        String overlay = canonicalPath(probe, overlayRoot);
        if (overlay == null || overlay.equals("/") || !probe.isDirectory(overlay)
                || !probe.canWrite(overlay) || within(overlay, game) || within(game, overlay)) {
            return MkxpErrorCode.INVALID_OVERLAY_ROOT;
        }
        String runtime = canonicalPath(probe, runtimeRoot);
        if (runtime == null || runtime.equals("/") || !probe.isDirectory(runtime)
                || !probe.canRead(runtime) || within(runtime, game) || within(game, runtime)
                || within(runtime, overlay) || within(overlay, runtime)) {
            return MkxpErrorCode.INVALID_RUNTIME_ROOT;
        }
        List<String> rtp = canonicalRootList(probe, rtpRoots, game, overlay, false);
        if (rtp == null) return MkxpErrorCode.INVALID_RTP_ROOT;
        List<String> fonts = canonicalRootList(probe, fontRoots, game, overlay, false);
        if (fonts == null) return MkxpErrorCode.INVALID_FONT_ROOT;
        List<String> preloads = new ArrayList<>();
        if (preloadScripts != null) {
            if (preloadScripts.size() > MAX_ROOTS) return MkxpErrorCode.INVALID_PRELOAD_SCRIPT;
            for (String raw : preloadScripts) {
                String path = canonicalPath(probe, raw);
                if (path == null || !within(path, runtime) || !probe.isFile(path)
                        || !probe.canRead(path)) {
                    return MkxpErrorCode.INVALID_PRELOAD_SCRIPT;
                }
                preloads.add(path);
            }
        }
        List<String> loadpaths = new ArrayList<>();
        if (rubyLoadpaths != null) {
            if (rubyLoadpaths.size() > MAX_ROOTS) return MkxpErrorCode.INVALID_RUBY_LOADPATH;
            for (String raw : rubyLoadpaths) {
                String path = canonicalPath(probe, raw);
                if (path == null || !within(path, runtime) || !probe.isDirectory(path)
                        || !probe.canRead(path)) {
                    return MkxpErrorCode.INVALID_RUBY_LOADPATH;
                }
                loadpaths.add(path);
            }
        }

        gameRoot = game;
        overlayRoot = overlay;
        runtimeRoot = runtime;
        rtpRoots = rtp;
        fontRoots = fonts;
        preloadScripts = preloads;
        rubyLoadpaths = loadpaths;
        return MkxpErrorCode.OK;
    }

    public String[] rtpRootArray() { return rtpRoots.toArray(new String[0]); }
    public String[] fontRootArray() { return fontRoots.toArray(new String[0]); }
    public String[] preloadScriptArray() { return preloadScripts.toArray(new String[0]); }
    public String[] rubyLoadpathArray() { return rubyLoadpaths.toArray(new String[0]); }

    private static List<String> canonicalRootList(PathProbe probe, List<String> rawRoots,
                                                  String game, String overlay, boolean writable) {
        List<String> result = new ArrayList<>();
        if (rawRoots == null) return result;
        if (rawRoots.size() > MAX_ROOTS) return null;
        Set<String> seen = new HashSet<>();
        for (String raw : rawRoots) {
            String path = canonicalPath(probe, raw);
            if (path == null || path.equals("/") || !probe.isDirectory(path)
                    || !probe.canRead(path) || (writable && !probe.canWrite(path))
                    || within(path, game) || within(path, overlay) || !seen.add(path)) {
                return null;
            }
            result.add(path);
        }
        return result;
    }

    private static String canonicalPath(PathProbe probe, String raw) {
        if (raw == null || raw.isEmpty()) return null;
        final int rawBytes = MkxpUtf8.byteLength(raw);
        if (rawBytes < 0 || rawBytes > MAX_PATH_LENGTH) return null;
        if (raw.indexOf('\0') >= 0 || !raw.startsWith("/")) return null;
        final String canonical;
        try {
            canonical = probe.canonical(raw);
        } catch (IOException | RuntimeException failure) {
            return null;
        }
        if (canonical == null || !isNormalizedAbsolute(canonical)) return null;
        return canonical;
    }

    static boolean isNormalizedAbsolute(String path) {
        if (path == null || path.isEmpty()) return false;
        final int bytes = MkxpUtf8.byteLength(path);
        if (bytes < 0 || bytes > MAX_PATH_LENGTH) return false;
        if (path.charAt(0) != '/') return false;
        if (path.indexOf('\0') >= 0) return false;
        if (path.length() > 1 && path.endsWith("/")) return false;
        if (path.contains("//")) return false;
        String[] segments = path.split("/", -1);
        for (int i = 1; i < segments.length; i++) {
            if (segments[i].isEmpty() || segments[i].equals(".") || segments[i].equals("..")) {
                return false;
            }
        }
        return true;
    }

    static boolean within(String path, String root) {
        if (path == null || root == null || path.isEmpty() || root.isEmpty()) return false;
        if (path.equals(root)) return true;
        if (root.equals("/")) return path.length() > 1 && path.charAt(0) == '/';
        return path.length() > root.length() && path.startsWith(root)
                && path.charAt(root.length()) == '/';
    }

    private static boolean validSessionId(String value) {
        if (value == null || value.isEmpty() || value.length() > 128) return false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '-' || c == '_' || c == '.';
            if (!ok) return false;
        }
        return true;
    }

    private static boolean validTitle(String value) {
        if (value == null) return false;
        final int bytes = MkxpUtf8.byteLength(value);
        if (bytes < 0 || bytes > MAX_TITLE_LENGTH) return false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\0' || c == '\r' || c == '\n' || (c < 0x20 && c != '\t')) return false;
        }
        return true;
    }
}
