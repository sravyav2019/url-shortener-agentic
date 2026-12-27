import { Component, DestroyRef, inject, signal } from '@angular/core';
import { HttpClient, HttpErrorResponse, HttpHeaders } from '@angular/common/http';
import { catchError, forkJoin, of } from 'rxjs';
import { FormsModule } from '@angular/forms';
import { JsonPipe, DatePipe } from '@angular/common';

interface Node { id: string; state: string; attempts: number; dependsOn: string[]; }
interface Run {
  id: string; status: string; mode: string; scenario: string; requirement: string;
  revision: number; planHash: string; nodes: Node[];
}
/** What a person needs to read before deciding, taken from the agents' stored outputs. */
interface Evidence {
  key: string; node: string; planHash: string; revision: number; failed: boolean;
  requirements?: { summary: string; acceptanceCriteria: string[]; assumptions?: string[]; questions?: string[] };
  impact?: { affectedFiles: { path: string; change: string; reason: string }[]; risks?: string[] };
  plan?: { tasks: { id: string; title: string }[]; risk?: string };
  build?: { passed: boolean; log: string; diff: string };
  review?: { summary?: string; rollback: string; findings: { severity: string; detail: string }[] };
}
interface Event { seq: number; at: number; actor: string; node: string | null; to: string; reason: string; }

/** Every value shown comes from the server; the page never guesses a state. */
@Component({
  selector: 'app-root',
  imports: [FormsModule, JsonPipe, DatePipe],
  templateUrl: './app.html',
  styleUrl: './app.css',
})
export class App {
  private http = inject(HttpClient);

  // Kept across page reloads: the token and open run for this tab only, the name for this browser.
  token = sessionStorage.getItem('token') ?? '';
  reviewer = localStorage.getItem('reviewer') ?? '';
  reason = '';
  text = '';
  scenario = 'greenfield';
  requirement = '';
  mode = 'claude';
  injectFailure = false;
  runId = sessionStorage.getItem('runId') ?? '';

  run = signal<Run | null>(null);
  events = signal<Event[]>([]);
  artifact = signal<{ node: string; body: unknown } | null>(null);
  evidence = signal<Evidence | null>(null);
  sending = signal(false);
  metrics = signal<Record<string, unknown>>({});
  error = signal('');

  constructor() {
    const timer = setInterval(() => this.refresh(), 2000);
    inject(DestroyRef).onDestroy(() => clearInterval(timer));
  }

  start() {
    this.post('/api/runs', {
      scenario: this.scenario, requirement: this.requirement, mode: this.mode, injectFailure: this.injectFailure,
    });
  }

  open() {
    this.runId = this.runId.trim();
    this.run.set(null);
    this.evidence.set(null);
    this.artifact.set(null);
    this.refresh();
  }

  waiting(): Node | undefined {
    return this.run()?.nodes.find((n) => n.state === 'WAITING_APPROVAL');
  }

  /** Says what is still missing before a decision can be sent, or nothing when it can. */
  missing(): string {
    const evidence = this.evidence();
    if (!evidence) return 'Loading what you are approving...';
    if (evidence.failed) return 'Could not load everything you are approving. Open the run again.';
    const fields = [!this.token.trim() && 'token', !this.reviewer.trim() && 'your name', !this.reason.trim() && 'a reason'];
    const empty = fields.filter(Boolean);
    return empty.length ? 'Fill in ' + empty.join(', ') + '.' : '';
  }

  /** Sends the revision and plan hash of what was shown, so the server refuses it if the plan has changed since. */
  decide(approved: boolean) {
    const shown = this.evidence();
    if (!shown || this.missing() || this.sending()) return;
    this.post(`/api/runs/${this.run()!.id}/approve`, {
      node: shown.node, approved, reviewer: this.reviewer.trim(), reason: this.reason.trim(),
      revision: shown.revision, planHash: shown.planHash,
    });
  }

  /** The last test line of a Maven log is the total. */
  testTotal(log: string): string {
    return log.match(/Tests run:.*/g)?.at(-1) ?? 'No test count in the build log';
  }

  private loadEvidence(run: Run) {
    const node = run.nodes.find((n) => n.state === 'WAITING_APPROVAL' || n.state === 'WAITING_INPUT')?.id;
    if (!node) {
      this.evidence.set(null);
      return;
    }
    const key = [run.id, run.revision, node, run.planHash].join(':');
    if (this.evidence()?.key === key) return;
    this.evidence.set(null);
    const names = node === 'plan' ? ['requirements', 'impact', 'plan'] : node === 'release' ? ['build', 'review'] : [node];
    let failed = false;
    forkJoin(names.map((n) => this.http.get(`/api/runs/${run.id}/artifacts/${n}`)
      .pipe(catchError(() => { failed = true; return of(undefined); })))).subscribe((bodies) => {
      if (this.run()?.id !== run.id) return;
      const loaded = Object.fromEntries(names.map((n, i) => [n, bodies[i]]));
      this.evidence.set({ key, node, planHash: run.planHash, revision: run.revision, failed, ...loaded });
    });
  }

  act(action: 'clarify' | 'replan' | 'retry' | 'cancel') {
    this.post(`/api/runs/${this.runId}/${action}`, { text: this.text });
  }

  view(node: string) {
    this.http.get(`/api/runs/${this.runId}/artifacts/${node}`).subscribe({
      next: (body) => this.artifact.set({ node, body }),
      error: (e) => this.fail(e),
    });
  }

  private refresh() {
    sessionStorage.setItem('token', this.token);
    sessionStorage.setItem('runId', this.runId);
    localStorage.setItem('reviewer', this.reviewer);
    this.http.get<Record<string, unknown>>('/api/metrics').subscribe({ next: (m) => this.metrics.set(m), error: () => {} });
    if (!this.runId) return;
    this.http.get<Run>(`/api/runs/${this.runId}`).subscribe({ next: (r) => this.show(r), error: (e) => this.fail(e) });
    this.http.get<Event[]>(`/api/runs/${this.runId}/events`).subscribe({ next: (e) => this.events.set(e), error: () => {} });
  }

  private show(run: Run) {
    if (run.id !== this.runId) return;
    this.run.set(run);
    this.loadEvidence(run);
  }

  private post(url: string, body: unknown) {
    this.error.set('');
    this.sending.set(true);
    const headers = new HttpHeaders({ 'X-Reviewer-Token': this.token.trim() });
    this.http.post<Run>(url, body, { headers }).subscribe({
      next: (r) => {
        this.sending.set(false);
        this.runId = r.id;
        this.text = '';
        this.reason = '';
        this.artifact.set(null);
        this.show(r);
        this.refresh();
      },
      error: (e) => { this.sending.set(false); this.fail(e); },
    });
  }

  private fail(e: HttpErrorResponse) {
    this.error.set(e.error?.error ?? e.message);
  }
}
