import { Component, DestroyRef, inject, signal } from '@angular/core';
import { HttpClient, HttpErrorResponse, HttpHeaders } from '@angular/common/http';
import { FormsModule } from '@angular/forms';
import { JsonPipe, DatePipe } from '@angular/common';

interface Node { id: string; state: string; attempts: number; dependsOn: string[]; }
interface Run {
  id: string; status: string; mode: string; scenario: string; requirement: string;
  revision: number; planHash: string; nodes: Node[];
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

  token = '';
  reviewer = '';
  reason = '';
  text = '';
  scenario = 'greenfield';
  requirement = '';
  mode = 'live';
  injectFailure = false;
  runId = '';

  run = signal<Run | null>(null);
  events = signal<Event[]>([]);
  artifact = signal<{ node: string; body: unknown } | null>(null);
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
    this.run.set(null);
    this.artifact.set(null);
    this.refresh();
  }

  waiting(): Node | undefined {
    return this.run()?.nodes.find((n) => n.state === 'WAITING_APPROVAL');
  }

  decide(approved: boolean) {
    const run = this.run()!;
    this.post(`/api/runs/${run.id}/approve`, {
      node: this.waiting()!.id, approved, reviewer: this.reviewer, reason: this.reason,
      revision: run.revision, planHash: run.planHash,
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
    this.http.get<Record<string, unknown>>('/api/metrics').subscribe({ next: (m) => this.metrics.set(m), error: () => {} });
    if (!this.runId) return;
    this.http.get<Run>(`/api/runs/${this.runId}`).subscribe({ next: (r) => this.run.set(r), error: (e) => this.fail(e) });
    this.http.get<Event[]>(`/api/runs/${this.runId}/events`).subscribe({ next: (e) => this.events.set(e), error: () => {} });
  }

  private post(url: string, body: unknown) {
    this.error.set('');
    const headers = new HttpHeaders({ 'X-Reviewer-Token': this.token });
    this.http.post<Run>(url, body, { headers }).subscribe({
      next: (r) => { this.runId = r.id; this.run.set(r); this.text = ''; this.refresh(); },
      error: (e) => this.fail(e),
    });
  }

  private fail(e: HttpErrorResponse) {
    this.error.set(e.error?.error ?? e.message);
  }
}
