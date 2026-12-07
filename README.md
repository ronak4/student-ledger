# Student Ledger

Student Ledger is the Java and Angular full-stack practical. It generates student records in Excel, converts an uploaded workbook to CSV, imports the uploaded CSV into PostgreSQL, and provides a searchable report with Excel, CSV and PDF exports.

## Run on GitHub

[Open Student Ledger in GitHub Codespaces](https://codespaces.new/ronak4/student-ledger)

Select **Create codespace** and wait for the containers to start. In the **Ports** tab, open **Student Ledger** on port **80**. This opens the Angular interface and connects it to Spring Boot and PostgreSQL in the same codespace. Each new codespace starts with an empty database. Generate and import a small workbook to try the report, or enter 1,000,000 for the assessment run.

The repository contains the [Spring Boot backend](backend/) and [Angular frontend](frontend/). On each push, [GitHub Actions](https://github.com/ronak4/student-ledger/actions/workflows/verify.yml) starts the complete application, checks a 100-student round trip through the web endpoint, and runs the backend and browser test suites.

## Run locally with Docker

From this directory, start Docker Desktop or Docker Engine with Compose and run:

```sh
docker compose up --build -d
```

Open [Student Ledger](http://localhost:4200). The UI, API and database listen on the local machine. The API is also available on port 8080 and PostgreSQL on port 55432. To choose different host ports, set `APP_PORT`, `API_PORT` or `DB_PORT` before running Compose. To stop the stack and retain its data, run `docker compose down`.

The Linux container writes generated workbooks and CSVs to `/var/log/applications/API/dataprocessing` in the persistent `student-files` volume. Both files are downloadable in the UI. To also keep them at the assessment's Windows host path, run these PowerShell commands from the project directory:

```powershell
$env:STUDENT_OUTPUT_MOUNT = 'C:/var/log/applications/API/dataprocessing'
New-Item -ItemType Directory -Force -Path $env:STUDENT_OUTPUT_MOUNT
docker compose up --build -d
```

## Process a dataset

1. On **Data processing**, enter the number of students, select **Generate Excel**, then download the completed workbook. The acceptance case uses 1,000,000 data rows plus the header.
2. Select that workbook under **Convert Excel to CSV**, run the conversion, then download the CSV. The converter preserves the student fields, writes birth dates as `YYYY-MM-DD`, and adds 10 to the Excel score.
3. Select the CSV under **Import into PostgreSQL** and run the import. A successful job shows the processed row count and elapsed time. Importing the same file again updates matching student IDs. IDs absent from the incoming file stay in the database.
4. Open **Student report**. Search by exact student ID, select a class or combine the two. Exports include all rows that match the applied filters across pages, in student ID order.

### Database score rule

The assessment's upload paragraph gives two different results. This implementation follows its explicit formula, **database score = original Excel score + 5**. Since the CSV already added 10, the database import subtracts 5 from the incoming score. For example, a generated score of **60** becomes **70** in CSV and **65** in PostgreSQL. Generated scores are 55–75, CSV scores are 65–85, and database scores are 60–80. The transformation is defined by `CSV_TO_DATABASE_SCORE_DELTA` in `StudentData.java`.

### Student fields

The file headers are `studentId,firstName,lastName,DOB,class,score`. IDs start at 1 and increment by one. Each name contains 3–8 random letters. Birth dates range from 2000-01-01 through 2010-12-31 inclusive. Class is one of `Class1` through `Class5`. Generation uses a date-formatted numeric cell for DOB so Excel recognizes it as a date.

## How the implementation works

- **Excel and CSV.** Apache POI's SXSSF writer keeps a window of rows in memory. The SAX-based reader processes one worksheet row at a time. Files become available after a successful write.
- **Imports.** PostgreSQL `COPY` loads a transaction-local staging table. The import checks the header, enforces the data constraints and merges records by student ID. A failed import rolls back the whole file.
- **Jobs.** Generation, conversion and import run on a background worker. The UI polls the job ID and can resume polling after a page refresh. One processing job runs at a time, with room for four queued jobs. Processing times exclude upload, queue and download time. The latest 200 job statuses are available until the API restarts. Output files and student data persist in their volumes.
- **Reports.** Filters, row counts and pagination run in PostgreSQL. Exports read the filtered result using a database cursor. CSV rows, Excel row windows and PDF pages are written incrementally.

## Develop locally

The backend uses **Java 17**, **Spring Boot 3.4.5** and Maven. The frontend uses **Angular 18.2**. The Compose database uses **PostgreSQL 16**.

Start only the database with `docker compose up -d db`. To run the backend directly in PowerShell:

```powershell
cd backend
$env:DATABASE_URL = 'jdbc:postgresql://localhost:55432/students'
mvn spring-boot:run
```

The development database user and password both default to `students`. Override credentials with `POSTGRES_USER` and `POSTGRES_PASSWORD` for a separately configured database. A native Windows backend defaults to `C:\var\log\applications\API\dataprocessing`. Set `STUDENT_DATA_DIR` to override the native output directory.

In a second terminal with Node.js 22.12 or later in the 22.x series:

```sh
cd frontend
npm ci
npm start
```

The Angular development server proxies `/api` to the backend on port 8080. Run `npm run build` for the production bundle.

## Run the edge-case tests

With Docker Compose and Python 3.9+ installed, run the suite from the project directory.

```sh
python scripts/run_tests.py
```

The runner builds the test images, starts a disposable PostgreSQL 16 database, and runs JUnit and headless Chromium. It returns a nonzero exit code if either suite fails and removes the test containers afterward. The development application can stay running.

- **Backend only.** Run `python scripts/run_tests.py backend`. Tests exercise malformed uploads, both Excel date systems, score and field boundaries, queue saturation and recovery, transaction rollback, repeat imports, and the contents of filtered and empty exports.
- **Browser only.** Run `python scripts/run_tests.py browser`. Playwright drives Angular with controlled API responses to check loading, rejection, retry, job recovery after a refresh, filters, pagination and downloads.
- **Native browser tests.** In `frontend`, run `npm ci`, `npx playwright install chromium`, then `npm test`. The tests start their own Angular server on port 4319.
- **Native Java tests.** Run `mvn test` from `backend` for the workbook, controller and worker tests. To include PostgreSQL integration tests, set `STUDENT_TEST_JDBC_URL` to a PostgreSQL 16 test connection URL with credentials and run `mvn "-Dtest=*Test,*IT" test`. The database tests use temporary schemas. The Compose runner supplies this URL automatically.

The million-row benchmark below is a separate acceptance run.

## Acceptance results

Measured on December 7, 2026, using the Docker Compose stack, Java 17 with a 768 MiB maximum heap, and PostgreSQL 16. Each timing covers the server job from worker start to file completion or database commit.

| Task | Status | Rows | Elapsed time | Minutes |
| --- | --- | ---: | ---: | ---: |
| Generate Excel | Done | 1,000,000 | 6.545 s | 0.1091 |
| Convert Excel to CSV | Done | 1,000,000 | 5.000 s | 0.0833 |
| Import CSV into PostgreSQL | Done | 1,000,000 | 9.710 s | 0.1618 |
| Student report | Done | 1,000,000 searchable | Not applicable | Not applicable |

The acceptance run downloaded the generated workbook, uploaded it for conversion, and uploaded the resulting CSV. It compared all six fields for every student against the database report. Student 1,000,000 had scores of 58 in Excel, 68 in CSV, and 63 in PostgreSQL. Checks also covered all five class totals, exact ID search, combined filters, missing IDs and pagination. The browser workflow was exercised on desktop and mobile layouts, including downloads in all three report formats.

Unfiltered exports also completed on the million-student dataset. CSV took 1.26 s, Excel took 9.06 s, and PDF took 3.16 s. The CSV and workbook each contained one header and 1,000,000 data rows. The PDF contained 20,409 pages.

To rerun the benchmark on an empty test database, start the application and run this from the project directory with Python 3.9 or later:

```sh
python scripts/verify_pipeline.py
```

Use `--count 100` for a quick run. The script downloads artifacts to a temporary directory and verifies them before cleanup. To intentionally replace matching student IDs on a populated test database, pass `--allow-existing`.
