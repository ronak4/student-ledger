package com.example.students.data;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.postgresql.ds.PGSimpleDataSource;

import java.sql.Connection;
import java.sql.Statement;
import java.util.UUID;

abstract class PostgresSchemaTest {
    final PGSimpleDataSource database = new PGSimpleDataSource();
    String schema;

    @BeforeEach
    void createSchema() throws Exception {
        database.setURL(System.getenv("STUDENT_TEST_JDBC_URL"));
        String name = "student_test_" + UUID.randomUUID().toString().replace("-", "");
        try (Connection connection = database.getConnection(); Statement setup = connection.createStatement()) {
            setup.execute("CREATE SCHEMA " + name);
            schema = name;
        }
        database.setCurrentSchema(schema);
    }

    @AfterEach
    void dropOwnSchema() throws Exception {
        if (schema == null) return;
        try (Connection connection = database.getConnection(); Statement ddl = connection.createStatement()) {
            ddl.execute("DROP SCHEMA " + schema + " CASCADE");
        }
    }
}
