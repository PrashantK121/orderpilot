import { HttpErrorResponse } from '@angular/common/http';
import { ChatApiError, getChatErrorMessage } from './chat-api';

describe('getChatErrorMessage', () => {
  it('explains invalid requests without exposing the HTTP status', () => {
    expect(getChatErrorMessage(new ChatApiError(400))).toBe(
      "I couldn't process that request. Please check your message and try again.",
    );
  });

  it('suggests retrying when the service is busy or unavailable', () => {
    expect(getChatErrorMessage(new ChatApiError(429))).toContain('wait a moment and try again');
    expect(getChatErrorMessage(new ChatApiError(503))).toContain('temporarily unavailable');
  });

  it('provides a connection message for network failures', () => {
    expect(getChatErrorMessage(new TypeError('Failed to fetch'))).toContain(
      'Check your connection and try again',
    );
    expect(getChatErrorMessage(new HttpErrorResponse({ status: 0 }))).toContain(
      'Check your connection and try again',
    );
  });
});
