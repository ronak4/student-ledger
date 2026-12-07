package com.example.students.data;

import com.lowagie.text.Document;
import com.lowagie.text.DocumentException;
import com.lowagie.text.PageSize;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.PdfContentByte;
import com.lowagie.text.pdf.PdfWriter;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVPrinter;
import org.apache.poi.ss.SpreadsheetVersion;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;

final class ReportFiles {
    private static final List<String> HEADERS = List.of("studentId", "firstName", "lastName", "DOB", "class", "score");
    private static final float[] PDF_COLUMNS = {42, 118, 206, 298, 392, 482};
    private static final int ROWS_PER_PDF_PAGE = 49;

    private ReportFiles() {}

    static void csv(ResultSet rows, OutputStream out) throws SQLException, IOException {
        CSVPrinter csv = new CSVPrinter(new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8)),
                CSVFormat.RFC4180);
        csv.printRecord(HEADERS);
        while (rows.next()) {
            StudentData.Student student = StudentData.readStudent(rows);
            csv.printRecord(student.studentId(), student.firstName(), student.lastName(), student.dob(),
                    student.studentClass(), student.score());
        }
        csv.flush();
    }

    static void xlsx(ResultSet rows, OutputStream out) throws IOException, SQLException {
        try (SXSSFWorkbook workbook = new SXSSFWorkbook(128)) {
            workbook.setCompressTempFiles(true);
            CellStyle dateStyle = workbook.createCellStyle();
            dateStyle.setDataFormat(workbook.createDataFormat().getFormat("yyyy-mm-dd"));
            Sheet sheet = addSheet(workbook);
            int nextRow = 1;
            while (rows.next()) {
                if (nextRow == SpreadsheetVersion.EXCEL2007.getMaxRows()) {
                    sheet = addSheet(workbook);
                    nextRow = 1;
                }
                StudentData.Student student = StudentData.readStudent(rows);
                Row row = sheet.createRow(nextRow++);
                row.createCell(0).setCellValue(student.studentId());
                row.createCell(1).setCellValue(student.firstName());
                row.createCell(2).setCellValue(student.lastName());
                Cell dob = row.createCell(3);
                dob.setCellValue(student.dob());
                dob.setCellStyle(dateStyle);
                row.createCell(4).setCellValue(student.studentClass());
                row.createCell(5).setCellValue(student.score());
            }
            workbook.write(out);
        }
    }

    private static Sheet addSheet(SXSSFWorkbook workbook) {
        Sheet sheet = workbook.createSheet("Students " + (workbook.getNumberOfSheets() + 1));
        sheet.createFreezePane(0, 1);
        Row header = sheet.createRow(0);
        for (int col = 0; col < HEADERS.size(); col++) {
            sheet.setColumnWidth(col, 15 * 256);
            header.createCell(col).setCellValue(HEADERS.get(col));
        }
        return sheet;
    }

    static void pdf(ResultSet rows, OutputStream out) throws IOException, SQLException {
        Document document = new Document(PageSize.A4);
        try {
            PdfWriter writer = PdfWriter.getInstance(document, out);
            writer.setCloseStream(false);
            BaseFont regular = BaseFont.createFont(BaseFont.HELVETICA, BaseFont.WINANSI, false);
            BaseFont bold = BaseFont.createFont(BaseFont.HELVETICA_BOLD, BaseFont.WINANSI, false);
            document.addTitle("Student report");
            document.open();
            int page = 1;
            int rowsOnPage = 0;
            PdfContentByte canvas = beginPdfPage(writer, regular, bold, page);
            while (rows.next()) {
                if (rowsOnPage == ROWS_PER_PDF_PAGE) {
                    canvas.endText();
                    document.newPage();
                    canvas = beginPdfPage(writer, regular, bold, ++page);
                    rowsOnPage = 0;
                }
                StudentData.Student student = StudentData.readStudent(rows);
                float baseline = 735 - (rowsOnPage++ * 14);
                writePdfCell(canvas, 0, baseline, Long.toString(student.studentId()));
                writePdfCell(canvas, 1, baseline, student.firstName());
                writePdfCell(canvas, 2, baseline, student.lastName());
                writePdfCell(canvas, 3, baseline, student.dob().toString());
                writePdfCell(canvas, 4, baseline, student.studentClass());
                writePdfCell(canvas, 5, baseline, Integer.toString(student.score()));
            }
            if (rowsOnPage == 0) {
                writePdfCell(canvas, 0, 735, "No students match these filters.");
            }
            canvas.endText();
        } catch (DocumentException error) {
            throw new IOException("Unable to write the PDF report.", error);
        } finally {
            if (document.isOpen()) document.close();
        }
    }

    private static PdfContentByte beginPdfPage(PdfWriter writer, BaseFont regular, BaseFont bold, int page) {
        PdfContentByte canvas = writer.getDirectContent();
        canvas.beginText();
        canvas.setFontAndSize(bold, 17);
        writePdfCell(canvas, 0, 794, "Student report");
        canvas.setFontAndSize(regular, 9);
        writePdfCell(canvas, 0, 30, "Page " + page);
        canvas.setFontAndSize(bold, 10);
        String[] titles = {"Student ID", "First name", "Last name", "Date of birth", "Class", "Score"};
        for (int col = 0; col < titles.length; col++) {
            writePdfCell(canvas, col, 758, titles[col]);
        }
        canvas.setFontAndSize(regular, 10);
        return canvas;
    }

    private static void writePdfCell(PdfContentByte canvas, int column, float y, String value) {
        canvas.setTextMatrix(PDF_COLUMNS[column], y);
        canvas.showText(value);
    }
}
