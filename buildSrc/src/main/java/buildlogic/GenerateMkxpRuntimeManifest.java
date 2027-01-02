package buildlogic;

import groovy.json.JsonSlurper;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

/**
 * Generates the mkxp-z runtime-data manifest from the staged archive.
 *
 * <p>The device installer verifies every file's size and SHA-256, recomputes
 * the buildId from the file list and checks the bundled kernel digest before
 * publishing the runtime tree. Keeping generation here avoids a hand-edited
 * manifest drifting from the archive.
 */
public abstract class GenerateMkxpRuntimeManifest extends DefaultTask {
    private static final int BUFFER_SIZE = 64 * 1024;

    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getZipFile();

    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getKernelFile();

    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getProvenanceFile();

    @Input
    public abstract ListProperty<String> getPreloadScripts();

    @Input
    public abstract ListProperty<String> getRubyLoadpaths();

    @OutputFile
    public abstract RegularFileProperty getManifestFile();

    private record Entry(String path, String sha256, long size) {}

    @TaskAction
    public void generate() {
        File zipFile = getZipFile().get().getAsFile();
        File kernelFile = getKernelFile().get().getAsFile();
        if (!zipFile.isFile()) {
            throw new GradleException("Missing mkxp-z runtime-data.zip: " + zipFile);
        }
        if (!kernelFile.isFile()) {
            throw new GradleException(
                    "Missing mkxp-z kernel for runtime manifest: " + kernelFile
                            + ". Place libmkxp-z.so in engine/src/main/jniLibs/arm64-v8a/ first.");
        }
        List<Entry> entries = new ArrayList<>();
        Set<String> names = new LinkedHashSet<>();
        try (ZipFile zip = new ZipFile(zipFile)) {
            Enumeration<? extends ZipEntry> all = zip.entries();
            while (all.hasMoreElements()) {
                ZipEntry entry = all.nextElement();
                if (entry.isDirectory()) {
                    continue;
                }
                String name = entry.getName();
                validatePath(name);
                if (!names.add(name)) {
                    throw new GradleException("Duplicate mkxp-z runtime entry: " + name);
                }
                String digest;
                long size;
                try (InputStream input = zip.getInputStream(entry)) {
                    MessageDigest sha = MessageDigest.getInstance("SHA-256");
                    byte[] buffer = new byte[BUFFER_SIZE];
                    size = 0;
                    while (true) {
                        int read = input.read(buffer);
                        if (read <= 0) break;
                        size += read;
                        sha.update(buffer, 0, read);
                    }
                    digest = HexFormat.of().formatHex(sha.digest());
                }
                entries.add(new Entry(name, digest, size));
            }
        } catch (IOException | NoSuchAlgorithmException error) {
            throw new GradleException("Cannot generate mkxp-z runtime manifest from " + zipFile, error);
        }
        if (entries.isEmpty()) {
            throw new GradleException("mkxp-z runtime-data.zip is empty: " + zipFile);
        }
        for (String preload : getPreloadScripts().get()) {
            if (!names.contains(preload)) {
                throw new GradleException("mkxp-z preload script is missing from runtime-data.zip: " + preload);
            }
        }
        for (String loadpath : getRubyLoadpaths().get()) {
            boolean found = names.stream().anyMatch(name -> name.startsWith(loadpath + "/"));
            if (!found) {
                throw new GradleException("mkxp-z ruby loadpath is missing from runtime-data.zip: " + loadpath);
            }
        }
        entries.sort(Comparator.comparing(Entry::path));
        String kernelSha = sha256(kernelFile);
        String buildId = computeBuildId(entries);

        StringBuilder json = new StringBuilder();
        json.append("{\n");
        json.append("  \"schema\": 1,\n");
        var parsed = new JsonSlurper().parse(getProvenanceFile().get().getAsFile());
        if (!(parsed instanceof Map<?, ?> source)
                || !kernelFile.getName().equals(source.get("library"))
                || !kernelSha.equals(source.get("sha256"))
                || !(source.get("libraries") instanceof List<?> libraries)) {
            throw new GradleException("mkxp-z kernel does not match provenance");
        }
        var kernels = libraries.stream()
                .filter(item -> item instanceof Map<?, ?> lib && kernelFile.getName().equals(lib.get("name")))
                .toList();
        if (kernels.size() != 1 || !kernelSha.equals(((Map<?, ?>) kernels.get(0)).get("sha256"))) {
            throw new GradleException("mkxp-z kernel digest mismatch in provenance libraries");
        }
        for (String key : List.of("hostApiVersion", "runtimeDataVersion", "overlayFormatVersion")) {
            if (!Integer.valueOf(1).equals(source.get(key))) {
                throw new GradleException("Missing or unsupported mkxp-z " + key + ": " + source.get(key));
            }
            json.append("  \"").append(key).append("\": ").append(source.get(key)).append(",\n");
        }
        json.append("  \"buildId\": \"").append(buildId).append("\",\n");
        json.append("  \"kernelSha256\": \"").append(kernelSha).append("\",\n");
        json.append("  \"preloadScripts\": ");
        appendStringArray(json, getPreloadScripts().get());
        json.append(",\n  \"rubyLoadpaths\": ");
        appendStringArray(json, getRubyLoadpaths().get());
        json.append(",\n  \"files\": [\n");
        for (int i = 0; i < entries.size(); i++) {
            Entry entry = entries.get(i);
            json.append("    {\"path\": \"").append(escape(entry.path()))
                    .append("\", \"sha256\": \"").append(entry.sha256())
                    .append("\", \"size\": ").append(entry.size()).append("}");
            if (i + 1 < entries.size()) json.append(",");
            json.append("\n");
        }
        json.append("  ]\n}\n");
        File output = getManifestFile().get().getAsFile();
        File parent = output.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            throw new GradleException("Cannot create mkxp-z runtime manifest directory: " + parent);
        }
        try {
            Files.writeString(output.toPath(), json.toString(), StandardCharsets.UTF_8);
        } catch (IOException error) {
            throw new GradleException("Cannot write mkxp-z runtime manifest: " + output, error);
        }
    }

    private static String computeBuildId(List<Entry> entries) {
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            for (Entry entry : entries) {
                sha.update(entry.path().getBytes(StandardCharsets.UTF_8));
                sha.update((byte) ':');
                sha.update(entry.sha256().getBytes(StandardCharsets.UTF_8));
                sha.update((byte) ':');
                sha.update(Long.toString(entry.size()).getBytes(StandardCharsets.UTF_8));
                sha.update((byte) '\n');
            }
            return HexFormat.of().formatHex(sha.digest());
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    private static String sha256(File file) {
        try (InputStream input = Files.newInputStream(file.toPath())) {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[BUFFER_SIZE];
            while (true) {
                int read = input.read(buffer);
                if (read <= 0) break;
                sha.update(buffer, 0, read);
            }
            return HexFormat.of().formatHex(sha.digest());
        } catch (IOException | NoSuchAlgorithmException error) {
            throw new GradleException("Cannot hash mkxp-z kernel: " + file, error);
        }
    }

    private static void validatePath(String path) {
        if (path == null || path.isEmpty() || path.startsWith("/") || path.contains("\\")
                || path.contains("\u0000")) {
            throw new GradleException("Invalid mkxp-z runtime path: " + path);
        }
        for (String part : path.split("/")) {
            if (part.isEmpty() || part.equals(".") || part.equals("..")) {
                throw new GradleException("Invalid mkxp-z runtime path: " + path);
            }
        }
    }

    private static void appendStringArray(StringBuilder out, List<String> values) {
        out.append("[");
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) out.append(", ");
            out.append("\"").append(escape(values.get(i))).append("\"");
        }
        out.append("]");
    }

    private static String escape(String value) {
        StringBuilder out = new StringBuilder(value.length() + 8);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '\\' -> out.append("\\\\");
                case '"' -> out.append("\\\"");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) out.append(String.format("\\u%04x", (int) c));
                    else out.append(c);
                }
            }
        }
        return out.toString();
    }
}
