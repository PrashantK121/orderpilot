import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { firstValueFrom } from 'rxjs';

import { AuthService } from '../auth/auth.service';
import { RefundCard } from '../refunds/refunds-api';

export interface Source {
  documentId: string;
  fileName: string;
  page: number | null;
  score: number | null;
  excerpt: string;
}

export interface ChatMessage {
  role: 'user' | 'assistant';
  content: string;
  sources?: Source[];
  /** Refund workflow card (Confirm / Cancel), when the message started a return. */
  refund?: RefundCard;
}

export interface ChatChunk {
  content: string;
  sources: Source[];
  /** What the agent is doing, e.g. "Checking the order…" (tool calls). */
  status: string | null;
  /** Set on the last event when the answer failed. */
  error: string | null;
  /** Set when the refund workflow answered: the card with Confirm / Cancel. */
  refund: RefundCard | null;
}

export interface TicketSummary {
  title: string;
  category: string;
  priority: 'LOW' | 'MEDIUM' | 'HIGH';
  summary: string;
  nextSteps: string[];
}

@Injectable({ providedIn: 'root' })
export class ChatApi {
  private readonly http = inject(HttpClient);
  private readonly auth = inject(AuthService);

  /**
   * Streams the answer from POST /api/chat/stream.
   * EventSource only supports GET, so we read the SSE stream with fetch.
   * Each event is `data:{"content":"...","sources":[...],"status":"..."}`.
   * Status events arrive while tools run; the first answer chunk carries the sources.
   */
  async *stream(
    conversationId: string,
    message: string,
    category: string | null,
    signal?: AbortSignal,
  ): AsyncGenerator<ChatChunk> {
    const res = await fetch('/api/chat/stream', {
      method: 'POST',
      // fetch() skips Angular interceptors, so add the token here
      headers: {
        'Content-Type': 'application/json',
        Accept: 'text/event-stream',
        Authorization: `Bearer ${this.auth.accessToken()}`,
      },
      body: JSON.stringify({ conversationId, message, category }),
      signal,
    });
    if (res.status === 401) {
      this.auth.login(); // token expired: sign in again
      throw new Error('Your session expired. Signing you in again…');
    }
    if (!res.ok || !res.body) {
      // e.g. 429 (rate limit or daily budget): show the server's explanation (ProblemDetail "detail")
      const problem = await res.json().catch(() => null);
      throw new Error(problem?.detail ?? `Chat failed (HTTP ${res.status})`);
    }

    const reader = res.body.getReader();
    const decoder = new TextDecoder();
    let buffer = '';

    while (true) {
      const { value, done } = await reader.read();
      if (done) break;
      buffer += decoder.decode(value, { stream: true });

      // SSE events are separated by a blank line
      let end: number;
      while ((end = buffer.indexOf('\n\n')) >= 0) {
        const event = buffer.slice(0, end);
        buffer = buffer.slice(end + 2);
        const data = event
          .split('\n')
          .filter((line) => line.startsWith('data:'))
          .map((line) => line.slice(5))
          .join('\n');
        if (data) {
          yield JSON.parse(data) as ChatChunk;
        }
      }
    }
  }

  history(conversationId: string): Promise<ChatMessage[]> {
    return firstValueFrom(this.http.get<ChatMessage[]>(`/api/chat/${conversationId}/history`));
  }

  summary(conversationId: string): Promise<TicketSummary> {
    return firstValueFrom(this.http.post<TicketSummary>('/api/chat/summary', { conversationId }));
  }
}
