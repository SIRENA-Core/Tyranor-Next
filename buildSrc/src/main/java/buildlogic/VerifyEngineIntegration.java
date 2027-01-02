package buildlogic;

import groovy.json.JsonSlurper;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.MapProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;

/**
 * Verifies that the built-in engine hosts declared in {@code gradle/engine-integration.json} match
 * the merged variant manifest, the Gradle runtime pack map and {@code NativeRuntimePack.kt}.
 *
 * <p>All task inputs are managed properties so the task stays configuration-cache compatible; the
 * actual checks live in {@link EngineIntegrationVerifier} and are exercised by isolated fixture
 * regressions.
 */
@DisableCachingByDefault(because = "Verifies local manifest and runtime pack declarations on every build")
public abstract class VerifyEngineIntegration extends DefaultTask {

    /** Merged variant manifest produced by AGP for the current build variant. */
    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getManifestFile();

    /** Android variant name, e.g. {@code debug} or {@code release}. */
    @Input
    public abstract Property<String> getVariantName();

    /** Runtime pack declarations from {@code app/build.gradle.kts bundledEngineRuntimePacks}. */
    @Input
    public abstract MapProperty<String, List<String>> getBundledPacks();

    /** Kotlin source file providing the PACK_* constants and PACK_LIBRARIES map. */
    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getNativeRuntimePackSource();

    /** Machine-readable integration catalog at {@code gradle/engine-integration.json}. */
    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getCatalogFile();

    @TaskAction
    public void verify() {
        EngineIntegrationVerifier.verify(
                getManifestFile().get().getAsFile(),
                getVariantName().get(),
                getBundledPacks().get(),
                getNativeRuntimePackSource().get().getAsFile(),
                getCatalogFile().get().getAsFile());
    }

    /** Pure verifier shared with the buildSrc regression harness. */
    public static final class EngineIntegrationVerifier {
        static final String CATALOG_SOURCE = "gradle/engine-integration.json";
        static final String GRADLE_SOURCE = "app/build.gradle.kts bundledEngineRuntimePacks";
        static final String NATIVE_SOURCE = "NativeRuntimePack.kt";
        static final String MANIFEST_SOURCE = "merged manifest";

        private static final String ANDROID_NAMESPACE = "http://schemas.android.com/apk/res/android";
        private static final List<String> ENGINE_TYPES = List.of(
                "KIRIKIRI",
                "ONS",
                "ARTEMIS",
                "TYRANO",
                "VN",
                "WEB_OTHER",
                "RPG_MV",
                "RPG_MZ",
                "SIGLUS",
                "REALLIVE",
                "AVG32",
                "UK2",
                "FVP",
                "SOFTPAL",
                "ETHORNELL",
                "CMVS",
                "XSYS35",
                "XSYS4",
                "SYSTEMNNN",
                "CATSYSTEM2",
                "MKXP_Z");
        private static final Set<String> ENGINE_SET = Set.copyOf(ENGINE_TYPES);
        // Wire values used by the Web TYPE and Framebuffer GAMES_ENGINE contracts.
        private static final Map<String, String> SHARED_DISCRIMINATORS = Map.of(
                "TYRANO", "Tyrano",
                "VN", "VN",
                "WEB_OTHER", "WebOther",
                "RPG_MV", "RPG",
                "RPG_MZ", "RMMZ",
                "REALLIVE", "reallive",
                "AVG32", "avg32",
                "UK2", "uk2");
        private static final Set<String> ROUTE_FIELDS = Set.of(
                "engine", "version", "activity", "process", "role", "packs", "discriminator");
        private static final Set<String> AUXILIARY_FIELDS = Set.of(
                "activity", "process", "role", "playtimeEngine");
        private static final Set<String> AUXILIARY_ROLES = Set.of("AUDIT", "MANUAL", "VIDEO");
        private static final Pattern PACK_ID = Pattern.compile("[a-z][a-z0-9_]*");
        private static final Pattern KOTLIN_CONSTANT = Pattern.compile(
                "\\bconst\\s+val\\s+(PACK_[A-Z0-9_]+)\\s*=\\s*\"([^\"]+)\"");
        private static final Pattern KOTLIN_PACK_MAP = Pattern.compile(
                "\\bval\\s+PACK_LIBRARIES\\b[^=]*=\\s*(?:linked)?mapOf\\s*\\(");
        private static final Pattern KOTLIN_MAP_ENTRY = Pattern.compile(
                "^(PACK_[A-Z0-9_]+|\"([^\"]+)\")\\s+to\\s+listOf\\s*\\(([^)]*)\\)$");
        private static final Pattern QUOTED = Pattern.compile("^\"([^\"]*)\"$");

        private EngineIntegrationVerifier() {}

        public static void verify(
                File manifestFile,
                String variantName,
                Map<String, List<String>> bundledPacks,
                File nativeRuntimePackSource,
                File catalogFile) {
            String variant = variantName == null || variantName.isBlank() ? "(unknown)" : variantName;
            if (variantName == null || variantName.isBlank()) {
                throw fail(variant, "variant name is required to verify built-in engine integration.");
            }
            Catalog catalog = readCatalog(catalogFile, variant);
            NativePackSource nativeSource = readNativeRuntimePack(nativeRuntimePackSource, catalog, variant);
            verifyPacks(catalog, bundledPacks, nativeSource, variant);
            verifyManifest(catalog, manifestFile, variant);
        }

        private static final class Route {
            final String engine;
            final String version;
            final String activity;
            final String process;
            final String role;
            final List<String> packs;
            final String discriminator;

            Route(
                    String engine,
                    String version,
                    String activity,
                    String process,
                    String role,
                    List<String> packs,
                    String discriminator) {
                this.engine = engine;
                this.version = version;
                this.activity = activity;
                this.process = process;
                this.role = role;
                this.packs = packs;
                this.discriminator = discriminator;
            }
        }

        private static final class Auxiliary {
            final String activity;
            final String process;
            final String role;
            final String playtimeEngine;

            Auxiliary(String activity, String process, String role, String playtimeEngine) {
                this.activity = activity;
                this.process = process;
                this.role = role;
                this.playtimeEngine = playtimeEngine;
            }
        }

        private static final class Catalog {
            final List<Route> routes = new ArrayList<>();
            final List<Auxiliary> auxiliaries = new ArrayList<>();
            final Map<String, List<String>> packs = new LinkedHashMap<>();
            final Map<String, Set<String>> enginesByPack = new LinkedHashMap<>();
        }

        private static final class NativePackSource {
            final Map<String, String> constants = new LinkedHashMap<>();
            final Map<String, List<String>> libraries = new LinkedHashMap<>();
        }

        private static final class JsonFrame {
            final boolean object;
            boolean expectKey;
            final Set<String> keys = new LinkedHashSet<>();

            JsonFrame(boolean object) {
                this.object = object;
                this.expectKey = object;
            }
        }

        /** Rejects duplicate keys before JsonSlurper can silently keep only the last value. */
        private static void rejectDuplicateJsonKeys(String json, String variantName) {
            Deque<JsonFrame> stack = new ArrayDeque<>();
            int index = 0;
            int length = json.length();
            while (index < length) {
                char ch = json.charAt(index);
                if (Character.isWhitespace(ch)) {
                    index++;
                    continue;
                }
                if (ch == '{' || ch == '[') {
                    stack.push(new JsonFrame(ch == '{'));
                    index++;
                    continue;
                }
                if (ch == '}' || ch == ']') {
                    if (!stack.isEmpty()) {
                        stack.pop();
                    }
                    index++;
                    continue;
                }
                if (ch == '"') {
                    StringBuilder token = new StringBuilder();
                    index++;
                    while (index < length) {
                        char current = json.charAt(index++);
                        if (current == '\\') {
                            if (index < length) {
                                token.append(json.charAt(index++));
                            }
                        } else if (current == '"') {
                            break;
                        } else {
                            token.append(current);
                        }
                    }
                    JsonFrame top = stack.peek();
                    if (top != null && top.object && top.expectKey) {
                        String key = token.toString();
                        if (!top.keys.add(key)) {
                            throw fail(variantName, CATALOG_SOURCE + " contains duplicate JSON key '" + key + "'.");
                        }
                        top.expectKey = false;
                    }
                    continue;
                }
                if (ch == ':') {
                    JsonFrame top = stack.peek();
                    if (top != null && top.object) {
                        top.expectKey = false;
                    }
                    index++;
                    continue;
                }
                if (ch == ',') {
                    JsonFrame top = stack.peek();
                    if (top != null && top.object) {
                        top.expectKey = true;
                    }
                    index++;
                    continue;
                }
                index++;
            }
        }

        private static Catalog readCatalog(File file, String variantName) {
            String json;
            try {
                json = Files.readString(file.toPath(), StandardCharsets.UTF_8);
            } catch (IOException error) {
                throw fail(variantName, CATALOG_SOURCE + " could not be read as UTF-8 JSON.");
            }
            rejectDuplicateJsonKeys(json, variantName);
            Object parsed;
            try {
                parsed = new JsonSlurper().parseText(json);
            } catch (RuntimeException error) {
                throw fail(variantName, CATALOG_SOURCE + " could not be parsed as JSON (invalid JSON or unreadable file).");
            }
            if (!(parsed instanceof Map<?, ?> root)) {
                throw fail(variantName, CATALOG_SOURCE + " root must be a JSON object with routes, auxiliary and packs.");
            }
            for (Object key : root.keySet()) {
                if (!(key instanceof String field)) {
                    throw fail(variantName, CATALOG_SOURCE + " top-level keys must be strings.");
                }
                if (!Set.of("routes", "auxiliary", "packs").contains(field)) {
                    throw fail(variantName, CATALOG_SOURCE + " has unknown top-level field '" + field + "'.");
                }
            }
            for (String required : List.of("routes", "auxiliary", "packs")) {
                if (!root.containsKey(required)) {
                    throw fail(variantName, CATALOG_SOURCE + " is missing top-level field '" + required + "'.");
                }
            }

            Catalog catalog = new Catalog();
            if (!(root.get("packs") instanceof Map<?, ?> rawPacks) || rawPacks.isEmpty()) {
                throw fail(variantName, CATALOG_SOURCE + " packs must be a non-empty object mapping pack ids to library lists.");
            }
            for (Map.Entry<?, ?> entry : rawPacks.entrySet()) {
                if (!(entry.getKey() instanceof String packId) || packId.isBlank()) {
                    throw fail(variantName, CATALOG_SOURCE + " packs contains a blank or non-string pack id.");
                }
                if (!PACK_ID.matcher(packId).matches()) {
                    throw fail(variantName, CATALOG_SOURCE + " packs declares invalid runtime pack id '" + packId
                            + "' (source: " + CATALOG_SOURCE + " packs).");
                }
                if (!(entry.getValue() instanceof List<?> rawLibraries)) {
                    throw fail(variantName, CATALOG_SOURCE + " packs entry '" + packId
                            + "' must be an array of library file names.");
                }
                List<String> libraries = new ArrayList<>();
                for (Object item : rawLibraries) {
                    if (!(item instanceof String library)) {
                        throw fail(variantName, CATALOG_SOURCE + " packs entry '" + packId
                                + "' contains a non-string library name.");
                    }
                    libraries.add(library);
                }
                if (catalog.packs.put(packId, libraries) != null) {
                    throw fail(variantName, CATALOG_SOURCE + " packs declares duplicate runtime pack '" + packId + "'.");
                }
            }

            Object rawRoutes = root.get("routes");
            if (!(rawRoutes instanceof List<?> routeList) || routeList.isEmpty()) {
                throw fail(variantName, CATALOG_SOURCE + " routes must be a non-empty array.");
            }
            Set<String> seenRouteKeys = new LinkedHashSet<>();
            Map<String, String> ownership = new LinkedHashMap<>();
            Map<String, String> activityProcesses = new LinkedHashMap<>();
            Map<String, String> activityEngines = new LinkedHashMap<>();
            Set<String> sharedActivities = new LinkedHashSet<>();
            int routeIndex = 0;
            for (Object item : routeList) {
                String location = CATALOG_SOURCE + " routes[" + routeIndex + "]";
                if (!(item instanceof Map<?, ?> map)) {
                    throw fail(variantName, location + " must be a JSON object.");
                }
                String engine = requireNonBlankString(map, "engine", location, variantName);
                if (!ENGINE_SET.contains(engine)) {
                    throw fail(variantName, location + " engine=" + engine
                            + " is not a built-in engine type; expected one of " + ENGINE_TYPES
                            + " (source: " + CATALOG_SOURCE + ").");
                }
                if (!map.containsKey("version")) {
                    throw fail(variantName, location + " engine=" + engine
                            + ": missing required field 'version' (use null when the engine has no version).");
                }
                Object rawVersion = map.get("version");
                String version = null;
                if (rawVersion != null) {
                    if (!(rawVersion instanceof String text) || text.isBlank()) {
                        throw fail(variantName, location + " engine=" + engine
                                + ": field 'version' must be null or a non-empty string.");
                    }
                    version = text;
                }
                String activity = requireNonBlankString(map, "activity", location + " engine=" + engine, variantName);
                String process = requireNonBlankString(map, "process", location + " engine=" + engine, variantName);
                String role = requireNonBlankString(map, "role", location + " engine=" + engine, variantName);
                if (!"GAME".equals(role)) {
                    throw fail(variantName, location + " engine=" + engine + " activity=" + activity
                            + ": role must be \"GAME\", found \"" + role + "\".");
                }
                String versionLabel = version == null ? "(null)" : version;
                String routeContext = CATALOG_SOURCE + " route engine=" + engine + " version=" + versionLabel
                        + " activity=" + activity;
                if (!map.containsKey("packs")) {
                    throw fail(variantName, routeContext
                            + ": missing required field 'packs' (undeclared; use [] to declare no runtime pack dependency).");
                }
                if (!(map.get("packs") instanceof List<?> rawRoutePacks)) {
                    throw fail(variantName, routeContext
                            + ": field 'packs' must be an array of runtime pack ids (use [] for explicit no dependency).");
                }
                List<String> routePacks = new ArrayList<>();
                for (Object rawPack : rawRoutePacks) {
                    if (!(rawPack instanceof String packId) || packId.isBlank()) {
                        throw fail(variantName, routeContext + ": 'packs' must contain non-empty string pack ids.");
                    }
                    if (!PACK_ID.matcher(packId).matches()) {
                        throw fail(variantName, routeContext + ": invalid runtime pack id '" + packId + "'.");
                    }
                    if (!catalog.packs.containsKey(packId)) {
                        throw fail(variantName, routeContext + " references undeclared runtime pack '" + packId
                                + "'; pack '" + packId + "' must be declared in " + CATALOG_SOURCE + " packs, "
                                + GRADLE_SOURCE + " and " + NATIVE_SOURCE + ".");
                    }
                    if (routePacks.contains(packId)) {
                        throw fail(variantName, routeContext + " lists duplicate runtime pack '" + packId + "'.");
                    }
                    routePacks.add(packId);
                }
                String discriminator = null;
                if (map.containsKey("discriminator")) {
                    Object rawDiscriminator = map.get("discriminator");
                    if (rawDiscriminator != null) {
                        if (!(rawDiscriminator instanceof String text) || text.isBlank()) {
                            throw fail(variantName, routeContext
                                    + ": field 'discriminator' must be null or a non-empty string.");
                        }
                        discriminator = text;
                    }
                }
                for (Object key : map.keySet()) {
                    if (!(key instanceof String field) || !ROUTE_FIELDS.contains(field)) {
                        throw fail(variantName, routeContext + ": unknown field '" + key + "'.");
                    }
                }
                String routeKey = engine + "\u0000" + (version == null ? "\u0001" : version);
                if (!seenRouteKeys.add(routeKey)) {
                    throw fail(variantName, CATALOG_SOURCE + " declares duplicate route engine=" + engine
                            + " version=" + versionLabel + " (activity=" + activity + ").");
                }
                String ownershipKey = activity + "\u0000" + (discriminator == null ? "\u0001" : discriminator);
                String previousEngine = ownership.putIfAbsent(ownershipKey, engine);
                if (previousEngine != null && !previousEngine.equals(engine)) {
                    throw fail(variantName, CATALOG_SOURCE + " declares conflicting host ownership for activity="
                            + activity
                            + (discriminator == null ? "" : " discriminator=" + discriminator)
                            + ": engine=" + previousEngine + " and engine=" + engine + ".");
                }
                String knownProcess = activityProcesses.putIfAbsent(activity, process);
                String knownEngine = activityEngines.putIfAbsent(activity, engine);
                if (knownEngine != null && !knownEngine.equals(engine)) {
                    sharedActivities.add(activity);
                }
                if (knownProcess != null && !knownProcess.equals(process)) {
                    throw fail(variantName, CATALOG_SOURCE + " activity=" + activity
                            + " declares conflicting processes \"" + knownProcess + "\" (engine=" + knownEngine
                            + ") and \"" + process + "\" (engine=" + engine + ").");
                }
                Route route = new Route(
                        engine, version, activity, process, role, List.copyOf(routePacks), discriminator);
                catalog.routes.add(route);
                for (String packId : routePacks) {
                    catalog.enginesByPack.computeIfAbsent(packId, ignored -> new LinkedHashSet<>()).add(engine);
                }
                routeIndex++;
            }

            Set<String> covered = new LinkedHashSet<>();
            for (Route route : catalog.routes) {
                // Check all versions, including the first owner encountered before a host was shared.
                String expected = SHARED_DISCRIMINATORS.get(route.engine);
                if (route.discriminator == null && sharedActivities.contains(route.activity)) {
                    throw fail(variantName, CATALOG_SOURCE + " route engine=" + route.engine
                            + " version=" + route.version + " activity=" + route.activity
                            + ": shared host requires a discriminator.");
                }
                if (expected != null && !expected.equals(route.discriminator)) {
                    throw fail(variantName, CATALOG_SOURCE + " route engine=" + route.engine
                            + " version=" + route.version + " activity=" + route.activity
                            + ": expected discriminator '" + expected + "'.");
                }
                covered.add(route.engine);
            }
            List<String> missingEngines = new ArrayList<>();
            for (String engine : ENGINE_TYPES) {
                if (!covered.contains(engine)) {
                    missingEngines.add("engine=" + engine);
                }
            }
            if (!missingEngines.isEmpty()) {
                throw fail(variantName, CATALOG_SOURCE
                        + " routes do not cover all built-in engine types: missing "
                        + String.join(", ", missingEngines) + ".");
            }

            Object rawAuxiliary = root.get("auxiliary");
            if (!(rawAuxiliary instanceof List<?> auxiliaryList)) {
                throw fail(variantName, CATALOG_SOURCE + " auxiliary must be an array.");
            }
            Set<String> auxiliaryActivities = new LinkedHashSet<>();
            Set<String> auxiliaryRoles = new LinkedHashSet<>();
            int auxiliaryIndex = 0;
            for (Object item : auxiliaryList) {
                String location = CATALOG_SOURCE + " auxiliary[" + auxiliaryIndex + "]";
                if (!(item instanceof Map<?, ?> map)) {
                    throw fail(variantName, location + " must be a JSON object.");
                }
                String activity = requireNonBlankString(map, "activity", location, variantName);
                String process = requireNonBlankString(
                        map, "process", location + " activity=" + activity, variantName);
                String role = requireNonBlankString(map, "role", location + " activity=" + activity, variantName);
                if (!AUXILIARY_ROLES.contains(role)) {
                    throw fail(variantName, location + " engine=auxiliary activity=" + activity
                            + ": role must be one of " + AUXILIARY_ROLES + ", found \"" + role + "\".");
                }
                auxiliaryRoles.add(role);
                String auxiliaryLabel = "engine=auxiliary role=" + role + " activity=" + activity
                        + " process=" + process;
                if (!map.containsKey("playtimeEngine")) {
                    throw fail(variantName, CATALOG_SOURCE + " auxiliary " + auxiliaryLabel
                            + ": missing required field 'playtimeEngine' (use null for AUDIT/MANUAL).");
                }
                Object rawPlaytimeEngine = map.get("playtimeEngine");
                String playtimeEngine = null;
                if (rawPlaytimeEngine != null) {
                    if (!(rawPlaytimeEngine instanceof String text) || text.isBlank()) {
                        throw fail(variantName, CATALOG_SOURCE + " auxiliary " + auxiliaryLabel
                                + ": field 'playtimeEngine' must be null or an engine name.");
                    }
                    playtimeEngine = text;
                }
                if ("AUDIT".equals(role) || "MANUAL".equals(role)) {
                    if (playtimeEngine != null) {
                        throw fail(variantName, CATALOG_SOURCE + " auxiliary " + auxiliaryLabel
                                + " must declare playtimeEngine=null, found playtimeEngine \"" + playtimeEngine
                                + "\" (engine=" + playtimeEngine
                                + "); auxiliary AUDIT/MANUAL pages never create playtime sessions.");
                    }
                } else if (!"ARTEMIS".equals(playtimeEngine)) {
                    throw fail(variantName, CATALOG_SOURCE + " auxiliary " + auxiliaryLabel
                            + " must declare playtimeEngine=\"ARTEMIS\" (engine=ARTEMIS), found "
                            + (playtimeEngine == null
                                    ? "null"
                                    : "\"" + playtimeEngine + "\" (engine=" + playtimeEngine + ")")
                            + ".");
                }
                for (Object key : map.keySet()) {
                    if (!(key instanceof String field) || !AUXILIARY_FIELDS.contains(field)) {
                        throw fail(variantName, CATALOG_SOURCE + " auxiliary " + auxiliaryLabel
                                + ": unknown field '" + key + "'.");
                    }
                }
                if (!auxiliaryActivities.add(activity)) {
                    throw fail(variantName, CATALOG_SOURCE + " declares duplicate auxiliary component "
                            + auxiliaryLabel + ".");
                }
                if (activityEngines.containsKey(activity)) {
                    throw fail(variantName, CATALOG_SOURCE + " declares activity=" + activity
                            + " as both route engine=" + activityEngines.get(activity)
                            + " and auxiliary " + auxiliaryLabel + ".");
                }
                catalog.auxiliaries.add(new Auxiliary(activity, process, role, playtimeEngine));
                auxiliaryIndex++;
            }
            List<String> missingAuxiliaryRoles = new ArrayList<>();
            for (String role : List.of("AUDIT", "MANUAL", "VIDEO")) {
                if (!auxiliaryRoles.contains(role)) {
                    missingAuxiliaryRoles.add(role);
                }
            }
            if (!missingAuxiliaryRoles.isEmpty()) {
                throw fail(variantName, CATALOG_SOURCE
                        + " auxiliary is missing required role declaration(s): "
                        + String.join(", ", missingAuxiliaryRoles) + ".");
            }
            return catalog;
        }

        private static NativePackSource readNativeRuntimePack(File file, Catalog catalog, String variantName) {
            String text;
            try {
                text = Files.readString(file.toPath(), StandardCharsets.UTF_8);
            } catch (IOException error) {
                throw fail(variantName, NATIVE_SOURCE + " could not be read as UTF-8 source.");
            }
            text = text.replaceAll("(?s)/\\*.*?\\*/", " ").replaceAll("//[^\\r\\n]*", " ");
            NativePackSource source = new NativePackSource();
            Matcher constants = KOTLIN_CONSTANT.matcher(text);
            while (constants.find()) {
                String name = constants.group(1);
                String value = constants.group(2);
                if (source.constants.put(name, value) != null) {
                    throw fail(variantName, NATIVE_SOURCE + " declares duplicate constant " + name + ".");
                }
            }
            if (source.constants.isEmpty()) {
                throw fail(variantName, NATIVE_SOURCE
                        + " does not declare any PACK_* runtime pack constants; " + expectedPacksSummary(catalog) + ".");
            }
            Matcher mapMatcher = KOTLIN_PACK_MAP.matcher(text);
            int declarations = 0;
            String block = null;
            while (mapMatcher.find()) {
                declarations++;
                if (declarations > 1) {
                    throw fail(variantName, NATIVE_SOURCE + " declares PACK_LIBRARIES more than once.");
                }
                block = extractParenthesizedBlock(text, mapMatcher.end(), variantName);
            }
            if (block == null) {
                throw fail(variantName, NATIVE_SOURCE + " is missing the PACK_LIBRARIES map; "
                        + expectedPacksSummary(catalog) + ".");
            }
            for (String entryText : splitTopLevel(block, ',')) {
                String entry = entryText.trim();
                if (entry.isEmpty()) {
                    continue;
                }
                Matcher entryMatcher = KOTLIN_MAP_ENTRY.matcher(entry);
                if (!entryMatcher.matches()) {
                    throw fail(variantName, NATIVE_SOURCE
                            + " PACK_LIBRARIES has an unsupported entry: " + entry
                            + " (source: " + NATIVE_SOURCE + " PACK_LIBRARIES).");
                }
                String keyToken = entryMatcher.group(1);
                String literalKey = entryMatcher.group(2);
                String packId;
                if (literalKey != null) {
                    packId = literalKey;
                } else {
                    packId = source.constants.get(keyToken);
                    if (packId == null) {
                        String derivedPack = keyToken.startsWith("PACK_")
                                ? keyToken.substring("PACK_".length()).toLowerCase(Locale.ROOT)
                                : "";
                        if (!derivedPack.isEmpty() && PACK_ID.matcher(derivedPack).matches()) {
                            throw fail(variantName, NATIVE_SOURCE + " is missing pack constant " + keyToken
                                    + " referenced by PACK_LIBRARIES for runtime pack '" + derivedPack + "'; "
                                    + packRouteSummary(catalog, derivedPack) + ". Sources: " + NATIVE_SOURCE + ", "
                                    + CATALOG_SOURCE + " packs, " + GRADLE_SOURCE + ".");
                        }
                        throw fail(variantName, NATIVE_SOURCE + " PACK_LIBRARIES references unknown constant "
                                + keyToken + " (source: " + NATIVE_SOURCE + " PACK_LIBRARIES).");
                    }
                }
                if (!PACK_ID.matcher(packId).matches()) {
                    throw fail(variantName, NATIVE_SOURCE + " PACK_LIBRARIES declares invalid runtime pack '"
                            + packId + "' (source: " + NATIVE_SOURCE + " PACK_LIBRARIES).");
                }
                List<String> libraries = new ArrayList<>();
                String listBody = entryMatcher.group(3).trim();
                if (!listBody.isEmpty()) {
                    for (String item : listBody.split(",", -1)) {
                        Matcher quoted = QUOTED.matcher(item.trim());
                        if (!quoted.matches() || quoted.group(1).isBlank()) {
                            throw fail(variantName, NATIVE_SOURCE + " PACK_LIBRARIES pack '" + packId
                                    + "' contains an invalid library entry '" + item.trim()
                                    + "' (source: " + NATIVE_SOURCE + " PACK_LIBRARIES).");
                        }
                        libraries.add(quoted.group(1));
                    }
                }
                if (source.libraries.put(packId, libraries) != null) {
                    throw fail(variantName, NATIVE_SOURCE + " PACK_LIBRARIES declares duplicate runtime pack '"
                            + packId + "' (source: " + NATIVE_SOURCE + " PACK_LIBRARIES).");
                }
            }
            if (source.libraries.isEmpty()) {
                throw fail(variantName, NATIVE_SOURCE + " PACK_LIBRARIES is empty; "
                        + expectedPacksSummary(catalog) + ".");
            }
            return source;
        }

        private static String extractParenthesizedBlock(String text, int start, String variantName) {
            int depth = 1;
            boolean inString = false;
            for (int index = start; index < text.length(); index++) {
                char current = text.charAt(index);
                if (inString) {
                    if (current == '\\' && index + 1 < text.length()) {
                        index++;
                    } else if (current == '"') {
                        inString = false;
                    }
                } else if (current == '"') {
                    inString = true;
                } else if (current == '(') {
                    depth++;
                } else if (current == ')') {
                    depth--;
                    if (depth == 0) {
                        return text.substring(start, index);
                    }
                }
            }
            throw fail(variantName, NATIVE_SOURCE + " PACK_LIBRARIES mapOf( is not closed.");
        }

        private static List<String> splitTopLevel(String block, char separator) {
            List<String> parts = new ArrayList<>();
            int depth = 0;
            boolean inString = false;
            int start = 0;
            for (int index = 0; index < block.length(); index++) {
                char current = block.charAt(index);
                if (inString) {
                    if (current == '\\' && index + 1 < block.length()) {
                        index++;
                    } else if (current == '"') {
                        inString = false;
                    }
                } else if (current == '"') {
                    inString = true;
                } else if (current == '(' || current == '[' || current == '{') {
                    depth++;
                } else if (current == ')' || current == ']' || current == '}') {
                    depth--;
                } else if (current == separator && depth == 0) {
                    parts.add(block.substring(start, index));
                    start = index + 1;
                }
            }
            parts.add(block.substring(start));
            return parts;
        }

        private static void verifyPacks(
                Catalog catalog,
                Map<String, List<String>> bundledPacks,
                NativePackSource nativeSource,
                String variantName) {
            if (bundledPacks == null) {
                throw fail(variantName, GRADLE_SOURCE + " is missing; expected the bundled engine runtime pack map.");
            }
            Map<String, List<String>> gradlePacks = new LinkedHashMap<>();
            for (Map.Entry<String, List<String>> entry : bundledPacks.entrySet()) {
                String packId = entry.getKey();
                if (packId == null || !PACK_ID.matcher(packId).matches()) {
                    throw fail(variantName, GRADLE_SOURCE + " declares invalid runtime pack id '" + packId
                            + "' (source: " + GRADLE_SOURCE + ").");
                }
                if (entry.getValue() == null) {
                    throw fail(variantName, GRADLE_SOURCE + " declares runtime pack '" + packId
                            + "' without a library list (source: " + GRADLE_SOURCE + ").");
                }
                gradlePacks.put(packId, new ArrayList<>(entry.getValue()));
            }

            for (Map.Entry<String, List<String>> entry : catalog.packs.entrySet()) {
                String packId = entry.getKey();
                try {
                    VerifyEngineRuntimePack.validatePackLibraries(
                            packId, entry.getValue(), CATALOG_SOURCE + " packs");
                } catch (GradleException error) {
                    throw wrapPackFailure(variantName, catalog, packId, error);
                }
            }
            for (Map.Entry<String, List<String>> entry : gradlePacks.entrySet()) {
                String packId = entry.getKey();
                try {
                    VerifyEngineRuntimePack.validatePackLibraries(packId, entry.getValue(), GRADLE_SOURCE);
                } catch (GradleException error) {
                    throw wrapPackFailure(variantName, catalog, packId, error);
                }
            }
            for (Map.Entry<String, List<String>> entry : nativeSource.libraries.entrySet()) {
                String packId = entry.getKey();
                try {
                    VerifyEngineRuntimePack.validatePackLibraries(
                            packId, entry.getValue(), NATIVE_SOURCE + " PACK_LIBRARIES");
                } catch (GradleException error) {
                    throw wrapPackFailure(variantName, catalog, packId, error);
                }
            }

            for (String packId : catalog.packs.keySet()) {
                if (!gradlePacks.containsKey(packId)) {
                    throw fail(variantName, CATALOG_SOURCE + " packs declares runtime pack '" + packId
                            + "' missing from " + GRADLE_SOURCE + "; " + packRouteSummary(catalog, packId)
                            + ". Sources: " + CATALOG_SOURCE + " packs, " + GRADLE_SOURCE + ", "
                            + NATIVE_SOURCE + ".");
                }
            }
            for (String packId : gradlePacks.keySet()) {
                if (!catalog.packs.containsKey(packId)) {
                    throw fail(variantName, GRADLE_SOURCE + " declares runtime pack '" + packId
                            + "' not present in " + CATALOG_SOURCE + " packs; " + packRouteSummary(catalog, packId)
                            + ". Sources: " + CATALOG_SOURCE + " packs, " + GRADLE_SOURCE + ", "
                            + NATIVE_SOURCE + ".");
                }
            }

            for (Map.Entry<String, String> entry : nativeSource.constants.entrySet()) {
                String name = entry.getKey();
                String packId = entry.getValue();
                if (!PACK_ID.matcher(packId).matches()) {
                    throw fail(variantName, NATIVE_SOURCE + " constant " + name
                            + " declares invalid runtime pack '" + packId + "' (source: " + NATIVE_SOURCE + ").");
                }
                if (!catalog.packs.containsKey(packId)) {
                    String expectedPack = name.startsWith("PACK_")
                            ? name.substring("PACK_".length()).toLowerCase(Locale.ROOT)
                            : "";
                    throw fail(variantName, NATIVE_SOURCE + " constant " + name
                            + " declares undeclared runtime pack '" + packId + "'; expected pack '"
                            + expectedPack + "' from " + CATALOG_SOURCE + " packs and " + GRADLE_SOURCE
                            + " (constant " + name + " must be " + constantNameFor(expectedPack) + " = \""
                            + expectedPack + "\"); " + packRouteSummary(catalog, expectedPack) + ".");
                }
                String expectedName = constantNameFor(packId);
                if (!expectedName.equals(name)) {
                    throw fail(variantName, NATIVE_SOURCE + " constant " + name + " must be named " + expectedName
                            + " for runtime pack '" + packId + "'; " + packRouteSummary(catalog, packId)
                            + ". Sources: " + NATIVE_SOURCE + ", " + CATALOG_SOURCE + " packs, "
                            + GRADLE_SOURCE + ".");
                }
            }
            for (String packId : catalog.packs.keySet()) {
                String expectedName = constantNameFor(packId);
                if (!nativeSource.constants.containsKey(expectedName)) {
                    throw fail(variantName, NATIVE_SOURCE + " is missing pack constant " + expectedName
                            + " for runtime pack '" + packId + "'; " + packRouteSummary(catalog, packId)
                            + ". Sources: " + NATIVE_SOURCE + ", " + CATALOG_SOURCE + " packs, "
                            + GRADLE_SOURCE + ".");
                }
                String actualPack = nativeSource.constants.get(expectedName);
                if (!packId.equals(actualPack)) {
                    throw fail(variantName, NATIVE_SOURCE + " constant " + expectedName
                            + " declares runtime pack '" + actualPack + "' instead of '" + packId + "'; "
                            + packRouteSummary(catalog, packId) + ". Sources: " + NATIVE_SOURCE + ", "
                            + CATALOG_SOURCE + " packs, " + GRADLE_SOURCE + ".");
                }
            }

            for (String packId : catalog.packs.keySet()) {
                if (!nativeSource.libraries.containsKey(packId)) {
                    throw fail(variantName, NATIVE_SOURCE + " PACK_LIBRARIES is missing runtime pack '" + packId
                            + "' declared in " + CATALOG_SOURCE + " packs and " + GRADLE_SOURCE + "; "
                            + packRouteSummary(catalog, packId) + ".");
                }
            }
            for (String packId : nativeSource.libraries.keySet()) {
                if (!catalog.packs.containsKey(packId)) {
                    throw fail(variantName, NATIVE_SOURCE + " PACK_LIBRARIES declares runtime pack '" + packId
                            + "' not present in " + CATALOG_SOURCE + " packs or " + GRADLE_SOURCE + "; "
                            + packRouteSummary(catalog, packId) + ".");
                }
            }

            for (String packId : catalog.packs.keySet()) {
                List<String> expected = catalog.packs.get(packId);
                try {
                    VerifyEngineRuntimePack.requireMatchingPackLibraries(
                            packId,
                            expected,
                            CATALOG_SOURCE + " packs",
                            gradlePacks.get(packId),
                            GRADLE_SOURCE);
                } catch (GradleException error) {
                    throw wrapPackFailure(variantName, catalog, packId, error);
                }
                try {
                    VerifyEngineRuntimePack.requireMatchingPackLibraries(
                            packId,
                            expected,
                            CATALOG_SOURCE + " packs",
                            nativeSource.libraries.get(packId),
                            NATIVE_SOURCE + " PACK_LIBRARIES");
                } catch (GradleException error) {
                    throw wrapPackFailure(variantName, catalog, packId, error);
                }
            }
        }

        private static String constantNameFor(String packId) {
            return "PACK_" + packId.toUpperCase(Locale.ROOT);
        }

        private static String expectedPacksSummary(Catalog catalog) {
            List<String> engines = new ArrayList<>();
            Set<String> seen = new LinkedHashSet<>();
            for (Route route : catalog.routes) {
                if (seen.add(route.engine)) {
                    engines.add("engine=" + route.engine);
                }
            }
            return "expected packs " + catalog.packs.keySet() + " from " + CATALOG_SOURCE + " packs and "
                    + GRADLE_SOURCE + "; routes: " + String.join(", ", engines);
        }

        private static String packRouteSummary(Catalog catalog, String packId) {
            Set<String> engines = catalog.enginesByPack.get(packId);
            if (engines == null || engines.isEmpty()) {
                return "routes: engine=(none reference pack '" + packId + "')";
            }
            List<String> labels = new ArrayList<>();
            for (String engine : engines) {
                labels.add("engine=" + engine);
            }
            return "routes: " + String.join(", ", labels);
        }

        private static GradleException wrapPackFailure(
                String variantName, Catalog catalog, String packId, GradleException error) {
            String message = error.getMessage() == null ? "" : error.getMessage();
            return fail(
                    variantName,
                    message + " Sources: " + CATALOG_SOURCE + " packs, " + GRADLE_SOURCE + ", "
                            + NATIVE_SOURCE + " PACK_LIBRARIES; " + packRouteSummary(catalog, packId) + ".");
        }

        private static void verifyManifest(Catalog catalog, File manifestFile, String variantName) {
            Document document = readManifest(manifestFile, variantName);
            String packageName = document.getDocumentElement().getAttribute("package");
            if (packageName == null) {
                packageName = "";
            }
            NodeList activityNodes = document.getElementsByTagName("activity");
            Map<String, List<Element>> activitiesByName = new LinkedHashMap<>();
            for (int index = 0; index < activityNodes.getLength(); index++) {
                Element element = (Element) activityNodes.item(index);
                String name = normalizeClassName(element.getAttributeNS(ANDROID_NAMESPACE, "name"), packageName);
                if (!name.isEmpty()) {
                    activitiesByName.computeIfAbsent(name, ignored -> new ArrayList<>()).add(element);
                }
            }
            for (Route route : catalog.routes) {
                String versionLabel = route.version == null ? "(null)" : route.version;
                String label = "engine=" + route.engine + " version=" + versionLabel
                        + " activity=" + route.activity + " process=" + route.process + " role=" + route.role;
                verifyComponent(
                        activitiesByName,
                        route.activity,
                        route.process,
                        label,
                        CATALOG_SOURCE + " route",
                        variantName);
            }
            for (Auxiliary auxiliary : catalog.auxiliaries) {
                String engineLabel = auxiliary.playtimeEngine == null
                        ? "engine=auxiliary"
                        : "engine=" + auxiliary.playtimeEngine;
                String label = engineLabel + " role=" + auxiliary.role + " activity=" + auxiliary.activity
                        + " process=" + auxiliary.process;
                verifyComponent(
                        activitiesByName,
                        auxiliary.activity,
                        auxiliary.process,
                        label,
                        CATALOG_SOURCE + " auxiliary",
                        variantName);
            }
        }

        private static void verifyComponent(
                Map<String, List<Element>> activitiesByName,
                String activity,
                String process,
                String label,
                String catalogKind,
                String variantName) {
            List<Element> matches = activitiesByName.getOrDefault(activity, List.of());
            if (matches.isEmpty()) {
                throw fail(variantName, label + " is missing from " + MANIFEST_SOURCE
                        + " (expected exactly once with process=\"" + process
                        + "\" exported=\"false\"; sources: " + catalogKind + ", " + MANIFEST_SOURCE + ").");
            }
            if (matches.size() > 1) {
                throw fail(variantName, label + " is declared " + matches.size() + " times in " + MANIFEST_SOURCE
                        + " (expected exactly once with process=\"" + process
                        + "\" exported=\"false\"; sources: " + catalogKind + ", " + MANIFEST_SOURCE + ").");
            }
            Element element = matches.get(0);
            String actualProcess = element.getAttributeNS(ANDROID_NAMESPACE, "process");
            if (!process.equals(actualProcess)) {
                throw fail(variantName, label + " process mismatch in " + MANIFEST_SOURCE + ": expected \""
                        + process + "\" (source: " + catalogKind + ") but found \"" + actualProcess
                        + "\" (" + MANIFEST_SOURCE + ").");
            }
            String actualExported = element.getAttributeNS(ANDROID_NAMESPACE, "exported");
            if (!"false".equals(actualExported)) {
                throw fail(variantName, label + " exported mismatch in " + MANIFEST_SOURCE
                        + ": expected \"false\" (source: " + catalogKind + ") but found \"" + actualExported
                        + "\" (" + MANIFEST_SOURCE + ").");
            }
        }

        private static Document readManifest(File file, String variantName) {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            try {
                factory.setNamespaceAware(true);
                factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
                factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
                factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
                factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
                factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
                factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
                factory.setXIncludeAware(false);
                factory.setExpandEntityReferences(false);
                DocumentBuilder builder = factory.newDocumentBuilder();
                try (InputStream input = Files.newInputStream(file.toPath())) {
                    return builder.parse(new InputSource(input));
                }
            } catch (SAXParseException error) {
                throw fail(variantName, MANIFEST_SOURCE + " is not valid XML at line " + error.getLineNumber()
                        + ", column " + error.getColumnNumber() + ": " + error.getMessage()
                        + " (source: " + MANIFEST_SOURCE + ").");
            } catch (SAXException error) {
                throw fail(variantName, MANIFEST_SOURCE + " is not valid XML: " + error.getMessage()
                        + " (source: " + MANIFEST_SOURCE + ").");
            } catch (IOException error) {
                throw fail(variantName, MANIFEST_SOURCE + " could not be read (source: " + MANIFEST_SOURCE + ").");
            } catch (ParserConfigurationException error) {
                throw new IllegalStateException("Cannot configure XML parser for engine integration check", error);
            }
        }

        private static String normalizeClassName(String rawName, String packageName) {
            if (rawName == null) {
                return "";
            }
            String name = rawName.trim();
            if (name.isEmpty()) {
                return "";
            }
            if (name.startsWith(".") && !packageName.isEmpty()) {
                return packageName + name;
            }
            if (!name.contains(".") && !packageName.isEmpty()) {
                return packageName + "." + name;
            }
            return name;
        }

        private static String requireNonBlankString(
                Map<?, ?> map, String field, String context, String variantName) {
            if (!map.containsKey(field)) {
                throw fail(variantName, context + ": missing required field '" + field + "'.");
            }
            Object value = map.get(field);
            if (!(value instanceof String text) || text.isBlank()) {
                throw fail(variantName, context + ": field '" + field + "' must be a non-empty string.");
            }
            return text;
        }

        private static GradleException fail(String variantName, String detail) {
            return new GradleException(
                    "Built-in engine integration check failed (variant=" + variantName + "): " + detail);
        }
    }
}
