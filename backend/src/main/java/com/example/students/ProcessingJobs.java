package com.example.students;

import com.example.students.data.StudentData;
import com.example.students.files.StudentFiles;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@Service
public class ProcessingJobs {
    public record Status(UUID id, String status, long processedRows, long elapsedMillis,
                         String downloadUrl, String error) {}

    private static final Logger log = LoggerFactory.getLogger(ProcessingJobs.class);
    private static final int HISTORY_SIZE = 200;
    private final Map<UUID, Job> jobs = new LinkedHashMap<>();
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(
            1, 1, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(4));
    private final Path outputDirectory;
    private final StudentData data;

    ProcessingJobs(@Value("${students.output-dir}") String configuredDirectory, StudentData data)
            throws IOException {
        this.data = data;
        boolean windows = System.getProperty("os.name").toLowerCase(Locale.ROOT).startsWith("windows");
        String defaultRoot = windows ? "C:/var/log" : "/var/log";
        outputDirectory = configuredDirectory.isBlank()
                ? Path.of(defaultRoot, "applications", "API", "dataprocessing")
                : Path.of(configuredDirectory).toAbsolutePath();
        Files.createDirectories(outputDirectory);
    }

    Status generate(int count) {
        if (count < 1) throw new IllegalArgumentException("Enter a positive number of students.");
        Job job = new Job("xlsx");
        return submit(job, () -> {
            StudentFiles.generate(job.output, count);
            return count;
        });
    }

    Status upload(MultipartFile file, boolean convert) throws IOException {
        if (file.isEmpty()) throw new IllegalArgumentException("Select a non-empty file.");
        Path upload = Files.createTempFile("student-upload-", convert ? ".xlsx" : ".csv");
        try {
            try (InputStream stream = file.getInputStream()) {
                Files.copy(stream, upload, StandardCopyOption.REPLACE_EXISTING);
            }
            Job job = new Job(convert ? "csv" : null);
            return submit(job, () -> {
                try {
                    return convert ? StudentFiles.convert(upload, job.output) : data.importCsv(upload);
                } finally {
                    deleteTemporaryFile(upload);
                }
            });
        } catch (IOException | RuntimeException ex) {
            deleteTemporaryFile(upload);
            throw ex;
        }
    }

    private static void deleteTemporaryFile(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ex) {
            log.warn("Could not delete temporary file {}", path, ex);
        }
    }

    private synchronized Status submit(Job job, Work work) {
        try {
            worker.execute(() -> {
                job.start();
                try {
                    job.complete(work.run());
                } catch (Exception ex) {
                    if (job.output != null) deleteTemporaryFile(job.output);
                    log.warn("Processing job {} failed", job.id, ex);
                    String message = ex.getMessage();
                    job.fail(message == null || message.isBlank() ? "Could not process the file." : message);
                }
            });
        } catch (RejectedExecutionException ex) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "The processing queue is full. Try again shortly.");
        }
        jobs.put(job.id, job);
        if (jobs.size() > HISTORY_SIZE) jobs.remove(jobs.keySet().iterator().next());
        return job.snapshot();
    }

    private synchronized Job find(UUID id) {
        Job job = jobs.get(id);
        if (job == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown or expired job.");
        return job;
    }

    Status status(UUID id) {
        return find(id).snapshot();
    }

    Path download(UUID id) {
        Job job = find(id);
        if (job.snapshot().downloadUrl() == null || !Files.isRegularFile(job.output)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No download is available for this job.");
        }
        return job.output;
    }

    @PreDestroy
    void shutdown() {
        worker.shutdown();
    }

    @FunctionalInterface
    private interface Work {
        long run() throws Exception;
    }

    private final class Job {
        final UUID id = UUID.randomUUID();
        final Path output;
        private long started, elapsedMillis, rows;
        private String state = "QUEUED";
        private String error;

        Job(String extension) {
            output = extension == null ? null : outputDirectory.resolve("students-" + id + "." + extension);
        }

        synchronized void start() {
            started = System.nanoTime();
            state = "RUNNING";
        }

        synchronized void complete(long count) {
            elapsedMillis = runningTime();
            rows = count;
            state = "COMPLETED";
        }

        synchronized void fail(String message) {
            elapsedMillis = runningTime();
            error = message;
            state = "FAILED";
        }

        private long runningTime() {
            return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        }

        synchronized Status snapshot() {
            String url = output != null && state.equals("COMPLETED") ? "/api/jobs/" + id + "/download" : null;
            long millis = state.equals("RUNNING") ? runningTime() : elapsedMillis;
            return new Status(id, state, rows, millis, url, error);
        }
    }
}
