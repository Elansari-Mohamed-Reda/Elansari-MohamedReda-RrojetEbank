import { HttpErrorResponse, HttpEvent, HttpInterceptorFn } from '@angular/common/http';
import { inject } from '@angular/core';
import { OAuthService } from 'angular-oauth2-oidc';
import { Observable, catchError, from, switchMap, throwError } from 'rxjs';

const REFRESH_WINDOW_MS = 25_000;

/**
 * Adds the Keycloak access token to Lumen API calls, refreshes it shortly before
 * expiry (or once after a 401), and logs out when the session can no longer be renewed.
 * The public bot simulator endpoints (/api/bot/**) never require an E-Bank token.
 */
export const authInterceptor: HttpInterceptorFn = (req, next) => {
  if (!req.url.startsWith('/api') || req.url.startsWith('/api/bot')) {
    return next(req);
  }
  const oauth = inject(OAuthService);
  const hasRefreshToken = !!oauth.getRefreshToken();

  const send = (): Observable<HttpEvent<unknown>> => {
    const token = oauth.getAccessToken();
    return next(token ? req.clone({ setHeaders: { Authorization: `Bearer ${token}` } }) : req);
  };

  const withRefreshFallback = (source: Observable<HttpEvent<unknown>>): Observable<HttpEvent<unknown>> =>
    source.pipe(
      catchError((error: unknown) => {
        if (error instanceof HttpErrorResponse && error.status === 401 && hasRefreshToken) {
          return from(oauth.refreshToken()).pipe(
            switchMap(() => send()),
            catchError(() => {
              oauth.logOut();
              return throwError(() => error);
            }),
          );
        }
        return throwError(() => error);
      }),
    );

  const expiresAt = oauth.getAccessTokenExpiration();
  const needsProactiveRefresh =
    hasRefreshToken && expiresAt !== null && expiresAt - Date.now() < REFRESH_WINDOW_MS;

  if (!needsProactiveRefresh) {
    return withRefreshFallback(send());
  }

  return from(
    oauth.refreshToken().catch(() => {
      // Let the request proceed with the current token; a 401 below will retry or log out.
      return null;
    }),
  ).pipe(switchMap(() => withRefreshFallback(send())));
};
