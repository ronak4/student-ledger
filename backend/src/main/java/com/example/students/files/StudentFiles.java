package com.example.students.files;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.Iterator;
import java.util.Locale;
import java.util.concurrent.ThreadLocalRandom;

import javax.xml.parsers.ParserConfigurationException;
import org.apache.poi.openxml4j.exceptions.OpenXML4JException;
import org.apache.poi.openxml4j.opc.OPCPackage;
import org.apache.poi.openxml4j.opc.PackageAccess;
import org.apache.poi.ss.SpreadsheetVersion;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.util.XMLHelper;
import org.apache.poi.xssf.eventusermodel.XSSFReader;
import org.apache.poi.xssf.eventusermodel.XSSFSheetXMLHandler;
import org.apache.poi.xssf.model.SharedStrings;
import org.apache.poi.xssf.model.StylesTable;
import org.apache.poi.xssf.streaming.SXSSFSheet;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.apache.poi.xssf.usermodel.XSSFComment;
import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.XMLReader;
import org.xml.sax.helpers.DefaultHandler;

public final class StudentFiles {
    private static final String[] HEADERS = {"studentId", "firstName", "lastName", "DOB", "class", "score"};
    private static final String[] CLASSES = {"Class1", "Class2", "Class3", "Class4", "Class5"};
    private static final int ROWS_PER_SHEET = SpreadsheetVersion.EXCEL2007.getMaxRows() - 1;
    private static final LocalDate MIN_DOB = LocalDate.of(2000, 1, 1);
    private static final LocalDate MAX_DOB = LocalDate.of(2010, 12, 31);
    // Excel's 1900 date system uses this epoch for dates after its fictitious leap day.
    private static final long EXCEL_EPOCH_DAY = LocalDate.of(1899, 12, 30).toEpochDay();
    private static final long MAC_EPOCH_DAY = LocalDate.of(1904, 1, 1).toEpochDay();
    private static final int MIN_SERIAL = (int) (MIN_DOB.toEpochDay() - EXCEL_EPOCH_DAY);
    private static final int MAX_SERIAL = (int) (MAX_DOB.toEpochDay() - EXCEL_EPOCH_DAY);

    private StudentFiles() {}

    public static void generate(Path output, int records) throws IOException {
        if (records < 1) {
            throw new IllegalArgumentException("Record count must be a positive integer.");
        }
        writeResult(output, temporary -> {
            try (SXSSFWorkbook workbook = new SXSSFWorkbook(128)) {
                workbook.setCompressTempFiles(true);
                CellStyle dateStyle = workbook.createCellStyle();
                dateStyle.setDataFormat(workbook.createDataFormat().getFormat("yyyy-mm-dd"));
                ThreadLocalRandom random = ThreadLocalRandom.current();
                SXSSFSheet sheet = null;
                for (int index = 0; index < records; index++) {
                    int rowIndex = index % ROWS_PER_SHEET;
                    if (rowIndex == 0) {
                        sheet = newSheet(workbook);
                    }
                    Row row = sheet.createRow(rowIndex + 1);
                    row.createCell(0).setCellValue(index + 1);
                    row.createCell(1).setCellValue(randomName(random));
                    row.createCell(2).setCellValue(randomName(random));
                    var dob = row.createCell(3);
                    dob.setCellValue(random.nextInt(MIN_SERIAL, MAX_SERIAL + 1));
                    dob.setCellStyle(dateStyle);
                    row.createCell(4).setCellValue(CLASSES[random.nextInt(CLASSES.length)]);
                    row.createCell(5).setCellValue(random.nextInt(55, 76));
                }
                try (OutputStream stream = Files.newOutputStream(temporary)) {
                    workbook.write(stream);
                }
            }
            return null;
        });
    }

    private static SXSSFSheet newSheet(SXSSFWorkbook workbook) {
        int number = workbook.getNumberOfSheets() + 1;
        SXSSFSheet sheet = workbook.createSheet(number == 1 ? "Students" : "Students " + number);
        sheet.createFreezePane(0, 1);
        sheet.setDefaultColumnWidth(14);
        Row headers = sheet.createRow(0);
        for (int i = 0; i < HEADERS.length; i++) {
            headers.createCell(i).setCellValue(HEADERS[i]);
        }
        return sheet;
    }

    private static String randomName(ThreadLocalRandom random) {
        char[] letters = new char[random.nextInt(3, 9)];
        letters[0] = (char) ('A' + random.nextInt(26));
        for (int i = 1; i < letters.length; i++) {
            letters[i] = (char) ('a' + random.nextInt(26));
        }
        return new String(letters);
    }

    public static long convert(Path input, Path output) throws IOException {
        return writeResult(output, temporary -> {
            try (OPCPackage workbook = OPCPackage.open(input.toFile(), PackageAccess.READ);
                 BufferedWriter csv = Files.newBufferedWriter(temporary, StandardCharsets.UTF_8)) {
                XSSFReader reader = new XSSFReader(workbook);
                reader.setUseReadOnlySharedStringsTable(true);
                SharedStrings strings = reader.getSharedStringsTable();
                StylesTable styles = reader.getStylesTable();
                long epoch = dateEpoch(reader);
                XMLReader parser = XMLHelper.newXMLReader();
                Iterator<InputStream> sheets = reader.getSheetsData();
                csv.write(String.join(",", HEADERS));
                csv.newLine();
                long total = 0;
                for (int sheet = 1; sheets.hasNext(); sheet++) {
                    try (InputStream data = sheets.next()) {
                        CsvRows rows = new CsvRows(csv, epoch, sheet);
                        // The column definitions supply our types. Raw numbers preserve
                        // dates and IDs independently of the workbook's display locale.
                        parser.setContentHandler(new XSSFSheetXMLHandler(
                                styles, null, strings, rows, new RawNumbers(), false));
                        parser.parse(new InputSource(data));
                        if (!rows.hasHeader) {
                            throw new IllegalArgumentException("Missing header in worksheet " + sheet + ".");
                        }
                        total += rows.count;
                    }
                }
                if (total == 0) {
                    throw new IllegalArgumentException("The workbook contains no student records.");
                }
                return total;
            } catch (UncheckedIOException ex) {
                throw ex.getCause();
            } catch (OpenXML4JException | SAXException | ParserConfigurationException ex) {
                throw new IllegalArgumentException("Cannot read this Excel workbook.", ex);
            }
        });
    }

    private static long dateEpoch(XSSFReader reader)
            throws IOException, OpenXML4JException, SAXException, ParserConfigurationException {
        boolean[] use1904 = {false};
        XMLReader parser = XMLHelper.newXMLReader();
        parser.setContentHandler(new DefaultHandler() {
            @Override
            public void startElement(String uri, String local, String qualified, Attributes attrs) {
                if ("workbookPr".equals(local)) {
                    String flag = attrs.getValue("date1904");
                    use1904[0] = "1".equals(flag) || "true".equalsIgnoreCase(flag);
                }
            }
        });
        try (InputStream xml = reader.getWorkbookData()) {
            parser.parse(new InputSource(xml));
        }
        return use1904[0] ? MAC_EPOCH_DAY : EXCEL_EPOCH_DAY;
    }

    private static class RawNumbers extends DataFormatter {
        private RawNumbers() {
            super(Locale.ROOT);
        }

        @Override
        public String formatRawCellContents(double value, int index, String format) {
            return value == (long) value ? Long.toString((long) value) : Double.toString(value);
        }
    }

    private static final class CsvRows implements XSSFSheetXMLHandler.SheetContentsHandler {
        private final BufferedWriter csv;
        private final long epoch;
        private final int sheet;
        private final String[] cells = new String[HEADERS.length];
        private int row;
        private int nextColumn;
        private long count;
        private boolean hasHeader;

        private CsvRows(BufferedWriter csv, long epoch, int sheet) {
            this.csv = csv;
            this.epoch = epoch;
            this.sheet = sheet;
        }

        @Override
        public void startRow(int rowNum) {
            row = rowNum + 1;
            nextColumn = 0;
            Arrays.fill(cells, null);
        }

        @Override
        public void cell(String reference, String value, XSSFComment comment) {
            int column = nextColumn;
            if (reference != null) {
                column = reference.charAt(0) - 'A';
                if (reference.length() < 2 || !Character.isDigit(reference.charAt(1))) {
                    throw invalid("unexpected column " + reference);
                }
            }
            if (column < 0 || column >= cells.length || cells[column] != null) {
                throw invalid("expected six distinct columns");
            }
            cells[column] = value;
            nextColumn = column + 1;
        }

        @Override
        public void endRow(int rowNum) {
            if (!hasHeader) {
                if (row != 1 || !Arrays.equals(HEADERS, cells)) {
                    throw invalid("expected header " + String.join(", ", HEADERS));
                }
                hasHeader = true;
                return;
            }
            int id = integer(cells[0], "studentId", 1, Integer.MAX_VALUE);
            if (!validName(cells[1]) || !validName(cells[2])) {
                throw invalid("firstName and lastName must contain 3 to 8 letters");
            }
            String birthDate = date(cells[3]);
            if (!Arrays.asList(CLASSES).contains(cells[4])) {
                throw invalid("class must be Class1 through Class5");
            }
            int score = integer(cells[5], "score", 55, 75);
            // Every field has been restricted to letters, digits or ISO date hyphens.
            try {
                csv.write(id + "," + cells[1] + "," + cells[2] + "," + birthDate + "," + cells[4] + "," + (score + 10));
                csv.newLine();
            } catch (IOException ex) {
                throw new UncheckedIOException(ex);
            }
            count++;
        }

        private boolean validName(String value) {
            if (value == null || value.length() < 3 || value.length() > 8) {
                return false;
            }
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                if (!(c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z')) {
                    return false;
                }
            }
            return true;
        }

        private int integer(String value, String field, int min, int max) {
            if (value != null && !value.isBlank()) {
                try {
                    double number = Double.parseDouble(value);
                    if (number >= min && number <= max && number == (int) number) {
                        return (int) number;
                    }
                } catch (NumberFormatException ignored) {
                    // Return the same row-specific message for all invalid numbers.
                }
            }
            throw invalid(field + " must be an integer from " + min + " to " + max);
        }

        private String date(String value) {
            if (value != null && !value.isBlank()) {
                try {
                    LocalDate parsed;
                    if (value.indexOf('-') >= 0) {
                        parsed = LocalDate.parse(value);
                    } else {
                        double serial = Double.parseDouble(value);
                        if (serial != (int) serial || serial < 0 || serial > MAX_SERIAL) {
                            throw invalid("invalid date serial for DOB");
                        }
                        parsed = LocalDate.ofEpochDay(epoch + (int) serial);
                    }
                    if (!parsed.isBefore(MIN_DOB) && !parsed.isAfter(MAX_DOB)) {
                        return parsed.toString();
                    }
                } catch (NumberFormatException | DateTimeParseException ignored) {
                    // Include the worksheet and row number in the error below.
                }
            }
            throw invalid("DOB must be a date from " + MIN_DOB + " through " + MAX_DOB);
        }

        private IllegalArgumentException invalid(String message) {
            return new IllegalArgumentException("Worksheet " + sheet + ", row " + row + ": " + message + ".");
        }
    }

    @FunctionalInterface
    private interface WriteFile<T> {
        T write(Path path) throws IOException;
    }

    private static <T> T writeResult(Path output, WriteFile<T> operation) throws IOException {
        Path destination = output.toAbsolutePath();
        Files.createDirectories(destination.getParent());
        Path temporary = Files.createTempFile(destination.getParent(), ".students-", ".part");
        try {
            T result = operation.write(temporary);
            try {
                Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING);
            }
            return result;
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
