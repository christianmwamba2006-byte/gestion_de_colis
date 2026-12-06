package com.ngokaf.service;

import com.ngokaf.entity.Affectation;
import com.ngokaf.entity.Agence;
import com.ngokaf.entity.Role;
import com.ngokaf.entity.Utilisateur;
import com.ngokaf.repository.AffectationRepository;
import com.ngokaf.security.CurrentUtilisateurService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import jakarta.persistence.PersistenceContext;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Set;

@Service
public class AffectationService {

    private static final String STATUT_AFFECTATION_ACTIVE = "ACTIF";
    private static final String STATUT_AGENCE_ACTIVE = "ACTIVE";
    private static final String ROLE_ADMINISTRATEUR = "ADMINISTRATEUR";
    private static final Set<String> ROLES_RECONNUS = Set.of(
            ROLE_ADMINISTRATEUR,
            "AGENT_ENREGISTREMENT",
            "AGENT_STOCK",
            "RESPONSABLE_AGENCE");

    @PersistenceContext
    private EntityManager entityManager;

    private final AffectationRepository affectationRepository;
    private final CurrentUtilisateurService currentUtilisateurService;
    private final Clock clock;

    public AffectationService(
            AffectationRepository affectationRepository,
            CurrentUtilisateurService currentUtilisateurService,
            Clock clock) {
        this.affectationRepository = affectationRepository;
        this.currentUtilisateurService = currentUtilisateurService;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public List<Affectation> listerAffectationsValidesUtilisateurCourant() {
        Utilisateur utilisateur = currentUtilisateurService.requireAuthenticatedUtilisateur();
        LocalDateTime instant = LocalDateTime.now(clock);
        return trouverAffectationsValides(utilisateur.getId(), instant);
    }

    @Transactional(readOnly = true)
    public Affectation exigerAffectationOperationnelle(String codeRole, Long agenceId) {
        Utilisateur utilisateur = currentUtilisateurService.requireAuthenticatedUtilisateur();
        validerCodeRole(codeRole);
        if (agenceId == null) {
            throw new IllegalArgumentException("L'agence est obligatoire.");
        }

        Agence agence = entityManager.find(Agence.class, agenceId);
        if (agence == null) {
            throw new EntityNotFoundException("Agence introuvable.");
        }
        if (!STATUT_AGENCE_ACTIVE.equals(agence.getStatut())) {
            throw new AccessDeniedException(
                    "Une agence inactive ne permet pas de nouvelle opération.");
        }

        return trouverAffectationAutorisee(utilisateur.getId(), codeRole, agenceId);
    }

    @Transactional(readOnly = true)
    public Affectation exigerAffectationPourConsultation(String codeRole, Long agenceId) {
        Utilisateur utilisateur = currentUtilisateurService.requireAuthenticatedUtilisateur();
        validerCodeRole(codeRole);
        if (agenceId == null) {
            throw new IllegalArgumentException("L'agence est obligatoire.");
        }

        return trouverAffectationAutorisee(utilisateur.getId(), codeRole, agenceId);
    }

    @Transactional(readOnly = true)
    public Affectation exigerAdministrateurGlobal() {
        Utilisateur utilisateur = currentUtilisateurService.requireAuthenticatedUtilisateur();
        LocalDateTime instant = LocalDateTime.now(clock);
        return trouverAffectationsValides(utilisateur.getId(), instant).stream()
                .filter(this::estAdministrateurGlobal)
                .findFirst()
                .orElseThrow(() -> new AccessDeniedException(
                        "Une affectation Administrateur globale est requise."));
    }

    private Affectation trouverAffectationAutorisee(
            Long utilisateurId, String codeRole, Long agenceId) {
        LocalDateTime instant = LocalDateTime.now(clock);
        List<Affectation> affectations =
                trouverAffectationsValides(utilisateurId, instant);
        return affectations.stream()
                .filter(affectation -> correspondAuRoleEtAgence(
                        affectation, codeRole, agenceId))
                .findFirst()
                .or(() -> affectations.stream()
                        .filter(this::estAdministrateurGlobal)
                        .findFirst())
                .orElseThrow(() -> new AccessDeniedException(
                        "Aucune affectation valide n'autorise ce rôle dans cette agence."));
    }

    private List<Affectation> trouverAffectationsValides(
            Long utilisateurId, LocalDateTime instant) {
        return affectationRepository.findValidesA(
                        utilisateurId, STATUT_AFFECTATION_ACTIVE, instant)
                .stream()
                .filter(Objects::nonNull)
                .filter(affectation ->
                        STATUT_AFFECTATION_ACTIVE.equals(affectation.getStatut()))
                .filter(affectation -> affectation.getDateDebut() != null
                        && !affectation.getDateDebut().isAfter(instant))
                .filter(affectation -> affectation.getDateFin() == null
                        || instant.isBefore(affectation.getDateFin()))
                .toList();
    }

    private boolean correspondAuRoleEtAgence(
            Affectation affectation, String codeRole, Long agenceId) {
        Role role = affectation.getRole();
        Agence agence = affectation.getAgence();
        return role != null
                && codeRole.equals(role.getCode())
                && agence != null
                && Objects.equals(agenceId, agence.getId());
    }

    private boolean estAdministrateurGlobal(Affectation affectation) {
        Role role = affectation.getRole();
        return role != null
                && ROLE_ADMINISTRATEUR.equals(role.getCode())
                && affectation.getAgence() == null;
    }

    private void validerCodeRole(String codeRole) {
        if (codeRole == null || !ROLES_RECONNUS.contains(codeRole)) {
            throw new IllegalArgumentException("Le code du rôle est invalide.");
        }
    }
}
