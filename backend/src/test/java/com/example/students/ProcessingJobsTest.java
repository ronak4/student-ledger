package com.example.students;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.students.data.StudentData;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;

class ProcessingJobsTest {
    @TempDir Path output;

    @Test
    void fullQueueRejectsExtraWorkAndDrainsAfterTheRunningImportFails() throws Exception {
        var data = mock(StudentData.class);
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var inputPath = new AtomicReference<Path>();
        when(data.importCsv(any())).thenAnswer(call -> {
            inputPath.set(call.getArgument(0));
            started.countDown();
            if (!release.await(15, SECONDS)) throw new IllegalStateException("Test did not release the worker");
            throw new IllegalArgumentException("Invalid CSV record");
        });
        var jobs = new ProcessingJobs(output.toString(), data);
        var upload = new MockMultipartFile("file", new byte[]{1});
        var queued = new ArrayList<UUID>();
        try {
            var first = jobs.upload(upload, false);
            assertThat(started.await(5, SECONDS)).isTrue();
            assertThat(jobs.status(first.id()).status()).isEqualTo("RUNNING");
            assertThat(inputPath.get()).isRegularFile();
            for (int i = 0; i < 4; i++) {
                var job = jobs.generate(1);
                queued.add(job.id());
                assertThat(job.status()).isEqualTo("QUEUED");
                assertThat(job.downloadUrl()).isNull();
                assertThat(assertThrows(ResponseStatusException.class, () -> jobs.download(job.id()))
                        .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
            }
            assertThat(assertThrows(ResponseStatusException.class, () -> jobs.upload(upload, false))
                    .getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
            release.countDown();
            await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                    assertThat(jobs.status(queued.get(3)).status()).isEqualTo("COMPLETED"));
            assertThat(jobs.status(first.id()).error()).isEqualTo("Invalid CSV record");
            assertThat(jobs.status(first.id()).status()).isEqualTo("FAILED");
            assertThat(inputPath.get()).doesNotExist();
            for (UUID id : queued) {
                assertThat(jobs.status(id).processedRows()).isEqualTo(1);
                assertThat(jobs.download(id)).isRegularFile();
            }
            // A previously published link must return 404 if its backing file disappears.
            UUID last = queued.get(3);
            Files.delete(jobs.download(last));
            assertThat(assertThrows(ResponseStatusException.class, () -> jobs.download(last))
                    .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        } finally {
            release.countDown();
            jobs.shutdown();
        }
    }
}
