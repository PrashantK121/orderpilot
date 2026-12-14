import { AuthConfig } from 'angular-oauth2-oidc';

/**
 * OAuth2 Authorization Code + PKCE against our Spring Authorization Server.
 * Open the app at http://127.0.0.1:4200: Spring Authorization Server does not accept
 * "localhost" in redirect URIs (OAuth 2.1 rule), only the loopback IP.
 */
export const authConfig: AuthConfig = {
  issuer: 'http://localhost:8080',
  clientId: 'orderpilot-spa',
  responseType: 'code', // PKCE is added automatically
  redirectUri: window.location.origin + '/',
  postLogoutRedirectUri: window.location.origin + '/',
  scope: 'openid profile orders.read orders.write documents.write returns.approve',
  requireHttps: false, // local dev only
  showDebugInformation: false,
};
