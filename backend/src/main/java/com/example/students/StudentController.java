package com.example.students;

import com.example.students.data.StudentData;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api")
public class StudentController {
    private static final Map<String, String> EXPORT_TYPES = Map.of(
            "xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "csv", "text/csv;charset=UTF-8", "pdf", "application/pdf");
    private final ProcessingJobs jobs;
    private final StudentData data;

    StudentController(ProcessingJobs jobs, StudentData data) {
        this.jobs = jobs;
        this.data = data;
    }

    public record GenerationRequest(int count) {}

    @PostMapping("/jobs/generate")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ProcessingJobs.Status generate(@RequestBody GenerationRequest request) {
        return jobs.generate(request.count());
    }

    @PostMapping("/jobs/convert")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ProcessingJobs.Status convert(@RequestParam MultipartFile file) throws Exception {
        return jobs.upload(file, true);
    }

    @PostMapping("/jobs/import")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ProcessingJobs.Status upload(@RequestParam MultipartFile file) throws Exception {
        return jobs.upload(file, false);
    }

    @GetMapping("/jobs/{id}")
    public ProcessingJobs.Status status(@PathVariable UUID id) {
        return jobs.status(id);
    }

    @GetMapping("/jobs/{id}/download")
    public ResponseEntity<FileSystemResource> download(@PathVariable UUID id) {
        Path path = jobs.download(id);
        String filename = path.getFileName().toString();
        String extension = filename.substring(filename.lastIndexOf('.') + 1);
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(EXPORT_TYPES.get(extension)))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
                .body(new FileSystemResource(path));
    }

    @GetMapping("/students")
    public StudentData.StudentPage page(@RequestParam(required = false) Long studentId,
            @RequestParam(required = false) String studentClass, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size) throws Exception {
        return data.page(studentId, studentClass, page, size);
    }

    @GetMapping("/students/export/{format}")
    public void export(@PathVariable String format, @RequestParam(required = false) Long studentId,
            @RequestParam(required = false) String studentClass, HttpServletResponse response) throws Exception {
        if (!EXPORT_TYPES.containsKey(format)) throw new IllegalArgumentException("Choose xlsx, csv or pdf.");
        response.setContentType(EXPORT_TYPES.get(format));
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"student-report." + format + "\"");
        data.export(format, studentId, studentClass, response.getOutputStream());
    }

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, String> invalidInput(IllegalArgumentException exception, HttpServletResponse response) {
        response.reset();
        response.setStatus(HttpStatus.BAD_REQUEST.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        return Map.of("message", exception.getMessage());
    }
}
