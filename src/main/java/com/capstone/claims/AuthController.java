package com.capstone.claims;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/auth")
class AuthController {
    record Registration(String username, String password, String confirmPassword) {}
    record Token(String headerName, String parameterName, String token) {}

    private final AuthAccountService accounts;

    AuthController(AuthAccountService accounts) {
        this.accounts = accounts;
    }

    @GetMapping("/csrf")
    ResponseEntity<Token> csrf(CsrfToken csrf) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new Token(csrf.getHeaderName(), csrf.getParameterName(), csrf.getToken()));
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    void register(@RequestBody Registration form) {
        accounts.register(form.username(), form.password(), form.confirmPassword());
    }
}
