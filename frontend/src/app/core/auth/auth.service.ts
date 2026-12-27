import { Injectable, computed, inject, signal } from '@angular/core';
import { Router } from '@angular/router';
import { OAuthErrorEvent, OAuthService } from 'angular-oauth2-oidc';
import { environment } from '../../../environments/environment';
import { decodeJwtPayload } from '../utils/format';

export type AppRole = 'CLIENT' | 'ADVISOR';

export interface UserProfile {
  sub: string;
  username: string;
  name: string;
  email: string;
  givenName: string;
  familyName: string;
  roles: string[];
}

@Injectable({ providedIn: 'root' })
export class AuthService {
  private readonly oauth = inject(OAuthService);
  private readonly router = inject(Router);

  readonly ready = signal(false);
  readonly authenticated = signal(false);
  readonly initError = signal<string | null>(null);
  readonly discoveryReady = signal(false);
  readonly profile = signal<UserProfile | null>(null);
  readonly roles = signal<string[]>([]);

  readonly primaryRole = computed<AppRole | null>(() => {
    const roles = this.roles();
    if (roles.includes('ADVISOR')) {
      return 'ADVISOR';
    }
    if (roles.includes('CLIENT')) {
      return 'CLIENT';
    }
    return null;
  });
  readonly isAdvisor = computed(() => this.roles().includes('ADVISOR'));
  readonly isClient = computed(() => this.roles().includes('CLIENT'));
  readonly displayName = computed(() => {
    const profile = this.profile();
    if (!profile) {
      return 'Guest';
    }
    return profile.givenName || profile.name || profile.username || 'Member';
  });
  readonly fullName = computed(() => {
    const profile = this.profile();
    if (!profile) {
      return 'Guest';
    }
    const combined = [profile.givenName, profile.familyName].filter(Boolean).join(' ').trim();
    return combined || profile.name || profile.username || 'Member';
  });

  private initPromise: Promise<void> | null = null;

  constructor() {
    this.oauth.configure({
      issuer: environment.keycloakIssuer,
      clientId: environment.keycloakClientId,
      redirectUri: window.location.origin + '/callback',
      postLogoutRedirectUri: window.location.origin + '/login',
      responseType: 'code',
      scope: 'openid profile email',
      showDebugInformation: false,
      requireHttps: false,
      strictDiscoveryDocumentValidation: false,
      disableAtHashCheck: true,
      clockSkewInSec: 0,
      decreaseExpirationBySec: 0,
      timeoutFactor: 0.75,
      sessionChecksEnabled: false,
      useSilentRefresh: false,
      preserveRequestedRoute: false,
      clearHashAfterLogin: true,
    });

    this.oauth.events.subscribe((event) => {
      if (
        event.type === 'token_received' ||
        event.type === 'token_refreshed' ||
        event.type === 'logout' ||
        event.type === 'session_terminated'
      ) {
        this.refreshState();
      }
    });
  }

  initialize(): Promise<void> {
    if (!this.initPromise) {
      this.initPromise = this.doInitialize();
    }
    return this.initPromise;
  }

  private async doInitialize(): Promise<void> {
    try {
      await this.oauth.loadDiscoveryDocument();
      this.discoveryReady.set(true);
      await this.oauth.tryLoginCodeFlow();
      this.initError.set(null);
    } catch (error) {
      this.discoveryReady.set(false);
      if (error instanceof OAuthErrorEvent) {
        this.initError.set('Sign-in could not be completed. Please start the sign-in again.');
      } else {
        this.initError.set(
          `Cannot reach Keycloak at ${environment.keycloakIssuer}. Make sure the stack is running, then try again.`,
        );
      }
    } finally {
      this.refreshState();
      this.ready.set(true);
    }
  }

  refreshState(): void {
    let valid = false;
    try {
      valid = this.oauth.hasValidAccessToken();
    } catch {
      valid = false;
    }
    this.authenticated.set(valid);
    if (!valid) {
      this.profile.set(null);
      this.roles.set([]);
      return;
    }
    const accessClaims = (decodeJwtPayload(this.oauth.getAccessToken()) ?? {}) as Record<string, unknown>;
    const idClaims = (this.oauth.getIdentityClaims() ?? {}) as Record<string, unknown>;
    const roles = this.extractRoles(accessClaims, idClaims);
    this.roles.set(roles);
    const givenName = this.stringClaim(idClaims, accessClaims, 'given_name');
    const familyName = this.stringClaim(idClaims, accessClaims, 'family_name');
    const name = this.stringClaim(idClaims, accessClaims, 'name') || `${givenName} ${familyName}`.trim();
    this.profile.set({
      sub: this.stringClaim(accessClaims, idClaims, 'sub'),
      username: this.stringClaim(accessClaims, idClaims, 'preferred_username') || 'member',
      name,
      email: this.stringClaim(accessClaims, idClaims, 'email'),
      givenName,
      familyName,
      roles,
    });
  }

  async login(): Promise<void> {
    try {
      if (!this.discoveryReady()) {
        await this.oauth.loadDiscoveryDocument();
        this.discoveryReady.set(true);
        this.initError.set(null);
      }
      this.oauth.initCodeFlow();
    } catch {
      this.discoveryReady.set(false);
      this.initError.set(
        `Cannot reach Keycloak at ${environment.keycloakIssuer}. Make sure the stack is running, then try again.`,
      );
    }
  }

  logout(): void {
    try {
      this.oauth.logOut();
    } catch {
      this.oauth.logOut(true);
      this.router.navigateByUrl('/login');
    }
  }

  hasRole(role: AppRole): boolean {
    return this.roles().includes(role);
  }

  homeRoute(): string {
    switch (this.primaryRole()) {
      case 'ADVISOR':
        return '/app/advisor';
      case 'CLIENT':
        return '/app/overview';
      default:
        return '/login';
    }
  }

  private extractRoles(accessClaims: Record<string, unknown>, idClaims: Record<string, unknown>): string[] {
    const fromAccess = this.realmRoles(accessClaims);
    if (fromAccess.length > 0) {
      return fromAccess;
    }
    return this.realmRoles(idClaims);
  }

  private realmRoles(claims: Record<string, unknown>): string[] {
    const realmAccess = claims['realm_access'] as { roles?: unknown } | undefined;
    if (!realmAccess || !Array.isArray(realmAccess.roles)) {
      return [];
    }
    return realmAccess.roles.map((role) => String(role));
  }

  private stringClaim(primary: Record<string, unknown>, fallback: Record<string, unknown>, key: string): string {
    const value = primary[key] ?? fallback[key];
    return value === null || value === undefined ? '' : String(value);
  }
}
