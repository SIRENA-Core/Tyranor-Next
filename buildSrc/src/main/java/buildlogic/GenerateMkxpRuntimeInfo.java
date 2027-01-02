package buildlogic;

import groovy.json.JsonSlurper;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

/**
 * Generates {@code com.core.nativeplugin.MkxpRuntimeInfo} from the committed
 * mkxp-z provenance so the downloaded-kernel store compares against the same
 * bundled identity that the runtime pack manifest verifies.
 */
public abstract class GenerateMkxpRuntimeInfo extends DefaultTask {
    private static final List<String> LIBRARIES = List.of("libmkxp-z.so", "libSDL2_mkxp.so", "libc++_shared.so");
    private static final String SHA256 = "[0-9a-f]{64}";

    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getProvenanceFile();

    @OutputDirectory
    public abstract DirectoryProperty getGeneratedSourceDirectory();

    @TaskAction
    public void generate() {
        File provenanceFile = getProvenanceFile().get().getAsFile();
        if (!provenanceFile.isFile()) {
            throw new GradleException("Missing mkxp-z provenance: " + provenanceFile);
        }
        Object parsed;
        try {
            parsed = new JsonSlurper().parse(provenanceFile);
        } catch (RuntimeException error) {
            throw new GradleException("Cannot parse mkxp-z provenance: " + provenanceFile, error);
        }
        if (!(parsed instanceof Map<?, ?> manifest)) {
            throw new GradleException("mkxp-z provenance must be a JSON object");
        }
        String mainSha = requireSha(manifest.get("sha256"), "sha256");
        if (!"libmkxp-z.so".equals(manifest.get("library"))) {
            throw new GradleException("mkxp-z provenance library must be libmkxp-z.so");
        }
        Object rawLibraries = manifest.get("libraries");
        if (!(rawLibraries instanceof List<?> libraries) || libraries.size() != LIBRARIES.size()) {
            throw new GradleException("mkxp-z provenance must list the three runtime libraries");
        }
        Map<String, String> digests = new java.util.HashMap<>();
        for (Object item : libraries) {
            if (!(item instanceof Map<?, ?> library)) {
                throw new GradleException("Invalid mkxp-z provenance library entry");
            }
            Object name = library.get("name");
            if (!(name instanceof String key) || !LIBRARIES.contains(key)) {
                throw new GradleException("Unexpected mkxp-z provenance library: " + name);
            }
            if (digests.put(key, requireSha(library.get("sha256"), key)) != null) {
                throw new GradleException("Duplicate mkxp-z provenance library: " + key);
            }
        }
        if (!mainSha.equals(digests.get("libmkxp-z.so"))) {
            throw new GradleException("mkxp-z provenance sha256 must match libmkxp-z.so");
        }
        for (String key : List.of("hostApiVersion", "runtimeDataVersion", "overlayFormatVersion")) {
            Object version = manifest.get(key);
            if (!Integer.valueOf(1).equals(version)) {
                throw new GradleException("Missing or unsupported mkxp-z " + key + ": " + version);
            }
        }
        String source = "package com.core.nativeplugin\n\n"
                + "internal object MkxpRuntimeInfo {\n"
                + "    const val KERNEL_SHA256: String = \"" + digests.get("libmkxp-z.so") + "\"\n"
                + "    const val SDL2_SHA256: String = \"" + digests.get("libSDL2_mkxp.so") + "\"\n"
                + "    const val CXX_SHA256: String = \"" + digests.get("libc++_shared.so") + "\"\n"
                + "    const val HOST_API_VERSION: Int = 1\n"
                + "    const val RUNTIME_DATA_VERSION: Int = 1\n"
                + "    const val OVERLAY_FORMAT_VERSION: Int = 1\n"
                + "}\n";
        Path target = getGeneratedSourceDirectory().get().getAsFile().toPath()
                .resolve("com/core/nativeplugin/MkxpRuntimeInfo.kt");
        try {
            Files.createDirectories(target.getParent());
            Files.writeString(target, source, StandardCharsets.UTF_8);
        } catch (IOException error) {
            throw new GradleException("Cannot write MkxpRuntimeInfo.kt: " + target, error);
        }
    }

    private static String requireSha(Object value, String label) {
        if (!(value instanceof String text) || !text.matches(SHA256)) {
            throw new GradleException("Invalid mkxp-z " + label + " SHA-256");
        }
        return text;
    }
}
