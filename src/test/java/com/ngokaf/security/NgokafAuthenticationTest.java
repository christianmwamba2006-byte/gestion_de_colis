package com.ngokaf.security;

import com.ngokaf.entity.Utilisateur;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.InternalAuthenticationServiceException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.logout.LogoutFilter;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.authentication.www.BasicAuthenticationFilter;
import org.springframework.security.web.DefaultSecurityFilterChain;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class NgokafAuthenticationTest {

    private static final String MOT_DE_PASSE = "Ngokaf-test-Password-42";

    @Autowired
    private NgokafUserDetailsService userDetailsService;

    @Autowired
    private CurrentUtilisateurService currentUtilisateurService;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private AuthenticationProvider authenticationProvider;

    @Autowired
    private SecurityFilterChain securityFilterChain;

    @PersistenceContext
    private EntityManager entityManager;

    @AfterEach
    void nettoyerContexteSecurite() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void chargeUnCompteActifParEmailAvecUnPrincipalApplicatif() {
        Utilisateur utilisateur = creerUtilisateur("ACTIF", passwordEncoder.encode(MOT_DE_PASSE));

        var principal = userDetailsService.loadUserByUsername(utilisateur.getEmail());

        assertThat(principal).isInstanceOf(NgokafUserPrincipal.class);
        assertThat(principal).isNotInstanceOf(Utilisateur.class);
        assertThat(principal.getUsername()).isEqualTo(utilisateur.getEmail());
        assertThat(principal.getPassword()).isEqualTo(utilisateur.getMotDePasse());
        assertThat(principal.getAuthorities()).isEmpty();
        assertThat(((NgokafUserPrincipal) principal).getUtilisateurId())
                .isEqualTo(utilisateur.getId());
    }

    @Test
    void refuseUnUtilisateurInexistant() {
        String email = "absent-" + UUID.randomUUID() + "@ngokaf.cd";

        assertThatThrownBy(() ->
                userDetailsService.loadUserByUsername(email))
                .isInstanceOf(UsernameNotFoundException.class);
        assertThatThrownBy(() -> authenticationProvider.authenticate(
                new UsernamePasswordAuthenticationToken(email, MOT_DE_PASSE)))
                .isInstanceOf(BadCredentialsException.class);
    }

    @Test
    void refuseToutStatutAutreQueActif() {
        Utilisateur inactif = creerUtilisateur("INACTIF", passwordEncoder.encode(MOT_DE_PASSE));
        Utilisateur statutEnMinuscule = creerUtilisateur("actif", passwordEncoder.encode(MOT_DE_PASSE));

        assertThatThrownBy(() -> userDetailsService.loadUserByUsername(inactif.getEmail()))
                .isInstanceOf(DisabledException.class);
        assertThatThrownBy(() ->
                userDetailsService.loadUserByUsername(statutEnMinuscule.getEmail()))
                .isInstanceOf(DisabledException.class);
        assertThatThrownBy(() -> authenticationProvider.authenticate(
                new UsernamePasswordAuthenticationToken(
                        inactif.getEmail(), MOT_DE_PASSE)))
                .isInstanceOf(InternalAuthenticationServiceException.class)
                .hasCauseInstanceOf(DisabledException.class);
    }

    @Test
    void leFournisseurDaoVerifieLeMotDePasseAvecBcrypt() {
        Utilisateur utilisateur = creerUtilisateur("ACTIF", passwordEncoder.encode(MOT_DE_PASSE));

        assertThat(passwordEncoder).isInstanceOf(BCryptPasswordEncoder.class);
        assertThat(utilisateur.getMotDePasse()).startsWith("$2");
        assertThat(passwordEncoder.matches(MOT_DE_PASSE, utilisateur.getMotDePasse())).isTrue();

        Authentication authentification = authenticationProvider.authenticate(
                new UsernamePasswordAuthenticationToken(
                        utilisateur.getEmail(), MOT_DE_PASSE));

        assertThat(authentification.isAuthenticated()).isTrue();
        assertThat(authentification.getPrincipal()).isInstanceOf(NgokafUserPrincipal.class);
    }

    @Test
    void refuseUnMotDePasseIncorrectEtNAcceptePasLeClairEnSecours() {
        Utilisateur hache = creerUtilisateur("ACTIF", passwordEncoder.encode(MOT_DE_PASSE));
        Utilisateur enClair = creerUtilisateur("ACTIF", MOT_DE_PASSE);

        assertThatThrownBy(() -> authenticationProvider.authenticate(
                new UsernamePasswordAuthenticationToken(
                        hache.getEmail(), "mauvais-mot-de-passe")))
                .isInstanceOf(BadCredentialsException.class);
        assertThatThrownBy(() -> authenticationProvider.authenticate(
                new UsernamePasswordAuthenticationToken(
                        enClair.getEmail(), MOT_DE_PASSE)))
                .isInstanceOf(BadCredentialsException.class);
    }

    @Test
    void configureLeFournisseurDaoEtLaProtectionDeSession() {
        assertThat(authenticationProvider).isInstanceOf(DaoAuthenticationProvider.class);
        assertThat(securityFilterChain).isInstanceOf(DefaultSecurityFilterChain.class);

        var filters = ((DefaultSecurityFilterChain) securityFilterChain).getFilters();
        assertThat(filters).anyMatch(CsrfFilter.class::isInstance);
        assertThat(filters).noneMatch(BasicAuthenticationFilter.class::isInstance);
        assertThat(filters).noneMatch(UsernamePasswordAuthenticationFilter.class::isInstance);
        assertThat(filters).noneMatch(LogoutFilter.class::isInstance);
    }

    @Test
    void currentUtilisateurRefuseUnCompteDesactiveDepuisUneSessionExistante() {
        Utilisateur utilisateur = creerUtilisateur("ACTIF", passwordEncoder.encode(MOT_DE_PASSE));
        NgokafUserPrincipal principal = (NgokafUserPrincipal)
                userDetailsService.loadUserByUsername(utilisateur.getEmail());
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(
                        principal, null, principal.getAuthorities()));

        utilisateur.setStatut("INACTIF");
        entityManager.flush();

        assertThatThrownBy(currentUtilisateurService::requireAuthenticatedUtilisateur)
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    private Utilisateur creerUtilisateur(String statut, String motDePasse) {
        String email = "auth-" + UUID.randomUUID() + "@ngokaf.cd";
        Utilisateur utilisateur = new Utilisateur(
                "Test", "Ngokaf", "Utilisateur", "0990000000",
                email, motDePasse, statut, LocalDateTime.now());
        entityManager.persist(utilisateur);
        entityManager.flush();
        return utilisateur;
    }
}
