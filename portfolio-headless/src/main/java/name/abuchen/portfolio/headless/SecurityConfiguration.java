package name.abuchen.portfolio.headless;

import java.io.IOException;
import java.util.Map;

import jakarta.servlet.http.HttpServletResponse;

import org.springframework.boot.actuate.autoconfigure.web.server.ManagementPortType;
import org.springframework.boot.actuate.endpoint.web.WebServerNamespace;
import org.springframework.boot.web.context.WebServerApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.client.InMemoryOAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.oidc.web.logout.OidcClientInitiatedLogoutSuccessHandler;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.web.DefaultRedirectStrategy;
import org.springframework.security.web.FormPostRedirectStrategy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.authentication.SavedRequestAwareAuthenticationSuccessHandler;
import org.springframework.security.web.authentication.logout.LogoutSuccessHandler;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.util.StringUtils;
import org.springframework.web.context.support.WebApplicationContextUtils;

import com.fasterxml.jackson.databind.ObjectMapper;

@Configuration
class SecurityConfiguration
{
    @Bean
    OAuth2AuthorizedClientService authorizedClientService(ClientRegistrationRepository registrations)
    {
        return new InMemoryOAuth2AuthorizedClientService(registrations);
    }

    @Bean
    @Order(1)
    SecurityFilterChain managementSecurity(HttpSecurity http, Environment environment) throws Exception
    {
        boolean separatePort = ManagementPortType.get(environment) == ManagementPortType.DIFFERENT;
        var scrape = PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/actuator/prometheus"); //$NON-NLS-1$
        return http.securityMatcher(request -> separatePort && WebServerApplicationContext.hasServerNamespace(
                        WebApplicationContextUtils.getWebApplicationContext(request.getServletContext()),
                        WebServerNamespace.MANAGEMENT.getValue()))
                        .authorizeHttpRequests(auth -> auth.requestMatchers(scrape).permitAll().anyRequest().denyAll())
                        .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                        .requestCache(AbstractHttpConfigurer::disable)
                        .build();
    }

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, ObjectMapper mapper,
                    PortfolioOidcUserService oidcUsers, UserAccessService access,
                    PortfolioSessions sessions, OAuth2AuthorizedClientService authorizedClients,
                    ClientRegistrationRepository registrations) throws Exception
    {
        CookieCsrfTokenRepository csrf = CookieCsrfTokenRepository.withHttpOnlyFalse();
        csrf.setCookiePath("/"); //$NON-NLS-1$
        CsrfTokenRequestAttributeHandler csrfRequestHandler = new CsrfTokenRequestAttributeHandler();
        csrfRequestHandler.setCsrfRequestAttributeName(null);

        http.csrf(configurer -> configurer.csrfTokenRepository(csrf)
                        .csrfTokenRequestHandler(csrfRequestHandler))
                        .authorizeHttpRequests(auth -> auth
                                        .requestMatchers("/actuator", "/actuator/**").denyAll() //$NON-NLS-1$ //$NON-NLS-2$
                                        .requestMatchers("/api/auth/me", "/oauth2/**", "/login/**").permitAll() //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                                        .requestMatchers("/api/admin/status", "/api/admin/status/**").access((authentication, context) -> //$NON-NLS-1$ //$NON-NLS-2$
                                                        new AuthorizationDecision(access.current(authentication.get())
                                                                        .filter(ApiDtos.AuthenticatedUser::canViewStatus)
                                                                        .isPresent()))
                                        .anyRequest().access((authentication, context) ->
                                                        new AuthorizationDecision(access.current(authentication.get())
                                                                        .filter(ApiDtos.AuthenticatedUser::accessGranted)
                                                                        .isPresent())))
                        .oauth2Login(login -> login
                                        .authorizedClientService(authorizedClients)
                                        .userInfoEndpoint(userInfo -> userInfo.oidcUserService(oidcUsers)))
                        .logout(logout -> logout.logoutUrl("/api/auth/logout") //$NON-NLS-1$
                                        .invalidateHttpSession(true).clearAuthentication(true)
                                        .deleteCookies("JSESSIONID") //$NON-NLS-1$
                                        .logoutSuccessHandler(logoutSuccessHandler(mapper, registrations)))
                        .sessionManagement(session -> session.sessionFixation(fixation -> fixation.migrateSession()))
                        .exceptionHandling(errors -> errors
                                        .authenticationEntryPoint((request, response, exception) -> json(response,
                                                        mapper, HttpServletResponse.SC_UNAUTHORIZED,
                                                        Map.of("message", "Authentication is required"))) //$NON-NLS-1$ //$NON-NLS-2$
                                        .accessDeniedHandler((request, response, exception) -> json(response, mapper,
                                                        HttpServletResponse.SC_FORBIDDEN,
                                                        Map.of("message", "Access is denied")))) //$NON-NLS-1$ //$NON-NLS-2$
                        ;
        http.addFilterBefore(sessions.guard(), AuthorizationFilter.class);
        var success = new SavedRequestAwareAuthenticationSuccessHandler();
        success.setDefaultTargetUrl("/"); //$NON-NLS-1$
        success.setAlwaysUseDefaultTargetUrl(true);
        http.oauth2Login(login -> login.successHandler((request, response, authentication) -> {
            var principal = (PortfolioOidcPrincipal) authentication.getPrincipal();
            var user = principal.localUser();
            var lock = sessions.lock(user.oidcIssuer(), user.oidcSubject()).readLock();
            lock.lock();
            try
            {
                if (access.current(authentication).isPresent())
                    sessions.remember(request.getSession(false), user.id());
                else
                {
                    PortfolioSessions.invalidate(request.getSession(false));
                    authorizedClients.removeAuthorizedClient("pocket-id", authentication.getName()); //$NON-NLS-1$
                }
                success.onAuthenticationSuccess(request, response, authentication);
            }
            finally
            {
                lock.unlock();
            }
        }));
        return http.build();
    }

    private static LogoutSuccessHandler logoutSuccessHandler(ObjectMapper mapper,
                    ClientRegistrationRepository registrations)
    {
        String login = "/login"; //$NON-NLS-1$
        var oidcLogout = new OidcClientInitiatedLogoutSuccessHandler(registrations);
        oidcLogout.setDefaultTargetUrl(login);
        oidcLogout.setPostLogoutRedirectUri("{baseUrl}" + login); //$NON-NLS-1$

        var formPost = new FormPostRedirectStrategy();
        var localRedirect = new DefaultRedirectStrategy();
        oidcLogout.setRedirectStrategy((request, response, target) -> {
            if (login.equals(target))
                localRedirect.sendRedirect(request, response, target);
            else
                formPost.sendRedirect(request, response, target);
        });

        return (request, response, authentication) -> {
            if (StringUtils.startsWithIgnoreCase(request.getContentType(), MediaType.APPLICATION_FORM_URLENCODED_VALUE))
                oidcLogout.onLogoutSuccess(request, response, authentication);
            else
                json(response, mapper, HttpServletResponse.SC_OK, Map.of("authenticated", false)); //$NON-NLS-1$
        };
    }

    private static void json(HttpServletResponse response, ObjectMapper mapper, int status, Object value)
                    throws IOException
    {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        mapper.writeValue(response.getOutputStream(), value);
    }
}
