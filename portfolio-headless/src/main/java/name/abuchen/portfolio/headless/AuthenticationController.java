package name.abuchen.portfolio.headless;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import name.abuchen.portfolio.headless.ApiDtos.AuthenticatedUser;

@RestController
@RequestMapping("/api/auth")
class AuthenticationController
{
    private final UserAccessService access;

    AuthenticationController(UserAccessService access)
    {
        this.access = access;
    }

    @GetMapping("/me")
    ResponseEntity<AuthenticatedUser> me(Authentication authentication, CsrfToken csrfToken)
    {
        // Accessing the deferred token causes CookieCsrfTokenRepository to send
        // XSRF-TOKEN, including for the unauthenticated login page.
        csrfToken.getToken();
        return access.current(authentication).map(ResponseEntity::ok)
                        .orElseGet(() -> ResponseEntity.status(HttpStatus.UNAUTHORIZED).build());
    }
}
