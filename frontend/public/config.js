/*
 * Runtime configuration for the Lumen E-Bank web client.
 * Edit this file before `docker compose build` if your Keycloak runs on another host/port.
 */
window.__LUMEN_CONFIG__ = {
  keycloakIssuer: 'http://localhost:8180/realms/lumenbank',
  keycloakClientId: 'lumen-web'
};
