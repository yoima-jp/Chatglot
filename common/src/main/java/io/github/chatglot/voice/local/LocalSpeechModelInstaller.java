package io.github.chatglot.voice.local;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/** Explicit, checksum-verified installer for the pinned local speech models. */
public final class LocalSpeechModelInstaller {
    @FunctionalInterface
    public interface ProgressListener {
        void onProgress(DownloadProgress progress);
    }

    public record DownloadProgress(String modelId, String fileName, long downloadedBytes, long totalBytes) {}

    private final Path storageRoot;
    private final HttpClient httpClient;

    public LocalSpeechModelInstaller(Path storageRoot) {
        this.storageRoot = Objects.requireNonNull(storageRoot, "storageRoot").toAbsolutePath().normalize();
        this.httpClient = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofSeconds(30))
            .build();
    }

    /** Downloads an explicitly selected model into a directory named after its catalog id. */
    public Path install(String modelId, ProgressListener progressListener, BooleanSupplier cancelled) throws IOException {
        LocalSpeechModelCatalog.Model model = LocalSpeechModelCatalog.find(modelId)
            .orElseThrow(() -> new IOException("Unknown local speech model: " + modelId));
        ProgressListener listener = progressListener == null ? progress -> {} : progressListener;
        BooleanSupplier cancellation = cancelled == null ? () -> false : cancelled;
        checkCancelled(cancellation);

        Path modelDirectory = modelDirectory(modelId);
        Files.createDirectories(modelDirectory);
        for (LocalSpeechModelCatalog.ModelFile modelFile : model.files()) {
            checkCancelled(cancellation);
            Path destination = modelDirectory.resolve(modelFile.fileName());
            if (Files.isRegularFile(destination) && Files.size(destination) == modelFile.sizeBytes()
                && sha256(destination).equals(modelFile.sha256())) {
                listener.onProgress(new DownloadProgress(modelId, modelFile.fileName(), modelFile.sizeBytes(), modelFile.sizeBytes()));
                continue;
            }
            downloadFile(modelId, modelFile, destination, listener, cancellation);
        }
        return modelDirectory;
    }

    /** Returns true only when every catalog file is present at its expected size. */
    public boolean isInstalled(String modelId) {
        LocalSpeechModelCatalog.Model model = LocalSpeechModelCatalog.find(modelId).orElse(null);
        if (model == null) {
            return false;
        }
        Path directory = modelDirectory(modelId);
        return model.files().stream().allMatch(file -> {
            Path path = directory.resolve(file.fileName());
            try {
                return Files.isRegularFile(path) && Files.size(path) == file.sizeBytes();
            } catch (IOException ignored) {
                return false;
            }
        });
    }

    /** Deletes only the directory belonging to the requested catalog model. */
    public void delete(String modelId) throws IOException {
        if (LocalSpeechModelCatalog.find(modelId).isEmpty()) {
            throw new IOException("Unknown local speech model: " + modelId);
        }
        Path directory = modelDirectory(modelId);
        if (!Files.exists(directory)) {
            return;
        }
        try (var paths = Files.walk(directory)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    public Path modelDirectory(String modelId) {
        if (LocalSpeechModelCatalog.find(modelId).isEmpty()) {
            throw new IllegalArgumentException("Unknown local speech model: " + modelId);
        }
        Path directory = storageRoot.resolve(modelId).normalize();
        if (!directory.startsWith(storageRoot)) {
            throw new IllegalArgumentException("Invalid model id: " + modelId);
        }
        return directory;
    }

    private void downloadFile(
        String modelId,
        LocalSpeechModelCatalog.ModelFile modelFile,
        Path destination,
        ProgressListener listener,
        BooleanSupplier cancelled
    ) throws IOException {
        Path part = destination.resolveSibling(destination.getFileName() + ".part");
        Files.deleteIfExists(part);
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(modelFile.url()))
                .timeout(Duration.ofMinutes(45))
                .header("User-Agent", "Chatglot-local-speech/1")
                .GET()
                .build();
            HttpResponse<InputStream> response;
            try {
                response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException("Model download was interrupted.", interrupted);
            }

            try (InputStream input = response.body()) {
                if (response.statusCode() < 200 || response.statusCode() >= 300) {
                    throw new IOException("Model download failed with HTTP " + response.statusCode() + " for " + modelFile.fileName());
                }
                MessageDigest digest = newSha256();
                long downloaded = 0;
                long lastReported = 0;
                try (OutputStream output = Files.newOutputStream(part)) {
                    byte[] buffer = new byte[64 * 1024];
                    int count;
                    while ((count = input.read(buffer)) >= 0) {
                        checkCancelled(cancelled);
                        if (count == 0) {
                            continue;
                        }
                        output.write(buffer, 0, count);
                        digest.update(buffer, 0, count);
                        downloaded += count;
                        if (downloaded - lastReported >= 4 * 1024 * 1024L || downloaded == modelFile.sizeBytes()) {
                            listener.onProgress(new DownloadProgress(modelId, modelFile.fileName(), downloaded, modelFile.sizeBytes()));
                            lastReported = downloaded;
                        }
                    }
                }
                String actualSha256 = HexFormat.of().formatHex(digest.digest());
                if (downloaded != modelFile.sizeBytes() || !actualSha256.equals(modelFile.sha256())) {
                    throw new IOException("Model checksum or size mismatch for " + modelFile.fileName());
                }
            }

            try {
                Files.move(part, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                throw new IOException("Atomic model installation is not supported by the storage filesystem.", unsupported);
            }
        } catch (CancellationException cancelledException) {
            throw cancelledException;
        } finally {
            Files.deleteIfExists(part);
        }
    }

    private static void checkCancelled(BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) {
            throw new CancellationException("Local speech model installation was cancelled.");
        }
    }

    private static String sha256(Path file) throws IOException {
        MessageDigest digest = newSha256();
        try (InputStream input = Files.newInputStream(file)) {
            byte[] buffer = new byte[64 * 1024];
            int count;
            while ((count = input.read(buffer)) >= 0) {
                if (count > 0) {
                    digest.update(buffer, 0, count);
                }
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static MessageDigest newSha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable in this Java runtime.", impossible);
        }
    }
}
