package com.lumenbank.credit.config;

import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Maps Keycloak realm roles (realm_access.roles) and OAuth2 scopes to Spring authorities.
 */
@Component
public class KeycloakJwtAuthenticationConverter implements Converter<Jwt, AbstractAuthenticationToken> {

    private final JwtGrantedAuthoritiesConverter scopeConverter = new JwtGrantedAuthoritiesConverter();

    @Override
    public AbstractAuthenticationToken convert(Jwt jwt) {
        Collection<GrantedAuthority> authorities = Stream.concat(
                        scopeConverter.convert(jwt).stream(),
                        realmRoles(jwt).stream())
                .collect(Collectors.toSet());
        String name = jwt.getClaimAsString("preferred_username");
        if (name == null || name.isBlank()) {
            name = jwt.getSubject();
        }
        return new JwtAuthenticationToken(jwt, authorities, name);
    }

    private Collection<GrantedAuthority> realmRoles(Jwt jwt) {
        Object realmAccessClaim = jwt.getClaim("realm_access");
        Object roles = realmAccessClaim instanceof Map<?, ?> realmAccess ? realmAccess.get("roles") : null;
        if (!(roles instanceof Collection<?> roleCollection)) {
            return Set.of();
        }
        return roleCollection.stream()
                .map(String::valueOf)
                .map(SimpleGrantedAuthority::new)
                .collect(Collectors.toSet());
    }
}
