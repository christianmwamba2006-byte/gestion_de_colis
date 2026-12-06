package com.ngokaf.service;

import com.ngokaf.entity.Affectation;
import com.ngokaf.entity.Agence;
import com.ngokaf.entity.Role;
import com.ngokaf.entity.Utilisateur;
import com.ngokaf.repository.AffectationRepository;
import com.ngokaf.security.CurrentUtilisateurService;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AffectationServiceTest {

    private static final Long UTILISATEUR_ID = 17L;
    private static final Long AGENCE_ID = 31L;
    private static final Long AUTRE_AGENCE_ID = 32L;
    private static final ZoneId FUSEAU = ZoneId.of("Africa/Lubumbashi");
    private static final LocalDateTime INSTANT =
            LocalDateTime.of(2026, 6, 15, 12, 0);

    private final AffectationRepository affectationRepository =
            mock(AffectationRepository.class);
    private final CurrentUtilisateurService currentUtilisateurService =
            mock(CurrentUtilisateurService.class);
    private final EntityManager entityManager = mock(EntityManager.class);
    private final Utilisateur utilisateur = mock(Utilisateur.class);
    private final Clock clock = Clock.fixed(
            Instant.parse("2026-06-15T10:00:00Z"), FUSEAU);

    private AffectationService affectationService;

    @BeforeEach
    void initialiserService() {
        affectationService = new AffectationService(
                affectationRepository, currentUtilisateurService, clock);
        ReflectionTestUtils.setField(affectationService, "entityManager", entityManager);
        when(currentUtilisateurService.requireAuthenticatedUtilisateur())
                .thenReturn(utilisateur);
        when(utilisateur.getId()).thenReturn(UTILISATEUR_ID);
    }

    @Test
    void accepteUneAffectationActiveValidePourLeRoleEtLAgenceDemandes() {
        Agence agence = agence(AGENCE_ID, "ACTIVE");
        Affectation valide = affectation(
                "AGENT_STOCK", agence, INSTANT, INSTANT.plusHours(1), "ACTIF");
        Affectation statutNonExact = affectation(
                "AGENT_STOCK", agence, INSTANT, null, "actif");
        Affectation sansDateDebut = affectation(
                "AGENT_STOCK", agence, null, null, "ACTIF");
        when(affectationRepository.findValidesA(UTILISATEUR_ID, "ACTIF", INSTANT))
                .thenReturn(List.of(valide, statutNonExact, sansDateDebut));
        when(entityManager.find(Agence.class, AGENCE_ID)).thenReturn(agence);

        assertThat(affectationService.listerAffectationsValidesUtilisateurCourant())
                .containsExactly(valide);
        assertThat(affectationService.exigerAffectationOperationnelle(
                "AGENT_STOCK", AGENCE_ID))
                .isSameAs(valide);
        verify(affectationRepository, times(2))
                .findValidesA(UTILISATEUR_ID, "ACTIF", INSTANT);
    }

    @Test
    void refuseUneAffectationExpiree() {
        Agence agence = agence(AGENCE_ID, "ACTIVE");
        Affectation expiree = affectation(
                "AGENT_STOCK", agence, INSTANT.minusDays(1), INSTANT, "ACTIF");
        when(affectationRepository.findValidesA(UTILISATEUR_ID, "ACTIF", INSTANT))
                .thenReturn(List.of(expiree));
        when(entityManager.find(Agence.class, AGENCE_ID)).thenReturn(agence);

        assertThatThrownBy(() -> affectationService.exigerAffectationOperationnelle(
                "AGENT_STOCK", AGENCE_ID))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void refuseUneAffectationDontLaDateDeDebutEstFuture() {
        Agence agence = agence(AGENCE_ID, "ACTIVE");
        Affectation future = affectation(
                "AGENT_STOCK", agence, INSTANT.plusNanos(1), null, "ACTIF");
        when(affectationRepository.findValidesA(UTILISATEUR_ID, "ACTIF", INSTANT))
                .thenReturn(List.of(future));
        when(entityManager.find(Agence.class, AGENCE_ID)).thenReturn(agence);

        assertThatThrownBy(() -> affectationService.exigerAffectationOperationnelle(
                "AGENT_STOCK", AGENCE_ID))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void neCombinePasLeRoleEtLAgenceDeDeuxAffectationsDifferentes() {
        Agence agenceDemandee = agence(AGENCE_ID, "ACTIVE");
        Agence autreAgence = agence(AUTRE_AGENCE_ID, "ACTIVE");
        Affectation roleDansAutreAgence = affectation(
                "AGENT_STOCK", autreAgence, INSTANT.minusDays(1), null, "ACTIF");
        Affectation autreRoleDansAgenceDemandee = affectation(
                "AGENT_ENREGISTREMENT", agenceDemandee,
                INSTANT.minusDays(1), null, "ACTIF");
        when(affectationRepository.findValidesA(UTILISATEUR_ID, "ACTIF", INSTANT))
                .thenReturn(List.of(roleDansAutreAgence, autreRoleDansAgenceDemandee));
        when(entityManager.find(Agence.class, AGENCE_ID)).thenReturn(agenceDemandee);

        assertThatThrownBy(() -> affectationService.exigerAffectationOperationnelle(
                "AGENT_STOCK", AGENCE_ID))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void reconnaitUnAdministrateurGlobalEtLautoriseSurUneAgenceActive() {
        Agence agence = agence(AGENCE_ID, "ACTIVE");
        Affectation administrateurGlobal = affectation(
                "ADMINISTRATEUR", null, INSTANT.minusDays(1), null, "ACTIF");
        when(affectationRepository.findValidesA(UTILISATEUR_ID, "ACTIF", INSTANT))
                .thenReturn(List.of(administrateurGlobal));
        when(entityManager.find(Agence.class, AGENCE_ID)).thenReturn(agence);

        assertThat(affectationService.exigerAdministrateurGlobal())
                .isSameAs(administrateurGlobal);
        assertThat(affectationService.exigerAffectationOperationnelle(
                "AGENT_STOCK", AGENCE_ID))
                .isSameAs(administrateurGlobal);
    }

    @Test
    void refuseUnAdministrateurAvecUneAgenceCommeAdministrateurGlobal() {
        Agence agence = agence(AGENCE_ID, "ACTIVE");
        Affectation administrateurAgence = affectation(
                "ADMINISTRATEUR", agence, INSTANT.minusDays(1), null, "ACTIF");
        when(affectationRepository.findValidesA(UTILISATEUR_ID, "ACTIF", INSTANT))
                .thenReturn(List.of(administrateurAgence));

        assertThatThrownBy(() -> affectationService.exigerAdministrateurGlobal())
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void refuseUneAffectationSansAgencePourUnRoleNonAdministrateur() {
        Agence agence = agence(AGENCE_ID, "ACTIVE");
        Affectation sansAgence = affectation(
                "AGENT_STOCK", null, INSTANT.minusDays(1), null, "ACTIF");
        when(affectationRepository.findValidesA(UTILISATEUR_ID, "ACTIF", INSTANT))
                .thenReturn(List.of(sansAgence));
        when(entityManager.find(Agence.class, AGENCE_ID)).thenReturn(agence);

        assertThatThrownBy(() -> affectationService.exigerAffectationOperationnelle(
                "AGENT_STOCK", AGENCE_ID))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void refuseUneAgenceInactiveMemePourUnAdministrateurGlobal() {
        Agence agenceInactive = agence(AGENCE_ID, "INACTIVE");
        Affectation administrateurGlobal = affectation(
                "ADMINISTRATEUR", null, INSTANT.minusDays(1), null, "ACTIF");
        when(affectationRepository.findValidesA(UTILISATEUR_ID, "ACTIF", INSTANT))
                .thenReturn(List.of(administrateurGlobal));
        when(entityManager.find(Agence.class, AGENCE_ID)).thenReturn(agenceInactive);

        assertThatThrownBy(() -> affectationService.exigerAffectationOperationnelle(
                "AGENT_STOCK", AGENCE_ID))
                .isInstanceOf(AccessDeniedException.class);
    }

    private Affectation affectation(
            String codeRole,
            Agence agence,
            LocalDateTime dateDebut,
            LocalDateTime dateFin,
            String statut) {
        return new Affectation(
                dateDebut, dateFin, statut, utilisateur,
                new Role(codeRole, codeRole, null), agence);
    }

    private Agence agence(Long id, String statut) {
        Agence agence = new Agence("Agence test", "Adresse", "0990000000", statut, null);
        agence.setId(id);
        return agence;
    }
}
