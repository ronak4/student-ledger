package com.example.students.data;

import com.example.students.StudentApplication;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "STUDENT_TEST_JDBC_URL", matches = ".+")
class StudentHttpIT extends PostgresSchemaTest {
    private static final String HEADER = "studentId,firstName,lastName,DOB,class,score\r\n";
    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
    private final ObjectMapper json = new ObjectMapper();
    private URI base;

    @Test
    void multipartImportRollsBackOnFailureAndInvalidPdfReturnsJson(@TempDir Path output) throws Exception {
        try (var app = new SpringApplicationBuilder(StudentApplication.class).run(
                "--server.address=127.0.0.1", "--server.port=0",
                "--spring.datasource.url=" + database.getURL(),
                "--spring.datasource.username=" + Objects.toString(database.getUser(), ""),
                "--spring.datasource.password=" + Objects.toString(database.getPassword(), ""),
                "--spring.datasource.hikari.schema=" + schema,
                "--students.output-dir=" + output, "--logging.level.com.example.students.ProcessingJobs=ERROR")) {
            int port = ((ServletWebServerApplicationContext) app).getWebServer().getPort();
            base = URI.create("http://127.0.0.1:" + port + "/api/");
            var success = importAndAwait("1,Ann,West,2000-01-01,Class1,70\r\n");
            assertEquals("COMPLETED", success.path("status").asText(), success.toString());
            assertEquals(1, success.path("processedRows").asInt());
            var original = json.readTree(get("students", 200).body());
            assertEquals(1, original.path("totalElements").asInt());
            assertEquals(65, original.at("/content/0/score").asInt());

            var failure = importAndAwait("1,Ann,West,2000-01-01,Class1,85\r\n"
                    + "2,Sam,East,2001-01-01,Class2,70\r\n"
                    + "3,Tom,West,2002-01-01,Class3,86\r\n");
            assertEquals("FAILED", failure.path("status").asText());
            assertFalse(failure.path("error").asText().isBlank());
            assertEquals(original, json.readTree(get("students", 200).body()));

            var rejected = get("students/export/pdf?studentClass=Class9", 400);
            assertTrue(rejected.headers().firstValue("Content-Type").orElse("").startsWith("application/json"));
            assertTrue(rejected.headers().allValues("Content-Disposition").isEmpty());
            assertTrue(json.readTree(rejected.body()).path("message").asText().contains("Class1"));
        }
    }

    private JsonNode importAndAwait(String rows) throws Exception {
        String boundary = "student-file-boundary";
        String body = "--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"input.csv\"\r\n"
                + "Content-Type: text/csv\r\n\r\n" + HEADER + rows + "\r\n--" + boundary + "--\r\n";
        var request = HttpRequest.newBuilder(base.resolve("jobs/import")).timeout(TIMEOUT)
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        var accepted = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(202, accepted.statusCode(), accepted.body());
        String statusPath = "jobs/" + json.readTree(accepted.body()).required("id").asText();
        long deadline = System.nanoTime() + TIMEOUT.toNanos();
        do {
            var job = json.readTree(get(statusPath, 200).body());
            String status = job.required("status").asText();
            if (status.equals("COMPLETED") || status.equals("FAILED")) return job;
            assertTrue(status.equals("QUEUED") || status.equals("RUNNING"), status);
            Thread.sleep(25);
        } while (System.nanoTime() < deadline);
        return fail("Import did not reach a terminal state within " + TIMEOUT);
    }

    private HttpResponse<String> get(String path, int expectedStatus) throws Exception {
        var request = HttpRequest.newBuilder(base.resolve(path)).timeout(TIMEOUT).GET().build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(expectedStatus, response.statusCode(), response.body());
        return response;
    }
}
