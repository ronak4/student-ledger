package com.example.students.files;

import static org.junit.jupiter.api.Assertions.*;

import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.stream.Stream;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class StudentFilesTest {
    private static final String HEADER = "studentId,firstName,lastName,DOB,class,score";
    @TempDir Path folder;

    @Test
    void generatedWorkbookRoundTripsThroughCsv() throws Exception {
        Path input = folder.resolve("generated.xlsx");
        Path output = folder.resolve("converted.csv");
        StudentFiles.generate(input, 24);
        assertEquals(24, StudentFiles.convert(input, output));
        var csv = Files.readAllLines(output);
        assertEquals(HEADER, csv.get(0));
        try (var workbook = new XSSFWorkbook(input.toFile())) {
            for (int index = 1; index <= 24; index++) {
                Row row = workbook.getSheetAt(0).getRow(index);
                var fields = csv.get(index).split(",");
                assertEquals(index, (int) row.getCell(0).getNumericCellValue());
                assertEquals(row.getCell(3).getLocalDateTimeCellValue().toLocalDate(), LocalDate.parse(fields[3]));
                assertEquals((int) row.getCell(5).getNumericCellValue() + 10, Integer.parseInt(fields[5]));
            }
        }
    }

    @Test
    void convertsSharedStringsAnd1904DatesAtBoundaries() throws Exception {
        Path input = folder.resolve("mac-dates.xlsx");
        Path output = folder.resolve("result.csv");
        try (var workbook = new XSSFWorkbook()) {
            workbook.getCTWorkbook().getWorkbookPr().setDate1904(true);
            var sheet = workbook.createSheet();
            addHeader(sheet);
            Row first = addStudent(sheet, 1, 1);
            first.getCell(3).setCellValue(DateUtil.getExcelDate(LocalDate.of(2000, 1, 1), true));
            first.getCell(5).setCellValue(55);
            Row last = addStudent(sheet, 2, 2);
            last.getCell(3).setCellValue(DateUtil.getExcelDate(LocalDate.of(2010, 12, 31), true));
            last.getCell(5).setCellValue(75);
            try (OutputStream stream = Files.newOutputStream(input)) {
                workbook.write(stream);
            }
        }
        assertEquals(2, StudentFiles.convert(input, output));
        assertEquals(List.of(HEADER,
                        "1,Ada,Smith,2000-01-01,Class3,65", "2,Ada,Smith,2010-12-31,Class3,85"),
                Files.readAllLines(output));
    }

    @Test
    void failedConversionPreservesEarlierOutputAndRemovesPartialFiles() throws Exception {
        Path input = folder.resolve("invalid.xlsx");
        Path output = folder.resolve("result.csv");
        Files.writeString(output, "earlier result");
        try (var workbook = new XSSFWorkbook(); OutputStream stream = Files.newOutputStream(input)) {
            workbook.createSheet().createRow(0).createCell(0).setCellValue("wrong");
            workbook.write(stream);
        }
        assertThrows(IllegalArgumentException.class, () -> StudentFiles.convert(input, output));
        assertEquals("earlier result", Files.readString(output));
        try (var files = Files.list(folder)) {
            assertEquals(2, files.count());
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    void invalidRecordCountPreservesExistingWorkbook(int count) throws Exception {
        Path output = Files.writeString(folder.resolve("generated.xlsx"), "previous result");
        assertThrows(IllegalArgumentException.class, () -> StudentFiles.generate(output, count));
        assertEquals("previous result", Files.readString(output));
    }

    @Test
    void minimumCountProducesOneStudentWithAnExcelDate() throws Exception {
        Path input = folder.resolve("generated.xlsx");
        StudentFiles.generate(input, 1);
        try (var workbook = new XSSFWorkbook(input.toFile())) {
            Sheet sheet = workbook.getSheetAt(0);
            assertEquals(1, workbook.getNumberOfSheets());
            assertEquals(2, sheet.getPhysicalNumberOfRows());
            Row row = sheet.getRow(1);
            assertEquals(1d, row.getCell(0).getNumericCellValue());
            assertTrue(row.getCell(1).getStringCellValue().matches("[A-Za-z]{3,8}"));
            assertTrue(row.getCell(2).getStringCellValue().matches("[A-Za-z]{3,8}"));
            assertTrue(DateUtil.isCellDateFormatted(row.getCell(3)));
            LocalDate birthday = row.getCell(3).getLocalDateTimeCellValue().toLocalDate();
            assertFalse(birthday.isBefore(LocalDate.of(2000, 1, 1)));
            assertFalse(birthday.isAfter(LocalDate.of(2010, 12, 31)));
            assertTrue(row.getCell(4).getStringCellValue().matches("Class[1-5]"));
            double score = row.getCell(5).getNumericCellValue();
            assertTrue(score >= 55 && score <= 75 && score == Math.rint(score));
        }
    }

    @Test
    void convertsMultipleSheetsInOrderAndIgnoresDisplayFormatting() throws Exception {
        Path input = folder.resolve("formatted.xlsx");
        Path output = folder.resolve("converted.csv");
        try (var workbook = new XSSFWorkbook(); var stream = Files.newOutputStream(input)) {
            Sheet first = workbook.createSheet("Students");
            addHeader(first);
            Row student = addStudent(first, 1, 1);
            var display = workbook.createCellStyle();
            display.setDataFormat(workbook.createDataFormat().getFormat("000000"));
            student.getCell(0).setCellStyle(display);
            student.getCell(3).setCellValue(LocalDate.of(2000, 2, 29));
            var dateDisplay = workbook.createCellStyle();
            dateDisplay.setDataFormat(workbook.createDataFormat().getFormat("dd/mm/yyyy"));
            student.getCell(3).setCellStyle(dateDisplay);
            student.getCell(5).setCellStyle(display);
            Sheet second = workbook.createSheet("More students");
            addHeader(second);
            Row next = addStudent(second, 1, 2);
            next.getCell(2).setCellValue("Abcdefgh");
            next.getCell(4).setCellValue("Class5");
            workbook.write(stream);
        }
        assertEquals(2, StudentFiles.convert(input, output));
        assertEquals(List.of(HEADER, "1,Ada,Smith,2000-02-29,Class3,70",
                "2,Ada,Abcdefgh,2005-05-23,Class5,70"), Files.readAllLines(output));
    }

    @Test
    void headerWithoutStudentsLeavesNoDownload() throws Exception {
        Path input = folder.resolve("empty.xlsx");
        Path output = folder.resolve("converted.csv");
        try (var workbook = new XSSFWorkbook(); var stream = Files.newOutputStream(input)) {
            addHeader(workbook.createSheet());
            workbook.write(stream);
        }
        assertThrows(IllegalArgumentException.class, () -> StudentFiles.convert(input, output));
        assertFalse(Files.exists(output));
    }

    private static Stream<Arguments> invalidCells() {
        return Stream.of(
                Arguments.of(0, 0, "studentId"),
                Arguments.of(0, 1.5, "studentId"),
                Arguments.of(0, 2147483648d, "studentId"),
                Arguments.of(1, "Ab", "firstName"),
                Arguments.of(2, "NineChars", "lastName"),
                Arguments.of(2, "Sm1th", "lastName"),
                Arguments.of(3, "1999-12-31", "DOB"),
                Arguments.of(3, "2011-01-01", "DOB"),
                Arguments.of(3, "2001-02-29", "DOB"),
                Arguments.of(3, 36526.5, "DOB"),
                Arguments.of(4, "Class6", "class"),
                Arguments.of(4, null, "class"),
                Arguments.of(5, 54, "score"),
                Arguments.of(5, 76, "score"),
                Arguments.of(5, 60.5, "score"),
                Arguments.of(5, "sixty", "score"));
    }

    @ParameterizedTest(name = "Reject column {0} value {1} on the second sheet")
    @MethodSource("invalidCells")
    void rejectsBadRowWithoutPublishingEarlierRows(int column, Object value, String expectedField) throws Exception {
        Path input = folder.resolve("invalid.xlsx");
        Path output = Files.writeString(folder.resolve("converted.csv"), "previous result");
        try (var workbook = new XSSFWorkbook(); var stream = Files.newOutputStream(input)) {
            Sheet first = workbook.createSheet();
            addHeader(first);
            addStudent(first, 1, 1);
            Sheet second = workbook.createSheet();
            addHeader(second);
            Row row = addStudent(second, 1, 2);
            var cell = row.getCell(column);
            if (value == null) {
                row.removeCell(cell);
            } else if (value instanceof Number number) {
                cell.setCellValue(number.doubleValue());
            } else {
                cell.setCellValue((String) value);
            }
            workbook.write(stream);
        }
        var error = assertThrows(IllegalArgumentException.class, () -> StudentFiles.convert(input, output));
        assertTrue(error.getMessage().contains("Worksheet 2, row 2"), error::getMessage);
        assertTrue(error.getMessage().contains(expectedField), error::getMessage);
        assertEquals("previous result", Files.readString(output));
    }

    private static void addHeader(Sheet sheet) {
        Row header = sheet.createRow(0);
        String[] names = HEADER.split(",");
        for (int i = 0; i < names.length; i++) {
            header.createCell(i).setCellValue(names[i]);
        }
    }

    private static Row addStudent(Sheet sheet, int rowNumber, int id) {
        Row row = sheet.createRow(rowNumber);
        row.createCell(0).setCellValue(id);
        row.createCell(1).setCellValue("Ada");
        row.createCell(2).setCellValue("Smith");
        row.createCell(3).setCellValue("2005-05-23");
        row.createCell(4).setCellValue("Class3");
        row.createCell(5).setCellValue(60);
        return row;
    }
}
