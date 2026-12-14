import { Component, OnInit, inject, signal } from '@angular/core';
import { DatePipe } from '@angular/common';
import { FormsModule } from '@angular/forms';

import { ApprovalItem, RefundsApi } from '../refunds/refunds-api';

/** Staff screen: refunds above the approval limit wait here (human in the loop). */
@Component({
  standalone: true,
  selector: 'app-approvals',
  imports: [FormsModule, DatePipe],
  templateUrl: './approvals.html',
  styleUrl: './approvals.scss',
})
export class Approvals implements OnInit {
  private readonly api = inject(RefundsApi);

  readonly items = signal<ApprovalItem[]>([]);
  readonly loading = signal(false);
  readonly busyId = signal<string | null>(null);
  readonly error = signal<string | null>(null);
  readonly done = signal<string | null>(null);

  /** Note per workflow id, shown to the customer with the decision. */
  notes: Record<string, string> = {};

  async ngOnInit(): Promise<void> {
    await this.load();
  }

  async load(): Promise<void> {
    this.loading.set(true);
    this.error.set(null);
    try {
      this.items.set(await this.api.pendingApprovals());
    } catch {
      this.error.set('Could not load approvals.');
    } finally {
      this.loading.set(false);
    }
  }

  async decide(item: ApprovalItem, approve: boolean): Promise<void> {
    this.busyId.set(item.workflowId);
    this.error.set(null);
    this.done.set(null);
    try {
      const result = await this.api.decide(item.workflowId, approve, this.notes[item.workflowId] ?? '');
      this.items.update((list) => list.filter((i) => i.workflowId !== item.workflowId));
      this.done.set(`${result.orderNumber}: ${result.status === 'APPROVED' ? 'approved' : 'rejected'}. The customer has been told in their chat.`);
    } catch (e) {
      const status = (e as { status?: number }).status;
      this.error.set(status === 409 ? 'Already decided by someone else.' : 'Could not save the decision. Please try again.');
      await this.load();
    } finally {
      this.busyId.set(null);
    }
  }
}
