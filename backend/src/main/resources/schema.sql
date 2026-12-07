CREATE TABLE IF NOT EXISTS students (
    student_id bigint PRIMARY KEY CHECK (student_id > 0),
    first_name varchar(8) NOT NULL CHECK (first_name ~ '^[A-Za-z]{3,8}$'),
    last_name varchar(8) NOT NULL CHECK (last_name ~ '^[A-Za-z]{3,8}$'),
    dob date NOT NULL CHECK (dob BETWEEN DATE '2000-01-01' AND DATE '2010-12-31'),
    student_class varchar(6) NOT NULL CHECK (student_class IN ('Class1', 'Class2', 'Class3', 'Class4', 'Class5')),
    score smallint NOT NULL CHECK (score BETWEEN 0 AND 100)
);

CREATE INDEX IF NOT EXISTS students_class_id_idx ON students (student_class, student_id);
