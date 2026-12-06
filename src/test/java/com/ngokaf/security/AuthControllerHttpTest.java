package com.ngokaf.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ngokaf.entity.Utilisateur;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.http.MediaType;

import jakarta.servlet.http.Cookie;
import java.time.LocalDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class AuthControllerHttpTest {

    private static final String MOT_DE_PASSE = "Ngokaf-http-test-Password-42";
    private static final String HEADER_CSRF = "X-XSRF-TOKEN";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @PersistenceContext
    private EntityManager entityManager;

    @AfterEach
    void nettoyerContexteSecurite() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void connexionReussieRetourneUnDtoPublic() throws Exception {
        Utilisateur utilisateur = creerUtilisateur("ACTIF", passwordEncoder.encode(MOT_DE_PASSE));
        Cookie csrf = obtenirCookieCsrf();

        mockMvc.perform(requeteLogin(utilisateur.getEmail(), MOT_DE_PASSE, csrf))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(utilisateur.getId()))
                .andExpect(jsonPath("$.nom").value("Nom test"))
                .andExpect(jsonPath("$.postnom").value("Postnom test"))
                .andExpect(jsonPath("$.prenom").value("Prenom test"))
                .andExpect(jsonPath("$.email").value(utilisateur.getEmail()))
                .andExpect(jsonPath("$.statut").value("ACTIF"))
                .andExpect(jsonPath("$.motDePasse").doesNotExist())
                .andExpect(jsonPath("$.password").doesNotExist());
    }

    @Test
    void refuseUnMotDePasseIncorrectAvecUnMessageGenerique() throws Exception {
        Utilisateur utilisateur = creerUtilisateur("ACTIF", passwordEncoder.encode(MOT_DE_PASSE));
        Cookie csrf = obtenirCookieCsrf();

        mockMvc.perform(requeteLogin(utilisateur.getEmail(), "incorrect", csrf))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("Email ou mot de passe invalide."));
    }

    @Test
    void refuseUnCompteInactif() throws Exception {
        Utilisateur utilisateur = creerUtilisateur(
                "INACTIF", passwordEncoder.encode(MOT_DE_PASSE));
        Cookie csrf = obtenirCookieCsrf();

        mockMvc.perform(requeteLogin(utilisateur.getEmail(), MOT_DE_PASSE, csrf))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("Email ou mot de passe invalide."));
    }

    @Test
    void refuseUnStatutQuiNestPasExactementActif() throws Exception {
        Utilisateur utilisateur = creerUtilisateur(
                "actif", passwordEncoder.encode(MOT_DE_PASSE));
        Cookie csrf = obtenirCookieCsrf();

        mockMvc.perform(requeteLogin(utilisateur.getEmail(), MOT_DE_PASSE, csrf))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("Email ou mot de passe invalide."));
    }

    @Test
    void connexionCreeUneSessionAuthentifieeAvecUnPrincipalApplicatif() throws Exception {
        Utilisateur utilisateur = creerUtilisateur("ACTIF", passwordEncoder.encode(MOT_DE_PASSE));
        Cookie csrf = obtenirCookieCsrf();

        MvcResult resultat = mockMvc.perform(
                        requeteLogin(utilisateur.getEmail(), MOT_DE_PASSE, csrf))
                .andExpect(status().isOk())
                .andReturn();

        assertThat(resultat.getRequest().getSession(false)).isInstanceOf(MockHttpSession.class);
        MockHttpSession session =
                (MockHttpSession) resultat.getRequest().getSession(false);
        Object principal = session.getAttribute(
                "SPRING_SECURITY_CONTEXT") == null
                ? null
                : ((org.springframework.security.core.context.SecurityContext)
                        session.getAttribute("SPRING_SECURITY_CONTEXT")).getAuthentication()
                        .getPrincipal();
        assertThat(principal).isInstanceOf(NgokafUserPrincipal.class);
    }

    @Test
    void utilisateurConnectePeutConsulterSonProfil() throws Exception {
        Utilisateur utilisateur = creerUtilisateur("ACTIF", passwordEncoder.encode(MOT_DE_PASSE));
        Cookie csrf = obtenirCookieCsrf();
        MvcResult resultat = mockMvc.perform(
                        requeteLogin(utilisateur.getEmail(), MOT_DE_PASSE, csrf))
                .andExpect(status().isOk())
                .andReturn();
        MockHttpSession session =
                (MockHttpSession) resultat.getRequest().getSession(false);

        mockMvc.perform(get("/api/auth/me").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(utilisateur.getId()))
                .andExpect(jsonPath("$.email").value(utilisateur.getEmail()))
                .andExpect(jsonPath("$.statut").value("ACTIF"))
                .andExpect(jsonPath("$.motDePasse").doesNotExist());
    }

    @Test
    void consultationDuProfilSansSessionRetourne401() throws Exception {
        mockMvc.perform(get("/api/auth/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("Authentification requise."));
    }

    @Test
    void consultationRefuseUneSessionDontLeCompteEstDesactive() throws Exception {
        Utilisateur utilisateur = creerUtilisateur("ACTIF", passwordEncoder.encode(MOT_DE_PASSE));
        Cookie csrf = obtenirCookieCsrf();
        MvcResult resultat = mockMvc.perform(
                        requeteLogin(utilisateur.getEmail(), MOT_DE_PASSE, csrf))
                .andExpect(status().isOk())
                .andReturn();
        MockHttpSession session =
                (MockHttpSession) resultat.getRequest().getSession(false);

        utilisateur.setStatut("INACTIF");
        entityManager.flush();

        mockMvc.perform(get("/api/auth/me").session(session))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("Requête refusée."));
        assertThat(session.isInvalid()).isTrue();
    }

    @Test
    void deconnexionInvalideLaSessionEtSupprimeLesCookies() throws Exception {
        Utilisateur utilisateur = creerUtilisateur("ACTIF", passwordEncoder.encode(MOT_DE_PASSE));
        Cookie csrf = obtenirCookieCsrf();
        MvcResult resultat = mockMvc.perform(
                        requeteLogin(utilisateur.getEmail(), MOT_DE_PASSE, csrf))
                .andExpect(status().isOk())
                .andReturn();
        MockHttpSession session =
                (MockHttpSession) resultat.getRequest().getSession(false);

        var logoutResult = mockMvc.perform(post("/api/auth/logout")
                        .session(session)
                        .cookie(csrf)
                        .header(HEADER_CSRF, csrf.getValue()))
                .andExpect(status().isNoContent())
                .andReturn();

        assertThat(session.isInvalid()).isTrue();
        assertThat(logoutResult.getResponse().getCookie("JSESSIONID").getMaxAge()).isZero();
        mockMvc.perform(get("/api/auth/me"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void deconnexionSansSessionRetourne401() throws Exception {
        Cookie csrf = obtenirCookieCsrf();

        mockMvc.perform(post("/api/auth/logout")
                        .cookie(csrf)
                        .header(HEADER_CSRF, csrf.getValue()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("Authentification requise."));
    }

    @Test
    void refuseLePostSansJetonCsrf() throws Exception {
        Utilisateur utilisateur = creerUtilisateur("ACTIF", passwordEncoder.encode(MOT_DE_PASSE));

        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(contenuLogin(utilisateur.getEmail(), MOT_DE_PASSE)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("Requête refusée."));
    }

    @Test
    void requeteLoginInvalideRetourne400() throws Exception {
        Cookie csrf = obtenirCookieCsrf();

        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .cookie(csrf)
                        .header(HEADER_CSRF, csrf.getValue())
                        .content("{\"email\":\"\",\"motDePasse\":\"\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Requête invalide."));
    }

    @Test
    void accepteLePostAvecLeJetonCsrfDuCookie() throws Exception {
        Utilisateur utilisateur = creerUtilisateur("ACTIF", passwordEncoder.encode(MOT_DE_PASSE));
        Cookie csrf = obtenirCookieCsrf();

        mockMvc.perform(requeteLogin(utilisateur.getEmail(), MOT_DE_PASSE, csrf))
                .andExpect(status().isOk());
    }

    private Cookie obtenirCookieCsrf() throws Exception {
        MvcResult resultat = mockMvc.perform(get("/api/auth/me"))
                .andExpect(status().isUnauthorized())
                .andReturn();
        Cookie csrf = resultat.getResponse().getCookie("XSRF-TOKEN");
        assertThat(csrf).isNotNull();
        return csrf;
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder requeteLogin(
            String email, String motDePasse, Cookie csrf) throws Exception {
        return post("/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .cookie(csrf)
                .header(HEADER_CSRF, csrf.getValue())
                .content(contenuLogin(email, motDePasse));
    }

    private String contenuLogin(String email, String motDePasse) throws Exception {
        return objectMapper.writeValueAsString(
                new LoginPayload(email, motDePasse));
    }

    private Utilisateur creerUtilisateur(String statut, String motDePasseHache) {
        String suffixe = UUID.randomUUID().toString();
        Utilisateur utilisateur = new Utilisateur(
                "Nom test", "Postnom test", "Prenom test", "0990000000",
                "auth-http-" + suffixe + "@ngokaf.cd", motDePasseHache,
                statut, LocalDateTime.now());
        entityManager.persist(utilisateur);
        entityManager.flush();
        return utilisateur;
    }

    private record LoginPayload(String email, String motDePasse) {
    }
}
