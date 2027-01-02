package buildlogic;

import groovy.json.JsonSlurper;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.zip.ZipFile;
import javax.inject.Inject;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputDirectory;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.process.ExecOperations;

/**
 * Validates one bundled engine-runtime pack against its sources and, when available, its staged
 * container.
 *
 * <p>{@code bundledEngineRuntimePacks} in {@code app/build.gradle.kts} defines the
 * pack contents. A missing shared object would otherwise be skipped by the zip task
 * and only fail on the device.
 *
 * <p>The same task type is registered twice per pack: once before staging (sources only, so
 * {@code package<Pack>RuntimePack} itself rejects a stale manifest) and once after staging
 * ({@link #getContainerFile()} set), where a zero-entry zip is rejected as well. A zero-entry zip
 * would compress to a valid but useless asset and leave the engine unable to load its libraries
 * at first launch.
 */
public abstract class VerifyEngineRuntimePack extends DefaultTask {

    /** Pack identifier, e.g. {@code ijk}; used in failure messages. */
    @Input
    public abstract Property<String> getPackId();

    /** Shared object file names the pack is expected to contain. */
    @Input
    public abstract ListProperty<String> getLibraryNames();

    /** Directory of prebuilt or generated inputs for this pack. */
    @InputDirectory
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract DirectoryProperty getLibraryDirectory();

    /**
     * Uncompressed (STORED) zip container staged by the matching packaging task. Absent for the
     * pre-staging source check.
     */
    @Optional
    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getContainerFile();

    @Optional
    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getDynamicSymbolTool();

    @Optional
    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getProvenanceFile();

    /** Local patches applied to the Siglus runtime, in filename order. */
    @InputFiles
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract ConfigurableFileCollection getPatchFiles();

    /**
     * Optional properties file mapping each packaged library file name to its expected SHA-256
     * (for example {@code build/ocs2-runtime/runtime.properties}). When set, every declared
     * library in the staged container is verified against it.
     */
    @Optional
    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getRuntimeMetadataFile();

    @Input
    public abstract ListProperty<String> getRequiredDynamicSymbols();

    @Inject
    protected abstract ExecOperations getExecOperations();

    @TaskAction
    public void verify() {
        String packId = getPackId().get();
        List<String> libraryNames = validatePackLibraries(
                packId, getLibraryNames().get(), "VerifyEngineRuntimePack task inputs");
        File directory = getLibraryDirectory().get().getAsFile();
        List<String> missing = new ArrayList<>();
        for (String library : libraryNames) {
            if (!new File(directory, library).isFile()) {
                missing.add(library);
            }
        }
        if (!missing.isEmpty()) {
            throw new GradleException(
                    "Engine runtime pack '" + packId + "' references missing library source(s) in "
                            + directory + ": " + String.join(", ", missing)
                            + ". Prepare the files in the configured runtime directory.");
        }

        if (!getContainerFile().isPresent()) {
            return;
        }
        File container = getContainerFile().get().getAsFile();
        try (ZipFile zip = new ZipFile(container)) {
            if (zip.size() == 0) {
                throw new GradleException(
                        "Engine runtime pack '" + packId + "' produced an empty archive: " + container);
            }
            if (getRuntimeMetadataFile().isPresent()) {
                verifyRuntimeMetadata(zip, libraryNames);
            }
            if (!getRequiredDynamicSymbols().get().isEmpty()) {
                verifyLibrary(zip, libraryNames.get(0));
            }
        } catch (IOException error) {
            throw new GradleException(
                    "Cannot inspect engine runtime pack '" + packId + "' archive: " + container, error);
        }
    }

    /**
     * Validates one declared runtime pack library list and returns it as an immutable copy.
     *
     * <p>Used by both the pack task itself and {@code VerifyEngineIntegration} so the Gradle,
     * catalog and Kotlin runtime pack declarations reject empty lists, invalid names and
     * duplicates with the same rules.
     */
    public static List<String> validatePackLibraries(String packId, List<String> libraries, String source) {
        if (packId == null || packId.isBlank()) {
            throw new GradleException("Engine runtime pack declaration has a blank pack id in " + source);
        }
        if (libraries == null || libraries.isEmpty()) {
            throw new GradleException(
                    "Engine runtime pack '" + packId + "' has no libraries declared in " + source);
        }
        Set<String> seen = new LinkedHashSet<>();
        for (String library : libraries) {
            if (library == null || library.isBlank() || library.contains("/") || library.contains("\\")
                    || !library.endsWith(".so")) {
                throw new GradleException(
                        "Engine runtime pack '" + packId + "' has invalid library '" + library + "' in " + source);
            }
            if (!seen.add(library)) {
                throw new GradleException(
                        "Engine runtime pack '" + packId + "' lists duplicate library '" + library + "' in " + source);
            }
        }
        return List.copyOf(libraries);
    }

    /**
     * Requires two declarations of the same runtime pack to agree on the exact ordered library list.
     */
    public static void requireMatchingPackLibraries(
            String packId,
            List<String> expectedLibraries,
            String expectedSource,
            List<String> actualLibraries,
            String actualSource) {
        List<String> expected = validatePackLibraries(packId, expectedLibraries, expectedSource);
        List<String> actual = validatePackLibraries(packId, actualLibraries, actualSource);
        if (!expected.equals(actual)) {
            throw new GradleException(
                    "Engine runtime pack '" + packId + "' library mismatch between " + expectedSource + " " + expected
                            + " and " + actualSource + " " + actual + ".");
        }
    }

    private void verifyRuntimeMetadata(ZipFile zip, List<String> libraryNames) throws IOException {
        File metadata = getRuntimeMetadataFile().get().getAsFile();
        Properties expected = new Properties();
        try (var reader = Files.newBufferedReader(metadata.toPath(), StandardCharsets.UTF_8)) {
            expected.load(reader);
        } catch (IOException error) {
            throw new GradleException(
                    "Cannot read runtime metadata " + metadata + " for engine runtime pack '"
                            + getPackId().get() + "'",
                    error);
        }
        File container = getContainerFile().get().getAsFile();
        for (String library : libraryNames) {
            String digest = expected.getProperty(library);
            if (digest == null || !digest.matches("[0-9a-f]{64}")) {
                throw new GradleException(
                        "Invalid runtime metadata SHA-256 for " + library + " in " + metadata);
            }
            var entry = zip.getEntry(library);
            if (entry == null) {
                throw new GradleException(
                        "Engine runtime pack '" + getPackId().get() + "' archive " + container
                                + " is missing " + library);
            }
            String actual = digestEntry(zip, library);
            if (!digest.equals(actual)) {
                throw new GradleException(
                        library + " in runtime pack '" + getPackId().get()
                                + "' does not match " + metadata + ": expected " + digest
                                + ", got " + actual);
            }
        }
    }

    private static String digestEntry(ZipFile zip, String library) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
        var entry = zip.getEntry(library);
        try (var input = zip.getInputStream(entry)) {
            byte[] buffer = new byte[65536];
            int count;
            while ((count = input.read(buffer)) != -1) {
                digest.update(buffer, 0, count);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private void verifyLibrary(ZipFile zip, String library) throws IOException {
        var entry = zip.getEntry(library);
        if (entry == null) {
            throw new GradleException("Engine runtime pack '" + getPackId().get() + "' is missing " + library);
        }
        var extracted = Files.createTempFile(getTemporaryDir().toPath(), "exports-", ".so");
        try {
            try (var input = zip.getInputStream(entry)) {
                Files.copy(input, extracted, StandardCopyOption.REPLACE_EXISTING);
            }
            if (getProvenanceFile().isPresent()) {
                verifyProvenance(extracted, library, getPackId().get(),
                        getProvenanceFile().get().getAsFile(), getPatchFiles().getFiles());
            }
            var output = new ByteArrayOutputStream();
            getExecOperations().exec(spec -> {
                spec.commandLine(getDynamicSymbolTool().get().getAsFile(), "--dynamic", "--defined-only",
                        "--format=just-symbols", extracted);
                spec.setStandardOutput(output);
            });
            var exports = output.toString(StandardCharsets.UTF_8).lines().toList();
            var missing = getRequiredDynamicSymbols().get().stream()
                    .filter(symbol -> !exports.contains(symbol))
                    .toList();
            if (!missing.isEmpty()) {
                throw new GradleException(
                        library + " in engine runtime pack '" + getPackId().get()
                                + "' is missing dynamic exports: " + String.join(", ", missing)
                                + ". Rebuild the Android library for this runtime pack.");
            }
        } finally {
            Files.deleteIfExists(extracted);
        }
    }

    public static void verifyProvenance(
            Path libraryFile, String library, String packId, File provenance, Collection<File> patchFiles)
            throws IOException {
        var parsed = new JsonSlurper().parse(provenance);
        if (!(parsed instanceof Map<?, ?> fields)
                || !(fields.get("sha256") instanceof String expected)
                || !expected.matches("[0-9a-f]{64}")) {
            throw new GradleException("Invalid runtime library SHA-256 in " + provenance);
        }
        if (!expected.equals(digestFile(libraryFile))) {
            throw new GradleException(library + " in runtime pack '" + packId
                    + "' does not match " + provenance);
        }
        if ("siglus".equals(packId)) {
            List<File> sortedPatches = new ArrayList<>(patchFiles);
            sortedPatches.sort(Comparator.comparing(File::getName));
            List<Map<String, String>> expectedPatches = new ArrayList<>();
            for (File patch : sortedPatches) {
                expectedPatches.add(Map.of("file", patch.getName(), "sha256", digestFile(patch.toPath())));
            }
            Object recordedPatches = fields.containsKey("patches") ? fields.get("patches") : List.of();
            if (!expectedPatches.equals(recordedPatches)) {
                throw new GradleException("Runtime patches for engine runtime pack '" + packId
                        + "' do not match " + provenance + ". Rebuild the runtime with the current repository patches.");
            }
        }
    }

    private static String digestFile(Path file) throws IOException {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            try (var input = Files.newInputStream(file)) {
                byte[] buffer = new byte[65536];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    digest.update(buffer, 0, count);
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }
}
