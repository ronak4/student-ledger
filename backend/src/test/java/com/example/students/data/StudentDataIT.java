package com.example.students.data;

import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.*;

/** Every test uses its own schema on the configured test PostgreSQL server. */
@EnabledIfEnvironmentVariable(named = "STUDENT_TEST_JDBC_URL", matches = ".+")
class StudentDataIT extends PostgresSchemaTest {
    private static final String HEADER = "studentId,firstName,lastName,DOB,class,score\r\n";
    private static final String ORIGINAL = "1,Ann,Smith,2000-01-01,Class1,65\r\n";
    private static final String UPDATED = "1,Beatrice,West,2010-12-31,Class5,85\r\n";
    private static final String NEW = "2,Sam,Jones,2004-02-29,Class2,70\r\n";

    @TempDir Path files;
    private StudentData service;

    @BeforeEach
    void createTables() throws Exception {
        try (Connection connection = database.getConnection(); Statement ddl = connection.createStatement();
             var sql = Objects.requireNonNull(getClass().getResourceAsStream("/schema.sql"))) {
            ddl.execute(new String(sql.readAllBytes(), StandardCharsets.UTF_8));
        }
        service = new StudentData(database);
    }

    private long importFile(String contents) throws Exception {
        return service.importCsv(Files.writeString(files.resolve("students.csv"), contents));
    }

    private byte[] export(String format, Long id, String studentClass) throws Exception {
        ByteArrayOutputStream report = new ByteArrayOutputStream();
        service.export(format, id, studentClass, report);
        return report.toByteArray();
    }

    @Test
    void acceptsQuotedBomCsvAndInclusiveFieldBoundariesWithoutFinalNewline() throws Exception {
        String last = "3,\"Beatrice\",\"Westlake\",2010-12-31,\"Class5\",85";
        assertEquals(3, importFile("\uFEFF" + HEADER + ORIGINAL + NEW + last));
        var all = service.page(null, null, 0, 3);
        assertEquals(List.of(
                new StudentData.Student(1, "Ann", "Smith", LocalDate.of(2000, 1, 1), "Class1", 60),
                new StudentData.Student(2, "Sam", "Jones", LocalDate.of(2004, 2, 29), "Class2", 65),
                new StudentData.Student(3, "Beatrice", "Westlake", LocalDate.of(2010, 12, 31), "Class5", 80)
        ), all.content());
    }

    @Test
    void reimportUpdatesMatchingIdsOnlyAndNeverAppliesTheScoreAdjustmentTwice() throws Exception {
        assertEquals(2, importFile((HEADER + ORIGINAL + NEW).replace("\r\n", "\n")));
        assertEquals(1, importFile(HEADER + UPDATED));
        assertEquals(1, importFile(HEADER + UPDATED));
        var result = service.page(null, null, 0, 10);
        assertEquals(2, result.totalElements());
        assertEquals(List.of(
                new StudentData.Student(1, "Beatrice", "West", LocalDate.of(2010, 12, 31), "Class5", 80),
                new StudentData.Student(2, "Sam", "Jones", LocalDate.of(2004, 2, 29), "Class2", 65)
        ), result.content());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "2,Ada,Test,2005-01-01,Class1,70",  // ID already present in the incoming file
            "0,Ada,Test,2005-01-01,Class1,70",
            "3,Al,Test,2005-01-01,Class1,70",
            "3,Alexander,Test,2005-01-01,Class1,70",
            "3,Ada,Test1,2005-01-01,Class1,70",
            "3,Ada,Test,1999-12-31,Class1,70",
            "3,Ada,Test,2011-01-01,Class1,70",
            "3,Ada,Test,2001-02-29,Class1,70",
            "3,Ada,Test,2005-01-01,Class6,70",
            "3,Ada,Test,2005-01-01,Class1,64",
            "3,Ada,Test,2005-01-01,Class1,86",
            "3,Ada,Test,2005-01-01,Class1,70.5",
            "3,Ada,Test,2005-01-01,Class1",
            "3,Ada,Test,2005-01-01,Class1,70,extra"
    })
    void invalidLastRowRollsBackBothAPendingUpdateAndANewStudent(String invalidRow) throws Exception {
        importFile(HEADER + ORIGINAL);
        var before = service.page(null, null, 0, 10);
        assertThrows(IllegalArgumentException.class, () -> importFile(HEADER + UPDATED + NEW + invalidRow));
        assertEquals(before, service.page(null, null, 0, 10));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", HEADER, "firstName,studentId,lastName,DOB,class,score\r\n" + ORIGINAL,
            "studentId,givenName,lastName,DOB,class,score\r\n" + ORIGINAL})
    void rejectsEmptyAndMislabelledFilesAndAcceptsNextValidImport(String invalid) throws Exception {
        assertThrows(IllegalArgumentException.class, () -> importFile(invalid));
        assertEquals(0, service.page(null, null, 0, 1).totalElements());
        assertEquals(1, importFile(HEADER + ORIGINAL));
    }

    @Test
    void paginationHandlesGapsPartialLastPageAndOffsetsBeyondTheLastStudent() throws Exception {
        importFile(HEADER + "9,End,Row,2000-01-01,Class1,70\r\n" + NEW + ORIGINAL
                + "6,Mid,Row,2000-01-01,Class1,70\r\n");
        var first = service.page(null, "Class1", 0, 2);
        assertEquals(3, first.totalElements());
        assertEquals(List.of(1L, 6L), first.content().stream().map(StudentData.Student::studentId).toList());
        var last = service.page(null, "Class1", 1, 2);
        assertEquals(3, last.totalElements());
        assertEquals(List.of(9L), last.content().stream().map(StudentData.Student::studentId).toList());
        assertEquals(new StudentData.StudentPage(List.of(), 4, Integer.MAX_VALUE, 500),
                service.page(null, " ", Integer.MAX_VALUE, 500));
        assertEquals(List.of(), service.page(2L, "Class1", 0, 1).content());
        assertEquals(1, service.page(2L, "Class2", 0, 1).totalElements());
    }

    @ParameterizedTest
    @CsvSource({
            ", , -1, 25",
            ", , 0, 0",
            ", , 0, 501",
            "0, , 0, 25",
            ", Class6, 0, 25"
    })
    void rejectsInvalidPaginationOrFilters(Long id, String studentClass, int page, int size) {
        assertThrows(IllegalArgumentException.class, () -> service.page(id, studentClass, page, size));
    }

    @Test
    void unmatchedFilterProducesUsableEmptyFilesInAllThreeFormats() throws Exception {
        importFile(HEADER + ORIGINAL);
        assertEquals(HEADER, new String(export("csv", 1L, "Class2"), StandardCharsets.UTF_8));
        try (var book = new XSSFWorkbook(new ByteArrayInputStream(export("xlsx", 1L, "Class2")))) {
            var sheet = book.getSheetAt(0);
            assertEquals(1, sheet.getPhysicalNumberOfRows());
            var header = sheet.getRow(0);
            var expected = HEADER.stripTrailing().split(",");
            assertEquals(expected.length, header.getPhysicalNumberOfCells());
            for (int column = 0; column < expected.length; column++) {
                assertEquals(expected[column], header.getCell(column).getStringCellValue());
            }
        }
        PdfReader pdf = new PdfReader(export("pdf", 1L, "Class2"));
        try {
            assertEquals(1, pdf.getNumberOfPages());
            assertTrue(new PdfTextExtractor(pdf).getTextFromPage(1).contains("No students match these filters."));
        } finally {
            pdf.close();
        }
    }

    @Test
    void filteredExportsContainOrderedStoredDataAndExcelDates() throws Exception {
        importFile(HEADER + "8,Zed,Last,2008-02-29,Class1,85\r\n" + NEW + ORIGINAL);
        assertEquals(HEADER + "1,Ann,Smith,2000-01-01,Class1,60\r\n8,Zed,Last,2008-02-29,Class1,80\r\n",
                new String(export("csv", null, "Class1"), StandardCharsets.UTF_8));
        try (var book = new XSSFWorkbook(new ByteArrayInputStream(export("xlsx", null, "Class1")))) {
            var sheet = book.getSheetAt(0);
            assertEquals(3, sheet.getPhysicalNumberOfRows());
            assertEquals(1, sheet.getRow(1).getCell(0).getNumericCellValue());
            var last = sheet.getRow(2);
            assertEquals(8, last.getCell(0).getNumericCellValue());
            assertTrue(DateUtil.isCellDateFormatted(last.getCell(3)));
            assertEquals(LocalDate.of(2008, 2, 29), last.getCell(3).getLocalDateTimeCellValue().toLocalDate());
            assertEquals(80, last.getCell(5).getNumericCellValue());
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {49, 50})
    void pdfKeepsTheLastStudentAtThePageBoundary(int count) throws Exception {
        StringBuilder csv = new StringBuilder(HEADER);
        for (int id = 1; id <= count; id++) {
            String name = id == count ? "Final" : "Student";
            csv.append(id).append(',').append(name).append(",Smith,2000-01-01,Class1,70\r\n");
        }
        importFile(csv.toString());
        PdfReader pdf = new PdfReader(export("pdf", null, "Class1"));
        try {
            int expectedPages = count == 49 ? 1 : 2;
            assertEquals(expectedPages, pdf.getNumberOfPages());
            var extractor = new PdfTextExtractor(pdf);
            assertTrue(extractor.getTextFromPage(expectedPages).contains("Final"));
            if (expectedPages == 2) assertFalse(extractor.getTextFromPage(1).contains("Final"));
        } finally {
            pdf.close();
        }
    }
}
