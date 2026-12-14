import { Injectable, computed, inject, signal } from '@angular/core';
import { OAuthService } from 'angular-oauth2-oidc';

import { authConfig } from './auth.config';

/** Sign-in state for the whole app. Tokens are kept by angular-oauth2-oidc (sessionStorage). */
@Injectable({ providedIn: 'root' })
export class AuthService {
  private readonly oauth = inject(OAuthService);

  /** Username = customer id, from the ID token's "sub". */
  readonly user = signal<string | null>(null);
  readonly roles = signal<string[]>([]);
  readonly isAdmin = computed(() => this.roles().includes('ADMIN'));

  /** Runs before the app starts: finishes a login redirect, or starts one. */
  async init(): Promise<void> {
    this.oauth.configure(authConfig);
    await this.oauth.loadDiscoveryDocumentAndLogin();
    if (this.oauth.hasValidAccessToken()) {
      const claims = this.oauth.getIdentityClaims() as Record<string, unknown>;
      this.user.set((claims['sub'] as string) ?? null);
      this.roles.set((claims['roles'] as string[]) ?? []);
    }
  }

  accessToken(): string {
    return this.oauth.getAccessToken();
  }

  /** Access tokens live 30 minutes and public clients get no refresh token: sign in again. */
  login(): void {
    this.oauth.initCodeFlow();
  }

  logout(): void {
    this.oauth.logOut(); // also ends the session on the authorization server
  }
}
