package buildlogic;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Properties;
import java.util.Set;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

@DisableCachingByDefault(because = "Verify the local library against its pinned digest on every build")
public abstract class FetchSystemNnnRuntime extends DefaultTask {
    private static final String RELEASES =
            "https://github.com/SIRENA-Core/SystemNNN-Emberfall/releases/download/";

    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getLockFile();

    @Input public abstract Property<Boolean> getOffline();
    @OutputDirectory public abstract DirectoryProperty getJniDirectory();

    @TaskAction
    public void fetch() throws Exception {
        Properties pins = new Properties();
        try (InputStream in = Files.newInputStream(getLockFile().get().getAsFile().toPath())) {
            pins.load(in);
        }
        String name = "libsystemnnn.so";
        String release = pins.getProperty("release", "");
        String expected = pins.getProperty(name, "");
        if (!pins.stringPropertyNames().equals(Set.of("release", name))
                || !release.matches("native-arm64-[0-9a-f]{7}-[0-9]+")
                || !expected.matches("[0-9a-f]{64}")) {
            throw new GradleException("Expected a native systemnnn release and one SHA-256 pin");
        }
        Path dir = getJniDirectory().get().getAsFile().toPath().resolve("arm64-v8a");
        Files.createDirectories(dir);
        Path target = dir.resolve(name);
        if (Files.isRegularFile(target) && digest(target).equals(expected)) {
            getLogger().lifecycle("Reusing verified {} for {}", target, release);
            return;
        }
        String url = RELEASES + release + "/" + name;
        if (getOffline().get()) {
            throw new GradleException(
                    "Missing or invalid " + target + " for release " + release + " (" + url
                            + "). Run fetchSystemNnnRuntime without --offline.");
        }
        getLogger().lifecycle("Downloading {} to {}", url, target);
        Path temp = Files.createTempFile(dir, name, ".tmp");
        try {
            var connection = URI.create(url).toURL().openConnection();
            connection.setConnectTimeout(30000);
            connection.setReadTimeout(90000);
            try (InputStream in = connection.getInputStream()) {
                Files.copy(in, temp, StandardCopyOption.REPLACE_EXISTING);
            }
            String actual = digest(temp);
            if (!actual.equals(expected)) {
                throw new GradleException(
                        name + " SHA-256 mismatch for " + target + " from " + url
                                + ": expected " + expected + ", got " + actual);
            }
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new GradleException(
                    "Cannot fetch " + url + " to " + target + ": " + e.getMessage(), e);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static String digest(Path file) throws Exception {
        MessageDigest hash = MessageDigest.getInstance("SHA-256");
        try (var in = new DigestInputStream(Files.newInputStream(file), hash)) {
            in.transferTo(OutputStream.nullOutputStream());
        }
        return HexFormat.of().formatHex(hash.digest());
    }
}
