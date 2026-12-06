package com.ngokaf.controller;

import com.ngokaf.dto.auth.AuthErrorResponse;
import com.ngokaf.dto.auth.LoginRequest;
import com.ngokaf.dto.auth.UtilisateurConnecteResponse;
import com.ngokaf.entity.Utilisateur;
import com.ngokaf.security.CurrentUtilisateurService;
import com.ngokaf.security.NgokafUserPrincipal;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.session.SessionAuthenticationStrategy;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.http.converter.HttpMessageNotReadableException;

import java.util.Objects;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private static final String MESSAGE_IDENTIFIANTS_INVALIDES =
            "Email ou mot de passe invalide.";

    private final AuthenticationManager authenticationManager;
    private final CurrentUtilisateurService currentUtilisateurService;
    private final SecurityContextRepository securityContextRepository;
    private final SessionAuthenticationStrategy sessionAuthenticationStrategy;
    private final CookieCsrfTokenRepository csrfTokenRepository;

    public AuthController(
            AuthenticationManager authenticationManager,
            CurrentUtilisateurService currentUtilisateurService,
            SecurityContextRepository securityContextRepository,
            SessionAuthenticationStrategy sessionAuthenticationStrategy,
            CookieCsrfTokenRepository csrfTokenRepository) {
        this.authenticationManager = authenticationManager;
        this.currentUtilisateurService = currentUtilisateurService;
        this.securityContextRepository = securityContextRepository;
        this.sessionAuthenticationStrategy = sessionAuthenticationStrategy;
        this.csrfTokenRepository = csrfTokenRepository;
    }

    @PostMapping("/login")
    public ResponseEntity<?> login(
            @Valid @RequestBody LoginRequest loginRequest,
            HttpServletRequest request,
            HttpServletResponse response) {
        Authentication authentication;
        try {
            authentication = authenticationManager.authenticate(
                    new UsernamePasswordAuthenticationToken(
                            loginRequest.email(), loginRequest.motDePasse()));
        } catch (AuthenticationException exception) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(new AuthErrorResponse(MESSAGE_IDENTIFIANTS_INVALIDES));
        }

        if (!(authentication.getPrincipal() instanceof NgokafUserPrincipal)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(new AuthErrorResponse(MESSAGE_IDENTIFIANTS_INVALIDES));
        }

        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);

        Utilisateur utilisateur;
        try {
            utilisateur = currentUtilisateurService.requireAuthenticatedUtilisateur();
        } catch (AccessDeniedException exception) {
            SecurityContextHolder.clearContext();
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(new AuthErrorResponse(MESSAGE_IDENTIFIANTS_INVALIDES));
        }

        sessionAuthenticationStrategy.onAuthentication(authentication, request, response);
        request.getSession(true);
        securityContextRepository.saveContext(context, request, response);

        return ResponseEntity.ok(UtilisateurConnecteResponse.depuis(utilisateur));
    }

    @GetMapping("/me")
    public ResponseEntity<UtilisateurConnecteResponse> me(
            @AuthenticationPrincipal NgokafUserPrincipal principal,
            HttpServletRequest request,
            HttpServletResponse response) {
        if (principal == null) {
            throw new AccessDeniedException("Identité authentifiée invalide.");
        }

        Utilisateur utilisateur;
        try {
            utilisateur = currentUtilisateurService.requireAuthenticatedUtilisateur();
        } catch (AccessDeniedException exception) {
            invaliderSession(request, response);
            throw exception;
        }
        if (!Objects.equals(principal.getUtilisateurId(), utilisateur.getId())) {
            invaliderSession(request, response);
            throw new AccessDeniedException("Identité authentifiée invalide.");
        }

        return ResponseEntity.ok(UtilisateurConnecteResponse.depuis(utilisateur));
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(
            HttpServletRequest request,
            HttpServletResponse response) {
        invaliderSession(request, response);

        return ResponseEntity.noContent().build();
    }

    private void invaliderSession(
            HttpServletRequest request,
            HttpServletResponse response) {
        SecurityContextHolder.clearContext();
        securityContextRepository.saveContext(
                SecurityContextHolder.createEmptyContext(), request, response);

        HttpSession session = request.getSession(false);
        if (session != null) {
            session.invalidate();
        }

        Cookie sessionCookie = new Cookie("JSESSIONID", "");
        sessionCookie.setMaxAge(0);
        sessionCookie.setPath(request.getContextPath().isEmpty()
                ? "/" : request.getContextPath());
        sessionCookie.setHttpOnly(true);
        sessionCookie.setSecure(request.isSecure());
        response.addCookie(sessionCookie);
        csrfTokenRepository.saveToken(null, request, response);
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class})
    public ResponseEntity<AuthErrorResponse> requeteInvalide(Exception exception) {
        return ResponseEntity.badRequest().body(new AuthErrorResponse("Requête invalide."));
    }
}
