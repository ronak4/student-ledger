"""Exercise the running application with Python 3.9+ and its standard library."""
import argparse
import csv
import datetime as dt
import json
import re
import shutil
import sys
import tempfile
import time
import uuid
import xml.etree.ElementTree as ET
import zipfile
from collections import Counter
from pathlib import Path
from urllib.parse import urlencode
from urllib.request import Request, urlopen

HEADERS = ["studentId", "firstName", "lastName", "DOB", "class", "score"]
NAME = re.compile(r"[A-Za-z]{3,8}")
CLASSES = {f"Class{i}" for i in range(1, 6)}
XML = "{http://schemas.openxmlformats.org/spreadsheetml/2006/main}"
EXCEL_EPOCH = dt.date(1899, 12, 30)
CHUNK = 1024 * 1024


def require(condition, message):
    if not condition:
        raise ValueError(message)


def json_request(url, body=None):
    data = None if body is None else json.dumps(body).encode()
    request = Request(url, data=data, headers={"Content-Type": "application/json"})
    with urlopen(request, timeout=120) as response:
        return json.load(response)


def upload(url, path):
    boundary = uuid.uuid4().hex
    prefix = (
        f"--{boundary}\r\n"
        f'Content-Disposition: form-data; name="file"; filename="{path.name}"\r\n'
        "Content-Type: application/octet-stream\r\n\r\n"
    ).encode()
    suffix = f"\r\n--{boundary}--\r\n".encode()

    def chunks():
        yield prefix
        with path.open("rb") as file:
            yield from iter(lambda: file.read(CHUNK), b"")
        yield suffix

    request = Request(url, data=chunks(), headers={
        "Content-Type": f"multipart/form-data; boundary={boundary}",
        "Content-Length": str(len(prefix) + path.stat().st_size + len(suffix)),
    })
    with urlopen(request, timeout=300) as response:
        return json.load(response)


def wait_for_job(base, stage, job, count):
    print(f"{stage} job {job['id']}", flush=True)
    deadline = time.monotonic() + 3600
    while job["status"] in ("QUEUED", "RUNNING"):
        require(time.monotonic() < deadline, f"{stage} job timed out")
        time.sleep(1)
        job = json_request(f"{base}/api/jobs/{job['id']}")
    require(job["status"] == "COMPLETED", f"{stage} failed: {job['error']}")
    require(job["processedRows"] == count, f"Wrong {stage} job row count: {job['processedRows']}")
    elapsed = job["elapsedMillis"]
    print(f"{stage}: {count:,} rows in {elapsed / 60000:.4f} min ({elapsed} ms)", flush=True)
    return job


def download(base, endpoint, path):
    with urlopen(base + endpoint, timeout=300) as response, path.open("wb") as file:
        shutil.copyfileobj(response, file, CHUNK)
    print(f"Downloaded {path.name} ({path.stat().st_size:,} bytes)", flush=True)


def headings(row, kind):
    require(row == HEADERS, f"Unexpected {kind} headers: {row}")


def workbook_rows(path):
    """Read the numeric and inline string cells produced by this application's generator."""
    with zipfile.ZipFile(path) as book:
        sheets = [p for p in book.namelist() if re.fullmatch(r"xl/worksheets/sheet\d+\.xml", p)]
        sheets.sort(key=lambda p: int(re.search(r"(\d+)\.xml", p).group(1)))
        require(sheets, "Workbook has no worksheets")
        for sheet in sheets:
            with book.open(sheet) as data:
                sheet_data = None
                header = True
                for event, element in ET.iterparse(data, events=("start", "end")):
                    if event == "start" and element.tag == XML + "sheetData":
                        sheet_data = element
                    elif event == "end" and element.tag == XML + "row":
                        row = ["".join(cell.itertext()).strip() for cell in element]
                        if header:
                            headings(row, sheet)
                            header = False
                        else:
                            yield row
                        sheet_data.clear()
                require(not header, f"Missing header in {sheet}")


def report(base, **filters):
    return json_request(f"{base}/api/students?{urlencode(filters)}")


def verify_files(workbook, converted, exported, count):
    samples = {}
    class_counts = Counter()
    sample_ids = {1, max(1, count // 2), count}
    # Serial-to-ISO conversion is identical for all students with the same DOB.
    dates = {
        (day - EXCEL_EPOCH).days: day.isoformat()
        for offset in range((dt.date(2010, 12, 31) - dt.date(2000, 1, 1)).days + 1)
        for day in [dt.date(2000, 1, 1) + dt.timedelta(days=offset)]
    }
    with converted.open(encoding="utf-8", newline="") as c, exported.open(encoding="utf-8", newline="") as d:
        csv_rows, db_rows = csv.reader(c), csv.reader(d)
        headings(next(csv_rows, None), "converted CSV")
        headings(next(db_rows, None), "database export")
        seen = 0
        for seen, xls in enumerate(workbook_rows(workbook), start=1):
            require(len(xls) == 6, f"Excel row {seen} has an invalid width")
            student_id, first, last, serial, group, score = xls
            require(float(student_id) == seen, f"Wrong Excel student ID at {seen}")
            require(NAME.fullmatch(first) and NAME.fullmatch(last), f"Invalid student name at {seen}")
            require(group in CLASSES, f"Invalid class at {seen}")
            birthday = dates.get(float(serial))
            require(birthday is not None, f"Invalid Excel DOB at {seen}")
            excel_score = float(score)
            require(excel_score.is_integer() and 55 <= excel_score <= 75, f"Invalid Excel score at {seen}")
            excel_score = int(excel_score)
            fields = [str(seen), first, last, birthday, group]
            require(next(csv_rows, None) == fields + [str(excel_score + 10)], f"CSV mismatch at student {seen}")
            require(next(db_rows, None) == fields + [str(excel_score + 5)], f"Database mismatch at student {seen}")
            class_counts[group] += 1
            if seen in sample_ids:
                samples[seen] = dict(studentId=seen, firstName=first, lastName=last, dob=birthday,
                                     studentClass=group, score=excel_score + 5)
                print(f"Student {seen}: {first} {last}, {birthday}, {group}, "
                      f"scores {excel_score} / {excel_score + 10} / {excel_score + 5}", flush=True)
        require(seen == count, f"Expected {count} Excel students, found {seen}")
        require(next(csv_rows, None) is None, "Converted CSV contains extra rows")
    return samples, class_counts


def verify_reports(base, samples, counts, count, had_existing):
    total = report(base, size=1)["totalElements"]
    require(total >= count if had_existing else total == count, f"Unexpected database total {total}")
    for student_id, sample in samples.items():
        found = report(base, studentId=student_id)
        require(found["content"] == [sample] and found["totalElements"] == 1, "Exact ID query failed")
        match = report(base, studentId=student_id, studentClass=sample["studentClass"])
        require(match["content"] == [sample], "Combined filter failed")
        other = next(group for group in sorted(CLASSES) if group != sample["studentClass"])
        require(report(base, studentId=student_id, studentClass=other)["totalElements"] == 0,
                "Combined filter returned an unrelated class")
    if not had_existing:
        require(report(base, studentId=count + 1)["totalElements"] == 0, "Expected an empty ID search")
    for group in sorted(CLASSES):
        group_page = report(base, studentClass=group, size=2)
        observed = group_page["totalElements"]
        require(observed >= counts[group] if had_existing else observed == counts[group], f"Wrong {group} count")
        require(all(item["studentClass"] == group for item in group_page["content"]), "Class filter failed")
        if observed > 2:
            next_page = report(base, studentClass=group, size=2, page=1)
            require(group_page["content"][-1]["studentId"] < next_page["content"][0]["studentId"],
                    "Pagination repeated or reordered a student")
    print(f"Report contains {total:,} students. Verified ID search, class counts and pagination.", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base-url", default="http://localhost:8080")
    parser.add_argument("--count", type=int, default=1_000_000)
    parser.add_argument("--allow-existing", action="store_true",
                        help="allow overwriting existing student IDs 1 through count")
    parser.add_argument("--generation-id", type=uuid.UUID, help="reuse a generation job already started on this API")
    args = parser.parse_args()
    require(args.count > 0, "Count must be positive")
    base = args.base_url.rstrip("/")
    existing = report(base, size=1)["totalElements"]
    require(not existing or args.allow_existing,
            f"Database contains {existing:,} students. Run against an empty test database or pass --allow-existing.")
    jobs = f"{base}/api/jobs"
    with tempfile.TemporaryDirectory(prefix="student-practical-") as folder:
        temp = Path(folder)
        workbook, converted, exported = temp / "generated.xlsx", temp / "converted.csv", temp / "database.csv"
        generation = (json_request(f"{jobs}/{args.generation_id}") if args.generation_id
                      else json_request(jobs + "/generate", {"count": args.count}))
        generation = wait_for_job(base, "Generation", generation, args.count)
        download(base, generation["downloadUrl"], workbook)
        conversion = wait_for_job(base, "Conversion", upload(jobs + "/convert", workbook), args.count)
        download(base, conversion["downloadUrl"], converted)
        # Repeat the empty-database check immediately before the only write to student records.
        require(args.allow_existing or report(base, size=1)["totalElements"] == 0,
                "Another process populated the database during file generation. Import cancelled.")
        wait_for_job(base, "Import", upload(jobs + "/import", converted), args.count)
        download(base, "/api/students/export/csv", exported)
        samples, counts = verify_files(workbook, converted, exported, args.count)
        verify_reports(base, samples, counts, args.count, existing > 0)
    print(f"Verified all six fields across all three stages for {args.count:,} students.", flush=True)


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, KeyError) as error:
        sys.exit(f"Verification failed: {error}")
