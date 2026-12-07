package com.example.students.data;

import org.postgresql.PGConnection;
import org.springframework.stereotype.Service;

import javax.sql.DataSource;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

@Service
public class StudentData {
    private static final String COLUMNS = "student_id, first_name, last_name, dob, student_class, score";
    // The brief's explicit formula is database = Excel + 5. The incoming CSV already added 10.
    private static final int CSV_TO_DATABASE_SCORE_DELTA = -5;
    private static final String CREATE_STAGE = """
            CREATE TEMPORARY TABLE incoming_students (
                "studentId" bigint PRIMARY KEY,
                "firstName" varchar(8) NOT NULL,
                "lastName" varchar(8) NOT NULL,
                "DOB" date NOT NULL,
                class varchar(6) NOT NULL,
                score smallint NOT NULL CHECK (score BETWEEN 65 AND 85)
            ) ON COMMIT DROP
            """;
    private static final String MERGE = """
            INSERT INTO students (student_id, first_name, last_name, dob, student_class, score)
            SELECT "studentId", "firstName", "lastName", "DOB", class, score + ?
            FROM incoming_students ORDER BY "studentId"
            ON CONFLICT (student_id) DO UPDATE SET
                first_name = EXCLUDED.first_name, last_name = EXCLUDED.last_name,
                dob = EXCLUDED.dob, student_class = EXCLUDED.student_class, score = EXCLUDED.score
            WHERE (students.first_name, students.last_name, students.dob, students.student_class, students.score)
                  IS DISTINCT FROM
                  (EXCLUDED.first_name, EXCLUDED.last_name, EXCLUDED.dob, EXCLUDED.student_class, EXCLUDED.score)
            """;

    public record Student(long studentId, String firstName, String lastName, LocalDate dob,
                          String studentClass, int score) {}
    public record StudentPage(List<Student> content, long totalElements, int page, int size) {}

    private final DataSource database;

    public StudentData(DataSource database) {
        this.database = database;
    }

    public long importCsv(Path input) throws SQLException, IOException {
        try (Connection connection = database.getConnection();
             BufferedInputStream file = new BufferedInputStream(Files.newInputStream(input))) {
            skipUtf8Bom(file);
            connection.setAutoCommit(false);
            try {
                try (Statement ddl = connection.createStatement()) {
                    ddl.execute(CREATE_STAGE);
                }
                long rows = connection.unwrap(PGConnection.class).getCopyAPI().copyIn(
                        "COPY incoming_students FROM STDIN WITH (FORMAT csv, HEADER MATCH, ENCODING 'UTF8')", file);
                if (rows == 0) {
                    throw new IllegalArgumentException("The CSV must contain at least one student.");
                }
                try (PreparedStatement merge = connection.prepareStatement(MERGE)) {
                    merge.setInt(1, CSV_TO_DATABASE_SCORE_DELTA);
                    merge.executeUpdate();
                }
                connection.commit();
                return rows;
            } catch (SQLException error) {
                connection.rollback();
                throwIfInvalidCsv(error);
                throw error;
            } catch (IOException | RuntimeException error) {
                connection.rollback();
                throw error;
            }
        }
    }

    private static void skipUtf8Bom(BufferedInputStream file) throws IOException {
        file.mark(3);
        if (file.read() != 0xef || file.read() != 0xbb || file.read() != 0xbf) {
            file.reset();
        }
    }

    private static void throwIfInvalidCsv(SQLException error) {
        String state = error.getSQLState();
        if ("23505".equals(state)) {
            throw new IllegalArgumentException("The CSV contains a duplicate student ID.", error);
        }
        if (state != null && (state.startsWith("22") || state.startsWith("23"))) {
            throw new IllegalArgumentException("Invalid CSV. Check the six headers, column order, field values and score range (65–85).", error);
        }
    }

    public StudentPage page(Long studentId, String studentClass, int page, int size) throws SQLException {
        if (page < 0 || size < 1 || size > 500) {
            throw new IllegalArgumentException("Page must be zero or greater and page size must be from 1 to 500.");
        }
        Filter filter = new Filter(studentId, studentClass);
        try (Connection connection = database.getConnection()) {
            // Both queries must see the same data even if another user completes an import.
            connection.setReadOnly(true);
            connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            connection.setAutoCommit(false);
            long total;
            try (PreparedStatement count = connection.prepareStatement("SELECT count(*) FROM students" + filter.where())) {
                filter.bind(count);
                try (ResultSet result = count.executeQuery()) {
                    result.next();
                    total = result.getLong(1);
                }
            }
            List<Student> students = new ArrayList<>(size);
            try (PreparedStatement query = connection.prepareStatement(filter.select() + " LIMIT ? OFFSET ?")) {
                int index = filter.bind(query);
                query.setInt(index++, size);
                query.setLong(index, (long) page * size);
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) {
                        students.add(readStudent(rows));
                    }
                }
            }
            connection.commit();
            return new StudentPage(students, total, page, size);
        }
    }

    public void export(String format, Long studentId, String studentClass, OutputStream out) throws SQLException, IOException {
        String type = format == null ? "" : format.toLowerCase(Locale.ROOT);
        if (!List.of("xlsx", "excel", "csv", "pdf").contains(type)) {
            throw new IllegalArgumentException("Choose an XLSX, CSV or PDF export.");
        }
        Filter filter = new Filter(studentId, studentClass);
        try (Connection connection = database.getConnection()) {
            connection.setReadOnly(true);
            // pgJDBC fetches results in cursor-sized batches only with auto-commit disabled.
            connection.setAutoCommit(false);
            try (PreparedStatement query = connection.prepareStatement(filter.select())) {
                filter.bind(query);
                query.setFetchSize(1_000);
                try (ResultSet rows = query.executeQuery()) {
                    switch (type) {
                        case "csv" -> ReportFiles.csv(rows, out);
                        case "pdf" -> ReportFiles.pdf(rows, out);
                        default -> ReportFiles.xlsx(rows, out);
                    }
                }
            }
            connection.commit();
        }
    }

    static Student readStudent(ResultSet rows) throws SQLException {
        return new Student(rows.getLong(1), rows.getString(2), rows.getString(3), rows.getObject(4, LocalDate.class),
                rows.getString(5), rows.getInt(6));
    }

    private record Filter(Long id, String studentClass) {
        Filter {
            if (id != null && id < 1) {
                throw new IllegalArgumentException("Student ID must be positive.");
            }
            if (studentClass != null && studentClass.isBlank()) {
                studentClass = null;
            }
            if (studentClass != null && !studentClass.matches("Class[1-5]")) {
                throw new IllegalArgumentException("Choose a class from Class1 through Class5.");
            }
        }

        String where() {
            List<String> filters = new ArrayList<>(2);
            if (id != null) filters.add("student_id = ?");
            if (studentClass != null) filters.add("student_class = ?");
            return filters.isEmpty() ? "" : " WHERE " + String.join(" AND ", filters);
        }

        String select() {
            return "SELECT " + COLUMNS + " FROM students" + where() + " ORDER BY student_id";
        }

        int bind(PreparedStatement query) throws SQLException {
            int index = 1;
            if (id != null) query.setLong(index++, id);
            if (studentClass != null) query.setString(index++, studentClass);
            return index;
        }
    }
}
