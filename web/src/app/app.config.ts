import { APP_INITIALIZER, ApplicationConfig } from '@angular/core';
import { provideRouter } from '@angular/router';
import { provideHttpClient, withFetch, withInterceptorsFromDi } from '@angular/common/http';
import { provideOAuthClient } from 'angular-oauth2-oidc';

import { routes } from './app.routes';
import { AuthService } from './auth/auth.service';

export const appConfig: ApplicationConfig = {
  providers: [
    provideRouter(routes),
    // withInterceptorsFromDi: angular-oauth2-oidc adds the Bearer token with a class-based interceptor
    provideHttpClient(withFetch(), withInterceptorsFromDi()),
    provideOAuthClient({
      resourceServer: { allowedUrls: ['/api'], sendAccessToken: true },
    }),
    // Sign in before the first screen renders
    {
      provide: APP_INITIALIZER,
      multi: true,
      deps: [AuthService],
      useFactory: (auth: AuthService) => () => auth.init(),
    },
  ],
};
