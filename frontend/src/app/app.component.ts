import { DecimalPipe } from '@angular/common';
import { HttpClient, HttpErrorResponse, HttpParams } from '@angular/common/http';
import { Component, HostListener, OnDestroy, OnInit, inject } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Subscription } from 'rxjs';

type Operation = 'generate' | 'convert' | 'import';
type Screen = 'processing' | 'report';
type JobStatus = 'QUEUED' | 'RUNNING' | 'COMPLETED' | 'FAILED';

interface Job {
  id: string;
  status: JobStatus;
  processedRows: number;
  elapsedMillis: number;
  downloadUrl: string | null;
  error: string | null;
}

interface Stage {
  operation: Operation;
  title: string;
  description: string;
  action: string;
  accept: string;
  downloadLabel: string;
  file?: File;
  job?: Job;
  submitting?: boolean;
  error?: string;
  pollingError?: boolean;
}

interface Student {
  studentId: number;
  firstName: string;
  lastName: string;
  dob: string;
  studentClass: string;
  score: number;
}

interface StudentPage {
  content: Student[];
  page: number;
  size: number;
  totalElements: number;
}

@Component({
  selector: 'app-root',
  standalone: true,
  imports: [FormsModule, DecimalPipe],
  templateUrl: './app.component.html'
})
export class AppComponent implements OnInit, OnDestroy {
  private readonly http = inject(HttpClient);
  private readonly jobRequests = new Subscription();
  private readonly timers = new Map<Operation, ReturnType<typeof setTimeout>>();
  private reportRequest?: Subscription;

  readonly classes = ['Class1', 'Class2', 'Class3', 'Class4', 'Class5'];
  readonly formats = ['xlsx', 'csv', 'pdf'];
  readonly stages: Stage[] = [
    { operation: 'generate', title: 'Generate workbook', description: 'Create randomized student records in an Excel workbook.', action: 'Generate Excel', accept: '', downloadLabel: 'Download Excel' },
    { operation: 'convert', title: 'Convert Excel to CSV', description: 'Upload the workbook to produce a CSV with 10 points added to each score.', action: 'Convert to CSV', accept: '.xlsx', downloadLabel: 'Download CSV' },
    { operation: 'import', title: 'Import into PostgreSQL', description: 'Upload the converted CSV to populate the student report.', action: 'Import records', accept: '.csv', downloadLabel: '' }
  ];

  screen: Screen = this.screenFromLocation();
  recordCount: number | null = 1000000;
  idInput = '';
  classInput = '';
  studentId = '';
  studentClass = '';
  pageSize = 25;
  requestedPage = 0;
  report?: StudentPage;
  reportLoading = false;
  reportError = '';
  filterError = '';

  ngOnInit(): void {
    for (const stage of this.stages) {
      try {
        const id = localStorage.getItem('student-ledger.job.' + stage.operation);
        if (id) {
          stage.job = { id, status: 'QUEUED', processedRows: 0, elapsedMillis: 0, downloadUrl: null, error: null };
          this.poll(stage);
        }
      } catch { /* Processing works even when browser storage is unavailable. */ }
    }
    if (this.screen === 'report') this.loadReport(0);
  }

  ngOnDestroy(): void {
    this.jobRequests.unsubscribe();
    this.reportRequest?.unsubscribe();
    this.timers.forEach(timer => clearTimeout(timer));
  }

  private screenFromLocation(): Screen {
    return window.location.hash === '#report' ? 'report' : 'processing';
  }

  @HostListener('window:hashchange')
  navigate(): void {
    this.screen = this.screenFromLocation();
    if (this.screen === 'report') this.loadReport(0);
  }

  isActive(stage: Stage): boolean {
    return !!stage.submitting || stage.job?.status === 'QUEUED' || stage.job?.status === 'RUNNING';
  }

  get countValid(): boolean {
    return this.recordCount !== null && Number.isSafeInteger(this.recordCount) &&
      this.recordCount >= 1 && this.recordCount <= 2147483647;
  }

  selectFile(stage: Stage, event: Event): void {
    const input = event.target as HTMLInputElement;
    const selected = input.files?.[0];
    stage.error = '';
    if (selected && !selected.name.toLowerCase().endsWith(stage.accept)) {
      stage.error = 'Choose a ' + stage.accept + ' file.';
      input.value = '';
      stage.file = undefined;
      return;
    }
    stage.file = selected;
  }

  submit(stage: Stage): void {
    if (this.isActive(stage)) return;
    let body: FormData | { count: number };
    if (stage.operation === 'generate') {
      if (!this.countValid || this.recordCount === null) return;
      body = { count: this.recordCount };
    } else {
      if (!stage.file) return;
      body = new FormData();
      body.append('file', stage.file);
    }
    stage.submitting = true;
    stage.job = undefined;
    this.storeId(stage.operation, null);
    stage.error = '';
    stage.pollingError = false;
    this.jobRequests.add(this.http.post<Job>('/api/jobs/' + stage.operation, body).subscribe({
      next: job => {
        stage.submitting = false;
        this.storeId(stage.operation, job.id);
        this.updateJob(stage, job);
      },
      error: error => {
        stage.submitting = false;
        stage.error = this.message(error, 'Could not start this task.');
      }
    }));
  }

  private storeId(operation: Operation, id: string | null): void {
    try {
      const key = 'student-ledger.job.' + operation;
      if (id) localStorage.setItem(key, id);
      else localStorage.removeItem(key);
    } catch { /* Persistence is optional. */ }
  }

  poll(stage: Stage): void {
    if (!stage.job) return;
    stage.error = '';
    stage.pollingError = false;
    this.jobRequests.add(this.http.get<Job>('/api/jobs/' + encodeURIComponent(stage.job.id)).subscribe({
      next: job => this.updateJob(stage, job),
      error: error => {
        if (error instanceof HttpErrorResponse && error.status === 404) {
          this.storeId(stage.operation, null);
          stage.job = undefined;
          stage.error = 'The server no longer has this task. Start it again to get a new result.';
        } else {
          stage.pollingError = true;
          stage.error = this.message(error, 'Could not refresh the task.');
        }
      }
    }));
  }

  private updateJob(stage: Stage, job: Job): void {
    stage.job = job;
    if (this.isActive(stage)) {
      this.timers.set(stage.operation, setTimeout(() => this.poll(stage), 1500));
    } else if (job.status === 'COMPLETED' && stage.operation === 'import' && this.screen === 'report') {
      this.loadReport(0);
    }
  }

  statusText(stage: Stage): string {
    if (stage.submitting) return stage.operation === 'generate' ? 'Starting task…' : 'Uploading file…';
    switch (stage.job?.status) {
      case 'QUEUED': return 'Queued';
      case 'RUNNING': return 'Processing…';
      case 'COMPLETED': return 'Completed';
      case 'FAILED': return 'Failed';
      default: return '';
    }
  }

  elapsed(milliseconds: number): string {
    const seconds = Math.max(0, milliseconds) / 1000;
    return seconds < 60 ? seconds.toFixed(1) + ' s' : (seconds / 60).toFixed(2) + ' min';
  }

  applyFilters(): void {
    const id = this.idInput.trim();
    if (id && (!/^[1-9]\d*$/.test(id) || !Number.isSafeInteger(Number(id)))) {
      this.filterError = 'Enter a positive whole student ID.';
      return;
    }
    this.filterError = '';
    this.studentId = id;
    this.studentClass = this.classInput;
    this.loadReport(0);
  }

  clearFilters(): void {
    this.idInput = '';
    this.classInput = '';
    this.applyFilters();
  }

  private filterParams(): HttpParams {
    let params = new HttpParams();
    if (this.studentId) params = params.set('studentId', this.studentId);
    if (this.studentClass) params = params.set('studentClass', this.studentClass);
    return params;
  }

  loadReport(page: number): void {
    this.reportRequest?.unsubscribe();
    this.requestedPage = page;
    this.reportError = '';
    this.reportLoading = true;
    const params = this.filterParams().set('page', page).set('size', this.pageSize);
    this.reportRequest = this.http.get<StudentPage>('/api/students', { params }).subscribe({
      next: result => { this.report = result; this.reportLoading = false; },
      error: error => {
        this.report = undefined;
        this.reportLoading = false;
        this.reportError = this.message(error, 'Could not load the student report.');
      }
    });
  }

  exportUrl(format: string): string {
    const query = this.filterParams().toString();
    return '/api/students/export/' + format + (query ? '?' + query : '');
  }

  get pageCount(): number {
    return this.report ? Math.ceil(this.report.totalElements / this.report.size) : 0;
  }

  private message(error: unknown, fallback: string): string {
    if (!(error instanceof HttpErrorResponse)) return fallback;
    if (!error.status || error.status === 502 || error.status === 503 || error.status === 504) {
      return fallback + ' Check the API connection and retry.';
    }
    const detail = error.error?.message || error.error?.detail || error.error?.error;
    return typeof detail === 'string' ? detail : fallback + ' HTTP ' + error.status + '.';
  }
}
