package com.ngokaf.service;

import com.ngokaf.entity.Agence;
import com.ngokaf.entity.Emplacement;
import com.ngokaf.entity.JournalAudit;
import com.ngokaf.entity.StatutEmplacement;
import com.ngokaf.entity.TypeActionAudit;
import com.ngokaf.entity.Utilisateur;
import com.ngokaf.repository.EmplacementRepository;
import com.ngokaf.repository.JournalAuditRepository;
import com.ngokaf.security.CurrentUtilisateurService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import jakarta.persistence.PersistenceContext;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class EmplacementService {

    @PersistenceContext
    private EntityManager entityManager;

    private final EmplacementRepository emplacementRepository;
    private final JournalAuditRepository journalAuditRepository;
    private final CurrentUtilisateurService currentUtilisateurService;
    private final AffectationService affectationService;
    private final Validator validator;
    private final Clock clock;

    public EmplacementService(
            EmplacementRepository emplacementRepository,
            JournalAuditRepository journalAuditRepository,
            CurrentUtilisateurService currentUtilisateurService,
            AffectationService affectationService,
            Validator validator,
            Clock clock) {
        this.emplacementRepository = emplacementRepository;
        this.journalAuditRepository = journalAuditRepository;
        this.currentUtilisateurService = currentUtilisateurService;
        this.affectationService = affectationService;
        this.validator = validator;
        this.clock = clock;
    }

    @Transactional
    public Emplacement creer(
            Long agenceId, String code, String libelle, String description) {
        Utilisateur acteur = currentUtilisateurService.requireAuthenticatedUtilisateur();
        Agence agence = requireEntity(Agence.class, agenceId, "Agence");
        affectationService.exigerAffectationOperationnelle("AGENT_STOCK", agenceId);
        Emplacement emplacement = new Emplacement(
                code, libelle, description, StatutEmplacement.ACTIF, agence);

        valider(emplacement);
        verifierUniciteCode(agenceId, code, null);
        entityManager.persist(emplacement);
        entityManager.flush();

        journalAuditRepository.save(new JournalAudit(
                TypeActionAudit.CREATION,
                "Emplacement",
                emplacement.getId(),
                null,
                detailsAudit(emplacement, "descriptionPresente="
                        + (description != null && !description.isBlank())),
                acteur,
                LocalDateTime.now(clock)));
        return emplacement;
    }

    @Transactional(readOnly = true)
    public Emplacement consulter(Long emplacementId) {
        Emplacement emplacement = emplacementRepository
                .findById(requireId(emplacementId, "Emplacement"))
                .orElseThrow(() -> new EntityNotFoundException("Emplacement introuvable."));
        affectationService.exigerAffectationPourConsultation(
                "AGENT_STOCK", emplacement.getAgence().getId());
        return emplacement;
    }

    @Transactional(readOnly = true)
    public List<Emplacement> listerParAgence(Long agenceId) {
        requireEntity(Agence.class, agenceId, "Agence");
        affectationService.exigerAffectationPourConsultation("AGENT_STOCK", agenceId);
        return emplacementRepository.findByAgence_IdOrderByCodeEmplacementAscIdAsc(agenceId);
    }

    @Transactional(readOnly = true)
    public List<Emplacement> listerActifsParAgence(Long agenceId) {
        requireEntity(Agence.class, agenceId, "Agence");
        affectationService.exigerAffectationPourConsultation("AGENT_STOCK", agenceId);
        return emplacementRepository.findActifsByAgenceId(agenceId);
    }

    @Transactional(readOnly = true)
    public Emplacement rechercherParCode(Long agenceId, String code) {
        requireEntity(Agence.class, agenceId, "Agence");
        if (code == null || code.isBlank() || code.length() > 50) {
            throw new IllegalArgumentException("Le code de l'emplacement est invalide.");
        }
        affectationService.exigerAffectationPourConsultation("AGENT_STOCK", agenceId);
        return emplacementRepository.findByAgence_IdAndCodeEmplacement(agenceId, code)
                .orElseThrow(() -> new EntityNotFoundException("Emplacement introuvable."));
    }

    @Transactional
    public Emplacement modifier(
            Long emplacementId, Long agenceId, String code,
            String libelle, String description) {
        Utilisateur acteur = currentUtilisateurService.requireAuthenticatedUtilisateur();
        Emplacement emplacement = requireEmplacement(emplacementId);
        if (!Objects.equals(emplacement.getAgence().getId(), agenceId)) {
            throw new IllegalArgumentException(
                    "L'agence d'un emplacement ne peut pas être modifiée; créez un nouvel emplacement.");
        }
        affectationService.exigerAffectationOperationnelle("AGENT_STOCK", agenceId);

        Emplacement candidat = new Emplacement(
                code, libelle, description, emplacement.getStatut(), emplacement.getAgence());
        valider(candidat);
        verifierUniciteCode(agenceId, code, emplacement.getId());

        String ancienneValeur = detailsAudit(emplacement, "descriptionPresente="
                + (emplacement.getDescription() != null
                && !emplacement.getDescription().isBlank()));
        boolean descriptionModifiee = !Objects.equals(emplacement.getDescription(), description);

        emplacement.setCodeEmplacement(code);
        emplacement.setLibelle(libelle);
        emplacement.setDescription(description);
        entityManager.flush();

        journalAuditRepository.save(new JournalAudit(
                TypeActionAudit.MODIFICATION,
                "Emplacement",
                emplacement.getId(),
                ancienneValeur,
                detailsAudit(emplacement, "descriptionModifiee=" + descriptionModifiee),
                acteur,
                LocalDateTime.now(clock)));
        return emplacement;
    }

    @Transactional
    public Emplacement desactiver(Long emplacementId) {
        Utilisateur acteur = currentUtilisateurService.requireAuthenticatedUtilisateur();
        Emplacement emplacement = requireEmplacement(emplacementId);
        affectationService.exigerAffectationOperationnelle(
                "AGENT_STOCK", emplacement.getAgence().getId());
        if (emplacement.getStatut() == StatutEmplacement.INACTIF) {
            throw new IllegalStateException("L'emplacement est déjà inactif.");
        }

        emplacement.setStatut(StatutEmplacement.INACTIF);
        entityManager.flush();

        journalAuditRepository.save(new JournalAudit(
                TypeActionAudit.CHANGEMENT_STATUT,
                "Emplacement",
                emplacement.getId(),
                "statut=ACTIF",
                "statut=INACTIF",
                acteur,
                LocalDateTime.now(clock)));
        return emplacement;
    }

    private Emplacement requireEmplacement(Long emplacementId) {
        return emplacementRepository.findById(requireId(emplacementId, "Emplacement"))
                .orElseThrow(() -> new EntityNotFoundException("Emplacement introuvable."));
    }

    private <T> T requireEntity(Class<T> type, Long id, String label) {
        if (id == null) {
            throw new IllegalArgumentException(label + " obligatoire.");
        }
        T entity = entityManager.find(type, id);
        if (entity == null) {
            throw new EntityNotFoundException(label + " introuvable.");
        }
        return entity;
    }

    private Long requireId(Long id, String label) {
        if (id == null) {
            throw new IllegalArgumentException(label + " obligatoire.");
        }
        return id;
    }

    private void verifierUniciteCode(Long agenceId, String code, Long emplacementId) {
        emplacementRepository.findByAgence_IdAndCodeEmplacement(agenceId, code)
                .filter(existant -> !Objects.equals(existant.getId(), emplacementId))
                .ifPresent(existant -> {
                    throw new IllegalArgumentException(
                            "Ce code est déjà utilisé dans cette agence.");
                });
    }

    private void valider(Emplacement emplacement) {
        Set<ConstraintViolation<Emplacement>> violations = validator.validate(emplacement);
        if (!violations.isEmpty()) {
            String message = violations.stream()
                    .map(ConstraintViolation::getMessage)
                    .sorted(Comparator.naturalOrder())
                    .collect(Collectors.joining(" "));
            throw new IllegalArgumentException(message);
        }
    }

    private String detailsAudit(Emplacement emplacement, String complement) {
        return "code=" + emplacement.getCodeEmplacement()
                + ", libelle=" + emplacement.getLibelle()
                + ", " + complement;
    }
}
