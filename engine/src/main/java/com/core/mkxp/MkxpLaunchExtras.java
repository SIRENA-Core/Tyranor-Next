package com.core.mkxp;

/** LaunchContract extras owned by the mkxp-z host. Proposed additions to LaunchContract. */
public final class MkxpLaunchExtras {
    private MkxpLaunchExtras() {}

    public static final String LAUNCH_MODE = "internal.mkxp";
    public static final String RGSS_MODE = "mkxpRgssMode";             // int 1/2/3
    public static final String OVERLAY_ROOT = "mkxpOverlayRoot";       // canonical absolute dir
    public static final String RUNTIME_ROOT = "mkxpRuntimeRoot";       // canonical absolute dir
    public static final String RTP_ROOTS = "mkxpRtpRoots";             // String[]
    public static final String FONT_ROOTS = "mkxpFontRoots";           // String[]
    public static final String PRELOAD_SCRIPTS = "mkxpPreloadScripts"; // String[]
    public static final String RUBY_LOADPATHS = "mkxpRubyLoadpaths";   // String[]
    public static final String MANAGED_CONFIG = "mkxpManagedConfig";   // whitelisted JSON object
    public static final String RUNTIME_PACK_ID = "mkxp";
    public static final String SDL_LIBRARY_NAME = "libSDL2_mkxp.so";
    public static final String LIBRARY_NAME = "libmkxp-z.so";
}
