import { Injectable, inject } from '@angular/core';
import { Subject } from 'rxjs';

import { AuthService } from '../auth/auth.service';
import { RefundCard } from '../refunds/refunds-api';

export interface AppNotification {
  type: 'REFUND_DECIDED';
  customerId: string;
  conversationId: string;
  message: string;
  refund: RefundCard | null;
}

/**
 * One server-sent events connection per tab: GET /api/notifications/stream.
 * Uses fetch (not EventSource) so it can send the Bearer token. Reconnects automatically
 * (pod restart, 30-minute server timeout, network blip).
 */
@Injectable({ providedIn: 'root' })
export class NotificationsService {
  private readonly auth = inject(AuthService);
  private readonly events = new Subject<AppNotification>();
  private started = false;

  readonly notifications$ = this.events.asObservable();

  start(): void {
    if (this.started || !this.auth.user()) return;
    this.started = true;
    void this.loop();
  }

  private async loop(): Promise<void> {
    while (true) {
      try {
        const res = await fetch('/api/notifications/stream', {
          headers: { Accept: 'text/event-stream', Authorization: `Bearer ${this.auth.accessToken()}` },
        });
        if (res.status === 401) {
          return; // token expired: the next API call sends the user to sign in
        }
        if (res.ok && res.body) {
          await this.read(res.body);
        }
      } catch {
        // connection dropped: retry below
      }
      await new Promise((r) => setTimeout(r, 3000));
    }
  }

  private async read(body: ReadableStream<Uint8Array>): Promise<void> {
    const reader = body.getReader();
    const decoder = new TextDecoder();
    let buffer = '';
    while (true) {
      const { value, done } = await reader.read();
      if (done) return;
      buffer += decoder.decode(value, { stream: true });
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
          this.events.next(JSON.parse(data) as AppNotification); // comments (heartbeats) have no data
        }
      }
    }
  }
}
