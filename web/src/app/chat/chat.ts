import { Component, ElementRef, OnInit, inject, signal, viewChild } from '@angular/core';
import { FormsModule } from '@angular/forms';

import { CATEGORIES } from '../categories';
import { ChatApi, ChatMessage, Source, TicketSummary } from './chat-api';
import { MarkdownPipe } from '../pipe/markdown.pipe';

const STORAGE_KEY = 'orderpilot.conversationId';
const CUSTOMER_KEY = 'orderpilot.customerId';

/** Demo users until Phase 5 adds real sign-in. */
export const DEMO_CUSTOMERS = ['ravi', 'priya'] as const;

@Component({
  selector: 'app-chat',
  imports: [FormsModule, MarkdownPipe],
  templateUrl: './chat.html',
  styleUrl: './chat.scss',
  standalone: true,
})
export class Chat implements OnInit {
  private readonly api = inject(ChatApi);
  private readonly scroller = viewChild<ElementRef<HTMLElement>>('scroller');

  readonly categories = CATEGORIES;
  readonly messages = signal<ChatMessage[]>([]);
  readonly streaming = signal(false);
  readonly error = signal<string | null>(null);
  readonly ticket = signal<TicketSummary | null>(null);
  /** Live tool activity, e.g. "Checking the order…"; cleared when answer text arrives. */
  readonly status = signal<string | null>(null);
  readonly customers = DEMO_CUSTOMERS;

  draft = '';
  /** '' = search all documents; otherwise only documents of this category */
  category = '';
  customerId = localStorage.getItem(CUSTOMER_KEY) ?? DEMO_CUSTOMERS[0];
  conversationId = this.loadOrCreateId();
  private abort?: AbortController;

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
      const stream = this.api.stream(this.conversationId, text, this.category || null, this.customerId, this.abort.signal);
      for await (const chunk of stream) {
        if (chunk.error) {
          this.error.set(chunk.error);
          this.dropEmptyAnswer();
          break;
        }
        if (chunk.status) {
          this.status.set(chunk.status);
        }
        if (chunk.content || chunk.sources?.length) {
          if (chunk.content) this.status.set(null);
          this.updateLastMessage(chunk.content, chunk.sources ?? []);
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

  /** Switching the demo user starts a new conversation, like signing in as someone else. */
  onCustomerChange(): void {
    localStorage.setItem(CUSTOMER_KEY, this.customerId);
    this.newChat();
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
    localStorage.setItem(STORAGE_KEY, this.conversationId);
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

  private updateLastMessage(token: string, sources: Source[]): void {
    this.messages.update((m) => {
      const copy = [...m];
      const last = copy[copy.length - 1];
      copy[copy.length - 1] = {
        ...last,
        content: last.content + token,
        sources: sources.length ? sources : last.sources,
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
    let id = localStorage.getItem(STORAGE_KEY);
    if (!id) {
      id = crypto.randomUUID();
      localStorage.setItem(STORAGE_KEY, id);
    }
    return id;
  }
}
