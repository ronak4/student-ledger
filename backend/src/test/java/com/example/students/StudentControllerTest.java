package com.example.students;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.example.students.data.StudentData;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@WebMvcTest(StudentController.class)
@Import(ProcessingJobs.class)
class StudentControllerTest {
    @TempDir static Path output;
    @Autowired MockMvc http;
    @Autowired ObjectMapper json;
    @MockitoBean StudentData data;

    @DynamicPropertySource
    static void useTemporaryOutput(DynamicPropertyRegistry properties) {
        properties.add("students.output-dir", () -> output.toString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"count\":null}", "{\"count\":0}", "{\"count\":-1}",
            "{\"count\":1.5}", "{\"count\":2147483648}", "{\"count\":\"abc\"}"})
    void invalidCountsReturnBadRequest(String body) throws Exception {
        http.perform(post("/api/jobs/generate").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest());
    }

    @ParameterizedTest
    @ValueSource(strings = {"convert", "import"})
    void requiredFilePartMustBePresentAndNonempty(String operation) throws Exception {
        String url = "/api/jobs/" + operation;
        http.perform(multipart(url)).andExpect(status().isBadRequest());
        http.perform(multipart(url).file("file", new byte[0]))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("non-empty")));
    }

    @Test
    void missingJobsAndMalformedIdsHaveDistinctResponses() throws Exception {
        UUID missing = UUID.randomUUID();
        for (String suffix : new String[]{"", "/download"}) {
            http.perform(get("/api/jobs/" + missing + suffix)).andExpect(status().isNotFound());
            http.perform(get("/api/jobs/unknown" + suffix)).andExpect(status().isBadRequest());
        }
    }

    @Test
    void unsupportedExportFormatReturnsJsonError() throws Exception {
        http.perform(get("/api/students/export/txt"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(header().doesNotExist(HttpHeaders.CONTENT_DISPOSITION))
                .andExpect(jsonPath("$.message").isNotEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"studentId", "page", "size"})
    void malformedNumericQueryParametersReturnBadRequest(String field) throws Exception {
        http.perform(get("/api/students").param(field, "1.5")).andExpect(status().isBadRequest());
    }

    @Test
    void oneStudentWorkbookCanBeDownloadedUploadedAndConverted() throws Exception {
        MvcResult generation = http.perform(post("/api/jobs/generate")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"count\":1}"))
                .andExpect(status().isAccepted()).andReturn();
        ProcessingJobs.Status generated = waitFor(generation, "COMPLETED");
        byte[] workbook = http.perform(get(generated.downloadUrl()))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, containsString(".xlsx\"")))
                .andExpect(content().contentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .andReturn().getResponse().getContentAsByteArray();

        MockMultipartFile upload = new MockMultipartFile("file", "student.xlsx", "application/octet-stream", workbook);
        MvcResult conversion = http.perform(multipart("/api/jobs/convert").file(upload))
                .andExpect(status().isAccepted()).andReturn();
        ProcessingJobs.Status converted = waitFor(conversion, "COMPLETED");
        assertThat(converted.processedRows()).isEqualTo(1);
        byte[] csv = http.perform(get(converted.downloadUrl()))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, containsString(".csv\"")))
                .andExpect(content().contentTypeCompatibleWith("text/csv"))
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(new String(csv, StandardCharsets.UTF_8).lines().toList()).hasSize(2)
                .first().isEqualTo("studentId,firstName,lastName,DOB,class,score");
    }

    @Test
    void failedImportReportsErrorAndHasNoDownload() throws Exception {
        when(data.importCsv(any(Path.class))).thenThrow(new IllegalArgumentException("Duplicate student ID."));
        String csv = """
                studentId,firstName,lastName,DOB,class,score
                1,Ada,Smith,2000-01-01,Class1,70
                1,Ada,Smith,2000-01-01,Class1,70
                """;
        MvcResult submission = http.perform(multipart("/api/jobs/import")
                        .file("file", csv.getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isAccepted()).andReturn();
        ProcessingJobs.Status failed = waitFor(submission, "FAILED");
        assertThat(failed.error()).isEqualTo("Duplicate student ID.");
        assertThat(failed.processedRows()).isZero();
        assertThat(failed.downloadUrl()).isNull();
        http.perform(get("/api/jobs/" + failed.id() + "/download")).andExpect(status().isNotFound());
    }

    private ProcessingJobs.Status waitFor(MvcResult submission, String state) throws Exception {
        UUID id = json.readValue(submission.getResponse().getContentAsByteArray(), ProcessingJobs.Status.class).id();
        return await().atMost(Duration.ofSeconds(10)).until(() -> {
            var status = http.perform(get("/api/jobs/" + id)).andExpect(status().isOk()).andReturn();
            return json.readValue(status.getResponse().getContentAsByteArray(), ProcessingJobs.Status.class);
        }, job -> state.equals(job.status()));
    }
}
