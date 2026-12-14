import { Component, DestroyRef, ElementRef, OnInit, inject, signal, viewChild } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';

import { AuthService } from '../auth/auth.service';
import { CATEGORIES } from '../categories';
import { NotificationsService } from '../notify/notifications.service';
import { MarkdownPipe } from '../pipe/markdown.pipe';
import { RefundCard, RefundsApi } from '../refunds/refunds-api';
import { ChatApi, ChatMessage, Source, TicketSummary } from './chat-api';

/** One remembered conversation per user (another user's conversation would answer 404). */
const STORAGE_PREFIX = 'orderpilot.conversationId.';

@Component({
  standalone: true,
  selector: 'app-chat',
  imports: [FormsModule, MarkdownPipe],
  templateUrl: './chat.html',
  styleUrl: './chat.scss',
})
export class Chat implements OnInit {
  private readonly api = inject(ChatApi);
  private readonly refunds = inject(RefundsApi);
  private readonly auth = inject(AuthService);
  private readonly storageKey = STORAGE_PREFIX + (this.auth.user() ?? 'anonymous');
  private readonly scroller = viewChild<ElementRef<HTMLElement>>('scroller');

  readonly categories = CATEGORIES;
  readonly messages = signal<ChatMessage[]>([]);
  readonly streaming = signal(false);
  readonly error = signal<string | null>(null);
  readonly ticket = signal<TicketSummary | null>(null);
  /** Live tool activity, e.g. "Checking the order…"; cleared when answer text arrives. */
  readonly status = signal<string | null>(null);
  /** A Confirm/Cancel request is in flight (disables the buttons). */
  readonly refundBusy = signal(false);

  draft = '';
  /** '' = search all documents; otherwise only documents of this category */
  category = '';
  conversationId = this.loadOrCreateId();
  private abort?: AbortController;

  constructor() {
    // A staff decision arrives live: show it if it belongs to the open conversation
    inject(NotificationsService)
      .notifications$.pipe(takeUntilDestroyed(inject(DestroyRef)))
      .subscribe((n) => {
        if (n.conversationId !== this.conversationId) return; // it is in that conversation's history
        this.messages.update((m) => {
          const updated = m.map((msg) =>
            n.refund && msg.refund?.workflowId === n.refund.workflowId ? { ...msg, refund: n.refund } : msg,
          );
          return [...updated, { role: 'assistant' as const, content: n.message }];
        });
        this.scrollToEnd();
      });
  }

  async ngOnInit(): Promise<void> {
    try {
      this.messages.set(await this.api.history(this.conversationId));
      this.scrollToEnd();
    } catch {
      // No history yet, or the backend is down; the first send will show an error if so
    }
  }

  async send(): Promise<void> {
    const text = this.draft.trim();
    if (!text || this.streaming()) return;

    this.draft = '';
    this.error.set(null);
    this.ticket.set(null);
    this.messages.update((m) => [...m, { role: 'user', content: text }, { role: 'assistant', content: '', sources: [] }]);
    this.streaming.set(true);
    this.abort = new AbortController();

    try {
      const stream = this.api.stream(this.conversationId, text, this.category || null, this.abort.signal);
      for await (const chunk of stream) {
        if (chunk.error) {
          this.error.set(chunk.error);
          this.dropEmptyAnswer();
          break;
        }
        if (chunk.status) {
          this.status.set(chunk.status);
        }
        if (chunk.content || chunk.sources?.length || chunk.refund) {
          if (chunk.content) this.status.set(null);
          this.updateLastMessage(chunk.content, chunk.sources ?? [], chunk.refund ?? undefined);
        }
        this.scrollToEnd();
      }
    } catch (e) {
      if ((e as Error).name !== 'AbortError') {
        this.error.set((e as Error).message);
      }
    } finally {
      this.streaming.set(false);
      this.status.set(null);
    }
  }

  /** Confirm / Cancel on a refund card. The server does the write only on this explicit click. */
  async refundAction(index: number, card: RefundCard, action: 'confirm' | 'cancel'): Promise<void> {
    if (this.refundBusy()) return;
    this.refundBusy.set(true);
    this.error.set(null);
    this.status.set(action === 'confirm' ? 'Submitting the return…' : null);
    try {
      const result =
        action === 'confirm' ? await this.refunds.confirm(card.workflowId) : await this.refunds.cancel(card.workflowId);
      this.messages.update((m) => {
        const copy = [...m];
        copy[index] = { ...copy[index], refund: result.refund };
        return [...copy, { role: 'assistant', content: result.reply }];
      });
      this.scrollToEnd();
    } catch (e) {
      const status = (e as { status?: number }).status;
      this.error.set(status === 409 ? 'This return was already handled.' : 'Could not update the return. Please try again.');
    } finally {
      this.refundBusy.set(false);
      this.status.set(null);
    }
  }

  /** Short label for a card's status. */
  refundLabel(card: RefundCard): string {
    switch (card.status) {
      case 'AWAITING_CUSTOMER':
        return 'Waiting for your confirmation';
      case 'PENDING_APPROVAL':
        return 'Submitted · waiting for staff approval';
      case 'APPROVED':
        return 'Approved';
      case 'REJECTED':
        return 'Not approved';
      case 'CANCELLED':
        return 'Cancelled';
      case 'NOT_ELIGIBLE':
        return 'Not eligible';
      default:
        return 'Could not be submitted';
    }
  }

  stop(): void {
    this.abort?.abort();
  }

  async summarize(): Promise<void> {
    this.error.set(null);
    try {
      this.ticket.set(await this.api.summary(this.conversationId));
    } catch {
      this.error.set('Could not create a ticket summary.');
    }
  }

  newChat(): void {
    this.stop();
    this.conversationId = crypto.randomUUID();
    localStorage.setItem(this.storageKey, this.conversationId);
    this.messages.set([]);
    this.ticket.set(null);
    this.error.set(null);
  }

  onEnter(event: Event): void {
    const e = event as KeyboardEvent;
    if (!e.shiftKey) {
      e.preventDefault();
      void this.send();
    }
  }

  /** Unique documents for the citation chips (one chip per file + page). */
  citations(sources: Source[] | undefined): Source[] {
    const seen = new Set<string>();
    return (sources ?? []).filter((s) => {
      const key = `${s.fileName}#${s.page}`;
      if (seen.has(key)) return false;
      seen.add(key);
      return true;
    });
  }

  /** Remove the placeholder assistant bubble if the answer failed before any text arrived. */
  private dropEmptyAnswer(): void {
    this.messages.update((m) => {
      const last = m[m.length - 1];
      return last?.role === 'assistant' && !last.content ? m.slice(0, -1) : m;
    });
  }

  private updateLastMessage(token: string, sources: Source[], refund?: RefundCard): void {
    this.messages.update((m) => {
      const copy = [...m];
      const last = copy[copy.length - 1];
      copy[copy.length - 1] = {
        ...last,
        content: last.content + token,
        sources: sources.length ? sources : last.sources,
        refund: refund ?? last.refund,
      };
      return copy;
    });
  }

  private scrollToEnd(): void {
    queueMicrotask(() => {
      const el = this.scroller()?.nativeElement;
      if (el) el.scrollTop = el.scrollHeight;
    });
  }

  private loadOrCreateId(): string {
    let id = localStorage.getItem(this.storageKey);
    if (!id) {
      id = crypto.randomUUID();
      localStorage.setItem(this.storageKey, id);
    }
    return id;
  }
}
