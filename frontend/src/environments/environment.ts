interface LumenRuntimeConfig {
  keycloakIssuer?: string;
  keycloakClientId?: string;
}

const runtime = ((window as unknown as { __LUMEN_CONFIG__?: LumenRuntimeConfig }).__LUMEN_CONFIG__) ?? {};

export const environment = {
  production: false,
  keycloakIssuer: runtime.keycloakIssuer ?? 'http://localhost:8180/realms/lumenbank',
  keycloakClientId: runtime.keycloakClientId ?? 'lumen-web',
  apiBaseUrl: '',
};
